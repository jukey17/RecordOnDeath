package io.github.jukey17.replayrecorder;

import ca.spottedleaf.moonrise.patches.entity_tracker.EntityTrackerEntity;
import io.github.jukey17.replayrecorder.Timeline.Action;
import io.github.jukey17.replayrecorder.Timeline.Entry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.RegistrySynchronization;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ClientboundUpdateEnabledFeaturesPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.network.protocol.game.ClientboundInitializeBorderPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagNetworkSerialization;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.Scoreboard;

/** Reads the state of the game as one player sees it. On the main thread only. */
final class World {
	private World() {}

	/** What a client is told before it enters the world. It is the same for everyone. */
	static List<Entry> configuration(MinecraftServer server) {
		List<Packet<? super ClientConfigurationPacketListener>> packets = new ArrayList<>();
		packets.add(new ClientboundUpdateEnabledFeaturesPacket(FeatureFlags.REGISTRY.toNames(server.getWorldData().enabledFeatures())));
		RegistrySynchronization.packRegistries(server.registryAccess().createSerializationContext(NbtOps.INSTANCE),
				server.registries().getAccessFrom(RegistryLayer.WORLD), Set.of(), (key, entries) -> packets.add(new ClientboundRegistryDataPacket(key, entries)));
		packets.add(new ClientboundUpdateTagsPacket(TagNetworkSerialization.serializeTagsToNetwork(server.registries())));
		var codec = ConfigurationProtocols.CLIENTBOUND.codec();
		return packets.stream().map(packet -> new Entry(Action.CONFIGURATION_PACKET, Packets.bytes(buffer -> codec.encode(buffer, packet)))).toList();
	}

	static Packet<?> login(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		return new ClientboundLoginPacket(player.getId(), player.level().getLevelData().isHardcore(), server.levelKeys(), server.getMaxPlayers(),
				server.getPlayerList().getViewDistance(), server.getPlayerList().getSimulationDistance(), false, true, false,
				player.createCommonSpawnInfo(player.level()), false, false);
	}

	static Entry localPlayer(ServerPlayer player) {
		return new Entry(Action.CREATE_LOCAL_PLAYER, Packets.bytes(bytes -> {
			FriendlyByteBuf buffer = new FriendlyByteBuf(bytes);
			buffer.writeUUID(player.getUUID());
			buffer.writeDouble(player.getX());
			buffer.writeDouble(player.getY());
			buffer.writeDouble(player.getZ());
			buffer.writeFloat(player.getXRot());
			buffer.writeFloat(player.getYRot());
			buffer.writeFloat(player.getYHeadRot());
			buffer.writeDouble(player.getDeltaMovement().x);
			buffer.writeDouble(player.getDeltaMovement().y);
			buffer.writeDouble(player.getDeltaMovement().z);
			ByteBufCodecs.GAME_PROFILE.encode(buffer, player.getGameProfile());
			buffer.writeVarInt(player.gameMode().getId());
		}));
	}

	/** The state of the level and the server, without chunks and entities. */
	static List<Packet<?>> surroundings(ServerPlayer player) {
		ServerLevel level = player.level();
		List<Packet<?>> packets = new ArrayList<>();
		packets.add(ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(level.getServer().getPlayerList().getPlayers().stream()
				.filter(other -> player.getBukkitEntity().canSee(other.getBukkitEntity())).toList()));
		packets.add(new ClientboundInitializeBorderPacket(level.getWorldBorder()));
		// Paper has a clock for every level; the one of the server stands still.
		packets.add(level.clockManager().createFullSyncPacket(player));
		if (level.isRaining()) {
			packets.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.START_RAINING, 0));
			packets.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.RAIN_LEVEL_CHANGE, level.getRainLevel(1)));
			packets.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.THUNDER_LEVEL_CHANGE, level.getThunderLevel(1)));
		}
		Scoreboard scoreboard = player.getBukkitEntity().getScoreboard().getHandle();
		scoreboard.getPlayerTeams().forEach(team -> packets.add(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true)));
		if (scoreboard instanceof ServerScoreboard shown) {
			Set<Objective> added = new HashSet<>();
			for (DisplaySlot slot : DisplaySlot.values()) {
				Objective objective = shown.getDisplayObjective(slot);
				// The packets name all slots in which the objective is shown.
				if (objective != null && added.add(objective)) {
					packets.addAll(shown.getStartTrackingPackets(objective));
				}
			}
		}
		return packets;
	}

	/** What others see of the player, except for the equipment, which the client of the player gets in another way. */
	static List<Packet<?>> self(ServerPlayer player) {
		List<Packet<?>> packets = new ArrayList<>();
		var data = player.getEntityData().getNonDefaultValues();
		if (data != null) {
			packets.add(new ClientboundSetEntityDataPacket(player.getId(), data));
		}
		packets.add(new ClientboundUpdateAttributesPacket(player.getId(), player.getAttributes().getSyncableAttributes()));
		return packets;
	}

	static List<Packet<?>> entities(ServerPlayer player) {
		List<Packet<?>> packets = new ArrayList<>();
		for (Entity entity : player.level().getAllEntities()) {
			if (entity != player && sees(player, entity)) {
				tracked(entity).serverEntity.sendPairingData(player, packets::add);
			}
		}
		return packets;
	}

	static boolean sees(ServerPlayer player, Entity entity) {
		ChunkMap.TrackedEntity tracked = tracked(entity);
		return tracked != null && tracked.seenBy.contains(player.connection);
	}

	private static ChunkMap.TrackedEntity tracked(Entity entity) {
		return ((EntityTrackerEntity) entity).moonrise$getTrackedEntity();
	}

	/** The chunks that the client already has. */
	static List<ClientboundLevelChunkWithLightPacket> sentChunks(ServerPlayer player) {
		List<ClientboundLevelChunkWithLightPacket> packets = new ArrayList<>();
		if (player.moonrise$getChunkLoader() != null) {
			for (long position : player.getBukkitEntity().getSentChunkKeys()) {
				ClientboundLevelChunkWithLightPacket packet = chunk(player.level(), position);
				if (packet != null) {
					packets.add(packet);
				}
			}
		}
		return packets;
	}

	/** Null when the chunk is not loaded. */
	static ClientboundLevelChunkWithLightPacket chunk(ServerLevel level, long position) {
		LevelChunk chunk = level.getChunkIfLoaded((int) position, (int) (position >> 32));
		return chunk == null ? null : new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null, false);
	}
}

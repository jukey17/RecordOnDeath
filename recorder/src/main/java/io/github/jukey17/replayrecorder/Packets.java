package io.github.jukey17.replayrecorder;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.game.*;

/** Which packets a replay contains, and their bytes. */
final class Packets {
	/**
	 * The packets that Flashback can play. A single other one makes it fail, so whatever is not listed is left out.
	 * Movements are not listed, because they are recorded as Action.MOVE_ENTITIES. The others that are missing only
	 * concern the client that is connected, such as its menus, or are kept track of, such as the loaded chunks.
	 */
	private static final Set<Class<?>> PLAYABLE = Set.of(
			ClientboundAddEntityMotionPacket.class, ClientboundAddEntityPacket.class, ClientboundAddTransientBlockPacket.class,
			ClientboundAnimatePacket.class, ClientboundBlockDestructionPacket.class, ClientboundBlockEntityDataPacket.class,
			ClientboundBlockEventPacket.class, ClientboundBlockUpdatePacket.class, ClientboundBossEventPacket.class,
			ClientboundChangeDifficultyPacket.class, ClientboundChunksBiomesPacket.class, ClientboundClearTitlesPacket.class,
			ClientboundDamageEventPacket.class, ClientboundDisguisedChatPacket.class, ClientboundEntityEventPacket.class,
			ClientboundExplodePacket.class, ClientboundGameEventPacket.class, ClientboundHurtAnimationPacket.class,
			ClientboundInitializeBorderPacket.class, ClientboundLevelChunkWithLightPacket.class, ClientboundLevelEventPacket.class,
			ClientboundLevelParticlesPacket.class, ClientboundLightUpdatePacket.class, ClientboundLoginPacket.class,
			ClientboundMapItemDataPacket.class, ClientboundPlayerInfoRemovePacket.class, ClientboundPlayerInfoUpdatePacket.class,
			ClientboundProjectilePowerPacket.class, ClientboundRemoveEntitiesPacket.class, ClientboundRemoveMobEffectPacket.class,
			ClientboundResetScorePacket.class, ClientboundRespawnPacket.class, ClientboundSectionBlocksUpdatePacket.class,
			ClientboundSetActionBarTextPacket.class, ClientboundSetBorderCenterPacket.class, ClientboundSetBorderLerpSizePacket.class,
			ClientboundSetBorderSizePacket.class, ClientboundSetBorderWarningDelayPacket.class,
			ClientboundSetBorderWarningDistancePacket.class, ClientboundSetDefaultSpawnPositionPacket.class,
			ClientboundSetDisplayObjectivePacket.class, ClientboundSetEntityDataPacket.class, ClientboundSetEntityLinkPacket.class,
			ClientboundSetEntityMotionPacket.class, ClientboundSetEquipmentPacket.class, ClientboundSetObjectivePacket.class,
			ClientboundSetPassengersPacket.class, ClientboundSetPlayerTeamPacket.class, ClientboundSetScorePacket.class,
			ClientboundSetSubtitleTextPacket.class, ClientboundSetTimePacket.class, ClientboundSetTitleTextPacket.class,
			ClientboundSetTitlesAnimationPacket.class, ClientboundSoundEntityPacket.class, ClientboundSoundPacket.class,
			ClientboundStopSoundPacket.class, ClientboundSwingAnimationPacket.class, ClientboundSystemChatPacket.class,
			ClientboundTabListPacket.class, ClientboundTakeItemEntityPacket.class, ClientboundUpdateAttributesPacket.class,
			ClientboundUpdateMobEffectPacket.class, ClientboundUpdateTagsPacket.class);

	private final StreamCodec<ByteBuf, Packet<? super ClientGamePacketListener>> codec;

	Packets(RegistryAccess registries) {
		codec = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries)).codec();
	}

	/** The packet to record in place of the one that was sent; null to leave it out. */
	static Packet<?> playable(Packet<?> packet) {
		if (packet instanceof ClientboundPlayerChatPacket chat) {
			// Only the signature is lost.
			Component text = chat.unsignedContent().orElseGet(() -> Component.literal(chat.body().content()));
			return new ClientboundDisguisedChatPacket(text, chat.chatType());
		}
		return PLAYABLE.contains(packet.getClass()) ? packet : null;
	}

	@SuppressWarnings("unchecked")
	byte[] encode(Packet<?> packet) {
		return bytes(buffer -> codec.encode(buffer, (Packet<? super ClientGamePacketListener>) packet));
	}

	static byte[] bytes(Consumer<ByteBuf> writer) {
		ByteBuf buffer = Unpooled.buffer();
		writer.accept(buffer);
		return ByteBufUtil.getBytes(buffer);
	}
}

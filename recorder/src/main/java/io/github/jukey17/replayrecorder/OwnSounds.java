package io.github.jukey17.replayrecorder;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.MobBucketItem;
import net.minecraft.world.item.SolidBucketItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BeehiveBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BucketPickup;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.block.state.properties.WoodType;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import org.bukkit.GameEvent;

/**
 * The sounds that players make themselves. The server sends them to everyone else, because the client of the player
 * makes them without being told, so they have to be made again here, the way the server does it. On the main thread only.
 *
 * <p>Being hurt, dying and eating are missing on purpose: whoever plays the replay can tell them from the other packets,
 * and video/ does.
 */
final class OwnSounds {
	record Sound(Holder<SoundEvent> event, float volume, float pitch) {}

	private OwnSounds() {}

	/** @param pos where the event is; the block there has changed already */
	static List<Packet<?>> of(GameEvent event, ServerPlayer player, BlockPos pos) {
		if (event == GameEvent.STEP) {
			return byPlayer(player, step(player));
		} else if (event == GameEvent.SWIM) {
			return byPlayer(player, List.of(swim(player)));
		} else if (event == GameEvent.SPLASH) {
			return byPlayer(player, List.of(splash(player)));
		} else if (event == GameEvent.BLOCK_OPEN || event == GameEvent.BLOCK_CLOSE) {
			SoundEvent sound = opening(player.level().getBlockState(pos).getBlock(), event == GameEvent.BLOCK_OPEN);
			return sound == null ? List.of() : List.of(atBlock(pos, new Sound(holder(sound), 1, 0.9F + random() * 0.1F)));
		} else if (event == GameEvent.BLOCK_ACTIVATE) {
			// The sound of a lever is sent to everyone.
			if (player.level().getBlockState(pos).getBlock() instanceof ButtonBlock button) {
				return List.of(atBlock(pos, new Sound(holder(field(ButtonBlock.class, "type", BlockSetType.class, button).buttonClickOn()), 1, 1)));
			}
		} else if (event == GameEvent.FLUID_PICKUP) {
			// A bottle leaves the water where it is; a bucket does not.
			boolean honey = player.level().getBlockState(pos).getBlock() instanceof BeehiveBlock;
			if (honey || player.level().getFluidState(pos).getType() == Fluids.WATER) {
				return List.of(packet(player.position(), honey ? SoundSource.BLOCKS : SoundSource.NEUTRAL, new Sound(holder(SoundEvents.BOTTLE_FILL), 1, 1)));
			}
		}
		return List.of();
	}

	/** Before the bucket is filled from the block. */
	static List<Packet<?>> fillingBucket(ServerPlayer player, BlockPos pos) {
		Optional<SoundEvent> sound = player.level().getBlockState(pos).getBlock() instanceof BucketPickup block ? block.getPickupSound() : Optional.empty();
		return byPlayer(player, sound.map(event -> new Sound(holder(event), 1, 1)).stream().toList());
	}

	/** Before the bucket is emptied. */
	static List<Packet<?>> emptyingBucket(Level level, BlockPos pos, Item bucket) {
		if (!(bucket instanceof BucketItem item)) {
			return List.of();
		} else if (item.getContent() == Fluids.WATER && level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, pos)) {
			return List.of(atBlock(pos, new Sound(holder(SoundEvents.FIRE_EXTINGUISH), 0.5F, 2.6F + (random() - random()) * 0.8F)));
		} else if (bucket instanceof MobBucketItem) {
			return List.of(packet(Vec3.atCenterOf(pos), SoundSource.NEUTRAL, new Sound(holder(field(MobBucketItem.class, "emptySound", SoundEvent.class, bucket)), 1, 1)));
		}
		return List.of(atBlock(pos, new Sound(holder(item.getContent() == Fluids.LAVA ? SoundEvents.BUCKET_EMPTY_LAVA : SoundEvents.BUCKET_EMPTY), 1, 1)));
	}

	/** After the block is placed. */
	static List<Packet<?>> placing(Level level, BlockPos pos, Item item) {
		if (!(item instanceof BlockItem)) {
			// Others, such as flint and steel, have sounds that are sent to everyone.
			return List.of();
		}
		BlockSoundSet block = level.getBlockState(pos).getSounds(level);
		Optional<Holder<SoundEvent>> sound = item instanceof SolidBucketItem ? Optional.of(SoundEvents.BUCKET_EMPTY_POWDER_SNOW) : block.placeSound();
		return place(sound, block).stream().<Packet<?>>map(placed -> atBlock(pos, placed)).toList();
	}

	/** Before the block is broken. The client makes the sound and the particles. */
	static Packet<?> breaking(Level level, BlockPos pos) {
		return new ClientboundLevelEventPacket(LevelEvent.PARTICLES_AND_SOUND_DESTROY_BLOCK, pos, Block.getId(level.getBlockState(pos)), false);
	}

	/** Falls that do not hurt make no sound. */
	static List<Packet<?>> falling(ServerPlayer player, int damage) {
		List<Sound> sounds = new ArrayList<>();
		sounds.add(new Sound(holder(player.getFallDamageSound(damage)), 1, 1));
		BlockState ground = player.level().getBlockState(BlockPos.containing(player.getX(), player.getY() - 0.2F, player.getZ()));
		if (!ground.isAir()) {
			sounds.addAll(land(ground.getSounds(player.level())));
		}
		return byPlayer(player, sounds);
	}

	@SuppressWarnings("deprecation")
	private static List<Sound> step(ServerPlayer player) {
		Level level = player.level();
		BlockPos pos = player.getOnPosLegacy();
		BlockState ground = level.getBlockState(pos);
		if (ground.isAir()) {
			return List.of();
		}
		if (player.isInSwimmableLiquid()) {
			List<Sound> sounds = new ArrayList<>(List.of(swim(player)));
			sounds.addAll(muffled(ground.getSounds(level)));
			return sounds;
		}
		BlockState above = level.getBlockState(pos.above());
		boolean both = above.is(BlockTags.COMBINATION_STEP_SOUND_BLOCKS);
		return step(ground.getSounds(level), both || above.is(BlockTags.INSIDE_STEP_SOUND_BLOCKS) ? above.getSounds(level) : null, both);
	}

	/**
	 * @param inside of a block that the player walks through, such as snow; null when there is none
	 * @param both whether the ground can be heard through it
	 */
	static List<Sound> step(BlockSoundSet ground, BlockSoundSet inside, boolean both) {
		BlockSoundSet main = inside == null ? ground : inside;
		List<Sound> sounds = new ArrayList<>(sound(main.stepSound(), main.volume() * 0.15F, main.pitch()));
		if (inside != null && both) {
			sounds.addAll(muffled(ground));
		}
		return sounds;
	}

	private static List<Sound> muffled(BlockSoundSet ground) {
		return sound(ground.stepSound(), ground.volume() * 0.05F, ground.pitch() * 0.8F);
	}

	static List<Sound> land(BlockSoundSet ground) {
		return sound(ground.fallSound(), ground.volume() * 0.5F, ground.pitch() * 0.75F);
	}

	static List<Sound> place(Optional<Holder<SoundEvent>> event, BlockSoundSet block) {
		return sound(event, (block.volume() + 1) / 2, block.pitch() * 0.8F);
	}

	private static Sound swim(ServerPlayer player) {
		return new Sound(holder(SoundEvents.PLAYER_SWIM), waterVolume(player.getKnownMovement(), 0.35F), 1 + (random() - random()) * 0.4F);
	}

	private static Sound splash(ServerPlayer player) {
		float volume = waterVolume(player.getKnownMovement(), 0.2F);
		return new Sound(holder(volume < 0.25F ? SoundEvents.PLAYER_SPLASH : SoundEvents.PLAYER_SPLASH_HIGH_SPEED), volume, 1 + (random() - random()) * 0.4F);
	}

	static float waterVolume(Vec3 movement, float factor) {
		return Math.min(1, (float) Math.sqrt(movement.x * movement.x * 0.2 + movement.y * movement.y + movement.z * movement.z * 0.2) * factor);
	}

	/** Null when the client does not make it itself, for example that of a chest. */
	private static SoundEvent opening(Block block, boolean open) {
		if (block instanceof DoorBlock door) {
			return open ? door.type().doorOpen() : door.type().doorClose();
		} else if (block instanceof TrapDoorBlock) {
			BlockSetType type = field(TrapDoorBlock.class, "type", BlockSetType.class, block);
			return open ? type.trapdoorOpen() : type.trapdoorClose();
		} else if (block instanceof FenceGateBlock) {
			WoodType type = field(FenceGateBlock.class, "type", WoodType.class, block);
			return open ? type.fenceGateOpen() : type.fenceGateClose();
		}
		return null;
	}

	/** Which sounds some blocks and items have is private. */
	static <T> T field(Class<?> owner, String name, Class<T> type, Object from) {
		try {
			return type.cast(field(owner, name).get(from));
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}

	static Field field(Class<?> owner, String name) throws NoSuchFieldException {
		Field field = owner.getDeclaredField(name);
		field.setAccessible(true);
		return field;
	}

	private static List<Sound> sound(Optional<Holder<SoundEvent>> event, float volume, float pitch) {
		return event.map(holder -> new Sound(holder, volume, pitch)).stream().toList();
	}

	private static Holder<SoundEvent> holder(SoundEvent event) {
		return BuiltInRegistries.SOUND_EVENT.wrapAsHolder(event);
	}

	private static float random() {
		return ThreadLocalRandom.current().nextFloat();
	}

	private static List<Packet<?>> byPlayer(ServerPlayer player, List<Sound> sounds) {
		return player.isSilent() ? List.of() : sounds.stream().<Packet<?>>map(sound -> packet(player.position(), player.getSoundSource(), sound)).toList();
	}

	private static Packet<?> atBlock(BlockPos pos, Sound sound) {
		return packet(Vec3.atCenterOf(pos), SoundSource.BLOCKS, sound);
	}

	private static Packet<?> packet(Vec3 position, SoundSource source, Sound sound) {
		return new ClientboundSoundPacket(sound.event(), source, position.x, position.y, position.z, sound.volume(), sound.pitch(), ThreadLocalRandom.current().nextLong());
	}
}

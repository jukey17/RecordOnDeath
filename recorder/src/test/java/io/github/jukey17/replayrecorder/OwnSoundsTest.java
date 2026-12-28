package io.github.jukey17.replayrecorder;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.jukey17.replayrecorder.OwnSounds.Sound;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.MobBucketItem;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.block.state.properties.WoodType;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class OwnSoundsTest {
	private static final BlockSoundSet STONE = sounds("stone", 1, 1);
	private static final BlockSoundSet SNOW = sounds("snow", 0.5F, 2);

	private static Holder<SoundEvent> event(String name) {
		return Holder.direct(SoundEvent.createVariableRangeEvent(Identifier.parse("test:" + name)));
	}

	private static BlockSoundSet sounds(String name, float volume, float pitch) {
		return new BlockSoundSet(volume, pitch, Optional.of(event(name + ".break")), Optional.of(event(name + ".step")),
				Optional.of(event(name + ".place")), Optional.of(event(name + ".hit")), Optional.of(event(name + ".fall")));
	}

	/** Such as "stone.step 0.15 1.00". */
	private static String text(List<Sound> sounds) {
		return String.join(", ", sounds.stream().map(sound -> String.format(java.util.Locale.ROOT, "%s %.3f %.2f",
				sound.event().value().location().getPath(), sound.volume(), sound.pitch())).toList());
	}

	@Test
	void stepsSoundLikeTheGround() {
		assertEquals("stone.step 0.150 1.00", text(OwnSounds.step(STONE, null, false)));
	}

	@Test
	void stepsSoundLikeWhatIsWalkedThrough() {
		assertEquals("snow.step 0.075 2.00", text(OwnSounds.step(STONE, SNOW, false)));
		assertEquals("snow.step 0.075 2.00, stone.step 0.050 0.80", text(OwnSounds.step(STONE, SNOW, true)));
	}

	@Test
	void landingAndPlacing() {
		assertEquals("snow.fall 0.250 1.50", text(OwnSounds.land(SNOW)));
		assertEquals("snow.place 0.750 1.60", text(OwnSounds.place(SNOW.placeSound(), SNOW)));
	}

	@Test
	void blocksWithoutSoundsAreSilent() {
		assertEquals("", text(OwnSounds.step(BlockSoundSet.EMPTY, null, false)));
		assertEquals("", text(OwnSounds.land(BlockSoundSet.EMPTY)));
		assertEquals("", text(OwnSounds.place(Optional.empty(), BlockSoundSet.EMPTY)));
	}

	/** They are private, so the compiler does not notice when another version of the server has other ones. */
	@Test
	void theFieldsExist() throws ReflectiveOperationException {
		assertEquals(BlockSetType.class, OwnSounds.field(ButtonBlock.class, "type").getType());
		assertEquals(BlockSetType.class, OwnSounds.field(TrapDoorBlock.class, "type").getType());
		assertEquals(WoodType.class, OwnSounds.field(FenceGateBlock.class, "type").getType());
		assertEquals(SoundEvent.class, OwnSounds.field(MobBucketItem.class, "emptySound").getType());
	}

	@Test
	void swimmingFastIsLouder() {
		assertEquals(0, OwnSounds.waterVolume(Vec3.ZERO, 0.35F));
		assertEquals(0.35F, OwnSounds.waterVolume(new Vec3(0, -1, 0), 0.35F), 1e-6);
		assertEquals(1, OwnSounds.waterVolume(new Vec3(0, -9, 0), 0.2F));
	}
}

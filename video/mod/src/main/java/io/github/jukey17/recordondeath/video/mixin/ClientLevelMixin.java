package io.github.jukey17.recordondeath.video.mixin;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Lets the recorded player be heard, for example when they are hurt or die. A server does not send players their own
 * sounds, so they are not in the replay: the client makes them, but only for the player at the keyboard. In a replay
 * that is the camera, so the recorded player is taken for it here.
 */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
	@ModifyVariable(
			method = {
					"playSeededSound(Lnet/minecraft/world/entity/Entity;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
					"playSeededSound(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V"},
			at = @At("HEAD"), argsOnly = true, ordinal = 0)
	private Entity recordOnDeath$hearRecordedPlayer(Entity except) {
		ReplayServer server = Flashback.getReplayServer();
		return except != null && server != null && except.getId() == server.getLocalPlayerId() ? Minecraft.getInstance().player : except;
	}
}

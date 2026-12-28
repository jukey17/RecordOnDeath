package io.github.jukey17.recordondeath.video.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.moulberry.flashback.exporting.ExportJob;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Leaves out the progress screen, which nobody sees. Flashback copies the frame and draws text over it, on the CPU for
 * almost every frame of the video. finishHiddenFrame is what Flashback itself calls for frames that it does not show.
 */
@Mixin(ExportJob.class)
abstract class ExportJobMixin {
	@Shadow
	private static void finishHiddenFrame() {
		throw new AssertionError();
	}

	@Inject(method = "finishFrame", at = @At("HEAD"), cancellable = true)
	private void recordOnDeath$skipProgressScreen(RenderTarget frame, List<String> lines, boolean forceShow, boolean showCancel,
			CallbackInfoReturnable<Boolean> cancelled) {
		finishHiddenFrame();
		cancelled.setReturnValue(false);
	}
}

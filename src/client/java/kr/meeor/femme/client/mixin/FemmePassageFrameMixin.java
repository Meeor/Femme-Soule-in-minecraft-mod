package kr.meeor.femme.client.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import kr.meeor.femme.client.ClientPresentation;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class FemmePassageFrameMixin {
    @Shadow @Final private RenderTarget mainRenderTarget;
    @Unique private boolean femme$worldComposited;

    @Inject(method = "render", at = @At("HEAD"))
    private void femme$beginPassageRender(CallbackInfo callback) {
        ClientPresentation.beginPassageRenderFrame();
    }

    @Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;applyPostEffects()V"))
    private void femme$keepRawGuideFrame(CallbackInfo callback) {
        ClientPresentation.captureGuideFrame(mainRenderTarget);
    }

    @Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;applyPostEffects()V",
            shift = At.Shift.AFTER))
    private void femme$checkCompositedCorridor(CallbackInfo callback) {
        femme$worldComposited = true;
        ClientPresentation.checkIncomingPassageFrame();
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void femme$releaseCompletedPassage(CallbackInfo callback) {
        ClientPresentation.finishPassageFrame(femme$worldComposited);
        femme$worldComposited = false;
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void femme$releasePassageOnShutdown(CallbackInfo callback) {
        ClientPresentation.releasePassageFrame();
    }
}

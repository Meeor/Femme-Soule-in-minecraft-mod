package kr.meeor.femme.client.mixin;

import kr.meeor.femme.client.ClientPresentation;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelLoadingScreen.class)
abstract class FemmeLoadingMixin {
    @Inject(method = "extractBackground", at = @At("HEAD"), cancellable = true)
    private void femme$skipPanoramaDuringPassage(GuiGraphicsExtractor gui, int x, int y, float delta, CallbackInfo ci) {
        if (ClientPresentation.loadingFrameAvailable()) ci.cancel();
    }

    @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
    private void femme$continuePassage(GuiGraphicsExtractor gui, int x, int y, float delta, CallbackInfo ci) {
        if (ClientPresentation.drawLoadingPassage(gui)) ci.cancel();
    }
}

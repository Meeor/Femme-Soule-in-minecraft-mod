package kr.meeor.femme.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import kr.meeor.femme.client.FemmeClient;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class FemmeCameraEffectsMixin {
    @Inject(method = {"bobView", "bobHurt"}, at = @At("HEAD"), cancellable = true)
    private void femme$steadyCamera(CameraRenderState camera, PoseStack pose, CallbackInfo callback) {
        if (FemmeClient.lookLocked()) callback.cancel();
    }
}


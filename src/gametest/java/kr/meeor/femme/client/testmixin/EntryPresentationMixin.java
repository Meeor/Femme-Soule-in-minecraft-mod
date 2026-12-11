package kr.meeor.femme.client.testmixin;

import kr.meeor.femme.client.EntryRecorder;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class EntryPresentationMixin {
    @Inject(method = "renderFrame(Z)V", at = @At("HEAD"))
    private void femme$startNativeFrame(boolean runGameTick, CallbackInfo callback) {
        EntryRecorder.beginNativeFrame();
    }

    @Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/device/GpuSurface;present()V"))
    private void femme$beginPresent(boolean runGameTick, CallbackInfo callback) {
        EntryRecorder.beginPresent();
    }

    @Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/device/GpuSurface;present()V", shift = At.Shift.AFTER))
    private void femme$finishNativeFrame(boolean runGameTick, CallbackInfo callback) {
        EntryRecorder.observePresent((Minecraft) (Object) this);
    }
}

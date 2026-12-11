package kr.meeor.femme.client.testmixin;

import kr.meeor.femme.client.EntryRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "kr.meeor.femme.client.PassageFrame", remap = false)
abstract class EntryPassageMixin {
    @Inject(method = "draw", at = @At("RETURN"))
    private void femme$observeBridge(CallbackInfoReturnable<Boolean> callback) {
        if (callback.getReturnValueZ()) EntryRecorder.markBridgeDrawn();
    }

    @Inject(method = "animationColor", at = @At("RETURN"), require = 0)
    private static void femme$observeBridgeAnimation(long start, int opacity, CallbackInfoReturnable<Integer> callback) {
        EntryRecorder.markBridgeAnimation(callback.getReturnValueI());
    }
}

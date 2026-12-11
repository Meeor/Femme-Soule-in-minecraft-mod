package kr.meeor.femme.client.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import kr.meeor.femme.client.FemmeClient;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
abstract class FemmeInputMixin {
    // The first call consumes queued presses; the second is vanilla's held-item repeat.
    @WrapWithCondition(method = "handleKeybinds", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;startUseItem()V", ordinal = 1))
    private boolean femme$allowHeldUse(Minecraft client) {
        return !FemmeClient.atTable();
    }

    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void femme$use(CallbackInfo callback) {
        if (FemmeClient.use((Minecraft) (Object) this)) callback.cancel();
    }

    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void femme$attack(CallbackInfoReturnable<Boolean> callback) {
        if (FemmeClient.blocksInteraction()) callback.setReturnValue(false);
    }

    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void femme$continueAttack(boolean pressed, CallbackInfo callback) {
        if (FemmeClient.blocksInteraction()) callback.cancel();
    }

    @Inject(method = "pickBlockOrEntity", at = @At("HEAD"), cancellable = true)
    private void femme$pickBlock(CallbackInfo callback) {
        if (FemmeClient.blocksInteraction()) callback.cancel();
    }
}


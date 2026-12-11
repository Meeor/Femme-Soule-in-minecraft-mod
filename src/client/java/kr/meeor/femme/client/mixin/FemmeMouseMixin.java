package kr.meeor.femme.client.mixin;

import kr.meeor.femme.client.FemmeClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
abstract class FemmeMouseMixin {
    @Shadow private double accumulatedDX;
    @Shadow private double accumulatedDY;

    @Inject(method = "turnPlayer", at = @At("HEAD"), cancellable = true)
    private void femme$holdView(double delta, CallbackInfo callback) {
        if (FemmeClient.lookLocked()) {
            accumulatedDX = 0;
            accumulatedDY = 0;
            callback.cancel();
        }
    }

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void femme$preventHotbarScroll(long window, double xOffset, double yOffset, CallbackInfo callback) {
        if (Minecraft.getInstance().gui.screen() == null && FemmeClient.blocksInteraction()) callback.cancel();
    }
}


package kr.meeor.femme.client.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import kr.meeor.femme.client.FemmeClient;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
abstract class FemmeKeyboardMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void femme$tableKey(long window, int action, KeyEvent input, CallbackInfo callback) {
        if (action == InputConstants.PRESS && input.isEscape() && FemmeClient.cancelCupAim()) callback.cancel();
        if (action == InputConstants.REPEAT && FemmeClient.atTable()) {
            Minecraft client = Minecraft.getInstance();
            if (client.gui.screen() == null && client.options.keyUse.matches(input)) callback.cancel();
        }
    }
}

package kr.meeor.femme.client.mixin;

import kr.meeor.femme.client.FemmeClient;
import net.minecraft.client.CameraType;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Options.class)
abstract class FemmeOptionsMixin {
    @Inject(method = "setCameraType", at = @At("HEAD"), cancellable = true)
    private void femme$firstPerson(CameraType requested, CallbackInfo callback) {
        if (FemmeClient.active() && requested != CameraType.FIRST_PERSON) callback.cancel();
    }
}


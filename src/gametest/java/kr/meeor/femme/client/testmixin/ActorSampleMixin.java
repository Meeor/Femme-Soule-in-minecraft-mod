package kr.meeor.femme.client.testmixin;

import kr.meeor.femme.client.TavernMotionChecks;
import kr.meeor.femme.model.FemmeSceneRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(FemmeSceneRenderer.class)
abstract class ActorSampleMixin {
    @ModifyArg(method = "submitWorld", at = @At(value = "INVOKE",
            target = "Lkr/meeor/femme/model/FemmeSceneRenderer;actorPose(Lkr/meeor/femme/model/FemmeRig;Lkr/meeor/femme/model/FemmeSceneRenderer$ActorState;D)[Lorg/joml/Matrix4f;"), index = 2)
    private static double femme$observeSample(double seconds) {
        TavernMotionChecks.actorSample(seconds);
        return seconds;
    }
}

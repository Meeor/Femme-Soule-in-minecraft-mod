package kr.meeor.femme.client.mixin;

import kr.meeor.femme.client.ClientPresentation;
import kr.meeor.femme.client.FemmeClient;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
abstract class FemmeCameraMixin {
    @Shadow public abstract Vec3 position();
    @Shadow public abstract float yRot();
    @Shadow public abstract float xRot();
    @Shadow protected abstract void setPosition(Vec3 position);
    @Shadow protected abstract void setRotation(float yaw, float pitch);
    @Unique private long femme$lastAim;
    @Unique private float femme$lastYaw;
    @Unique private float femme$lastPitch;
    @Unique private FemmeClient.SeatedView femme$seatedView;
    @Unique private ResourceKey<Level> femme$lastDimension;

    @Inject(method = "update", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;calculateFov(F)F"))
    private void femme$orientCinematicCamera(DeltaTracker delta, CallbackInfo callback) {
        var level = Minecraft.getInstance().level;
        var dimension = level == null ? null : level.dimension();
        boolean changedLevel = dimension != null && femme$lastDimension != null && dimension != femme$lastDimension;
        femme$lastDimension = dimension;
        FemmeClient.SeatedView view = FemmeClient.seatedView(position(), yRot(), xRot());
        femme$seatedView = view;
        if (view != null) setPosition(view.position());
        FemmeClient.frame();
        if (view != null && view.controlledRotation()) {
            setRotation(view.yaw(), view.pitch());
            femme$lastAim = 0;
            return;
        }
        Vec3 target = FemmeClient.cameraTarget();
        if (target == null) {
            femme$lastAim = 0;
            return;
        }
        Vec3 fromCamera = target.subtract(position());
        double horizontal = Math.hypot(fromCamera.x, fromCamera.z);
        if (horizontal < 1.0e-6 && Math.abs(fromCamera.y) < 1.0e-6) return;
        float yaw = (float) Math.toDegrees(Math.atan2(-fromCamera.x, fromCamera.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(fromCamera.y, horizontal));
        long now = System.nanoTime();
        if (changedLevel && ClientPresentation.crossingDimensions()) {
            // The destination's north is independent of the entry view heading.
            femme$lastYaw = yaw;
            femme$lastPitch = pitch;
            femme$lastAim = now;
            setRotation(yaw, pitch);
            return;
        }
        if (femme$lastAim == 0) {
            femme$lastYaw = yRot();
            femme$lastPitch = xRot();
        }
        double seconds = femme$lastAim == 0 ? 1.0 / 60.0 : Math.min(0.075, (now - femme$lastAim) / 1_000_000_000.0);
        femme$lastAim = now;
        float weight = FemmeClient.exactCameraAim() ? 1
                : (float) (1 - Math.exp(-13 * seconds)) * FemmeClient.cameraAimWeight();
        weight = Mth.lerp(FemmeClient.cameraHandoffWeight(), weight, 1);
        femme$lastYaw += weight * Mth.wrapDegrees(yaw - femme$lastYaw);
        femme$lastPitch = Mth.lerp(weight, femme$lastPitch, pitch);
        setRotation(femme$lastYaw, femme$lastPitch);
    }

    @Inject(method = "calculateFov", at = @At("RETURN"), cancellable = true)
    private void femme$cinematicLens(float partialTick, CallbackInfoReturnable<Float> callback) {
        if (femme$seatedView != null) callback.setReturnValue(femme$seatedView.fieldOfView(callback.getReturnValue()));
    }
}


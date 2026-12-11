package kr.meeor.femme.model;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.io.IOException;
import kr.meeor.femme.RoundTimeline;
import kr.meeor.femme.client.FemmeClient;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Client-side scene state. World props and the animated character have independent origins. */
public final class FemmeSceneRenderer {
    public static final float MODEL_UNIT = 0.045F;
    public static final float CUP_SPACING = 0.52F;
    public static final float CUP_HEIGHT = 2.85F * MODEL_UNIT;
    public static final double CUP_POP_SECONDS = .45;
    public static final double CUP_PREVIEW_SECONDS = RoundTimeline.TURN_PREVIEW_TICKS / 20.0;
    public static final double CUP_SHUFFLE_SECONDS = RoundTimeline.TURN_SHUFFLE_TICKS / 20.0;
    private static final double CUP_GATHER_SECONDS = RoundTimeline.TURN_GATHER_TICKS / 20.0;
    private static final double CUP_CLUSTER_END = CUP_GATHER_SECONDS + RoundTimeline.TURN_GATHER_HOLD_TICKS / 20.0;
    private static final double CUP_SPREAD_SECONDS = RoundTimeline.TURN_SPREAD_TICKS / 20.0;
    private static final float CUP_RIM_Y = 2.85F;
    private static final float CUP_CLUSTER_SPACING = .105F;
    private static final RenderType CUP_FLAME = RenderTypes.entityCutout(Identifier.fromNamespaceAndPath("minecraft", "textures/particle/flame.png"));
    private static final float[] FLAME_QUAD = {
        -.5F, 0, 0,  0, 0, 1,  0, 1,
         .5F, 0, 0,  0, 0, 1,  1, 1,
         .5F, 1, 0,  0, 0, 1,  1, 0,
        -.5F, 1, 0,  0, 0, 1,  0, 0
    };
    private static final float RAD = (float) (Math.PI / 180.0);
    private static final long BLEND_NANOS = 120_000_000L;
    private static final Vector3f HAND_GRIP = new Vector3f(0.025F, -0.95F, -0.48F);
    private static final Vector3f FIST_CENTER = new Vector3f(-0.109F, -1.306F, -0.356F);
    private static final Logger LOGGER = LoggerFactory.getLogger("femme-renderer");
    private static volatile ActorState actor;
    private static volatile StageState stage;
    private static volatile double cupReveal = -1;
    private static volatile GlassState glass;
    private static volatile HandState firstPerson;
    private static volatile DrinkSlots drinkSlots = new DrinkSlots(-1, -1);
    private static volatile Gaze gaze;
    private static Assets assets;
    private static boolean attemptedLoad;
    private static boolean initialized;

    private FemmeSceneRenderer() { }

    public static void initialize() {
        if (!initialized) {
            initialized = true;
            LevelRenderEvents.COLLECT_SUBMITS.register(FemmeSceneRenderer::submitWorld);
        }
    }

    public static void setActor(Vec3 origin, float yawDegrees, String clip, double clipSeconds, boolean visible) {
        if (!visible) {
            actor = null;
            return;
        }
        ActorState before = actor;
        boolean sameClip = before != null && before.clip().equals(clip);
        String previous = before == null ? null : sameClip ? before.previous() : before.clip();
        double previousTime = before == null ? 0 : sameClip ? before.previousTime() : before.seconds();
        long transition = sameClip ? before.transition() : System.nanoTime();
        actor = new ActorState(origin, yawDegrees, clip, clipSeconds, previous, previousTime, transition);
    }

    public static void setStage(Vec3 tableTopCenter, float yawDegrees, int selectedSlot, int visibleMask) {
        stage = new StageState(tableTopCenter, yawDegrees, selectedSlot, visibleMask & 7);
    }

    /** Expects the absolute reveal presentation time, with a negative value for ordinary static slots. */
    public static void setCupReveal(double seconds) {
        cupReveal = Double.isFinite(seconds) ? seconds : -1;
    }

    public static void setGlass(Vec3 worldPosition, float yawDegrees, float tiltDegrees, boolean visible) {
        glass = visible ? new GlassState(worldPosition, yawDegrees, tiltDegrees) : null;
    }

    public static void setDrinkSlots(int playerSlot, int femmeSlot) {
        drinkSlots = new DrinkSlots(playerSlot, femmeSlot);
    }

    public static void setGazeTarget(Vec3 target, float weight) {
        gaze = target == null || weight <= 0 ? null : new Gaze(target, Math.clamp(weight, 0, 1));
    }

    public static void setFirstPerson(String clip, double clipSeconds, boolean visible) {
        if (!visible) {
            firstPerson = null;
            return;
        }
        HandState before = firstPerson;
        if (before != null && before.clip().equals(clip)) {
            firstPerson = new HandState(clip, clipSeconds, before.previous(), before.previousTime(), before.transition());
            return;
        }
        boolean linked = before != null && before.clip().startsWith("player_hand_") && clip.startsWith("player_hand_");
        firstPerson = new HandState(clip, clipSeconds, linked ? before.clip() : null,
                linked ? before.seconds() : 0, System.nanoTime());
    }

    public static void clearStage() {
        stage = null;
        cupReveal = -1;
    }

    public static void clear() {
        actor = null;
        stage = null;
        cupReveal = -1;
        glass = null;
        firstPerson = null;
        drinkSlots = new DrinkSlots(-1, -1);
        gaze = null;
    }

    public static double clipDuration(String clip) {
        Assets ready = assets();
        return ready == null ? 0 : ready.actor().duration(clip);
    }

    public static double punchImpactSeconds() {
        Assets ready = assets();
        return ready == null ? 8.0 / 30.0 : ready.actor().impactSeconds;
    }

    /** Current, blended hand point in world coordinates, or null when the actor is hidden. */
    public static Vec3 handAnchor() {
        ActorState current = actor;
        Assets ready = assets();
        if (current == null || ready == null) {
            return null;
        }
        return anchor(current, ready.actor(), actorPose(ready.actor(), current, current.seconds()), current.clip());
    }

    /** Exact keyframed hand point for a camera looking at an upcoming impact. */
    public static Vec3 handAnchor(String clip, double clipSeconds) {
        ActorState current = actor;
        Assets ready = assets();
        if (current == null || ready == null) {
            return null;
        }
        return anchor(current, ready.actor(), ready.actor().pose(clip, clipSeconds), clip);
    }

    /** Aim or place an actor without modifying the current scene state. */
    public static Vec3 handOffset(float baseYaw, String clip, double clipSeconds) {
        Assets ready = assets();
        if (ready == null) {
            return null;
        }
        FemmeRig rig = ready.actor();
        Matrix4f[] joints = rig.pose(clip, clipSeconds);
        Vector3f offset = clip.startsWith("victory_") ? FIST_CENTER : HAND_GRIP;
        return vec(worldTransform(Vec3.ZERO, baseYaw, MODEL_UNIT).mul(joints[rig.index("Hand_R")])
            .transformPosition(offset, new Vector3f()));
    }

    public static Vec3 rootOffset(float baseYaw, String clip, double clipSeconds) {
        Assets ready = assets();
        if (ready == null) {
            return null;
        }
        FemmeRig rig = ready.actor();
        Matrix4f[] joints = rig.pose(clip, clipSeconds);
        return vec(worldTransform(Vec3.ZERO, baseYaw, MODEL_UNIT).mul(joints[rig.index("Motion_Root")])
            .getTranslation(new Vector3f()));
    }

    public static Vec3 actorRootAnchor() {
        ActorState current = actor;
        Assets ready = assets();
        if (current == null || ready == null) {
            return null;
        }
        FemmeRig rig = ready.actor();
        Matrix4f root = actorPose(rig, current, current.seconds())[rig.index("Motion_Root")];
        Matrix4f matrix = worldTransform(Vec3.ZERO, current.yaw(), MODEL_UNIT).mul(root);
        return actorOrigin(rig, current, current.seconds(), stage, drinkSlots.femme())
            .add(vec(matrix.getTranslation(new Vector3f())));
    }

    public static boolean actorPinkActive() {
        ActorState current = actor;
        return current != null && strongPink(current.clip(), current.seconds());
    }

    public static Vec3 actorGlass() {
        ActorState current = actor;
        Assets ready = assets();
        if (current == null || ready == null) {
            return null;
        }
        Matrix4f[] matrices = actorPose(ready.actor(), current, current.seconds());
        Matrix4f held = worldTransform(Vec3.ZERO, current.yaw(), MODEL_UNIT).mul(matrices[ready.actor().index("cup")]);
        Vec3 origin = actorOrigin(ready.actor(), current, current.seconds(), stage, drinkSlots.femme());
        return origin.add(vec(held.getTranslation(new Vector3f())));
    }

    public static Vec3 faceAnchor() {
        ActorState current = actor;
        Assets ready = assets();
        if (current == null || ready == null) {
            return null;
        }
        Matrix4f[] matrices = actorPose(ready.actor(), current, current.seconds());
        Matrix4f head = worldTransform(Vec3.ZERO, current.yaw(), MODEL_UNIT).mul(matrices[ready.actor().index("Motion_Head")]);
        Vec3 origin = actorOrigin(ready.actor(), current, current.seconds(), stage, drinkSlots.femme());
        return origin.add(vec(head.transformPosition(0, 3.21F, -3.56F, new Vector3f())));
    }

    public static Vec3 playerGlassAnchor(double clipSeconds) {
        Assets ready = assets();
        var camera = Minecraft.getInstance().gameRenderer.mainCamera();
        if (ready == null || camera == null) {
            return null;
        }
        Matrix4f grip = FirstPersonModel.glassInWorld(ready.player(), clipSeconds, camera.rotation());
        return camera.position().add(vec(grip.getTranslation(new Vector3f())));
    }

    /** Actual animated rim for the slot's label, including both hands' transfers. */
    public static Vec3 cupLabelAnchor(int slot) {
        CupVisual visual = cupVisual(slot);
        return visual == null ? null : visual.labelAnchor();
    }

    public static CupVisual cupVisual(int slot) {
        StageState props = stage;
        if (props == null || slot < 0 || slot > 2 || (props.mask() & (1 << slot)) == 0) {
            return null;
        }
        Assets ready = assets();
        var camera = Minecraft.getInstance().gameRenderer.mainCamera();
        if (ready == null || camera == null) {
            return null;
        }
        Vec3 eye = camera.position();
        DrinkSlots slots = drinkSlots;
        ActorState owner = actor;
        HandState hand = firstPerson;
        if (slots.femme() == slot && owner != null && holdingCup(owner.clip(), owner.seconds())) {
            FemmeRig rig = ready.actor();
            Matrix4f[] pose = actorPose(rig, owner, owner.seconds());
            Vec3 origin = actorOrigin(rig, owner, owner.seconds(), props, slot);
            Matrix4f transform = worldTransform(origin.subtract(eye), owner.yaw(), MODEL_UNIT).mul(pose[rig.index("cup")]);
            return visual(eye, transform, true, false);
        }
        if (slots.player() == slot && playerHoldingCup(hand)) {
            return visual(eye, FirstPersonModel.glassInWorld(ready.player(), hand.seconds(), camera.rotation()), true, true);
        }
        StageCup cup = groundCup(ready.player(), props, owner, hand, slots, slot, cupReveal, eye, camera.rotation());
        return cup == null ? null : visual(eye, cup.transform(), false, false);
    }

    /** Rim center in native hand-pass coordinates, for HUD projection with the hand-pass FOV. */
    public static Vec3 playerCupLabelInView() {
        HandState hand = firstPerson;
        Assets ready = assets();
        if (!playerHoldingCup(hand) || ready == null) {
            return null;
        }
        return vec(FirstPersonModel.glassInView(ready.player(), hand.seconds()).transformPosition(0, CUP_RIM_Y, 0, new Vector3f()));
    }

    private static CupVisual visual(Vec3 eye, Matrix4f transform, boolean held, boolean playerHeld) {
        Vec3 base = eye.add(vec(transform.getTranslation(new Vector3f())));
        Vec3 label = eye.add(vec(transform.transformPosition(0, CUP_RIM_Y, 0, new Vector3f())));
        return new CupVisual(base, label, transform.getScale(new Vector3f()).x / MODEL_UNIT, held, playerHeld);
    }

    /** Measured 3D separation between the rendered player palm and target, in world blocks. */
    public static double latestGuideGap() {
        return firstPerson == null ? Double.NaN : FirstPersonModel.guideGap();
    }

    private static Vec3 anchor(ActorState state, FemmeRig rig, Matrix4f[] matrices, String clip) {
        Vector3f offset = clip.startsWith("victory_") ? FIST_CENTER : HAND_GRIP;
        Matrix4f hand = worldTransform(Vec3.ZERO, state.yaw(), MODEL_UNIT).mul(matrices[rig.index("Hand_R")]);
        Vec3 origin = actorOrigin(rig, state, state.seconds(), stage, drinkSlots.femme());
        return origin.add(vec(hand.transformPosition(offset, new Vector3f())));
    }

    private static Matrix4f worldTransform(Vec3 origin, float yaw, float scale) {
        return new Matrix4f().translation((float) origin.x, (float) origin.y, (float) origin.z).rotateY(yaw * RAD).scale(scale);
    }

    private static Matrix4f[] actorPose(FemmeRig rig, ActorState state, double seconds) {
        float fraction = Math.clamp((float) (System.nanoTime() - state.transition()) / BLEND_NANOS, 0, 1);
        fraction *= fraction * (3 - 2 * fraction);
        return rig.pose(state.clip(), seconds, state.previous(), state.previousTime(), fraction);
    }

    private static void submitWorld(LevelRenderContext context) {
        ActorState actorState = actor;
        StageState stageState = stage;
        GlassState glassState = glass;
        HandState playerState = firstPerson;
        DrinkSlots slots = drinkSlots;
        double reveal = cupReveal;
        if (actorState == null && stageState == null && glassState == null) {
            return;
        }
        Assets ready = assets();
        if (ready == null || context.levelState().cameraRenderState == null) {
            return;
        }
        var camera = context.levelState().cameraRenderState;
        Vec3 eye = camera.pos;
        PoseStack stack = context.poseStack();
        SubmitNodeCollector collector = context.submitNodeCollector();
        boolean actorHolding = false;
        float glitch = Math.clamp(FemmeClient.doorGlitch(), 0, 1);
        if (actorState != null && glitch < 1 && actorState.origin().distanceToSqr(eye) < 4_096) {
            // The camera update already sampled this frame's animation time for the actor and its attachments.
            double seconds = actorState.seconds();
            Matrix4f[] joints = actorPose(ready.actor(), actorState, seconds);
            Vec3 origin = actorOrigin(ready.actor(), actorState, seconds, stageState, slots.femme());
            Matrix4f relative = worldTransform(origin.subtract(eye), actorState.yaw(), MODEL_UNIT);
            int light = readableLight(origin.add(0, 1.2, 0), 12, 9);
            applyGaze(ready.actor(), joints, actorState, origin);
            boolean pink = strongPink(actorState.clip(), seconds);
            int bodyLight = pink ? LightCoordsUtil.FULL_BRIGHT : light;
            if (glitch > 0.015F && camera.orientation != null) {
                double clock = (context.levelState().gameTime + context.levelState().worldPartialTicks) / 20.0;
                ActorGlitch.submit(ready.actor(), joints, relative, stack, collector, camera.orientation, clock, glitch, bodyLight, pink);
            } else {
                drawRig(ready.actor(), joints, relative, stack, collector, bodyLight, pink);
            }
            actorHolding = holdingCup(actorState.clip(), seconds);
            if (actorHolding) {
                float fill = 1 - ease((seconds * 30 - 45) / 15);
                drawGlass(ready.glass(), new Matrix4f(relative).mul(joints[ready.actor().index("cup")]), stack, collector, light, 0xFFFFFFFF, fill);
            }
            if ((actorState.clip().equals("rebirth_receive") && seconds >= 18.0 / 30.0) || actorState.clip().equals("farewell_pass")) {
                Matrix4f pass = new Matrix4f(relative).mul(joints[ready.actor().index("Prop_Rebirth_Pass")]);
                drawPass(ready.pass(), pass, stack, collector, light);
            }
        }
        if (stageState != null && stageState.origin().distanceToSqr(eye) < 2_304) {
            int light = readableLight(stageState.origin(), 14, 10);
            int litCups = FemmeClient.litCupMask();
            double clock = context.levelState().gameTime + context.levelState().worldPartialTicks;
            for (int slot = 0; slot < 3; slot++) {
                if ((stageState.mask() & (1 << slot)) == 0 || slot == slots.femme() && actorHolding) {
                    continue;
                }
                StageCup cup = groundCup(ready.player(), stageState, actorState, playerState, slots, slot, reveal, eye, camera.orientation);
                if (cup == null) continue;
                drawGlass(ready.glass(), cup.transform(), stack, collector, light, cup.tint(), cup.fill());
                if ((litCups & (1 << slot)) != 0 && cup.fill() > .01F && camera.orientation != null) {
                    drawCupFlame(cup.transform(), camera.orientation, clock, slot, stack, collector);
                }
            }
        }
        if (glassState != null) {
            Matrix4f transform = worldTransform(glassState.origin().subtract(eye), glassState.yaw(), MODEL_UNIT).rotateX(glassState.tilt() * RAD);
            drawGlass(ready.glass(), transform, stack, collector, readableLight(glassState.origin(), 14, 10), 0xFFFFFFFF, 1);
        }
    }

    private static StageCup groundCup(FemmeRig playerRig, StageState stage, ActorState actor, HandState hand, DrinkSlots slots,
                                      int slot, double reveal, Vec3 eye, Quaternionfc camera) {
        Placement placement = placement(slot, reveal);
        if (placement.scale() <= .001F) {
            return null;
        }
        int tint = slot == stage.selected() ? 0xFFFFD994 : 0xFFFFFFFF;
        float fill = slot == slots.femme() && actor != null && drinkClip(actor.clip()) && actor.seconds() * 30 >= 90 ? 0 : 1;
        Matrix4f transform = worldTransform(stage.origin().subtract(eye), stage.yaw(), 1)
            .translate(placement.x(), placement.y(), placement.z()).scale(MODEL_UNIT * placement.scale());
        if (slot == slots.player() && hand != null && hand.clip().equals("player_drink")) {
            if (playerHoldingCup(hand)) {
                return null;
            }
            double frames = hand.seconds() * 30.0;
            fill = frames >= 92 - 1e-6 ? 0 : 1;
            float slide = frames < 21 ? ease(frames / 21) : 1 - ease((frames - 92) / 19);
            if (slide > 0 && camera != null) {
                Matrix4f pickUp = FirstPersonModel.glassInWorld(playerRig, 21.0 / 30.0, camera);
                transform = slide(transform, pickUp, slide);
            }
        }
        return new StageCup(transform, tint, fill);
    }

    private static Placement placement(int slot, double presentation) {
        float x = (slot - 1) * CUP_SPACING;
        if (presentation < 0) {
            return new Placement(x, 0, 0, 1);
        }
        if (presentation < CUP_POP_SECONDS) {
            float t = ease((presentation - slot * .105) / .19);
            return new Placement(x, .056F * 4 * t * (1 - t), 0, t);
        }
        double shuffle = presentation - CUP_POP_SECONDS - CUP_PREVIEW_SECONDS;
        float gather = shuffle <= CUP_GATHER_SECONDS ? ease(shuffle / CUP_GATHER_SECONDS)
            : 1 - ease((shuffle - CUP_CLUSTER_END) / CUP_SPREAD_SECONDS);
        return new Placement(x * (1 - gather), 0, (slot - 1) * CUP_CLUSTER_SPACING * gather, 1);
    }

    private static boolean playerHoldingCup(HandState hand) {
        return hand != null && playerHoldingCup(hand.clip(), hand.seconds());
    }

    static boolean playerHoldingCup(String clip, double seconds) {
        double frames = seconds * 30;
        return clip.equals("player_drink") && frames >= 21 - 1e-6 && frames < 92 - 1e-6;
    }

    public static boolean submitFirstPerson(float partialTick, PoseStack stack, SubmitNodeCollector collector, PlayerRenderState player) {
        HandState hand = firstPerson;
        if (hand == null) {
            return false;
        }
        Assets ready = assets();
        if (ready == null || player == null || player.avatarRenderState == null || player.avatarRenderState.skin == null) {
            return false;
        }
        boolean pass = hand.clip().equals("player_pass_offer");
        Vec3 target = pass ? handAnchor("rebirth_receive", 18.0 / 30.0) : handAnchor();
        float blend = ease((double) (System.nanoTime() - hand.transition()) / BLEND_NANOS);
        Matrix4f[] pose = ready.player().pose(hand.clip(), hand.seconds(), hand.previous(), hand.previousTime(), blend);
        FirstPersonModel.submit(ready.player(), pose, ready.glass(), ready.pass(), hand.clip(), hand.seconds(),
            stack, collector, player, target, pass ? passAtContact(ready.actor()) : null);
        return true;
    }

    private static void applyGaze(FemmeRig rig, Matrix4f[] joints, ActorState actor, Vec3 origin) {
        Gaze current = gaze;
        String clip = actor.clip();
        boolean ambient = clip.startsWith("idle_") && !clip.equals("idle_peek") || clip.startsWith("pick_");
        if (current == null || !ambient) {
            return;
        }
        Vec3 offset = current.target().subtract(origin);
        Matrix4f eye = worldTransform(Vec3.ZERO, actor.yaw(), MODEL_UNIT).mul(joints[rig.index("Motion_Head")]);
        Vector3f local = eye.invert().transformPosition((float) offset.x, (float) offset.y, (float) offset.z, new Vector3f());
        float yaw = (float) Math.toDegrees(Math.atan2(-local.x, -local.z));
        float pitch = (float) Math.toDegrees(Math.atan2(local.y - 3.2F, Math.hypot(local.x, local.z)));
        rig.rotateHead(joints, Math.clamp(pitch, -13, 13) * current.weight(), Math.clamp(yaw, -24, 24) * current.weight());
    }

    private static Matrix4f passAtContact(FemmeRig rig) {
        ActorState current = actor;
        if (current == null) {
            return null;
        }
        var camera = Minecraft.getInstance().gameRenderer.mainCamera();
        Matrix4f prop = rig.pose("rebirth_receive", 18.0 / 30.0)[rig.index("Prop_Rebirth_Pass")];
        return new Matrix4f().rotation(new Quaternionf(camera.rotation()).conjugate())
            .mul(worldTransform(current.origin().subtract(camera.position()), current.yaw(), MODEL_UNIT)).mul(prop);
    }

    private static Matrix4f slide(Matrix4f from, Matrix4f to, float progress) {
        Vector3f start = from.getTranslation(new Vector3f());
        Vector3f target = to.getTranslation(new Vector3f());
        Vector3f position = new Vector3f(start).lerp(target, progress);
        position.y = start.y + (target.y - start.y) * ease((progress - 0.56) / 0.44);
        Quaternionf direction = from.getUnnormalizedRotation(new Quaternionf()).normalize()
            .slerp(to.getUnnormalizedRotation(new Quaternionf()).normalize(), progress);
        float unit = MODEL_UNIT + (FirstPersonModel.UNIT - MODEL_UNIT) * progress;
        return new Matrix4f().translation(position).rotate(direction).scale(unit);
    }

    private static Vec3 actorOrigin(FemmeRig rig, ActorState state, double seconds, StageState props, int slot) {
        if (props == null || slot < 0 || slot > 2 || !drinkClip(state.clip())) {
            return state.origin();
        }
        double frame = seconds * 30;
        double release = state.clip().equals("drink_strong") ? 135 : 92;
        float stance = ease(frame / 21) * (1 - ease((frame - release) / 19));
        Vector3f socket = rig.pose(state.clip(), 21.0 / 30.0)[rig.index("cup")].getTranslation(new Vector3f());
        worldTransform(Vec3.ZERO, state.yaw(), MODEL_UNIT).transformPosition(socket);
        Vector3f offset = worldTransform(Vec3.ZERO, props.yaw(), 1)
            .transformPosition((slot - 1) * CUP_SPACING, 0, 0, new Vector3f());
        Vec3 desired = props.origin().add(vec(offset)).subtract(vec(socket));
        return state.origin().lerp(desired, stance);
    }

    private static float ease(double x) {
        float t = (float) Math.clamp(x, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static boolean drinkClip(String name) {
        return name.equals("drink_sequence") || name.equals("drink_strong");
    }

    private static boolean strongPink(String clip, double seconds) {
        return clip.equals("drink_strong") && seconds >= 1.5 && seconds < 2.0;
    }

    private static boolean holdingCup(String clip, double time) {
        double frame = time * 30;
        return switch (clip) {
            case "drink_sequence" -> frame >= 21 - 1e-6 && frame < 92 - 1e-6;
            case "drink_strong" -> frame >= 21 - 1e-6 && frame < 135 - 1e-6;
            case "drink_raise", "drink_sip", "drink_recover", "react_normal", "react_strong" -> true;
            default -> false;
        };
    }

    private static int readableLight(Vec3 origin, int blockFloor, int skyFloor) {
        var world = Minecraft.getInstance().level;
        if (world == null) {
            return LightCoordsUtil.FULL_BRIGHT;
        }
        int light = LightCoordsUtil.getLightCoords(world, BlockPos.containing(origin));
        return LightCoordsUtil.pack(Math.max(blockFloor, LightCoordsUtil.block(light)), Math.max(skyFloor, LightCoordsUtil.sky(light)));
    }

    private static void drawRig(FemmeRig rig, Matrix4f[] joints, Matrix4f world, PoseStack stack,
                                OrderedSubmitNodeCollector collector, int light, boolean pink) {
        for (int material = 0; material < rig.materials.length; material++) {
            int texture = material;
            collector.submitCustomGeometry(stack, (pink ? rig.pinkMaterials : rig.materials)[material], (pose, output) -> {
                for (FemmeRig.Mesh mesh : rig.meshes) {
                    if (mesh.material() == texture && rig.visible(mesh.bone())) {
                        emit(output, pose, new Matrix4f(world).mul(joints[mesh.bone()]), mesh.vertices(), light, 0xFFFFFFFF, pink);
                    }
                }
            });
        }
    }

    static void drawGlass(GlassParts glass, Matrix4f world, PoseStack stack, OrderedSubmitNodeCollector collector, int light, int tint, float fill) {
        collector.submitCustomGeometry(stack, glass.shell().materials[0], (pose, output) -> {
            if (fill > 0.001F) {
                Matrix4f liquid = new Matrix4f(world).translate(0, 0.25F, 0).scale(1, fill, 1).translate(0, -0.25F, 0);
                for (FemmeRig.Mesh mesh : glass.liquid().meshes) {
                    emit(output, pose, liquid, mesh.vertices(), light, tint);
                }
            }
            for (FemmeRig.Mesh mesh : glass.shell().meshes) {
                emit(output, pose, world, mesh.vertices(), light, tint);
            }
        });
    }

    private static void drawCupFlame(Matrix4f cup, Quaternionfc camera, double ticks, int slot,
                                     PoseStack stack, OrderedSubmitNodeCollector collector) {
        Vector3f rim = cup.transformPosition(0, CUP_RIM_Y - .1F, 0, new Vector3f());
        double phase = ticks * .53 + slot * 2.7;
        float flicker = (float) (.65 * Math.sin(phase) + .35 * Math.sin(phase * 2.3));
        Matrix4f flame = new Matrix4f().translation(rim).rotate(camera).rotateZ(.075F * flicker)
            .scale(.16F - .012F * flicker, .102F + .015F * flicker, 1);
        collector.submitCustomGeometry(stack, CUP_FLAME,
            (pose, vertices) -> emit(vertices, pose, flame, FLAME_QUAD, LightCoordsUtil.FULL_BRIGHT, 0xFFFFFFFF));
    }

    static void drawPass(FemmeRig card, Matrix4f world, PoseStack stack, OrderedSubmitNodeCollector collector, int light) {
        collector.submitCustomGeometry(stack, card.materials[0], (pose, vertices) -> {
            for (FemmeRig.Mesh mesh : card.meshes) {
                emit(vertices, pose, world, mesh.vertices(), light, 0xFFFFFFFF);
            }
        });
    }

    static void emit(VertexConsumer output, PoseStack.Pose pose, Matrix4f matrix, float[] vertices, int light, int tint) {
        emit(output, pose, matrix, vertices, light, tint, false);
    }

    private static void emit(VertexConsumer output, PoseStack.Pose pose, Matrix4f matrix, float[] vertices, int light, int tint, boolean flat) {
        Matrix3f normalMatrix = matrix.normal(new Matrix3f());
        Vector3f vertex = new Vector3f();
        Vector3f normal = new Vector3f();
        for (int i = 0; i < vertices.length; i += 8) {
            matrix.transformPosition(vertices[i], vertices[i + 1], vertices[i + 2], vertex);
            if (flat) {
                normal.set(0, 1, 0);
            } else {
                normalMatrix.transform(vertices[i + 3], vertices[i + 4], vertices[i + 5], normal).normalize();
            }
            output.addVertex(pose, vertex).setColor(tint).setUv(vertices[i + 6], vertices[i + 7])
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(pose, normal);
        }
    }

    private static Vec3 vec(Vector3f source) {
        return new Vec3(source.x, source.y, source.z);
    }

    private static Assets assets() {
        if (!attemptedLoad) {
            attemptedLoad = true;
            try {
                assets = new Assets(FemmeRig.load("femme"), new GlassParts(FemmeRig.load("glass"), FemmeRig.load("glass_liquid")),
                    FemmeRig.load("player"), FemmeRig.load("rebirth_pass"));
            } catch (IOException | RuntimeException failure) {
                LOGGER.error("Could not load the local Femme motion resources", failure);
            }
        }
        return assets;
    }

    public record CupVisual(Vec3 position, Vec3 labelAnchor, float scale, boolean held, boolean playerHeld) { }
    record GlassParts(FemmeRig shell, FemmeRig liquid) { }
    private record Assets(FemmeRig actor, GlassParts glass, FemmeRig player, FemmeRig pass) { }
    private record ActorState(Vec3 origin, float yaw, String clip, double seconds, String previous, double previousTime, long transition) { }
    private record StageState(Vec3 origin, float yaw, int selected, int mask) { }
    private record GlassState(Vec3 origin, float yaw, float tilt) { }
    private record HandState(String clip, double seconds, String previous, double previousTime, long transition) { }
    private record DrinkSlots(int player, int femme) { }
    private record Gaze(Vec3 target, float weight) { }
    private record StageCup(Matrix4f transform, int tint, float fill) { }
    private record Placement(float x, float y, float z, float scale) { }
}

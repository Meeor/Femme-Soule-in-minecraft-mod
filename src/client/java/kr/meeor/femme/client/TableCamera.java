package kr.meeor.femme.client;

import kr.meeor.femme.RoundTimeline;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

final class TableCamera {
    static final float ROUND_FOV = 43;
    private static final float BOARD_FOV = 0.85f;
    private static final double TICKS_PER_SECOND = 20.0;

    private TableCamera() {
    }

    static Vec3 eye(Vec3 standingEye) {
        return standingEye.add(0, RoundTimeline.SEATED_EYE_Y, RoundTimeline.SEATED_EYE_Z);
    }

    static FemmeClient.SeatedView view(FemmeSnapshot state, Vec3 nativeEye, float yaw, float pitch,
                                       boolean fromSetup, boolean fromEvent) {
        Vec3 position = eye(nativeEye);
        TableAnchors anchors = state.anchors();
        Vec3 center = center(anchors);
        Vec3 left = anchors.scoreBoard(false);
        Vec3 right = anchors.scoreBoard(true);
        Vec3 leftEye = closeTo(anchors, left);
        Vec3 rightEye = closeTo(anchors, right);
        double time = state.seconds();
        double glide = RoundTimeline.BOARD_GLIDE_TICKS / TICKS_PER_SECOND;
        return switch (state.phase()) {
            case "EVENT_REVEAL" -> {
                float approach = eased(time * TICKS_PER_SECOND / Math.max(1, state.number("phaseTicks", 24)));
                yield aim(position.lerp(eventEye(position), approach), center.lerp(eventFocus(anchors), approach), 1, 1);
            }
            case "WAIT_EVENT_CONFIRM" -> aim(eventEye(position), eventFocus(anchors), 1, 1);
            case "TURN_SETUP", "FEMME_PICK" -> {
                boolean reveal = "TURN_SETUP".equals(state.phase());
                float ease = eased(time / (reveal ? 0.38 : 0.34));
                Vec3 eye = reveal && fromEvent ? eventEye(position).lerp(position, ease) : position;
                FemmeClient.SeatedView focus = aim(eye, center, 1, 1);
                yield new FemmeClient.SeatedView(eye, Mth.rotLerp(ease, yaw, focus.yaw()),
                        Mth.lerp(ease, pitch, focus.pitch()), 1, reveal && fromSetup ? ease : 1, true);
            }
            case "TURN_PREVIEW", "TURN_SHUFFLE", "WAIT_CUP_ACTION" -> aim(position, center, 1, 1);
            case "WAIT_TURN_CONFIRM", "WAIT_LIGHT_PICK", "WAIT_PLAYER_PICK", "DRAW", "DRAW_RESTART" ->
                    new FemmeClient.SeatedView(position, yaw, pitch, 1, 1, false);
            case "DRINK_ANIMATION" -> aim(position, drinkCenter(state, center, time), 1, 1);
            case "SCORE_LEFT" -> pan(position, center, 1, 1, leftEye, left, BOARD_FOV, 0, time / glide);
            case "SCORE_RIGHT" -> pan(leftEye, left, BOARD_FOV, 0, rightEye, right, BOARD_FOV, 0, time / glide);
            case "SCORE_RETURN" -> pan(rightEye, right, BOARD_FOV, 0, position, center, 1, 1,
                    time / (RoundTimeline.SCORE_RETURN_TICKS / TICKS_PER_SECOND));
            default -> new FemmeClient.SeatedView(position, yaw, pitch, 1, 0, false);
        };
    }

    static FemmeClient.SeatedView centered(TableAnchors anchors, Vec3 nativeEye) {
        return aim(eye(nativeEye), center(anchors), 1, 1);
    }

    static FemmeClient.SeatedView eventCentered(TableAnchors anchors, Vec3 nativeEye) {
        return aim(eventEye(eye(nativeEye)), eventFocus(anchors), 1, 1);
    }

    static Vec3 eventEye(Vec3 seatedEye) {
        return seatedEye.add(0, 0, -.58);
    }

    private static Vec3 eventFocus(TableAnchors anchors) {
        return anchors.actor().add(0, 1.62, 0);
    }

    private static Vec3 center(TableAnchors anchors) {
        return anchors.point(0, 1.48, -0.30);
    }

    private static Vec3 drinkCenter(FemmeSnapshot state, Vec3 center, double time) {
        int slot = state.number("femmeSlot", 1);
        if (slot < 0 || slot > 2 || slot == 1) return center;
        double length = state.number("phaseTicks", 74) / TICKS_PER_SECOND;
        float follow = eased(time / 0.70) * eased((length - time) / 0.66);
        return center.add((slot - 1) * .34 * follow, 0, 0);
    }

    private static Vec3 closeTo(TableAnchors anchors, Vec3 board) {
        return new Vec3(Mth.lerp(0.28, board.x, anchors.table().x), board.y + 0.02, board.z + 0.97);
    }

    private static FemmeClient.SeatedView pan(Vec3 from, Vec3 fromTarget, float fromFov, float fromZoom,
                                             Vec3 to, Vec3 toTarget, float toFov, float toZoom, double progress) {
        float ease = eased(progress);
        return aim(from.lerp(to, ease), fromTarget.lerp(toTarget, ease), Mth.lerp(ease, fromFov, toFov),
                Mth.lerp(ease, fromZoom, toZoom));
    }

    private static float eased(double progress) {
        return Mth.smoothstep((float) Math.clamp(progress, 0, 1));
    }

    static FemmeClient.SeatedView aim(Vec3 position, Vec3 target, float fov) {
        return aim(position, target, fov, 0);
    }

    private static FemmeClient.SeatedView aim(Vec3 position, Vec3 target, float fov, float roundZoom) {
        Vec3 look = target.subtract(position);
        float yaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(look.y, look.horizontalDistance()));
        return new FemmeClient.SeatedView(position, yaw, pitch, fov, roundZoom, true);
    }
}

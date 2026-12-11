package kr.meeor.femme.client;

import kr.meeor.femme.model.FemmeSceneRenderer;
import kr.meeor.femme.TavernPath;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

final class FemmeChoreography {
    private static final String[] CALM_IDLE = {
            "femme_01_loop", "femme_02_loop", "femme_03_loop", "femme_04_loop", "idle_peek"
    };
    private static final String[] CALM_VARIATION = {
            "idle_breath", "idle_sway", "idle_chin_rest", "idle_finger_tap", "idle_head_tilt", "idle_hair_adjust",
            "idle_attention"
    };
    private static final double IDLE_WINDOW = 7.15;
    static final double DOOR_APPEAR = 0.82;
    static final double DOOR_HAND_CONTACT = 3.90;

    private FemmeChoreography() {
    }

    static Motion table(FemmeSnapshot state, String previousPhase) {
        double time = state.seconds();
        return switch (state.phase()) {
            case "SESSION_SETUP" -> new Motion("idle_breath", time);
            case "EVENT_REVEAL" -> new Motion(multiplier(state.number("multiplier", 1)), time);
            case "WAIT_EVENT_CONFIRM" -> new Motion("idle_attention", time);
            case "TURN_SETUP" -> new Motion("WAIT_EVENT_CONFIRM".equals(previousPhase) ? "idle_attention"
                    : multiplier(state.number("multiplier", 1)), time);
            case "TURN_PREVIEW", "WAIT_TURN_CONFIRM", "TURN_SHUFFLE" -> new Motion("idle_attention", time);
            case "WAIT_CUP_ACTION", "WAIT_LIGHT_PICK", "WAIT_PLAYER_PICK" -> pendingPick(state, time);
            case "FEMME_PICK" -> pick(state, time);
            case "DRINK_ANIMATION" -> drink(state, time);
            case "RESULT_REACTION", "SCORE_LEFT", "SCORE_RIGHT", "SCORE_RETURN" -> reaction(state, time);
            case "DRAW" -> sequence(time, "draw_surprise", "draw_laugh");
            case "DRAW_RESTART" -> new Motion("draw_laugh", duration("draw_laugh"));
            case "FEMME_DEFEAT" -> sequence(time, "defeat_vomit", "defeat_fall", "defeat_hold");
            case "DOOR_BLOCK" -> new Motion("exit_block", time);
            case "RELEASE_CINEMATIC" -> state.text("releaseMethod", "door").equals("pass")
                    ? sequence(time, "rebirth_receive", "farewell_pass", "farewell_watch")
                    : sequence(time, "farewell", "farewell_watch");
            case "RETURN_TO_WORLD" -> new Motion("farewell_watch", time);
            case "BAR_FREE_ROAM" -> "FEMME_DEFEAT".equals(previousPhase) && time < duration("defeat_recover")
                    ? new Motion("defeat_recover", time) : new Motion("idle_breath", time);
            case "PLAYER_RESPAWN_IN_BAR" -> new Motion("idle_breath", Math.max(0, time - 0.25));
            case "DEBUG_PREVIEW" -> new Motion(state.text("debugClip", "femme_idle"), time);
            default -> new Motion("femme_idle", time);
        };
    }

    private static Motion pendingPick(FemmeSnapshot state, double time) {
        int cycle = (int) (time / IDLE_WINDOW);
        int mix = state.text("confinementId", "").hashCode() + state.number("turn", 1) * 3 + cycle * 11;
        double drunk = state.number("femmeDrunk", 0) / (double) Math.max(1, state.number("femmeMax", 1));
        if (drunk >= 0.90) return new Motion((mix & 1) == 0 ? "drunk_dizzy" : "femme_04_loop", time);
        if (drunk >= 0.75) return new Motion("drunk_table_lean", time);
        if (drunk >= 0.50) return new Motion("drunk_sway", time);
        if (drunk >= 0.25) return new Motion((mix & 1) == 0 ? "drunk_playful" : "femme_03_loop", time);

        String[] pool = Math.floorMod(mix, 3) == 0 ? CALM_VARIATION : CALM_IDLE;
        String clip = pool[Math.floorMod(mix, pool.length)];
        double local = time % IDLE_WINDOW;
        if (local > duration(clip) && !"idle_breath".equals(clip)) return new Motion("idle_breath", local - duration(clip));
        return new Motion(clip, local);
    }

    private static String multiplier(int value) {
        return switch (value) {
            case 2 -> "multiplier_smile";
            case 3 -> "multiplier_expect";
            case 5 -> "multiplier_lean";
            default -> "idle_attention";
        };
    }

    private static Motion pick(FemmeSnapshot state, double time) {
        if (state.number("femmeSlot", -1) < 0) return new Motion("pick_think", time);
        String reach = switch (state.number("femmeSlot", -1)) {
            case 0 -> "pick_reach";
            case 1 -> "pick_reach_center";
            case 2 -> "pick_reach_left";
            default -> "pick_think";
        };
        double total = duration("pick_think") + duration(reach);
        double allowed = Math.max(1, state.number("phaseTicks", 21)) / 20.0;
        return sequence(time * Math.max(1, total / allowed), "pick_think", reach);
    }

    private static Motion drink(FemmeSnapshot state, double time) {
        String complete = state.text("femmeDrinkClip", "drink_sequence");
        if (duration(complete) > 0) {
            return new Motion(complete, time);
        }
        return sequence(time, "drink_raise", "drink_sip", "drink_recover");
    }

    private static Motion reaction(FemmeSnapshot state, double time) {
        // The continuous sip clips already contain the reaction pose. Use its end
        // instead of replaying the strong toast when the server holds for player FX.
        String complete = state.text("femmeDrinkClip", "");
        if (duration(complete) > 0) return new Motion(complete, duration(complete));
        return new Motion(state.flag("femmeStrong") ? "react_strong" : "react_normal", time);
    }

    static Motion sequence(double time, String... clips) {
        for (int i = 0; i < clips.length; i++) {
            double duration = duration(clips[i]);
            if (time <= duration || i == clips.length - 1) {
                return new Motion(clips[i], Math.min(duration, time));
            }
            time -= duration;
        }
        return new Motion("femme_idle", 0);
    }

    static DoorPose doorBlock(FemmeSnapshot state, TableAnchors anchors, Vec3 player) {
        if (anchors.exit() == null) return null;
        double elapsed = state.seconds();
        boolean farewell = !"DOOR_BLOCK".equals(state.phase());
        Vec3 atDoor = doorStation(anchors, player);
        float facing = FemmeClient.actorYaw(player.subtract(atDoor));
        if (elapsed < 0.39 && !"RETURN_TO_WORLD".equals(state.phase())) {
            return new DoorPose(anchors.actor(), 180, new Motion("idle_breath", elapsed), -1);
        }
        if (farewell) {
            Motion pose = "RETURN_TO_WORLD".equals(state.phase())
                    ? new Motion("farewell_watch", elapsed)
                    : new Motion("farewell", Math.clamp(elapsed - DOOR_APPEAR, 0, duration("farewell")));
            return new DoorPose(atDoor, facing, pose, -1);
        }
        if (elapsed < 2.50) {
            return new DoorPose(atDoor, facing,
                    new Motion("exit_block", Math.clamp(elapsed - DOOR_APPEAR, 0, duration("exit_block"))), -1);
        }

        Vec3 nextLeader = TavernPath.backLeader(player, player, anchors.table(), 0);
        Vec3 forward = TavernPath.backDirection(player, anchors.table(), 0);
        float guideYaw = FemmeClient.actorYaw(forward.scale(-1));
        double journey = ease((elapsed - 2.50) / 0.90);
        Vec3 body = orbit(player, atDoor, nextLeader, journey, anchors.table().x + 7.67);
        float turn = facing + Mth.wrapDegrees(guideYaw - facing) * (float) journey;
        if (elapsed < DOOR_HAND_CONTACT) {
            double reach = Math.max(0, elapsed - (DOOR_HAND_CONTACT - 1));
            return new DoorPose(body, turn,
                    new Motion(elapsed < 2.90 ? "walk" : "entry_offer_hand", elapsed < 2.90 ? elapsed - 2.50 : reach),
                    elapsed >= 2.90 ? reach : -1);
        }
        double turnTime = elapsed - DOOR_HAND_CONTACT;
        double handTime = 1 + turnTime * (2.2 / 1.3);
        return new DoorPose(nextLeader, guideYaw, new Motion("entry_turn", turnTime), handTime);
    }

    static Vec3 doorStation(TableAnchors anchors, Vec3 player) {
        Vec3 origin = anchors.exit() == null ? anchors.actor() : anchors.exit().add(-1.34, 0, -0.25);
        if (Math.hypot(origin.x - player.x, origin.z - player.z) < 0.76) {
            double side = player.z <= origin.z ? 0.83 : -0.83;
            origin = new Vec3(origin.x, origin.y, Math.clamp(player.z + side, anchors.table().z + 1.65, anchors.table().z + 4.54));
        }
        return origin;
    }

    private static Vec3 orbit(Vec3 pivot, Vec3 from, Vec3 to, double ratio, double maxX) {
        Vec3 start = from.subtract(pivot);
        Vec3 finish = to.subtract(pivot);
        double first = Math.toDegrees(Math.atan2(start.z, start.x));
        double last = Math.toDegrees(Math.atan2(finish.z, finish.x));
        double heading = Math.toRadians(first + Mth.wrapDegrees(last - first) * ratio);
        double radius = start.horizontalDistance() * (1 - ratio) + finish.horizontalDistance() * ratio;
        return new Vec3(Math.min(maxX, pivot.x + Math.cos(heading) * radius), from.y,
                pivot.z + Math.sin(heading) * radius);
    }

    private static double ease(double value) {
        return FemmeClient.smooth(value);
    }

    private static double duration(String clip) {
        if (clip.isEmpty()) return 0;
        return FemmeSceneRenderer.clipDuration(clip);
    }

    record Motion(String name, double time) {
    }

    record DoorPose(Vec3 origin, float yaw, Motion motion, double reachSeconds) {
    }
}


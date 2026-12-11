package kr.meeor.femme.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;

record FemmeSnapshot(JsonObject source, TableAnchors anchors, long receivedNanos, double scoreStartTick) {
    static final FemmeSnapshot IDLE = new FemmeSnapshot(new JsonObject(), null, 0, Double.NaN);
    private static final String[] DIFFICULTIES = {"BABY", "EASY", "NORMAL", "HARD", "VERY_HARD", "EXTREME"};

    static FemmeSnapshot read(JsonObject json, FemmeSnapshot previous) {
        TableAnchors anchors = null;
        JsonElement supplied = json.get("anchors");
        if (supplied instanceof JsonObject object && object.has("tableX")) {
            anchors = TableAnchors.read(object);
        } else if (json.has("phase") && !"IDLE".equals(json.get("phase").getAsString())) {
            anchors = previous.anchors();
        }
        String phase = json.has("phase") ? json.get("phase").getAsString() : "";
        double startTick = phase.startsWith("SCORE_") ? simulationTick() : Double.NaN;
        return new FemmeSnapshot(json, anchors, System.nanoTime(), startTick);
    }

    String text(String key, String fallback) {
        JsonElement value = source.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : fallback;
    }

    int number(String key, int fallback) {
        JsonElement value = source.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsInt() : fallback;
    }

    long longNumber(String key, long fallback) {
        JsonElement value = source.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsLong() : fallback;
    }

    boolean flag(String key) {
        JsonElement value = source.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsBoolean();
    }

    String phase() {
        return text("phase", "IDLE");
    }

    boolean active() {
        return !"IDLE".equals(phase());
    }

    boolean entry() {
        return switch (phase()) {
            case "ENTRY_PREPARE", "FEMME_SUMMON", "HAND_GUIDE", "CORRIDOR_TRANSITION", "CORRIDOR_READY",
                    "CORRIDOR_TRAVEL", "BAR_ARRIVAL" -> true;
            default -> false;
        };
    }

    boolean turnEvent() {
        return "EVENT_REVEAL".equals(phase()) || "WAIT_EVENT_CONFIRM".equals(phase());
    }

    String turnSelection() {
        String match = text("matchId", "");
        int turn = number("turn", 0);
        int revision = number("previewRevision", 0);
        return match.isEmpty() || turn < 1 || revision < 1 ? "" : match + ":" + turn + ":" + revision;
    }

    boolean cupAim() {
        return "WAIT_LIGHT_PICK".equals(phase()) || "WAIT_PLAYER_PICK".equals(phase());
    }

    String cupTurn() {
        String match = text("matchId", "");
        int turn = number("turn", 0);
        return match.isEmpty() || turn < 1 ? "" : match + ":" + turn;
    }

    boolean lookLocked() {
        return entry() || switch (phase()) {
            case "EVENT_REVEAL", "WAIT_EVENT_CONFIRM", "TURN_SETUP", "TURN_PREVIEW", "TURN_SHUFFLE", "WAIT_CUP_ACTION",
                    "FEMME_PICK", "DRINK_ANIMATION",
                    "SCORE_LEFT", "SCORE_RIGHT", "SCORE_RETURN", "PLAYER_DEFEAT", "FEMME_DEFEAT",
                    "HAND_GUIDE_BACK", "DOOR_BLOCK", "RELEASE_CINEMATIC", "RETURN_TO_WORLD" -> true;
            default -> false;
        };
    }

    boolean movementLocked() {
        return lookLocked() || flag("locked") || flag("seated");
    }

    double seconds() {
        if (!active()) return 0;
        double elapsed = (System.nanoTime() - receivedNanos) / 1_000_000_000.0;
        if (Double.isFinite(scoreStartTick)) {
            double now = simulationTick();
            if (Double.isFinite(now)) elapsed = Math.max(0, now - scoreStartTick) / 20;
        }
        double seconds = number("phaseTick", 0) / 20.0 + elapsed;
        int limit = number("phaseTicks", -1);
        return limit > 0 ? Math.min(limit / 20.0, seconds) : seconds;
    }

    private static double simulationTick() {
        Minecraft mc = Minecraft.getInstance();
        return mc == null || mc.player == null ? Double.NaN
                : mc.player.tickCount + (double) mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
    }

    int difficulty() {
        String value = text("difficulty", "NORMAL");
        for (int i = 0; i < DIFFICULTIES.length; i++) {
            if (DIFFICULTIES[i].equals(value)) return i;
        }
        return 2;
    }
}


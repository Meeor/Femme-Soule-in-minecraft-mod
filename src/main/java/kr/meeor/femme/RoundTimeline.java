package kr.meeor.femme;

/** Server and client timings for the reveal, shuffle and score presentation. */
public final class RoundTimeline {
    public static final int TABLE_USE_COOLDOWN_TICKS = 6;
    public static final int TURN_PREVIEW_TICKS = 30;
    public static final int TURN_GATHER_TICKS = 3;
    public static final int TURN_GATHER_HOLD_TICKS = 3;
    public static final int TURN_SPREAD_TICKS = 6;
    public static final int TURN_SHUFFLE_TICKS = TURN_GATHER_TICKS + TURN_GATHER_HOLD_TICKS + TURN_SPREAD_TICKS;
    public static final int BOARD_GLIDE_TICKS = 11;
    public static final int BOARD_PAUSE_TICKS = 10;
    public static final int BOARD_MIN_COUNT_TICKS = 13;
    private static final int FAST_COUNT_DELTA = 10;
    public static final int BOARD_HOLD_TICKS = 30;
    public static final int SCORE_RETURN_TICKS = 11;
    public static final double SEATED_EYE_Y = -.28;
    public static final double SEATED_EYE_Z = -.18;

    private RoundTimeline() {}

    public static int boardCountTicks(int delta) {
        int points = Math.abs(delta);
        return points >= FAST_COUNT_DELTA ? points : BOARD_MIN_COUNT_TICKS;
    }

    public static int boardTicks(int delta) {
        return BOARD_GLIDE_TICKS + BOARD_PAUSE_TICKS + boardCountTicks(delta) + BOARD_HOLD_TICKS;
    }

    public static int counted(double phaseTicks, int delta) {
        double elapsed = phaseTicks - BOARD_GLIDE_TICKS - BOARD_PAUSE_TICKS;
        int duration = boardCountTicks(delta);
        if (elapsed <= 0) return 0;
        if (elapsed >= duration) return delta;
        // Truncating toward zero gives rising and falling counters the same beat.
        return (int) (elapsed * delta / duration);
    }
}

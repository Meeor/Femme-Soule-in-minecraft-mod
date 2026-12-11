package kr.meeor.femme.client;

/** Remembers the highest visible count for the current board, including muted advancement. */
final class ScoreBellProgress {
    private String board = "";
    private int displayed;

    int advance(String key, int step, int stepWhenSynced, boolean audible) {
        if (!key.equals(board)) {
            board = key;
            displayed = stepWhenSynced;
        }
        if (step <= displayed) return 0;
        displayed = step;
        return audible ? step : 0;
    }

    void reset() {
        board = "";
        displayed = 0;
    }

    static float pitch(int step, boolean descending) {
        int semitones = Math.clamp(step - 1, 0, 24);
        if (descending) semitones = 24 - semitones;
        return (float) Math.pow(2.0, (semitones - 12) / 12.0);
    }
}

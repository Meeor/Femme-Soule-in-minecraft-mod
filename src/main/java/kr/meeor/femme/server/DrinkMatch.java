package kr.meeor.femme.server;

import java.util.Arrays;
import java.util.UUID;
import java.util.random.RandomGenerator;

/** All changing drink state belongs to one server-owned match. */
final class DrinkMatch {
    static final int DEFAULT_MAX = 45;
    static final int MIN_MAX = 15;
    static final int MAX_MAX = 999;
    static final int STRONG_THRESHOLD = 5;
    static final int FREE_REROLLS = 4;
    static final int CONFIRM_REWARD = 50;
    static final int EFFECT_REROLL_PRICE = 350;
    private static final int[] DRINK_STRENGTHS = {-3, 1, 5, 9};
    private static final long FIRST_REROLL_PRICE = 50;
    private static final int LIGHT_PRICE_PER_ORDER = 100;

    enum Difficulty {
        BABY(5, 50), EASY(10, 40), NORMAL(15, 30), HARD(18, 20), VERY_HARD(22, 10), EXTREME(30, 5);

        private final int numerator;
        private final int coinsPerStrength;

        Difficulty(int numerator, int coinsPerStrength) {
            this.numerator = numerator;
            this.coinsPerStrength = coinsPerStrength;
        }

        int femmeMax(int playerMax) {
            return (playerMax * this.numerator + 5) / 10;
        }

        int drinkReward(int baseStrength) {
            return coinsPerStrength * Math.max(0, baseStrength);
        }
    }

    enum Outcome {
        CONTINUE, FEMME_DEFEAT, PLAYER_DEFEAT, DRAW
    }

    record Applied(int playerBase, int femmeBase, int multiplier, int playerDelta, int femmeDelta,
                   int playerTotal, int femmeTotal, Outcome outcome) {
        boolean playerStrong() { return playerBase >= STRONG_THRESHOLD; }
        boolean femmeStrong() { return femmeBase >= STRONG_THRESHOLD; }
        int playerNominalDelta() { return playerBase * multiplier; }
        int femmeNominalDelta() { return femmeBase * multiplier; }
    }

    private final UUID id = UUID.randomUUID();
    private final int playerMax;
    private final int femmeMax;
    private final Difficulty difficulty;
    private final int[] drinks = new int[3];
    private int turn;
    private int previewRevision;
    private int cupModeRevision;
    private int drinkRerolls;
    private int multiplier = 1;
    private int playerDrunk;
    private int femmeDrunk;
    private int playerSlot = -1;
    private int femmeSlot = -1;
    private int litCups;
    private boolean shuffled;
    private Applied applied;

    DrinkMatch(int playerMax, Difficulty difficulty) {
        if (!validMax(playerMax)) throw new IllegalArgumentException("Invalid player maximum");
        this.playerMax = playerMax;
        this.difficulty = difficulty;
        this.femmeMax = difficulty.femmeMax(playerMax);
    }

    static boolean validMax(int max) {
        return max >= MIN_MAX && max <= MAX_MAX;
    }

    static boolean qualifiesForRelease(int max, Difficulty difficulty, Outcome outcome) {
        return outcome == Outcome.FEMME_DEFEAT && max >= 100 && difficulty.ordinal() >= Difficulty.NORMAL.ordinal();
    }

    void openTurn(RandomGenerator random) {
        if (turn > 0 && (applied == null || applied.outcome != Outcome.CONTINUE)) {
            throw new IllegalStateException("Cannot advance this match");
        }
        turn++;
        multiplier = effectRerollAvailable() ? rollMultiplier(random) : 1;
        rollDrinks(random);
        previewRevision = 1;
        cupModeRevision = 1;
        drinkRerolls = 0;
        playerSlot = -1;
        femmeSlot = -1;
        litCups = 0;
        shuffled = false;
        applied = null;
    }

    void reroll(RandomGenerator random) {
        if (turn == 0 || shuffled) throw new IllegalStateException("Cannot reroll this turn");
        rollDrinks(random);
        drinkRerolls++;
        previewRevision++;
    }

    boolean effectRerollAvailable() {
        return turn > 0 && turn % 3 == 0 && difficulty.ordinal() >= Difficulty.NORMAL.ordinal();
    }

    void rerollEffect(RandomGenerator random) {
        if (!effectRerollAvailable() || shuffled) throw new IllegalStateException("Cannot reroll the effect this turn");
        multiplier = rollMultiplier(random);
        previewRevision++;
    }

    private static int rollMultiplier(RandomGenerator random) {
        return random.nextInt(2, 4);
    }

    private void rollDrinks(RandomGenerator random) {
        for (int i = 0; i < drinks.length; i++) drinks[i] = rollStrength(random);
    }

    static int rollStrength(RandomGenerator random) {
        int percentile = random.nextInt(100);
        if (percentile < 30) return 1;
        if (percentile < 70) return 5;
        if (percentile < 85) return 9;
        return -3;
    }

    int previewRevision() { return previewRevision; }

    int cupModeRevision() { return cupModeRevision; }

    void advanceCupModeRevision() { cupModeRevision++; }

    int freeRerolls() {
        return Math.max(0, FREE_REROLLS - drinkRerolls);
    }

    long rerollPrice() {
        if (freeRerolls() > 0) return 0;
        int previousPaidRerolls = drinkRerolls - FREE_REROLLS;
        return previousPaidRerolls > 57 ? Long.MAX_VALUE : FIRST_REROLL_PRICE << previousPaidRerolls;
    }

    int playerDrinkReward() {
        return difficulty.drinkReward(drinks[playerSlot]);
    }

    int[] previewValues() {
        if (turn == 0 || shuffled) throw new IllegalStateException("Cannot preview this turn");
        return drinks.clone();
    }

    void shuffleForPick(RandomGenerator random) {
        if (turn == 0 || shuffled) throw new IllegalStateException("Cannot shuffle this turn");
        for (int slot = drinks.length - 1; slot > 0; slot--) {
            int other = random.nextInt(slot + 1);
            int value = drinks[slot];
            drinks[slot] = drinks[other];
            drinks[other] = value;
        }
        shuffled = true;
    }

    int litCups() { return litCups; }

    int litCount() { return Integer.bitCount(litCups); }

    int lightPrice() {
        int count = litCount();
        return count == drinks.length ? 0 : (count + 1) * LIGHT_PRICE_PER_ORDER;
    }

    boolean canLight(int slot) {
        return shuffled && playerSlot == -1 && slot >= 0 && slot < drinks.length && !isLit(slot);
    }

    void light(int slot) {
        if (!canLight(slot)) throw new IllegalStateException("Cannot light this glass");
        litCups |= 1 << slot;
    }

    Integer litStrength(int slot) {
        return isLit(slot) ? drinks[slot] * multiplier : null;
    }

    private boolean isLit(int slot) {
        return (litCups & (1 << slot)) != 0;
    }

    boolean pick(int slot) {
        if (!shuffled || playerSlot != -1 || slot < 0 || slot >= drinks.length) return false;
        playerSlot = slot;
        return true;
    }

    void pickFemme(RandomGenerator random) {
        if (playerSlot == -1 || femmeSlot != -1) throw new IllegalStateException("Cannot choose Femme's glass");
        int candidate = random.nextInt(drinks.length - 1);
        femmeSlot = candidate >= playerSlot ? candidate + 1 : candidate;
    }

    boolean femmeWillDrinkStrong() {
        return femmeSlot >= 0 && drinks[femmeSlot] >= STRONG_THRESHOLD;
    }

    boolean playerWillDrinkStrong() {
        return playerSlot >= 0 && drinks[playerSlot] >= STRONG_THRESHOLD;
    }

    Applied commit() {
        if (applied != null || playerSlot == -1 || femmeSlot == -1) return null;
        int playerBase = drinks[playerSlot];
        int femmeBase = drinks[femmeSlot];
        int playerDelta = Math.max(-playerDrunk, playerBase * multiplier);
        int femmeDelta = Math.max(-femmeDrunk, femmeBase * multiplier);
        playerDrunk += playerDelta;
        femmeDrunk += femmeDelta;
        boolean playerOver = playerDrunk >= playerMax;
        boolean femmeOver = femmeDrunk >= femmeMax;
        Outcome outcome = playerOver
                ? (femmeOver ? Outcome.DRAW : Outcome.PLAYER_DEFEAT)
                : (femmeOver ? Outcome.FEMME_DEFEAT : Outcome.CONTINUE);
        applied = new Applied(playerBase, femmeBase, multiplier, playerDelta, femmeDelta, playerDrunk, femmeDrunk, outcome);
        return applied;
    }

    void forceValues(int first, int second, int third) {
        if (turn == 0 || playerSlot != -1 || !validStrength(first) || !validStrength(second) || !validStrength(third)) {
            throw new IllegalStateException("Invalid debug glasses");
        }
        drinks[0] = first;
        drinks[1] = second;
        drinks[2] = third;
    }

    private static boolean validStrength(int value) {
        return Arrays.binarySearch(DRINK_STRENGTHS, value) >= 0;
    }

    void forceDrunk(int player, int femme) {
        if (turn == 0 || applied != null || player < 0 || player >= playerMax || femme < 0 || femme >= femmeMax) {
            throw new IllegalStateException("Invalid debug totals");
        }
        playerDrunk = player;
        femmeDrunk = femme;
    }

    void forceMultiplier(int multiplier) {
        if (turn == 0 || playerSlot != -1 || multiplier < 1 || multiplier > 3) {
            throw new IllegalStateException("Invalid debug multiplier");
        }
        this.multiplier = multiplier;
    }

    UUID id() { return id; }
    int turn() { return turn; }
    int multiplier() { return multiplier; }
    int playerDrunk() { return playerDrunk; }
    int femmeDrunk() { return femmeDrunk; }
    int playerSlot() { return playerSlot; }
    int femmeSlot() { return femmeSlot; }
    Applied applied() { return applied; }
}

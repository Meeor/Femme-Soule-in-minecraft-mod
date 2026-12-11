package kr.meeor.femme.server;

import kr.meeor.femme.RoundTimeline;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** Standalone rules checks, runnable without launching Minecraft. */
public final class DrinkMatchChecks {
    public static void main(String[] args) {
        limitsAndRounding();
        turnSchedulingAndHiddenValues();
        previewAndIndependentShuffle();
        weightedCupDraws();
        rerollScheduleAndDrinkRewards();
        eventRerollOnlyChangesTheEffect();
        lightingRevealsOnlyDistinctShuffledPositions();
        orderedBoardCounting();
        outcomesAndOverflow();
        System.out.println("DrinkMatch checks passed");
    }

    private static void limitsAndRounding() {
        int[][] expected = {
            {8, 23, 500}, {15, 45, 999}, {23, 68, 1499}, {27, 81, 1798},
            {33, 99, 2198}, {45, 135, 2997}
        };
        int[] maxima = {15, 45, 999};
        for (var difficulty : DrinkMatch.Difficulty.values()) {
            for (int i = 0; i < maxima.length; i++) {
                require(difficulty.femmeMax(maxima[i]) == expected[difficulty.ordinal()][i], "difficulty rounding");
            }
        }
        require(!DrinkMatch.validMax(14) && !DrinkMatch.validMax(1000), "range rejection");
        require(DrinkMatch.validMax(15) && DrinkMatch.validMax(999), "range acceptance");
    }

    private static void turnSchedulingAndHiddenValues() {
        var random = new Random(819507);
        for (var difficulty : DrinkMatch.Difficulty.values()) {
            var match = new DrinkMatch(999, difficulty);
            for (int turn = 1; turn <= 9; turn++) {
                match.openTurn(random);
                require(match.turn() == turn, "turn sequence");
                int multiple = match.multiplier();
                Set<Integer> allowed = switch (difficulty) {
                    case BABY, EASY -> Set.of(1);
                    case NORMAL, HARD, VERY_HARD, EXTREME -> Set.of(2, 3);
                };
                require(turn % 3 == 0 ? allowed.contains(multiple) : multiple == 1, "multiplier");
                require(match.effectRerollAvailable() == (turn % 3 == 0 && difficulty.ordinal() >= DrinkMatch.Difficulty.NORMAL.ordinal()),
                        "effect eligibility follows natural turns and difficulty");
                require(match.applied() == null && match.playerSlot() == -1 && match.femmeSlot() == -1, "hidden state");
                require(!match.pick(0), "selection is closed during preview");
                match.shuffleForPick(random);
                require(!match.pick(-1) && !match.pick(3), "slot limits");
                require(match.pick(turn % 3) && !match.pick((turn + 1) % 3), "single input");
                match.pickFemme(random);
                require(match.femmeSlot() != match.playerSlot(), "AI chooses a different glass");
                int oldPlayer = match.playerDrunk(), oldFemme = match.femmeDrunk();
                var applied = match.commit();
                require(Set.of(-3, 1, 5, 9).contains(applied.playerBase()), "legal player strength");
                require(Set.of(-3, 1, 5, 9).contains(applied.femmeBase()), "legal Femme strength");
                require(applied.playerNominalDelta() == applied.playerBase() * multiple
                        && applied.playerDelta() == Math.max(-oldPlayer, applied.playerNominalDelta()), "signed player delta");
                require(applied.femmeNominalDelta() == applied.femmeBase() * multiple
                        && applied.femmeDelta() == Math.max(-oldFemme, applied.femmeNominalDelta()), "signed Femme delta");
                require(match.multiplier() == multiple && match.commit() == null, "last effect persists through this board without another commit");
            }
        }
    }

    private static void previewAndIndependentShuffle() {
        var match = new DrinkMatch(45, DrinkMatch.Difficulty.NORMAL);
        var random = new Random(2026);
        match.openTurn(random);
        match.forceValues(1, 5, 9);
        int[] preview = match.previewValues();
        require(Arrays.equals(preview, new int[] {1, 5, 9}), "preview contains all generated bases");
        preview[0] = 99;
        require(match.previewValues()[0] == 1, "preview cannot change match values");
        match.shuffleForPick(new Random() {
            @Override public int nextInt(int bound) { return 0; }
        });
        require(match.pick(0), "first slot becomes selectable after shuffle");
        match.pickFemme(random);
        require(match.commit().playerBase() == 5, "selected position is determined by server shuffle");
    }

    private static void rerollScheduleAndDrinkRewards() {
        var match = new DrinkMatch(45, DrinkMatch.Difficulty.EASY);
        var random = new Random(1);
        match.openTurn(random);
        long[] prices = {0, 0, 0, 0, 50, 100, 200, 400, 800, 1_600, 3_200};
        for (int used = 0; used < prices.length; used++) {
            require(match.freeRerolls() == Math.max(0, 4 - used) && match.previewRevision() == used + 1
                    && match.rerollPrice() == prices[used], "reroll count, price and revision after " + used + " uses");
            int draw = used % 4;
            int generated = new int[] {-3, 1, 5, 9}[draw];
            int ticket = new int[] {85, 0, 30, 70}[draw];
            match.reroll(tickets(ticket, ticket, ticket));
            require(Arrays.equals(match.previewValues(), new int[] {generated, generated, generated}),
                    "reroll is a fresh draw for all three visible glasses");
        }
        match.shuffleForPick(random);
        require(match.pick(0), "rerolled hand supports normal selection");
        match.pickFemme(random);
        require(match.commit().outcome() == DrinkMatch.Outcome.CONTINUE, "rerolled turn continues normally");
        match.openTurn(random);
        require(match.turn() == 2 && match.previewRevision() == 1 && match.freeRerolls() == 4 && match.rerollPrice() == 0,
                "the next turn resets free uses, revision and price");

        int[] factors = {50, 40, 30, 20, 10, 5};
        for (var difficulty : DrinkMatch.Difficulty.values()) {
            var scored = new DrinkMatch(45, difficulty);
            scored.openTurn(random);
            scored.forceValues(9, 9, 9);
            scored.forceMultiplier(3);
            scored.shuffleForPick(random);
            scored.pick(0);
            scored.pickFemme(random);
            require(scored.commit().playerDelta() == 27 && scored.playerDrinkReward() == 9 * factors[difficulty.ordinal()],
                    "coins multiply the raw value by " + difficulty + " independently of round score");
            var cooling = new DrinkMatch(45, difficulty);
            cooling.openTurn(random);
            cooling.forceValues(-3, -3, -3);
            cooling.forceMultiplier(3);
            cooling.forceDrunk(6, 12);
            cooling.shuffleForPick(random);
            cooling.pick(0);
            cooling.pickFemme(random);
            var lowered = cooling.commit();
            require(lowered.playerNominalDelta() == -9 && lowered.femmeNominalDelta() == -9
                    && lowered.playerDelta() == -6 && lowered.femmeDelta() == -9
                    && lowered.playerTotal() == 0 && lowered.femmeTotal() == 3 && cooling.playerDrinkReward() == 0,
                    "negative drinks apply signed values to both sides, floor at zero, and pay no coins");
        }
    }

    private static void weightedCupDraws() {
        var frequencies = new HashMap<Integer, Integer>();
        for (int ticket = 0; ticket < 100; ticket++) {
            int strength = DrinkMatch.rollStrength(tickets(ticket));
            frequencies.merge(strength, 1, Integer::sum);
        }
        require(frequencies.equals(Map.of(1, 30, 5, 40, 9, 15, -3, 15)), "exact 100-ticket weights for all strengths");
        var match = new DrinkMatch(45, DrinkMatch.Difficulty.NORMAL);
        match.openTurn(tickets(0, 30, 85));
        require(Arrays.equals(match.previewValues(), new int[] {1, 5, -3}), "the three initial slots draw independently");
        match.reroll(tickets(70, 29, 69));
        require(Arrays.equals(match.previewValues(), new int[] {9, 1, 5}), "all three reroll slots use the same weighted draw");
    }

    private static Random tickets(int... values) {
        return new Random(1) {
            private int next;

            @Override public int nextInt(int bound) {
                require(bound == 100 && next < values.length, "one 0–99 ticket per glass");
                return values[next++];
            }
        };
    }

    private static void eventRerollOnlyChangesTheEffect() {
        var match = new DrinkMatch(45, DrinkMatch.Difficulty.NORMAL);
        var random = fixedEffect(2);
        for (int turn = 1; turn < 3; turn++) {
            match.openTurn(random);
            require(!match.effectRerollAvailable(), "ordinary turns cannot reroll effects");
            match.forceValues(1, 1, 1);
            match.shuffleForPick(random);
            match.pick(0);
            match.pickFemme(random);
            match.commit();
        }
        match.openTurn(random);
        require(match.effectRerollAvailable() && match.multiplier() == 2, "the natural third turn starts at x2");
        match.forceValues(-3, 1, 9);
        int[] preview = match.previewValues();
        int revision = match.previewRevision();
        match.rerollEffect(random);
        require(match.multiplier() == 2 && match.previewRevision() == revision + 1,
                "reroll with replacement can preserve x2 and still advances its revision");
        match.rerollEffect(fixedEffect(3));
        require(match.multiplier() == 3 && match.previewRevision() == revision + 2,
                "a different roll applies x3 through the same path");
        require(Arrays.equals(preview, match.previewValues()) && match.freeRerolls() == 4 && match.rerollPrice() == 0,
                "effect rolls preserve the ordered glasses and all four free glass rerolls");
    }

    private static Random fixedEffect(int multiplier) {
        return new Random(1) {
            @Override public int nextInt(int origin, int bound) {
                require(origin == 2 && bound == 4, "each effect chooses uniformly from x2 and x3");
                return multiplier;
            }
        };
    }

    private static void lightingRevealsOnlyDistinctShuffledPositions() {
        var match = new DrinkMatch(45, DrinkMatch.Difficulty.NORMAL);
        var random = new Random(1);
        match.openTurn(random);
        require(!match.canLight(0), "glasses cannot be lit before shuffling");
        match.shuffleForPick(random);
        match.forceValues(1, -3, 9);
        match.forceMultiplier(3);
        require(match.litCount() == 0 && match.litStrength(0) == null && match.litStrength(1) == null
                && match.litStrength(2) == null && match.lightPrice() == 100,
                "initial contact and preview values are hidden after shuffling");
        int[] order = {2, 0, 1};
        int[] strengths = {27, 3, -9};
        int mask = 0;
        for (int used = 0; used < order.length; used++) {
            int slot = order[used];
            require(match.canLight(slot) && match.lightPrice() == (used + 1) * 100, "first, second, third price regardless of slot");
            match.light(slot);
            mask |= 1 << slot;
            require(!match.canLight(slot) && match.litCount() == used + 1 && match.litCups() == mask,
                    "lighting is once per distinct shuffled position");
            require(match.litStrength(slot) == strengths[used], "true computed strength at the requested position");
        }
        require(match.lightPrice() == 0 && match.pick(1), "no fourth light and the lit glass remains selectable");
        match.pickFemme(random);
        require(match.commit().playerBase() == -3, "lit slot and consumed drink use the same shuffled value");
        match.openTurn(random);
        match.shuffleForPick(random);
        require(match.litCount() == 0 && match.litCups() == 0 && match.litStrength(1) == null && match.lightPrice() == 100,
                "every new turn starts with clean unlit glasses and first price");
    }

    private static void orderedBoardCounting() {
        require(RoundTimeline.TURN_PREVIEW_TICKS == 30, "preview lasts 1.5 seconds");
        require(RoundTimeline.TURN_SHUFFLE_TICKS == 12, "shuffle and re-spread timing");
        int start = RoundTimeline.BOARD_GLIDE_TICKS + RoundTimeline.BOARD_PAUSE_TICKS;
        int[] thresholdDeltas = {9, 10, 11, 12, 13, 27};
        int[] thresholdCounts = {13, 10, 11, 12, 13, 27};
        for (int i = 0; i < thresholdDeltas.length; i++) {
            require(RoundTimeline.boardCountTicks(thresholdDeltas[i]) == thresholdCounts[i], "fast count starts on a ten-point gain");
        }
        for (int delta = 1; delta <= 27; delta++) {
            int count = RoundTimeline.boardCountTicks(delta);
            require(count >= delta && (delta >= 10 ? count == delta : count == 13), "score-count cadence by gain size");
            require(RoundTimeline.counted(start, delta) == 0, "no gain before board pause ends");
            int previous = 0;
            for (int tick = 1; tick <= count; tick++) {
                int current = RoundTimeline.counted(start + tick, delta);
                require(current >= previous && current <= previous + 1, "increase one point at a time");
                require(delta < 10 || current == tick, "large gains advance from the first tick without pauses");
                previous = current;
            }
            require(previous == delta && RoundTimeline.counted(start + count + 30, delta) == delta,
                    "full value through hold");
            require(RoundTimeline.boardTicks(delta) - (start + count) == 30, "1.5 seconds after counting");
        }
        for (int delta = -9; delta <= 0; delta++) {
            int count = RoundTimeline.boardCountTicks(delta);
            int previous = 0;
            require(RoundTimeline.counted(start, delta) == 0, "no drop before count window");
            for (int tick = 1; tick <= count; tick++) {
                int current = RoundTimeline.counted(start + tick, delta);
                require(current <= previous && current >= previous - 1 && current >= delta, "signed count descends one point at a time");
                previous = current;
            }
            require(previous == delta && RoundTimeline.counted(start + count + 30, delta) == delta,
                    "signed and zero score changes reach and retain their exact total");
        }
    }

    private static void outcomesAndOverflow() {
        var normal = new DrinkMatch(45, DrinkMatch.Difficulty.NORMAL);
        normal.openTurn(new Random(1));
        normal.shuffleForPick(new Random(1));
        normal.forceValues(1, 5, 9);
        normal.forceDrunk(44, 67);
        normal.pick(0);
        normal.pickFemme(new Random(1));
        var draw = normal.commit();
        require(draw.outcome() == DrinkMatch.Outcome.DRAW && draw.playerTotal() == 45, "equal-limit draw");
        require(!draw.playerStrong(), "base 1 stays weak");
        var reset = new DrinkMatch(45, DrinkMatch.Difficulty.NORMAL);
        reset.openTurn(new Random(1));
        require(!reset.id().equals(normal.id()) && reset.turn() == 1 && reset.playerDrunk() == 0, "new draw match");

        var extreme = new DrinkMatch(999, DrinkMatch.Difficulty.EXTREME);
        extreme.openTurn(new Random(1));
        extreme.shuffleForPick(new Random(1));
        extreme.forceValues(5, 9, 9);
        extreme.forceDrunk(1, 2996);
        extreme.forceMultiplier(3);
        extreme.pick(0);
        extreme.pickFemme(new Random(1));
        var win = extreme.commit();
        require(win.outcome() == DrinkMatch.Outcome.FEMME_DEFEAT && win.femmeTotal() == 3023, "uncapped overflow");
        require(win.playerStrong(), "base 5 starts strong");
        require(DrinkMatch.qualifiesForRelease(100, DrinkMatch.Difficulty.NORMAL, win.outcome()), "release qualification");
        require(!DrinkMatch.qualifiesForRelease(99, DrinkMatch.Difficulty.NORMAL, win.outcome()), "99 does not qualify");
        require(!DrinkMatch.qualifiesForRelease(100, DrinkMatch.Difficulty.EASY, win.outcome()), "easy does not qualify");
        require(!DrinkMatch.qualifiesForRelease(100, DrinkMatch.Difficulty.NORMAL, draw.outcome()), "draw does not qualify");
    }

    private static void require(boolean condition, String claim) {
        if (!condition) throw new AssertionError(claim);
    }
}

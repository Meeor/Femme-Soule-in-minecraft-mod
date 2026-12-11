package kr.meeor.femme.client;

import com.mojang.blaze3d.platform.InputConstants;
import kr.meeor.femme.FemmeNet;
import kr.meeor.femme.server.MatchFixture;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.world.phys.Vec2;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static kr.meeor.femme.client.TavernPlaythrough.aim;
import static kr.meeor.femme.client.TavernPlaythrough.click;
import static kr.meeor.femme.client.TavernPlaythrough.phase;
import static kr.meeor.femme.client.TavernPlaythrough.sit;
import static kr.meeor.femme.client.TavernPlaythrough.verifyScores;

/** Exercises the wallet through native UI input and deliberately replays an already handled request. */
final class TavernWalletChecks {
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/test/wallet");
    private static final String WAIT = "WAIT_TURN_CONFIRM";
    static final int TABLE_CLICK_DELAY_TICKS = 6;
    private static final int HELD_CHECK_TICKS = 24;
    static final String CUP_MENU = "WAIT_CUP_ACTION";
    static final String LIGHT_PICK = "WAIT_LIGHT_PICK";
    static final String DRINK_PICK = "WAIT_PLAYER_PICK";

    private TavernWalletChecks() {}

    static void confirmTurn(ClientGameTestContext test) {
        confirmToCupMenu(test);
        chooseCupMode(test, true);
    }

    static void confirmToCupMenu(ClientGameTestContext test) {
        phase(test, WAIT);
        TurnPreview preview = TurnPreview.from(state(test));
        String action = preview.action("confirm");
        press(test, .48, action);
        phase(test, "TURN_SHUFFLE");
        long credited = Math.min(3_000, preview.coins() + 50);
        verifyCoins(state(test), credited);
        resend(test, action);
        phase(test, CUP_MENU);
        FemmeSnapshot shuffled = state(test);
        verifyCoins(shuffled, credited);
        if (shuffled.source().has("previewBases")) {
            throw new AssertionError("The shuffled hand still exposes positions: " + shuffled.source());
        }
    }

    static void chooseCupMode(ClientGameTestContext test, boolean drink) {
        phase(test, CUP_MENU);
        long balance = state(test).longNumber("coins", -1);
        pointAtButton(test, () -> FemmeClient.cupActionButtonCenter(drink));
        test.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
        phase(test, drink ? DRINK_PICK : LIGHT_PICK);
        test.waitFor(mc -> mc.gui.screen() == null && mc.mouseHandler.isMouseGrabbed(), 35);
        verifyCoins(state(test), balance);
    }

    static void pointAtButton(ClientGameTestContext test, Supplier<Vec2> button) {
        test.waitFor(mc -> !mc.mouseHandler.isMouseGrabbed() && button.get() != null, 45);
        Vec2 cursor = test.computeOnClient(mc -> {
            var window = mc.getWindow();
            Vec2 center = button.get();
            return new Vec2(center.x * window.getScreenWidth() / window.getGuiScaledWidth(),
                    center.y * window.getScreenHeight() / window.getGuiScaledHeight());
        });
        test.getInput().setCursorPos(cursor.x, cursor.y);
        test.waitTick();
    }

    static void exerciseRerolls(ClientGameTestContext test, TestSingleplayerContext world, long firstWallet) {
        verifyCoins(state(test), firstWallet);
        sit(test);
        click(test, test.computeOnClient(mc -> FemmeClient.snapshot().anchors().point(0, 1.30, .62)));
        phase(test, WAIT);
        TurnPreview preview = expectPreview(test, 1, 4, 0, firstWallet, true);

        send(test, "pick:" + preview.match() + ":" + preview.turn(), 1);
        test.waitTicks(35);
        assertUnchanged(test, preview, "Waiting and attempting to pick before confirming");
        captureBalance(test, preview.coins(), "wallet-01-free-and-coins");

        preview = rerollWhileHeld(test, preview, 3, 0, 0);
        preview = rerollWhileHeld(test, preview, 2, 0, 0);
        preview = rejectRapidRepress(test, preview);
        preview = rerollWhileHeld(test, preview, 0, 50, 0);
        aim(test, test.computeOnClient(mc -> FemmeClient.snapshot().anchors().point(-.48, 1.70, .12)));
        captureBalance(test, preview.coins(), "wallet-02-paid-reroll");

        for (long price : new long[] {50, 100, 200, 400}) {
            if (price > preview.coins()) break;
            String action = preview.action("reroll");
            if (price == 50) {
                preview = rerollWhileHeld(test, preview, 0, 100, price);
                resend(test, action);
                assertUnchanged(test, preview, "Replaying the first paid reroll");
            } else {
                press(test, -.48, action);
                preview = awaitReroll(test, preview, 0, price * 2, price);
                test.waitTicks(TABLE_CLICK_DELAY_TICKS);
            }
        }

        aim(test, test.computeOnClient(mc -> FemmeClient.snapshot().anchors().point(-.48, 1.70, .12)));
        test.waitFor(mc -> FemmeClient.hoveredSetupAction().isEmpty(), 45);
        captureBalance(test, preview.coins(), "wallet-03-insufficient-reroll");
        test.getInput().pressKey(options -> options.keyUse);
        resend(test, preview.action("reroll"));
        assertUnchanged(test, preview, "Attempting a reroll unaffordable by both the UI and direct request");

        confirmTurn(test);
        long afterConfirm = preview.coins() + 50;
        world.getServer().runOnServer(server -> MatchFixture.drinks(
                server.getPlayerList().getPlayers().getFirst(), 0, 0, 5, 2));
        click(test, test.computeOnClient(mc -> FemmeClient.snapshot().anchors().cup(1).add(0, .12, 0)));
        phase(test, "DRINK_ANIMATION");
        verifyCoins(state(test), afterConfirm);
        phase(test, "SCORE_LEFT");
        verifyCoins(state(test), afterConfirm);
        var scored = verifyScores(test, 0, 0, false);
        if (scored.number("playerBase", -1) != 5 || scored.number("playerDelta", -1) != 10
                || scored.number("lastMultiplier", -1) != 2 || !"EASY".equals(scored.text("difficulty", ""))) {
            throw new AssertionError("Expected an EASY 5-strength drink with a separate x2 score: " + scored.source());
        }
        verifyCoins(scored, afterConfirm + 5L * 40);
        phase(test, WAIT);
        var nextTurn = expectPreview(test, 1, 4, 0, afterConfirm + 5L * 40, true);
        if (!nextTurn.match().equals(preview.match()) || nextTurn.turn() != preview.turn() + 1) {
            throw new AssertionError("The next turn did not retain the match and reset its rerolls: " + nextTurn);
        }
        resend(test, preview.action("confirm"));
        assertUnchanged(test, nextTurn, "Replaying a confirm from the previous turn");
        captureBalance(test, nextTurn.coins(), "wallet-04-next-turn");
    }

    private static TurnPreview rerollWhileHeld(ClientGameTestContext test, TurnPreview before, int free, long nextPrice, long spent) {
        aimAtChoice(test, -.48, before.action("reroll"));
        test.getInput().holdMouse(InputConstants.MOUSE_BUTTON_RIGHT);
        try {
            var accepted = awaitReroll(test, before, free, nextPrice, spent);
            verifyHeldUnchanged(test, accepted, "Continuing to hold after the reroll acknowledgment");
            LOGGER.info("One held right-click advanced revision {}→{}, with {} coins spent and {} held ticks after acknowledgment",
                    before.revision(), accepted.revision(), spent, HELD_CHECK_TICKS);
            return accepted;
        } finally {
            releaseRightButton(test);
        }
    }

    private static TurnPreview rejectRapidRepress(ClientGameTestContext test, TurnPreview before) {
        aimAtChoice(test, -.48, before.action("reroll"));
        int pressedAt = test.computeOnClient(mc -> mc.player.tickCount);
        test.getInput().holdMouse(InputConstants.MOUSE_BUTTON_RIGHT);
        TurnPreview accepted;
        try {
            accepted = awaitReroll(test, before, 1, 0, 0);
        } finally {
            releaseRightButton(test);
        }

        test.waitFor(mc -> accepted.action("reroll").equals(FemmeClient.hoveredSetupAction()), 15);
        int elapsed = test.computeOnClient(mc -> mc.player.tickCount) - pressedAt;
        if (elapsed >= TABLE_CLICK_DELAY_TICKS) {
            throw new AssertionError("Rapid-press check missed the six-tick cooldown window: " + elapsed + " ticks");
        }
        test.getInput().holdMouse(InputConstants.MOUSE_BUTTON_RIGHT);
        try {
            verifyHeldUnchanged(test, accepted, "Repressing during cooldown and holding past its end");
            LOGGER.info("A fresh right-click after {} ticks was ignored while physically held past the six-tick cooldown", elapsed);
        } finally {
            releaseRightButton(test);
        }
        return accepted;
    }

    private static void verifyHeldUnchanged(ClientGameTestContext test, TurnPreview accepted, String description) {
        test.waitTicks(HELD_CHECK_TICKS);
        if (!test.computeOnClient(mc -> mc.mouseHandler.isRightPressed())) {
            throw new AssertionError("The native right mouse button was not held for the full test window");
        }
        assertUnchanged(test, accepted, description);
    }

    private static void releaseRightButton(ClientGameTestContext test) {
        test.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_RIGHT);
        test.waitTick();
        if (test.computeOnClient(mc -> mc.mouseHandler.isRightPressed())) {
            throw new AssertionError("The native right mouse button did not release between presses");
        }
    }

    private static TurnPreview awaitReroll(ClientGameTestContext test, TurnPreview before, int free, long price, long spent) {
        test.waitFor(mc -> FemmeClient.snapshot().number("previewRevision", -1) > before.revision(), 45);
        long remaining = before.coins() - spent;
        TurnPreview after = expectPreview(test, before.revision() + 1, free, price, remaining, remaining >= price);
        if (!after.match().equals(before.match()) || after.turn() != before.turn()) {
            throw new AssertionError("Reroll changed the turn or match: " + before + " -> " + after);
        }
        return after;
    }

    private static TurnPreview expectPreview(ClientGameTestContext test, int revision, int free, long price, long coins,
                                             boolean canReroll) {
        TurnPreview actual = TurnPreview.from(state(test));
        if (actual.revision() != revision || actual.free() != free || actual.price() != price
                || actual.coins() != coins || actual.canReroll() != canReroll) {
            throw new AssertionError("Expected revision " + revision + ", " + free + " free, price " + price
                    + ", wallet " + coins + ", afford=" + canReroll + "; got " + actual);
        }
        return actual;
    }

    private static void assertUnchanged(ClientGameTestContext test, TurnPreview before, String caseName) {
        TurnPreview actual = TurnPreview.from(state(test));
        if (!before.equals(actual)) {
            throw new AssertionError(caseName + " changed the preview: " + before + " -> " + actual);
        }
    }

    private static void press(ClientGameTestContext test, double x, String action) {
        aimAtChoice(test, x, action);
        test.getInput().pressKey(options -> options.keyUse);
        test.waitTick();
    }

    private static void aimAtChoice(ClientGameTestContext test, double x, String action) {
        aim(test, test.computeOnClient(mc -> FemmeClient.snapshot().anchors().point(x, 1.70, .12)));
        test.waitFor(mc -> action.equals(FemmeClient.hoveredSetupAction()), 45);
    }

    static void resend(ClientGameTestContext test, String action) {
        send(test, action, 0);
        test.waitTicks(5);
    }

    static void send(ClientGameTestContext test, String action, int value) {
        test.runOnClient(mc -> ClientPlayNetworking.send(new FemmeNet.Action(action, value)));
    }

    private static void captureBalance(ClientGameTestContext test, long coins, String name) {
        test.waitFor(mc -> FemmeClient.visibleCoinBalance() == coins, 45);
        test.takeScreenshot(name);
    }

    static void verifyCoins(FemmeSnapshot state, long expected) {
        if (state.longNumber("coins", -1) != expected) {
            throw new AssertionError("Expected " + expected + " coins: " + state.source());
        }
    }

    static FemmeSnapshot state(ClientGameTestContext test) {
        return test.computeOnClient(mc -> FemmeClient.snapshot());
    }

    private record TurnPreview(String match, int turn, int revision, int free, long price,
                               long coins, boolean canReroll, List<Integer> bases) {
        static TurnPreview from(FemmeSnapshot state) {
            var values = state.source().getAsJsonArray("previewBases");
            if (!WAIT.equals(state.phase()) || values == null || values.size() != 3 || !state.source().has("canReroll")) {
                throw new AssertionError("Expected the three-glass confirmation screen: " + state.source());
            }
            List<Integer> bases = values.asList().stream().map(value -> value.getAsInt()).toList();
            if (!Set.of(-3, 1, 5, 9).containsAll(bases)) {
                throw new AssertionError("The public glass values are out of range: " + bases);
            }
            return new TurnPreview(state.text("matchId", ""), state.number("turn", -1),
                    state.number("previewRevision", -1), state.number("freeRerolls", -1),
                    state.longNumber("rerollPrice", -1), state.longNumber("coins", -1), state.flag("canReroll"), bases);
        }

        String action(String verb) {
            return verb + ":" + match + ":" + turn + ":" + revision;
        }
    }
}

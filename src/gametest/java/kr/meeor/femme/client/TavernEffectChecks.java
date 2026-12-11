package kr.meeor.femme.client;

import com.mojang.blaze3d.platform.InputConstants;
import kr.meeor.femme.model.FemmeSceneRenderer;
import kr.meeor.femme.server.MatchFixture;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.narration.NarrationTrigger;
import net.minecraft.client.gui.narration.ScreenNarrationCollector;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static kr.meeor.femme.client.TavernPlaythrough.aim;
import static kr.meeor.femme.client.TavernPlaythrough.click;
import static kr.meeor.femme.client.TavernPlaythrough.phase;
import static kr.meeor.femme.client.TavernPlaythrough.verifyScores;
import static kr.meeor.femme.client.TavernWalletChecks.CUP_MENU;
import static kr.meeor.femme.client.TavernWalletChecks.DRINK_PICK;
import static kr.meeor.femme.client.TavernWalletChecks.LIGHT_PICK;
import static kr.meeor.femme.client.TavernWalletChecks.chooseCupMode;
import static kr.meeor.femme.client.TavernWalletChecks.confirmToCupMenu;
import static kr.meeor.femme.client.TavernWalletChecks.confirmTurn;
import static kr.meeor.femme.client.TavernWalletChecks.pointAtButton;
import static kr.meeor.femme.client.TavernWalletChecks.resend;
import static kr.meeor.femme.client.TavernWalletChecks.send;
import static kr.meeor.femme.client.TavernWalletChecks.state;
import static kr.meeor.femme.client.TavernWalletChecks.verifyCoins;

/** Walks through the first natural special turn using the real rendered menu and cup controls. */
final class TavernEffectChecks {
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/test/effect");
    private static final String EVENT_WAIT = "WAIT_EVENT_CONFIRM";

    private TavernEffectChecks() {}

    static boolean effectSmoke() {
        return "1".equals(System.getenv("FEMME_EFFECT_SMOKE"));
    }

    static void exercise(ClientGameTestContext test, TestSingleplayerContext world, TavernSoundProbe sounds) {
        for (int turn = 1; turn <= 2; turn++) {
            phase(test, "WAIT_TURN_CONFIRM");
            var normal = state(test);
            require(normal.number("turn", -1) == turn && normal.number("multiplier", 0) == 1
                    && !normal.flag("effectRerollAvailable"), "An ordinary turn exposed an effect: " + normal.source());
            test.waitFor(mc -> ("턴 " + normal.number("turn", -1)).equals(FemmeClient.visibleTurnBanner()), 20);
            if (turn == 1) {
                resend(test, token(normal, "reroll_effect"));
                var still = state(test);
                require(still.phase().equals(normal.phase()) && still.number("previewRevision", 0) == normal.number("previewRevision", -1),
                        "Ordinary turn accepted an effect action: " + still.source());
                verifyCoins(still, 500);
            }
            confirmTurn(test);
            TavernOutcomes.choose(test, world, turn - 1, turn - 1, 1, 1);
            if (turn == 2) EntryRecorder.installEvent();
            verifyCoins(verifyScores(test, turn - 1, turn - 1, false), 500L + 80L * turn);
        }

        phase(test, "EVENT_REVEAL");
        var reveal = state(test);
        checkEvent(reveal, 1, 660);
        require(reveal.number("phaseTicks", -1) == 24, "Event reveal should last 24 ticks: " + reveal.source());
        world.getServer().runOnServer(server -> MatchFixture.eventHand(server.getPlayerList().getPlayers().getFirst(), -3, -3, -3));
        test.waitFor(mc -> "EVENT_REVEAL".equals(FemmeClient.snapshot().phase()) && FemmeClient.snapshot().seconds() >= .64, 65);
        verifyBanner(test, reveal.number("multiplier", 0), true);
        verifyDialogue(test, reveal);
        verifyCupsHidden(test);
        test.takeScreenshot("effect-01-reveal");

        phase(test, EVENT_WAIT);
        var before = state(test);
        checkEvent(before, 1, 660);
        require(before.longNumber("age", -1) - reveal.longNumber("age", -1) == 24 && before.flag("canRerollEffect"),
                "The natural event did not expose an affordable effect after the zoom: " + before.source());
        require(before.text("eventDialogue", "").equals(reveal.text("eventDialogue", "")), "Dialogue changed as the choice opened");
        verifyDialogue(test, before);
        verifyEventButtonNarration(test);
        send(test, token(before, "confirm"), 0);
        resend(test, token(before, "reroll"));
        verifyNoChange(before, state(test));
        verifyCupsHidden(test);
        test.takeScreenshot("effect-02-choice");

        String reroll = token(before, "reroll_effect");
        var eventView = camera(test);
        hoverButton(test, false);
        test.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
        test.waitTicks(3);
        verifyNoChange(before, state(test));
        verifyFixedCamera(test, eventView);
        test.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
        test.waitFor(mc -> FemmeClient.snapshot().number("previewRevision", -1) == 2, 45);
        var purchased = state(test);
        checkEvent(purchased, 2, 310);
        require(purchased.longNumber("coinChange", 0) == -350 && !purchased.flag("canRerollEffect"),
                "One paid effect should make another unaffordable: " + purchased.source());
        require(purchased.text("eventDialogue", "").equals(before.text("eventDialogue", "")), "Reroll changed the spoken line");
        verifyDialogue(test, purchased);
        verifyFixedCamera(test, eventView);
        resend(test, reroll);
        verifyNoChange(purchased, state(test));
        hoverButton(test, false);
        test.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
        resend(test, token(purchased, "reroll_effect"));
        verifyNoChange(purchased, state(test));
        verifyBanner(test, purchased.number("multiplier", 0), true);
        test.takeScreenshot("effect-03-insufficient");

        String accept = token(purchased, "accept_effect");
        hoverButton(test, true);
        verifyFixedCamera(test, eventView);
        test.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
        phase(test, "TURN_SETUP");
        verifyCoins(state(test), 310);
        resend(test, accept);
        phase(test, "TURN_PREVIEW");
        var preview = state(test);
        int multiplier = purchased.number("multiplier", 0);
        var visible = preview.source().getAsJsonArray("previewBases");
        require(visible != null && visible.size() == 3 && visible.asList().stream().allMatch(cup -> cup.getAsInt() == -3),
                "The three seeded glass strengths did not appear intact after accepting the effect: " + visible);
        require(!preview.source().has("eventDialogue"), "The event's spoken line leaked into the glasses stage");
        String effectiveCup = Integer.toString(-3 * multiplier);
        verifyCupLabels(test, "TURN_PREVIEW", effectiveCup);
        phase(test, "WAIT_TURN_CONFIRM");
        var glasses = state(test);
        require(glasses.number("multiplier", 0) == multiplier && glasses.number("freeRerolls", -1) == 4
                && glasses.longNumber("rerollPrice", -1) == 0 && !glasses.flag("canRerollEffect"),
                "Accepting the effect changed the paid roll or the four free glass rolls: " + glasses.source());
        resend(test, token(glasses, "reroll_effect"));
        verifyCoins(state(test), 310);
        verifyBanner(test, multiplier, false);
        verifyCupLabels(test, "WAIT_TURN_CONFIRM", effectiveCup);
        test.takeScreenshot("effect-04-glass-preview");

        confirmToCupMenu(test);
        verifyCupLabels(test, CUP_MENU, "?");
        exerciseLight(test, effectiveCup);
        phase(test, "DRINK_ANIMATION");
        var scored = verifyScores(test, 2, 2, "effect-05-negative-femme", "effect-06-negative-player");
        require(scored.number("playerBase", 0) == -3 && scored.number("femmeBase", 0) == -3
                && scored.number("lastMultiplier", 0) == multiplier
                && scored.number("playerNominalDelta", 0) == -3 * multiplier
                && scored.number("femmeNominalDelta", 0) == -3 * multiplier
                && scored.number("playerDelta", 0) == -2 && scored.number("femmeDelta", 0) == -2
                && scored.number("playerDrunk", -1) == 0 && scored.number("femmeDrunk", -1) == 0,
                "The event must multiply both drinks, clamp them at zero, and animate only the actual two-point drop: " + scored.source());
        verifyCoins(scored, 60);
        require(!scored.source().has("litStrengths"), "The cup scouting data persisted after drinking");
        sounds.verifyBoards(scored);
        phase(test, "WAIT_TURN_CONFIRM");
        var next = state(test);
        require(next.number("turn", -1) == 4 && next.number("multiplier", 0) == 1 && !next.flag("effectRerollAvailable"),
                "The third-turn effect leaked into the fourth turn: " + next.source());
        confirmToCupMenu(test);
        checkLights(state(test), 0, 0, 100, 110, true);
        verifyCupLabels(test, CUP_MENU, "?");
        chooseCupMode(test, true);
        LOGGER.info("Natural event: x{}→x{}, 350 coins charged, 100+200 to light two glasses, no glass values until accept; "
                        + "signed −{} showed a two-point drop per board and no drink coins",
                before.number("multiplier", 0), multiplier, 3 * multiplier);
    }

    private static void exerciseLight(ClientGameTestContext test, String effectiveCup) {
        var unused = state(test);
        checkLights(unused, 0, 0, 100, 360, true);
        test.waitFor(mc -> FemmeClient.canChooseCupLight(), 35);
        test.takeScreenshot("effect-04-menu");
        var menuView = camera(test);
        pointAtButton(test, () -> FemmeClient.cupActionButtonCenter(true));
        test.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
        test.waitTicks(4);
        verifyFixedCamera(test, menuView);
        require(CUP_MENU.equals(state(test).phase()), "A right-click on the GUI entered a world mode");
        aim(test, unused.anchors().cup(0).add(0, .12, 0));
        send(test, cupToken(unused, "pick"), 0);
        send(test, lightToken(unused), 0);
        test.waitTicks(5);
        require(CUP_MENU.equals(state(test).phase()), "A pick or light packet bypassed the required menu");
        checkLights(state(test), 0, 0, 100, 360, true);

        chooseCupMode(test, false);
        var cancelled = state(test);
        checkLights(cancelled, 0, 0, 100, 360, true);
        test.getInput().pressKey(InputConstants.KEY_ESCAPE);
        phase(test, CUP_MENU);
        checkLights(state(test), 0, 0, 100, 360, true);
        chooseCupMode(test, false);
        var aiming = state(test);
        aim(test, aiming.anchors().cup(0).add(0, .12, 0));
        send(test, cupToken(aiming, "pick"), 0);
        test.waitTicks(5);
        require(LIGHT_PICK.equals(state(test).phase()), "A drink request during the light tool selected a glass");
        checkLights(state(test), 0, 0, 100, 360, true);

        var first = buyLight(test, 0);
        checkLights(first, 1, 1, 200, 260, true);
        test.waitFor(mc -> effectiveCup.equals(FemmeClient.visibleCupLabel(0))
                && "?".equals(FemmeClient.visibleCupLabel(1)) && "?".equals(FemmeClient.visibleCupLabel(2)), 25);
        test.waitTicks(5);
        test.takeScreenshot("effect-04a-first-cup-light");

        chooseCupMode(test, false);
        var repeat = state(test);
        send(test, lightToken(aiming), 0);
        click(test, repeat.anchors().cup(0).add(0, .12, 0));
        checkLights(state(test), 1, 1, 200, 260, true);
        require(LIGHT_PICK.equals(state(test).phase()), "A duplicate light returned to the menu or drank the glass");

        aim(test, repeat.anchors().actor().add(0, 1.65, 0));
        send(test, lightToken(repeat), 1);
        test.waitTicks(5);
        checkLights(state(test), 1, 1, 200, 260, true);
        var two = buyLight(test, 1);
        checkLights(two, 2, 3, 300, 60, false);
        test.waitFor(mc -> effectiveCup.equals(FemmeClient.visibleCupLabel(0)) && effectiveCup.equals(FemmeClient.visibleCupLabel(1))
                && "?".equals(FemmeClient.visibleCupLabel(2)), 25);
        test.takeScreenshot("effect-04b-two-cup-lights");

        rejectLightMenuChoice(test, two);
        checkLights(state(test), 2, 3, 300, 60, false);
        chooseCupMode(test, true);
        var drinking = state(test);
        aim(test, unused.anchors().cup(2).add(0, .12, 0));
        send(test, lightToken(drinking), 2);
        test.waitTicks(5);
        require(DRINK_PICK.equals(state(test).phase()) && state(test).number("litCount", -1) == 2,
                "A light request during ordinary drink selection changed the deck");
        verifyCoins(state(test), 60);
        click(test, unused.anchors().cup(1).add(0, .12, 0));
        phase(test, "FEMME_PICK");
        require(state(test).number("playerSlot", -1) == 1 && state(test).number("litCups", -1) == 3,
                "A paid cup was not selectable or lost its known label: " + state(test).source());
        test.waitFor(mc -> effectiveCup.equals(FemmeClient.visibleCupLabel(1)), 18);
        test.takeScreenshot("effect-04c-chosen-lit-cup");
    }

    static void exerciseAllLights(ClientGameTestContext test) {
        var unused = state(test);
        long openingBalance = unused.longNumber("coins", -1);
        require(openingBalance >= 600, "Prior drinks must fund all three lights: " + unused.source());
        checkLights(unused, 0, 0, 100, openingBalance, true);
        chooseCupMode(test, false);
        var first = buyLight(test, 2);
        checkLights(first, 1, 4, 200, openingBalance - 100, true);
        chooseCupMode(test, false);
        var second = buyLight(test, 0);
        checkLights(second, 2, 5, 300, openingBalance - 300, true);
        chooseCupMode(test, false);
        var third = buyLight(test, 1);
        checkLights(third, 3, 7, 0, openingBalance - 600, false);
        verifyCupLabels(test, CUP_MENU, "27");
        test.waitTicks(5);
        test.takeScreenshot("outcomes-06a-all-three-cup-lights");
        rejectLightMenuChoice(test, third);
        checkLights(state(test), 3, 7, 0, openingBalance - 600, false);
        chooseCupMode(test, true);
        LOGGER.info("Lit slots 2→0→1, spent 100+200+300, and retained all three signed strengths with no fourth charge");
    }

    private static void rejectLightMenuChoice(ClientGameTestContext test, FemmeSnapshot before) {
        pointAtButton(test, () -> FemmeClient.cupActionButtonCenter(false));
        require(!test.computeOnClient(mc -> FemmeClient.canChooseCupLight()), "The disabled light option still accepted input");
        test.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
        send(test, cupToken(before, "cup_mode"), 1);
        test.waitTicks(5);
        var after = state(test);
        require(CUP_MENU.equals(after.phase()) && after.number("cupModeRevision", -1) == before.number("cupModeRevision", 0),
                "A disabled light option accepted the GUI click or the raw mode packet: " + after.source());
    }

    private static FemmeSnapshot buyLight(ClientGameTestContext test, int slot) {
        var before = state(test);
        click(test, before.anchors().cup(slot).add(0, .12, 0));
        int expectedCount = before.number("litCount", -1) + 1;
        test.waitFor(mc -> CUP_MENU.equals(FemmeClient.snapshot().phase()) && FemmeClient.snapshot().number("litCount", -1) == expectedCount, 35);
        require(state(test).number("cupModeRevision", -1) == before.number("cupModeRevision", 0) + 1,
                "A successful light did not invalidate the old aiming token");
        test.waitTicks(TavernWalletChecks.TABLE_CLICK_DELAY_TICKS);
        return state(test);
    }

    private static void checkLights(FemmeSnapshot state, int count, int mask, int price, long coins, boolean allowed) {
        require((CUP_MENU.equals(state.phase()) || LIGHT_PICK.equals(state.phase())) && state.number("litCount", -1) == count
                && state.number("litCups", -1) == mask && state.number("lightPrice", -1) == price
                && state.flag("canLight") == allowed, "Unexpected selection scouting state: " + state.source());
        var strengths = state.source().getAsJsonArray("litStrengths");
        require(strengths != null && strengths.size() == 3, "Expected one optional strength per slot: " + state.source());
        for (int slot = 0; slot < 3; slot++) {
            require(strengths.get(slot).isJsonNull() == ((mask & (1 << slot)) == 0),
                    "An unlit glass leaked its strength or a lit slot lost it: " + strengths);
        }
        verifyCoins(state, coins);
    }

    private static String lightToken(FemmeSnapshot state) {
        return "light:" + state.text("matchId", "") + ":" + state.number("turn", -1) + ":" + state.number("litCount", -1)
                + ":" + state.number("cupModeRevision", -1);
    }

    private static String cupToken(FemmeSnapshot state, String verb) {
        return verb + ":" + state.text("matchId", "") + ":" + state.number("turn", -1) + ":" + state.number("cupModeRevision", -1);
    }

    private static void checkEvent(FemmeSnapshot state, int revision, long coins) {
        int multiplier = state.number("multiplier", 0);
        require(state.number("turn", -1) == 3 && (multiplier == 2 || multiplier == 3)
                && state.flag("effectRerollAvailable") && state.longNumber("effectRerollPrice", -1) == 350
                && state.number("previewRevision", 0) == revision && !state.text("eventDialogue", "").isBlank()
                && !state.source().has("previewBases")
                && !state.source().has("freeRerolls"), "Unexpected third-turn event details: " + state.source());
        verifyCoins(state, coins);
    }

    private static void verifyNoChange(FemmeSnapshot expected, FemmeSnapshot actual) {
        require(actual.phase().equals(expected.phase()) && actual.number("multiplier", 0) == expected.number("multiplier", -1)
                && actual.number("previewRevision", 0) == expected.number("previewRevision", -1)
                && actual.text("eventDialogue", "").equals(expected.text("eventDialogue", ""))
                && actual.text("coinEventId", "").equals(expected.text("coinEventId", "")),
                "A stale or disallowed event action changed the live turn: " + actual.source());
        verifyCoins(actual, expected.longNumber("coins", -1));
    }

    private static void verifyCupsHidden(ClientGameTestContext test) {
        require(test.computeOnClient(mc -> FemmeSceneRenderer.cupVisual(0) == null
                && FemmeSceneRenderer.cupVisual(1) == null && FemmeSceneRenderer.cupVisual(2) == null),
                "The event displayed cup models before the decision");
    }

    private static void verifyBanner(ClientGameTestContext test, int multiplier, boolean event) {
        String name = multiplier == 2 ? "더블" : "트리플";
        String label = event ? "이번 턴 " + name + " ×" + multiplier : "턴 3 · " + name;
        test.waitFor(mc -> label.equals(FemmeClient.visibleTurnBanner()), 20);
    }

    private static void verifyDialogue(ClientGameTestContext test, FemmeSnapshot state) {
        String dialogue = state.text("eventDialogue", "");
        test.waitFor(mc -> dialogue.equals(FemmeClient.visibleEventDialogue()), 20);
    }

    private static void verifyEventButtonNarration(ClientGameTestContext test) {
        test.runOnClient(mc -> {
            if (!(mc.gui.screen() instanceof TableChoiceScreen screen) || screen.menu() != TableChoiceScreen.Menu.EVENT) {
                throw new AssertionError("The event choice screen is missing");
            }
            var buttons = screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
            require(buttons.size() == 2, "Expected the event reroll and confirm buttons");
            String reroll = narration(buttons.getFirst());
            String confirm = narration(buttons.getLast());
            require(reroll.contains("다시 굴리기") && reroll.contains("350코인"), "Missing event reroll price: " + reroll);
            require(confirm.contains("결정") && !confirm.contains("무료"), "Unexpected event confirm narration: " + confirm);
        });
    }

    private static String narration(Button button) {
        var narration = new ScreenNarrationCollector();
        narration.update(button::updateNarration, NarrationTrigger.KEYBOARD);
        return narration.collectNarrationText(true);
    }

    private static void verifyCupLabels(ClientGameTestContext test, String phase, String expected) {
        test.waitFor(mc -> phase.equals(FemmeClient.snapshot().phase()) && expected.equals(FemmeClient.visibleCupLabel(0))
                && expected.equals(FemmeClient.visibleCupLabel(1)) && expected.equals(FemmeClient.visibleCupLabel(2)), 25);
    }

    private static void hoverButton(ClientGameTestContext test, boolean decide) {
        pointAtButton(test, () -> FemmeClient.eventButtonCenter(decide));
    }

    private static View camera(ClientGameTestContext test) {
        return test.computeOnClient(mc -> {
            var view = mc.gameRenderer.mainCamera();
            return new View(view.position(), Vec3.directionFromRotation(view.xRot(), view.yRot()));
        });
    }

    private static void verifyFixedCamera(ClientGameTestContext test, View before) {
        var after = camera(test);
        require(after.position().distanceTo(before.position()) < .01 && before.forward().dot(after.forward()) > .9999,
                "Moving or clicking the event cursor shifted the portrait: " + before + " -> " + after);
    }

    private record View(Vec3 position, Vec3 forward) {}

    private static String token(FemmeSnapshot state, String verb) {
        return verb + ":" + state.text("matchId", "") + ":" + state.number("turn", -1) + ":" + state.number("previewRevision", -1);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

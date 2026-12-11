package kr.meeor.femme.client;

import kr.meeor.femme.FemmeMod;
import kr.meeor.femme.TavernPath;
import kr.meeor.femme.model.FemmeSceneRenderer;
import kr.meeor.femme.server.FemmeServer;
import kr.meeor.femme.server.MatchFixture;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static kr.meeor.femme.client.TavernPlaythrough.cameraAngle;
import static kr.meeor.femme.client.TavernPlaythrough.click;
import static kr.meeor.femme.client.TavernPlaythrough.phase;
import static kr.meeor.femme.client.TavernPlaythrough.sit;
import static kr.meeor.femme.client.TavernPlaythrough.verifyScores;

/** Real singleplayer outcomes, with server-side fixture values only for deterministic drinks. */
public final class TavernOutcomes implements FabricClientGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/test");

    @Override
    public void runTest(ClientGameTestContext test) {
        if (TavernPlaythrough.entrySmoke() || TavernPlaythrough.walletSmoke()
                || TavernMotionChecks.motionSmoke() && !TavernEffectChecks.effectSmoke()) return;
        try (var entrance = new TavernEntranceChecks(); var sounds = new TavernSoundProbe(test); var world = test.worldBuilder().create()) {
            world.getConnection().waitForChunksRender();
            var originalDimension = test.computeOnClient(mc -> mc.level.dimension());
            Vec3 origin = test.computeOnClient(mc -> mc.player.position());
            world.getServer().runOnServer(server -> {
                var player = server.getPlayerList().getPlayers().getFirst();
                player.setGameMode(GameType.SURVIVAL);
                TavernPassChecks.stock(player, FemmeMod.HELL_PASS, InteractionHand.OFF_HAND);
            });
            test.waitFor(mc -> mc.player.getOffhandItem().is(FemmeMod.HELL_PASS));
            cancelBeforeTeleport(test, world);
            test.getInput().pressKey(options -> options.keyUse);
            phase(test, "CORRIDOR_TRANSITION");
            TavernPassChecks.verify(test, world, FemmeMod.HELL_PASS, InteractionHand.OFF_HAND, true,
                    "Survival offhand entry before teleport");
            phase(test, "CORRIDOR_TRAVEL");
            world.getServer().runOnServer(server -> entrance.verifyPassOnArrival(1, InteractionHand.OFF_HAND));
            TavernPassChecks.awaitSpent(test, world, FemmeMod.HELL_PASS, InteractionHand.OFF_HAND, "Survival offhand arrival");
            sit(test);
            configureQualifyingMatch(test);
            startMatch(test);
            TavernEffectChecks.exercise(test, world, sounds);
            if (TavernEffectChecks.effectSmoke()) return;

            String firstMatch = state(test).text("matchId", "");
            String confinement = state(test).text("confinementId", "");
            exerciseWeakDraw(test, world, sounds, firstMatch);

            exerciseFemmeDefeat(test, world, sounds, 1);
            EntryRecorder.installExit();
            GuideSamples samples = new GuideSamples();
            LevelRenderEvents.COLLECT_SUBMITS.register(context -> samples.capture(context.levelState().cameraRenderState.pos));
            approachExit(test, world);
            exerciseBlockedDoorReturn(test, samples);
            sounds.verifyCue("DOOR_BLOCK", "minecraft:entity.ender_pearl.throw", .13);
            sounds.verifyCue("DOOR_BLOCK", "minecraft:entity.enderman.teleport", .56);
            sounds.verifyCue("HAND_GUIDE_BACK", "minecraft:entity.ender_pearl.throw", 4.19);
            sounds.verifyCue("HAND_GUIDE_BACK", "minecraft:entity.enderman.teleport", 4.59);
            require(state(test).text("confinementId", "").equals(confinement), "Door block changed confinement identity");

            for (int wins = 2; wins <= 3; wins++) {
                rematch(test, wins == 3);
                exerciseFemmeDefeat(test, world, sounds, wins);
            }
            require(state(test).flag("canRelease") && state(test).number("releaseWins", -1) == 3,
                    "Exactly three qualifying victories should unlock the exit");
            test.waitTicks(8);
            require(state(test).phase().equals("BAR_FREE_ROAM"), "Third victory triggered automatic release");
            test.takeScreenshot("outcomes-07-qualified-roam");

            verifyDoorNeedsNoPass(test, world);
            approachExit(test, world);
            phase(test, "RELEASE_CINEMATIC");
            require(state(test).text("releaseMethod", "").equals("door"), "Expected the door release path");
            test.waitFor(mc -> FemmeClient.snapshot().seconds() >= 0.92, 110);
            test.takeScreenshot("outcomes-08-door-farewell");
            phase(test, "IDLE");
            require(test.computeOnClient(mc -> mc.level.dimension().equals(originalDimension) && mc.player.isAlive()),
                    "Door farewell did not return alive to the original dimension");
            require(test.computeOnClient(mc -> mc.player.position().distanceTo(origin) < 6.0),
                    "Door farewell did not return near the original position");
            verifyDoorNeedsNoPass(test, world);
            test.takeScreenshot("outcomes-09-returned");
            LOGGER.info("TavernOutcomes passed: weak base 1, draw reset to turn 1, blocked exit at 1/3, "
                    + "three qualifying Femme defeats, and door farewell returned to the original dimension");
        }
    }

    private static void cancelBeforeTeleport(ClientGameTestContext test, TestSingleplayerContext world) {
        var originalDimension = test.computeOnClient(mc -> mc.level.dimension());
        test.getInput().pressKey(options -> options.keyUse);
        phase(test, "FEMME_SUMMON");
        TavernPassChecks.verify(test, world, FemmeMod.HELL_PASS, InteractionHand.OFF_HAND, true, "early offhand use");
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            require(player.level().dimension().equals(originalDimension) && FemmeServer.confined(player),
                    "Cancel did not target an active entry before relocation");
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                    "femme cancel " + player.getGameProfile().name());
            require(!FemmeServer.confined(player), "Native administration command did not cancel the entry");
        });
        phase(test, "IDLE");
        require(test.computeOnClient(mc -> mc.level.dimension().equals(originalDimension)), "Cancel before teleport moved the player");
        TavernPassChecks.verify(test, world, FemmeMod.HELL_PASS, InteractionHand.OFF_HAND, true, "canceled entry, before reuse");
        test.waitTicks(5);
        LOGGER.info("Native cancel before teleport preserved the offhand Hell Pass and its reserve");
    }

    private static void verifyDoorNeedsNoPass(ClientGameTestContext test, TestSingleplayerContext world) {
        test.runOnClient(mc -> TavernPassChecks.verifyDoorNeedsNoRebirthPass(mc.player));
        world.getServer().runOnServer(server -> TavernPassChecks.verifyDoorNeedsNoRebirthPass(
                server.getPlayerList().getPlayers().getFirst()));
    }

    private static void configureQualifyingMatch(ClientGameTestContext test) {
        int initialMaximum = state(test).number("playerMax", 45);
        click(test, test.computeOnClient(mc -> FemmeClient.snapshot().anchors().point(-0.81, 1.51, 0.05)));
        test.waitFor(mc -> FemmeClient.snapshot().number("playerMax", 0) == initialMaximum + 100, 60);
        test.waitTicks(TavernWalletChecks.TABLE_CLICK_DELAY_TICKS);
        click(test, test.computeOnClient(mc -> FemmeClient.snapshot().anchors().point(1.34, 1.72, 0.05)));
        test.waitFor(mc -> FemmeClient.snapshot().text("difficulty", "").equals("NORMAL"), 60);
        test.waitTicks(TavernWalletChecks.TABLE_CLICK_DELAY_TICKS);
    }

    private static void startMatch(ClientGameTestContext test) {
        click(test, test.computeOnClient(mc -> FemmeClient.snapshot().anchors().point(0, 1.30, 0.62)));
    }

    private static void rematch(ClientGameTestContext test, boolean inspectAll) {
        String previous = state(test).text("matchId", "");
        sit(test);
        require(state(test).text("difficulty", "").equals("NORMAL") && state(test).number("playerMax", 0) >= 100,
                "Rematch settings did not preserve the qualifying range");
        startMatch(test);
        if (inspectAll) TavernWalletChecks.confirmToCupMenu(test);
        else TavernWalletChecks.confirmTurn(test);
        require(!state(test).text("matchId", "").equals(previous), "Rematch reused the previous match identity");
    }

    private static void exerciseWeakDraw(ClientGameTestContext test, TestSingleplayerContext world, TavernSoundProbe sounds, String match) {
        int max = state(test).number("playerMax", 0);
        int femmeMax = state(test).number("femmeMax", 0);
        chooseWeak(test, world, max - 1, femmeMax - 1);
        require(state(test).text("femmeDrinkClip", "").equals("drink_sequence"), "Base 1 did not select the weak actor motion");
        test.waitFor(mc -> FemmeClient.snapshot().seconds() >= 1.67, 115);
        require(!test.computeOnClient(mc -> FemmeSceneRenderer.actorPinkActive()), "Weak actor motion tinted pink");
        test.waitFor(mc -> !FemmeClient.snapshot().text("eventId", "").isEmpty(), 115);
        require(!state(test).source().has("playerBase") && !state(test).source().has("femmeBase")
                && !state(test).flag("playerStrong") && !state(test).flag("femmeStrong"), "Weak drink presentation leaked a base or misclassified it");
        LOGGER.info("Weak draw measurements: player max {}, Femme max {}, both glass strengths 1", max, femmeMax);
        test.takeScreenshot("outcomes-01-weak-drink");
        var scored = verifyScores(test, max - 1, femmeMax - 1, false);
        require(scored.number("playerBase", 0) == 1 && scored.number("femmeBase", 0) == 1,
                "The weak response did not score both 1-strength glasses");
        phase(test, "DRAW");
        sounds.verifyBoards(scored);
        require(state(test).text("result", "").equals("DRAW") && state(test).number("wins", 0) == 0
                && state(test).number("losses", 0) == 0, "Draw was counted as a victory or loss");
        test.waitFor(mc -> FemmeClient.snapshot().seconds() >= 0.65, 100);
        test.takeScreenshot("outcomes-02-draw");
        phase(test, "WAIT_TURN_CONFIRM");
        var restarted = state(test);
        require(!restarted.text("matchId", "").equals(match) && restarted.number("turn", -1) == 1
                && restarted.number("playerDrunk", -1) == 0 && restarted.number("femmeDrunk", -1) == 0
                && restarted.number("multiplier", -1) == 1 && restarted.number("playerMax", 0) == max
                && restarted.number("femmeMax", 0) == femmeMax, "Draw reset returned an invalid fresh match");
        TavernWalletChecks.verifyCoins(restarted, scored.longNumber("coins", -1));
        require(restarted.number("freeRerolls", -1) == 4 && restarted.longNumber("rerollPrice", -1) == 0,
                "Draw restart did not replenish the four free rerolls");
        TavernWalletChecks.confirmTurn(test);
        require(test.computeOnClient(mc -> mc.player.isAlive() && !(mc.gui.screen() instanceof DeathScreen)), "Draw killed the player");
    }

    private static void exerciseFemmeDefeat(ClientGameTestContext test, TestSingleplayerContext world, TavernSoundProbe sounds, int wins) {
        FemmeSnapshot highScores = null;
        int femmeMax = state(test).number("femmeMax", 0);
        if (wins == 3) {
            EntryRecorder.installHighScore();
            prepareDrinks(world, 0, femmeMax - 27, 9, 3);
            TavernEffectChecks.exerciseAllLights(test);
            chooseMiddle(test);
            highScores = verifyScores(test, 0, femmeMax - 27, false);
            require(highScores.number("femmeDelta", 0) == 27 && highScores.number("playerDelta", 0) == 27,
                    "Maximum legal score audio fixture did not produce +27 on both sides");
        } else {
            int value = wins == 1 ? 5 : 9;
            choose(test, world, 0, femmeMax - value, value, 1);
        }
        phase(test, "FEMME_DEFEAT");
        if (highScores != null) sounds.verifyBoards(highScores);
        require(state(test).text("result", "").equals("FEMME_DEFEAT")
                && state(test).number("wins", -1) == wins && state(test).number("releaseWins", -1) == wins
                && state(test).number("losses", -1) == 0, "Femme defeat did not count exactly one qualifying victory");
        if (wins == 1) {
            test.waitFor(mc -> FemmeClient.snapshot().seconds() >= 0.92, 100);
            test.takeScreenshot("outcomes-03-femme-defeat");
            test.waitFor(mc -> FemmeClient.snapshot().seconds() >= 2.62, 100);
            test.takeScreenshot("outcomes-04-femme-fallen");
        }
        phase(test, "BAR_FREE_ROAM");
        if (wins == 1) {
            sounds.verifyCue("FEMME_DEFEAT", "minecraft:entity.player.burp", 25 / 30.0);
            sounds.verifyCue("FEMME_DEFEAT", "minecraft:block.wood.step", 1.70 + 10 / 30.0);
            sounds.verifyCue("FEMME_DEFEAT", "minecraft:block.wool.fall", 1.70 + 24 / 30.0);
        }
        require(test.computeOnClient(mc -> mc.player.isAlive() && !(mc.gui.screen() instanceof DeathScreen)), "Femme defeat killed the player");
        test.waitTicks(40);
    }

    private static void chooseWeak(ClientGameTestContext test, TestSingleplayerContext world, int playerTotal, int femmeTotal) {
        choose(test, world, playerTotal, femmeTotal, 1, 1);
    }

    static void choose(ClientGameTestContext test, TestSingleplayerContext world, int playerTotal, int femmeTotal,
                       int value, int multiplier) {
        prepareDrinks(world, playerTotal, femmeTotal, value, multiplier);
        chooseMiddle(test);
    }

    private static void prepareDrinks(TestSingleplayerContext world, int playerTotal, int femmeTotal, int value, int multiplier) {
        world.getServer().runOnServer(server -> MatchFixture.drinks(
                server.getPlayerList().getPlayers().getFirst(), playerTotal, femmeTotal, value, multiplier));
    }

    private static void chooseMiddle(ClientGameTestContext test) {
        click(test, test.computeOnClient(mc -> FemmeClient.snapshot().anchors().cup(1).add(0, .12, 0)));
        phase(test, "DRINK_ANIMATION");
    }

    private static void exerciseBlockedDoorReturn(ClientGameTestContext test, GuideSamples samples) {
        phase(test, "DOOR_BLOCK");
        require(!state(test).flag("canRelease") && state(test).flag("locked"), "An ineligible player must be blocked");
        var anchors = state(test).anchors();
        test.waitFor(mc -> inPhase("DOOR_BLOCK") && FemmeClient.snapshot().seconds() >= 1.65
                && FemmeClient.doorGlitch() <= 0.01 && actorNear(anchors.exit(), 1.7), 100);
        test.runOnClient(mc -> samples.verifyDoorWarp());
        test.takeScreenshot("outcomes-05-door-block");

        phase(test, "HAND_GUIDE_BACK");
        var guide = state(test).source();
        Vec3 start = new Vec3(guide.get("pathX").getAsDouble(), guide.get("pathY").getAsDouble(), guide.get("pathZ").getAsDouble());
        Vec3 expectedStop = anchors.point(0, 0, 3.55);
        Vec3 routeEnd = TavernPath.back(start, anchors.table(), 1);
        require(TavernPath.back(start, anchors.table(), 0).distanceTo(start) < 1e-6
                && routeEnd.distanceTo(expectedStop) < 1e-6
                && TavernPath.back(start, anchors.table(), 69 / 70.0).distanceTo(routeEnd) < 0.02,
                "The shared return route did not ease from the actual doorway to the public aisle");
        test.waitFor(mc -> inPhase("HAND_GUIDE_BACK") && FemmeClient.snapshot().seconds() >= 1.35 && samples.count > 0, 100);
        String spacing = test.computeOnClient(mc -> samples.verify());
        test.takeScreenshot("outcomes-06-return-guide");

        test.waitFor(mc -> inPhase("HAND_GUIDE_BACK") && FemmeClient.snapshot().seconds() >= 3.61, 135);
        Vec3 stop = test.computeOnClient(mc -> mc.player.position());
        require(stop.distanceTo(expectedStop) <= 0.08, "The guided player missed the public aisle stop: " + stop);
        phase(test, "BAR_FREE_ROAM");
        test.waitFor(mc -> inPhase("BAR_FREE_ROAM") && actorNear(anchors.actor(), 1.0), 50);
        require(test.computeOnClient(mc -> mc.player.position().distanceTo(stop) <= 0.08), "Player drifted during return warp");
        test.waitFor(mc -> samples.returnGazeFrames >= 2, 50);
        test.runOnClient(mc -> samples.verifyReturnGaze());
        test.takeScreenshot("outcomes-06d-actor-home");
        test.runOnClient(mc -> samples.reportReturnWarp());
        LOGGER.info("Door return measurements: root gaps {} blocks, aisle stop {}, actor restored behind the counter", spacing, stop);
    }

    private static boolean inPhase(String phase) {
        return FemmeClient.snapshot().phase().equals(phase);
    }

    private static boolean actorNear(Vec3 expected, double tolerance) {
        Vec3 position = FemmeSceneRenderer.actorRootAnchor();
        return position != null && position.subtract(expected).horizontalDistance() <= tolerance;
    }

    private static final class GuideSamples {
        private int count;
        private double min = Double.POSITIVE_INFINITY;
        private double max;
        private GlitchFrame doorOut;
        private GlitchFrame doorHidden;
        private GlitchFrame doorIn;
        private GlitchFrame returnHidden;
        private GlitchFrame returnIn;
        private boolean returnObserved;
        private int returnGazeFrames;
        private double firstReturnGaze;
        private double maxReturnGaze;
        private int heldReturnFrames;
        private int missingReturnHands;
        private double maxReturnPalmGap;

        void capture(Vec3 playerView) {
            FemmeSnapshot state = FemmeClient.snapshot();
            if (state.anchors() == null) return;
            double time = state.seconds();
            double amount = FemmeClient.doorGlitch();
            boolean partial = amount >= 0.43 && amount <= 0.82;
            if ("DOOR_BLOCK".equals(state.phase())) {
                if (doorOut == null && time < 0.30 && partial && actorNear(state.anchors().actor(), 1.0)) {
                    doorOut = new GlitchFrame(time, amount);
                } else if (doorHidden == null && time >= 0.30 && time < 0.48 && amount >= 0.999) {
                    doorHidden = new GlitchFrame(time, amount);
                } else if (doorIn == null && time >= 0.48 && time < 0.82 && partial && actorNear(state.anchors().exit(), 1.7)) {
                    doorIn = new GlitchFrame(time, amount);
                }
                return;
            }
            if ("BAR_FREE_ROAM".equals(state.phase()) && returnObserved && time < .5) {
                Vec3 face = FemmeSceneRenderer.faceAnchor();
                if (face != null && actorNear(state.anchors().actor(), 1)) {
                    double angle = cameraAngle(net.minecraft.client.Minecraft.getInstance(), face);
                    if (returnGazeFrames++ == 0) firstReturnGaze = angle;
                    maxReturnGaze = Math.max(maxReturnGaze, angle);
                }
            }
            if (!"HAND_GUIDE_BACK".equals(state.phase())) return;
            returnObserved = true;
            if (time > .10 && time < TavernPath.GUIDE_BACK_TRAVEL_SECONDS + TavernPath.ARRIVAL_RELEASE_SECONDS - .08) {
                heldReturnFrames++;
                double gap = FemmeSceneRenderer.latestGuideGap();
                if (FemmeSceneRenderer.handAnchor() == null || !Double.isFinite(gap)) missingReturnHands++;
                else maxReturnPalmGap = Math.max(maxReturnPalmGap, gap);
            }
            if (returnHidden == null && time >= 4.30 && time < 4.52 && amount >= 0.999) {
                returnHidden = new GlitchFrame(time, amount);
            } else if (returnIn == null && time >= 4.52 && time < 4.86 && partial && actorNear(state.anchors().actor(), 1.0)) {
                returnIn = new GlitchFrame(time, amount);
            }
            if (time < 0.8 || time > 1.33) return;
            Vec3 actor = FemmeSceneRenderer.actorRootAnchor();
            if (actor == null) return;
            double distance = actor.subtract(playerView).horizontalDistance();
            min = Math.min(min, distance);
            max = Math.max(max, distance);
            count++;
        }

        void verifyDoorWarp() {
            require(doorOut != null && doorHidden != null && doorIn != null,
                    "Missing rendered doorway warp stage: " + doorOut + ", " + doorHidden + ", " + doorIn);
            LOGGER.info("Glitch samples: door-out {}, fully hidden {}, door-in {}", doorOut, doorHidden, doorIn);
        }

        void reportReturnWarp() {
            require(heldReturnFrames > 12 && missingReturnHands == 0 && maxReturnPalmGap < .075,
                    "The guiding hands lost contact before the authored release: " + heldReturnFrames + " samples, "
                            + missingReturnHands + " missing, max gap " + maxReturnPalmGap);
            LOGGER.info("Glitch samples: return hidden {}, return-in {}. Hand contact persisted for {} sampled frames, max gap {} blocks",
                    returnHidden, returnIn, heldReturnFrames, maxReturnPalmGap);
        }

        void verifyReturnGaze() {
            require(returnGazeFrames >= 2 && firstReturnGaze < 8 && maxReturnGaze < 10,
                    "Free-look handoff did not face the actual actor: " + firstReturnGaze + ".." + maxReturnGaze);
            LOGGER.info("Return-to-roam gaze: first deviation {}°, maximum {}° across {} rendered frames",
                    firstReturnGaze, maxReturnGaze, returnGazeFrames);
        }

        String verify() {
            require(count > 0 && min >= 0.92 && max <= 1.08,
                    "The hand guide did not keep a one-block root gap: " + min + ".." + max);
            return min + ".." + max;
        }
    }

    private record GlitchFrame(double time, double amount) {}

    private static void approachExit(ClientGameTestContext test, TestSingleplayerContext world) {
        long before = test.computeOnClient(mc -> FemmeClient.noticeSequence());
        Vec3 marker = state(test).anchors().exit().add(-2.80, 0, 0);
        TavernDoorChecks.moveTo(test, world, marker, -90);
        require(test.computeOnClient(mc -> inPhase("BAR_FREE_ROAM")), "Exit triggered outside its proximity");
        test.getInput().holdKeyFor(options -> options.keyUp, 12);
        test.waitFor(mc -> inPhase("DOOR_BLOCK") || inPhase("RELEASE_CINEMATIC"), 40);
        require(test.computeOnClient(mc -> FemmeClient.noticeSequence() == before),
                "Walking toward the exit emitted a side-door notice");
    }

    private static FemmeSnapshot state(ClientGameTestContext test) {
        return test.computeOnClient(mc -> FemmeClient.snapshot());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

package kr.meeor.femme.client;

import kr.meeor.femme.FemmeMod;
import kr.meeor.femme.RoundTimeline;
import kr.meeor.femme.Tavern;
import kr.meeor.femme.model.FemmeSceneRenderer;
import kr.meeor.femme.server.FemmeServer;
import kr.meeor.femme.server.MatchFixture;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class TavernPlaythrough implements FabricClientGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/checks");
    private static final String MATCH_WARNING = "술 대결 패배 시 실제로 사망합니다. 아이템과 경험치에는 현재 월드 규칙이 적용됩니다.";

    @Override public void runTest(ClientGameTestContext test) {
        if (TavernEffectChecks.effectSmoke() && !TavernMotionChecks.motionSmoke()) return;
        test.runOnClient(mc -> verifyFontRuns());
        EntryRecorder.install();
        RenderSamples samples = new RenderSamples();
        LevelRenderEvents.COLLECT_SUBMITS.register(context -> samples.capture(context.levelState().cameraRenderState.pos));
        try (var entrance = new TavernEntranceChecks(); var sounds = new TavernSoundProbe(test); var world = test.worldBuilder().create()) {
            world.getConnection().waitForChunksRender();
            world.getServer().runOnServer(server -> {
                var p = server.getPlayerList().getPlayers().getFirst();
                p.setGameMode(GameType.CREATIVE);
                TavernPassChecks.stock(p, FemmeMod.HELL_PASS, InteractionHand.MAIN_HAND);
            });
            test.waitFor(mc -> mc.player.getMainHandItem().is(FemmeMod.HELL_PASS));
            verifyMode(test, world, GameType.CREATIVE);
            test.runOnClient(mc -> mc.options.setCameraType(CameraType.THIRD_PERSON_BACK));
            test.getInput().pressKey(options -> options.keyUse);
            phase(test,"HAND_GUIDE");
            test.waitFor(mc -> FemmeClient.snapshot().seconds() >= 1.35,100);
            test.waitFor(mc -> Double.isFinite(FemmeSceneRenderer.latestGuideGap()),50);
            test.runOnClient(mc -> {
                var warmPost = ClientPresentation.tavernDistortion();
                if (!"HAND_GUIDE".equals(FemmeClient.snapshot().phase()) || warmPost == null
                        || !mc.gameRenderer.getAppliedPostEffects().contains(warmPost)) {
                    throw new AssertionError("The transition shader was not in the native render graph during hand guidance");
                }
                float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
                Vec3 root = FemmeSceneRenderer.actorRootAnchor();
                double spacing = root.subtract(mc.player.getPosition(partial)).horizontalDistance();
                double gap = FemmeSceneRenderer.latestGuideGap();
                LOGGER.info("Guide measurement: root={} blocks, palm gap={} blocks", spacing, gap);
                if (Math.abs(spacing - 1.0) > .015 || !(gap < .055))
                    throw new AssertionError("Contact pose: spacing " + spacing + ", palm gap " + gap);
            });
            test.takeScreenshot("01-hand-guide");
            phase(test,"CORRIDOR_TRANSITION");
            TavernPassChecks.verify(test, world, FemmeMod.HELL_PASS, InteractionHand.MAIN_HAND, true,
                    "Creative entry while the original world is still loaded");
            test.waitFor(mc -> atTime("CORRIDOR_TRANSITION", 1.25), 80);
            if (!test.computeOnClient(mc -> mc.gameRenderer.getAppliedPostEffects().contains(ClientPresentation.tavernDistortion())))
                throw new AssertionError("The space-fold post effect did not load");
            test.takeScreenshot("01b-space-fold");
            phase(test,"CORRIDOR_TRAVEL");
            world.getServer().runOnServer(server -> entrance.verifyPassOnArrival(1, InteractionHand.MAIN_HAND));
            TavernPassChecks.awaitSpent(test, world, FemmeMod.HELL_PASS, InteractionHand.MAIN_HAND, "Creative entry in the corridor");
            verifyMode(test, world, GameType.SURVIVAL);
            test.waitFor(mc -> atTime("CORRIDOR_TRAVEL", .18), 55);
            test.takeScreenshot("01b2-corridor-after-fold");
            test.waitTicks(30);
            test.runOnClient(mc -> samples.checkWalk());
            test.takeScreenshot("01c-guided-walk");
            phase(test,"BAR_FREE_ROAM");
            TavernPassChecks.verify(test, world, FemmeMod.HELL_PASS, InteractionHand.MAIN_HAND, false, "first complete entrance");
            test.runOnClient(mc -> samples.finishTransitionSampling());
            Vec3 arrival = test.computeOnClient(mc -> mc.player.position());
            Vec3 table = test.computeOnClient(mc -> FemmeClient.snapshot().anchors().table());
            BlockPos roomCenter = BlockPos.containing(table);
            world.getServer().runOnServer(server -> {
                var level = server.getPlayerList().getPlayers().getFirst().level();
                entrance.verify(server, 1);
                verifyDarkDoor(level, roomCenter, -1);
                verifyDarkDoor(level, roomCenter, 1);
            });
            if (entrySmoke()) {
                test.runOnClient(mc -> samples.checkTransitionHands());
                return;
            }
            if (TavernMotionChecks.motionSmoke()) {
                TavernMotionChecks.exercise(test, world);
                return;
            }
            TavernWalletChecks.verifyCoins(TavernWalletChecks.state(test), 500);
            if (walletSmoke()) {
                TavernWalletChecks.exerciseRerolls(test, world, 500);
                return;
            }
            // The first entry's fixture reserve has been verified. Do not let the scripted death drop it
            // at the seat where the next visit could pick it up after consuming its own pass.
            world.getServer().runOnServer(server -> TavernPassChecks.retireFixtureReserve(
                    server.getPlayerList().getPlayers().getFirst(), FemmeMod.HELL_PASS));
            if (test.computeOnClient(mc -> FemmeClient.snapshot().movementLocked() || FemmeClient.snapshot().flag("seated")
                    || Math.abs(mc.player.getY() - FemmeClient.snapshot().anchors().table().y) > 0.07)) {
                throw new AssertionError("Arrival did not leave the player standing in the aisle: " + arrival);
            }
            test.getInput().holdKeyFor(options -> options.keyRight, 6);
            test.waitFor(mc -> mc.player.position().subtract(arrival).horizontalDistance() >= 0.20, 45);
            test.takeScreenshot("01d-standing-arrival");
            verifyModeEnforcedInside(test, world);
            ChatVisiblity originalChat = test.computeOnClient(mc -> mc.options.chatVisibility().get());
            test.runOnClient(mc -> mc.options.chatVisibility().set(ChatVisiblity.HIDDEN));
            TavernDoorChecks.sideDoors(test, world, table);
            sit(test);
            if (!test.computeOnClient(mc -> mc.options.getCameraType() == CameraType.FIRST_PERSON))
                throw new AssertionError("Pass did not enter first-person view");
            test.getInput().pressKey(options -> options.keyTogglePerspective);
            test.waitTicks(2);
            if (!test.computeOnClient(mc -> mc.options.getCameraType() == CameraType.FIRST_PERSON))
                throw new AssertionError("Perspective key escaped the match camera");
            test.takeScreenshot("02-table-setup");
            Vec3 startButton = test.computeOnClient(mc -> FemmeClient.snapshot().anchors().point(0, 1.30, .62));
            aim(test, startButton);
            test.waitFor(mc -> "start".equals(FemmeClient.hoveredSetupAction()), 45);
            if (!test.computeOnClient(mc -> FemmeClient.snapshot().phase().equals("SESSION_SETUP")
                    && FemmeClient.snapshot().number("turn", -1) == 0))
                throw new AssertionError("Hover incorrectly started a match");
            test.takeScreenshot("02a-table-hover");
            aim(test, test.computeOnClient(mc -> FemmeClient.snapshot().anchors().point(0, 2.8, -.65)));
            test.waitFor(mc -> FemmeClient.hoveredSetupAction().isEmpty(), 45);
            click(test, startButton);
            phase(test,"TURN_SETUP");
            world.getServer().runOnServer(server -> MatchFixture.visibleHand(
                    server.getPlayerList().getPlayers().getFirst(), 44, 0, 5, 9, 5));
            phase(test,"TURN_PREVIEW");
            test.waitFor(mc -> atTime("TURN_PREVIEW", 0.30), 55);
            test.waitFor(mc -> mc.options.chatVisibility().get() == ChatVisiblity.HIDDEN
                    && MATCH_WARNING.equals(FemmeClient.visibleNotice()), 30);
            test.takeScreenshot("02b-match-warning-hud");
            test.runOnClient(mc -> mc.options.chatVisibility().set(originalChat));
            test.takeScreenshot("03a-glass-preview");
            TavernWalletChecks.confirmTurn(test);
            test.runOnClient(mc -> samples.checkShuffle());
            aim(test,test.computeOnClient(mc -> FemmeClient.snapshot().anchors().actor().add(0,1.5,0)));
            test.takeScreenshot("03-three-glasses");
            click(test,test.computeOnClient(mc -> FemmeClient.snapshot().anchors().cup(1).add(0,.12,0)));
            phase(test,"DRINK_ANIMATION");
            test.waitTicks(22);
            test.takeScreenshot("04-drink");
            test.waitFor(mc -> FemmeSceneRenderer.actorPinkActive() && FemmeClient.snapshot().seconds() > 1.58,90);
            test.takeScreenshot("04b-strong-pink");
            var scored = verifyScores(test, 44, 0, true);
            Set<Integer> preview = Set.of(5, 9);
            if (!preview.contains(scored.number("playerBase", -1)) || !preview.contains(scored.number("femmeBase", -1))
                    || scored.number("playerBase", -1) == 9 && scored.number("femmeBase", -1) == 9) {
                throw new AssertionError("Shuffled selection did not use two glasses from the visible hand: " + scored.source());
            }
            long firstWallet = 550 + 40L * scored.number("playerBase", -1);
            TavernWalletChecks.verifyCoins(scored, firstWallet);
            phase(test,"PLAYER_DEFEAT");
            sounds.verifyBoards(scored);
            test.waitFor(mc -> FemmeClient.snapshot().seconds() >= 2.3,100);
            test.takeScreenshot("05-punch");
            test.waitTicks(5);
            test.takeScreenshot("05b-recoil");
            test.runOnClient(mc -> samples.checkImpact());
            test.waitForScreen(DeathScreen.class);
            sounds.verifyCue("TURN_SETUP", "minecraft:block.wooden_button.click_on", 0);
            sounds.verifyCue("TURN_PREVIEW", "minecraft:block.glass.place", .03);
            sounds.verifyCue("TURN_SHUFFLE", "minecraft:block.glass.step", 0);
            sounds.verifyCue("TURN_SHUFFLE", "minecraft:block.glass.hit", .30);
            sounds.verifyCue("FEMME_PICK", "minecraft:block.wood.hit", 0);
            sounds.verifyCue("DRINK_ANIMATION", "minecraft:entity.generic.drink", 1.50);
            sounds.verifyCue("PLAYER_DEFEAT", "minecraft:entity.player.attack.strong", 46 / 20.0);
            test.takeScreenshot("06-death");
            test.waitTicks(24);
            test.clickScreenButton("deathScreen.respawn");
            phase(test,"BAR_FREE_ROAM");
            verifyMode(test, world, GameType.SURVIVAL);
            TavernWalletChecks.verifyCoins(TavernWalletChecks.state(test), firstWallet);
            test.takeScreenshot("07-respawn");
            EntryRecorder.installAmbience();
            test.waitTicks(60);
            test.takeScreenshot("07b-ambient-wave");
            if (!test.computeOnClient(mc -> mc.level.dimension() == Tavern.DIMENSION && mc.player.isAlive()))
                throw new AssertionError("Respawn outside tavern");
            world.getServer().runOnServer(server -> {
                var p = server.getPlayerList().getPlayers().getFirst();
                Tavern.seat(p);
                TavernPassChecks.stock(p, FemmeMod.REBIRTH_PASS, InteractionHand.MAIN_HAND);
            });
            test.waitFor(mc -> mc.player.getMainHandItem().is(FemmeMod.REBIRTH_PASS));
            aim(test,test.computeOnClient(mc -> FemmeClient.snapshot().anchors().actor().add(0,1.55,0)));
            test.getInput().pressKey(options -> options.keyUse);
            phase(test,"RELEASE_CINEMATIC");
            test.takeScreenshot("08-farewell");
            phase(test, "RETURN_TO_WORLD");
            TavernPassChecks.verify(test, world, FemmeMod.REBIRTH_PASS, InteractionHand.MAIN_HAND, true,
                    "Creative-original card return during the final tavern phase");
            phase(test,"IDLE");
            if (!test.computeOnClient(mc -> mc.level.dimension() != Tavern.DIMENSION
                    && mc.options.getCameraType() == CameraType.THIRD_PERSON_BACK))
                throw new AssertionError("Return did not restore world and perspective");
            verifyMode(test, world, GameType.CREATIVE);
            TavernPassChecks.awaitSpent(test, world, FemmeMod.REBIRTH_PASS, InteractionHand.MAIN_HAND,
                    "successful card return to Creative origin");
            world.getServer().runOnServer(server -> {
                entrance.assertClosed(server);
                var player = server.getPlayerList().getPlayers().getFirst();
                if (FemmeServer.confined(player)) throw new AssertionError("Return left the previous confinement active");
                TavernPassChecks.stock(player, FemmeMod.HELL_PASS, InteractionHand.MAIN_HAND);
            });
            test.waitFor(mc -> mc.gui.screen() == null && mc.player.getMainHandItem().is(FemmeMod.HELL_PASS), 100);
            world.getConnection().waitForChunksRender();
            test.runOnClient(mc -> {
                mc.player.setXRot(-75);
                mc.player.setOldRot();
            });
            test.waitTicks(5);
            test.waitFor(mc -> mc.gui.screen() == null && mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.MISS, 45);
            test.getInput().pressKey(options -> options.keyUse);
            test.waitFor(mc -> FemmeClient.snapshot().entry(), 65);
            world.getServer().runOnServer(server -> {
                if (!FemmeServer.confined(server.getPlayerList().getPlayers().getFirst())) {
                    throw new AssertionError("The second native pass use did not start a new server confinement");
                }
            });
            phase(test, "CORRIDOR_TRANSITION");
            TavernPassChecks.verify(test, world, FemmeMod.HELL_PASS, InteractionHand.MAIN_HAND, true, "second entry before teleport");
            phase(test, "CORRIDOR_TRAVEL");
            world.getServer().runOnServer(server -> entrance.verifyPassOnArrival(2, InteractionHand.MAIN_HAND));
            TavernPassChecks.awaitSpent(test, world, FemmeMod.HELL_PASS, InteractionHand.MAIN_HAND, "second entry in the corridor");
            phase(test, "BAR_FREE_ROAM");
            verifyMode(test, world, GameType.SURVIVAL);
            TavernPassChecks.awaitSpent(test, world, FemmeMod.HELL_PASS, InteractionHand.MAIN_HAND, "second complete entrance");
            world.getServer().runOnServer(server -> entrance.verify(server, 2));
            test.runOnClient(mc -> samples.checkTransitionHands());
            TavernWalletChecks.exerciseRerolls(test, world, firstWallet);
        }
    }

    static boolean entrySmoke() {
        return "1".equals(System.getenv("FEMME_ENTRY_SMOKE"));
    }

    static boolean walletSmoke() {
        return "1".equals(System.getenv("FEMME_WALLET_SMOKE"));
    }

    private static void verifyMode(ClientGameTestContext test, TestSingleplayerContext world, GameType expected) {
        test.waitFor(mc -> mc.gameMode.getPlayerMode() == expected, 60);
        world.getServer().runOnServer(server -> {
            GameType actual = server.getPlayerList().getPlayers().getFirst().gameMode();
            if (actual != expected) throw new AssertionError("Expected server game mode " + expected + ", saw " + actual);
        });
    }

    private static void verifyModeEnforcedInside(ClientGameTestContext test, TestSingleplayerContext world) {
        for (var attempted : new GameType[]{GameType.CREATIVE, GameType.ADVENTURE, GameType.SPECTATOR}) {
            world.getServer().runOnServer(server -> {
                var player = server.getPlayerList().getPlayers().getFirst();
                if (!player.setGameMode(attempted) && player.gameMode() != GameType.SURVIVAL) {
                    throw new AssertionError("Could not arrange in-tavern mode change to " + attempted);
                }
            });
            test.waitTicks(4);
            verifyMode(test, world, GameType.SURVIVAL);
        }
        LOGGER.info("In-tavern Creative, Adventure and Spectator changes each reverted to Survival on server and client");
    }

    private static void verifyFontRuns() {
        String text = "한A1?×_";
        var line = WorldTableUi.styled(text);
        var runs = line.getSiblings();
        var miSans = new FontDescription.Resource(FemmeMod.id("misans"));
        if (!line.getString().equals(text) || runs.size() != 3
                || !runs.get(0).getString().equals("한") || !runs.get(0).getStyle().getFont().equals(FontDescription.DEFAULT)
                || !runs.get(1).getString().equals("A1?") || !runs.get(1).getStyle().getFont().equals(miSans)
                || !runs.get(2).getString().equals("×_") || !runs.get(2).getStyle().getFont().equals(FontDescription.DEFAULT)) {
            throw new AssertionError("MiSans did not preserve the default font for the other characters: " + runs);
        }
    }

    private static void verifyDarkDoor(ServerLevel level, BlockPos center, int outward) {
        int doorX = outward * 9;
        int doorZ = outward * 3;
        Direction towardRoom = outward > 0 ? Direction.WEST : Direction.EAST;
        for (int y = 0; y <= 1; y++) {
            BlockPos door = center.offset(doorX, y, doorZ);
            var block = level.getBlockState(door);
            if (!block.is(Blocks.IRON_DOOR) || block.getValue(BlockStateProperties.HORIZONTAL_FACING) != towardRoom
                    || block.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) != (y == 0 ? DoubleBlockHalf.LOWER : DoubleBlockHalf.UPPER)
                    || block.getValue(BlockStateProperties.OPEN)
                    || !level.getBlockState(door.offset(outward, 0, 0)).isAir()
                    || !level.getBlockState(door.offset(outward, 0, 1)).is(Blocks.POLISHED_BLACKSTONE)
                    || !level.getBlockState(door.offset(outward * 2, 0, 0)).is(Blocks.CONCRETE.black())
                    || !level.getBlockState(door.offset(outward * 3, 0, 0)).is(Blocks.DEEPSLATE_TILES)) {
                throw new AssertionError("Iron door is missing its sealed dark recess at " + door);
            }
        }
    }

    /** Measure the actual hand and the actual camera on the rendered frame nearest contact. */
    private static final class RenderSamples {
        private double timeError = Double.POSITIVE_INFINITY;
        private double blocks;
        private double degrees;
        private double minSpacing = Double.POSITIVE_INFINITY;
        private double maxSpacing;
        private double maxPalmGap;
        private int approachingFoldFrames;
        private int lateFoldFrames;
        private int waitingInsideFoldFrames;
        private int emergingFoldFrames;
        private int corridorFrames;
        private double maxFoldPalmGap;
        private int missingFoldHands;
        private boolean transitionFinished;
        private final Map<String, GripFrame> transitionPeaks = new LinkedHashMap<>();
        private long previewAge = -1;
        private long decisionAge = -1;
        private long shuffleAge = -1;
        private long cupMenuAge = -1;
        private int previewFrames;
        private int shuffleFrames;
        private boolean previewProblem;

        void capture(Vec3 viewPosition) {
            var state = FemmeClient.snapshot();
            sampleTransition(state);
            switch (state.phase()) {
                case "TURN_PREVIEW" -> {
                    if (!state.source().has("previewBases") || state.source().getAsJsonArray("previewBases").size() != 3)
                        previewProblem = true;
                    if (previewAge < 0) previewAge = state.source().get("age").getAsLong();
                    previewFrames++;
                }
                case "WAIT_TURN_CONFIRM" -> {
                    if (!state.source().has("previewBases") || state.source().getAsJsonArray("previewBases").size() != 3)
                        previewProblem = true;
                    if (decisionAge < 0) decisionAge = state.source().get("age").getAsLong();
                }
                case "TURN_SHUFFLE" -> {
                    if (state.source().has("previewBases")) previewProblem = true;
                    if (shuffleAge < 0) shuffleAge = state.source().get("age").getAsLong();
                    shuffleFrames++;
                }
                case "WAIT_CUP_ACTION" -> {
                    if (state.source().has("previewBases")) previewProblem = true;
                    if (cupMenuAge < 0) cupMenuAge = state.source().get("age").getAsLong();
                }
                default -> { }
            }
            if ("CORRIDOR_TRAVEL".equals(state.phase()) && state.seconds() >= .9 && state.seconds() <= 1.6) {
                Vec3 root = FemmeSceneRenderer.actorRootAnchor();
                double gap = FemmeSceneRenderer.latestGuideGap();
                if (root != null && Double.isFinite(gap)) {
                    double spacing = root.subtract(viewPosition).horizontalDistance();
                    minSpacing = Math.min(minSpacing,spacing);
                    maxSpacing = Math.max(maxSpacing,spacing);
                    maxPalmGap = Math.max(maxPalmGap,gap);
                }
            }
            if (!"PLAYER_DEFEAT".equals(state.phase())) return;
            double error = Math.abs(state.seconds() - 2.30);
            if (error >= timeError) return;
            var camera = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainCamera();
            var hand = FemmeSceneRenderer.handAnchor();
            if (hand == null) return;
            Vec3 vector = hand.subtract(camera.position());
            Vec3 forward = Vec3.directionFromRotation(camera.xRot(), camera.yRot());
            blocks = vector.length();
            degrees = Math.toDegrees(Math.acos(Math.clamp(forward.dot(vector.normalize()), -1., 1.)));
            timeError = error;
        }

        private void sampleTransition(FemmeSnapshot state) {
            if (transitionFinished) return;
            double seconds = state.seconds();
            String stage = state.phase();
            if ("CORRIDOR_TRANSITION".equals(state.phase()) && seconds >= .70) {
                approachingFoldFrames++;
                if (seconds >= 1.25) lateFoldFrames++;
            } else if ("CORRIDOR_READY".equals(state.phase())) {
                waitingInsideFoldFrames++;
            } else if ("CORRIDOR_TRAVEL".equals(state.phase())) {
                corridorFrames++;
                if (seconds <= .64) {
                    emergingFoldFrames++;
                    stage = "corridor emerging";
                } else if (seconds >= state.number("phaseTicks", 112) / 20.0 - 1.22) {
                    stage = "corridor approach turn";
                }
            } else if ("BAR_ARRIVAL".equals(state.phase()) && seconds < .48) {
                corridorFrames++;
            } else {
                return;
            }

            var hand = FemmeSceneRenderer.handAnchor();
            double gap = FemmeSceneRenderer.latestGuideGap();
            var actorRoot = FemmeSceneRenderer.actorRootAnchor();
            if (hand == null || actorRoot == null || !Double.isFinite(gap)) {
                missingFoldHands++;
                return;
            }
            maxFoldPalmGap = Math.max(maxFoldPalmGap, gap);
            var peak = transitionPeaks.get(stage);
            if (peak == null || gap > peak.gap()) {
                var mc = Minecraft.getInstance();
                var camera = mc.gameRenderer.mainCamera();
                transitionPeaks.put(stage, new GripFrame(seconds, gap, hand.subtract(camera.position()),
                        actorRoot.subtract(camera.position()), camera.yRot(), camera.xRot(), mc.gameRenderer.projectPointToScreen(hand)));
            }
        }

        void finishTransitionSampling() {
            transitionFinished = true;
            LOGGER.info("Linked hands at fold: {} outgoing frames ({} near the cut), {} ready, {} emerging, {} corridor/arrival, max gap {} blocks",
                    approachingFoldFrames, lateFoldFrames, waitingInsideFoldFrames, emergingFoldFrames, corridorFrames, maxFoldPalmGap);
            transitionPeaks.forEach((stage, frame) -> LOGGER.info("Peak linked-hand gap during {}: {}", stage, frame));
        }

        void checkTransitionHands() {
            if (approachingFoldFrames < 2 || lateFoldFrames == 0 || emergingFoldFrames < 2 || corridorFrames < 12
                    || missingFoldHands != 0 || maxFoldPalmGap > .075) {
                throw new AssertionError("Linked hands disappeared or separated across the world transfer: " + missingFoldHands
                        + " missing; samples=" + approachingFoldFrames + "/" + waitingInsideFoldFrames + "/" + emergingFoldFrames
                        + "; peaks=" + transitionPeaks);
            }
        }

        private record GripFrame(double seconds, double gap, Vec3 handFromEye, Vec3 rootFromEye,
                                 float yaw, float pitch, Vec3 projection) {
        }

        void checkShuffle() {
            LOGGER.info("Glass phases: {} preview frames, {} shuffle frames, {} preview ticks, {} shuffle ticks",
                    previewFrames, shuffleFrames, decisionAge - previewAge, cupMenuAge - shuffleAge);
            if (previewProblem || previewFrames < 2 || shuffleFrames < 2 || decisionAge - previewAge != RoundTimeline.TURN_PREVIEW_TICKS
                    || shuffleAge < decisionAge
                    || cupMenuAge - shuffleAge != RoundTimeline.TURN_SHUFFLE_TICKS)
                throw new AssertionError("Preview, shuffle and cup menu did not follow the shared timeline");
        }

        void checkWalk() {
            LOGGER.info(
                    "Walking rendered frames: roots={}..{} blocks, maximum palm gap={} blocks", minSpacing,maxSpacing,maxPalmGap);
            if (minSpacing < .96 || maxSpacing > 1.04 || maxSpacing == 0 || maxPalmGap > .065)
                throw new AssertionError("Walking contact: " + minSpacing + ".." + maxSpacing + ", gap " + maxPalmGap);
        }

        void checkImpact() {
            LOGGER.info(
                    "Impact frame: time error={}s, fist to camera={} blocks, center angle={} degrees", timeError, blocks, degrees);
            if (timeError > .075 || blocks > .54 || degrees > 7)
                throw new AssertionError("Missed centered fist: time error " + timeError + ", blocks " + blocks + ", degrees " + degrees);
        }
    }

    static FemmeSnapshot verifyScores(ClientGameTestContext test, int playerBefore, int femmeBefore, boolean captureScreens) {
        return verifyScores(test, playerBefore, femmeBefore, captureScreens ? "04c-score-femme" : null,
                captureScreens ? "04d-score-player" : null);
    }

    static FemmeSnapshot verifyScores(ClientGameTestContext test, int playerBefore, int femmeBefore, String leftShot, String rightShot) {
        phase(test, "SCORE_LEFT");
        FemmeSnapshot left = test.computeOnClient(mc -> FemmeClient.snapshot());
        int femmeDelta = left.number("femmeDelta", Integer.MIN_VALUE);
        if (left.number("femmeDrunk", -1) != femmeBefore || left.number("playerDrunk", -1) != playerBefore
                || left.source().has("playerBase") || left.source().has("result")
                || femmeDelta != checkedDelta(left, "femme", femmeBefore)
                || test.computeOnClient(mc -> FemmeSceneRenderer.actorPinkActive())) {
            throw new AssertionError("The left board revealed totals, right hand data or pink too early: " + left.source());
        }
        checkBoard(test, left, false, femmeDelta, leftShot);
        phase(test, "SCORE_RIGHT");
        FemmeSnapshot right = test.computeOnClient(mc -> FemmeClient.snapshot());
        int playerDelta = right.number("playerDelta", Integer.MIN_VALUE);
        if (right.number("femmeDrunk", -1) != femmeBefore + femmeDelta || right.number("playerDrunk", -1) != playerBefore
                || right.source().has("result") || playerDelta != checkedDelta(right, "player", playerBefore)) {
            throw new AssertionError("The right board applied a score early or out of order: " + right.source());
        }
        checkBoard(test, right, true, playerDelta, rightShot);
        phase(test, "SCORE_RETURN");
        FemmeSnapshot returned = test.computeOnClient(mc -> FemmeClient.snapshot());
        if (returned.number("phaseTicks", -1) != RoundTimeline.SCORE_RETURN_TICKS
                || returned.number("femmeDrunk", -1) != femmeBefore + femmeDelta
                || returned.number("playerDrunk", -1) != playerBefore + playerDelta || returned.source().has("result")) {
            throw new AssertionError("Score return skipped a total or started the outcome too early: " + returned.source());
        }
        return returned;
    }

    private static int checkedDelta(FemmeSnapshot state, String side, int before) {
        int base = state.number(side + "Base", 0);
        int multiplier = state.number("lastMultiplier", 0);
        int nominalDelta = base * multiplier;
        if (!Set.of(-3, 1, 5, 9).contains(base) || multiplier < 1 || multiplier > 3
                || state.number(side + "NominalDelta", Integer.MIN_VALUE) != nominalDelta) {
            throw new AssertionError("Invalid revealed drink or effect values: " + state.source());
        }
        return Math.max(0, before + nominalDelta) - before;
    }

    private static void checkBoard(ClientGameTestContext test, FemmeSnapshot state, boolean player, int delta, String screenshot) {
        if (state.number("phaseTicks", -1) != RoundTimeline.boardTicks(delta))
            throw new AssertionError("Wrong board duration: " + state.source());
        double hold = (RoundTimeline.BOARD_GLIDE_TICKS + RoundTimeline.BOARD_PAUSE_TICKS
                + RoundTimeline.boardCountTicks(delta)) / 20.0;
        test.waitFor(mc -> atTime(state.phase(), hold + 0.12), 140);
        double angle = test.computeOnClient(mc -> cameraAngle(mc, state.anchors().scoreBoard(player)));
        LOGGER.info("{} board: {}-point increase, {}-tick phase, view error {} degrees", state.phase(), delta,
                state.number("phaseTicks", -1), angle);
        if (angle > 4) throw new AssertionError("The active score board is not centered: " + angle);
        if (screenshot != null) {
            String side = player ? "player" : "femme";
            String effective = Integer.toString(state.number(side + "NominalDelta", 0));
            test.waitFor(mc -> effective.equals(FemmeClient.visibleScoreGlass()), 15);
            test.takeScreenshot(screenshot);
        }
    }

    static double cameraAngle(Minecraft client, Vec3 target) {
        var camera = client.gameRenderer.mainCamera();
        Vec3 direction = Vec3.directionFromRotation(camera.xRot(), camera.yRot());
        return Math.toDegrees(Math.acos(Math.clamp(direction.dot(target.subtract(camera.position()).normalize()), -1., 1.)));
    }

    private static boolean atTime(String phase, double seconds) {
        var snapshot = FemmeClient.snapshot();
        return snapshot.phase().equals(phase) && snapshot.seconds() >= seconds;
    }

    static void sit(ClientGameTestContext test) {
        phase(test, "BAR_FREE_ROAM");
        click(test, test.computeOnClient(mc -> FemmeClient.snapshot().anchors().point(0, 0.31, 2)));
        phase(test, "SESSION_SETUP");
        if (!test.computeOnClient(mc -> FemmeClient.snapshot().flag("seated")))
            throw new AssertionError("Right-clicking the real chair failed to seat the player");
    }

    static void phase(ClientGameTestContext test,String name) {
        try {
            test.waitFor(mc -> name.equals(FemmeClient.snapshot().phase()), 650);
        } catch (RuntimeException | AssertionError failure) {
            throw new AssertionError("Expected " + name + ", saw " + test.computeOnClient(mc -> FemmeClient.snapshot().source()), failure);
        }
    }
    static void click(ClientGameTestContext test, Vec3 target) {
        aim(test,target);
        test.getInput().pressKey(options -> options.keyUse);
        test.waitTick();
    }
    static void aim(ClientGameTestContext test, Vec3 target) {
        test.runOnClient(mc -> {
            Vec3 delta = target.subtract(FemmeClient.interactionEye(mc));
            mc.player.setYRot((float)Math.toDegrees(Math.atan2(-delta.x,delta.z)));
            mc.player.setXRot((float)-Math.toDegrees(Math.atan2(delta.y,delta.horizontalDistance())));
        });
        test.waitTicks(3);
    }
}

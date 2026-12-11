package kr.meeor.femme.client;

import com.google.gson.GsonBuilder;
import kr.meeor.femme.Tavern;
import kr.meeor.femme.model.FemmeSceneRenderer;
import kr.meeor.femme.server.MatchFixture;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static kr.meeor.femme.client.TavernPlaythrough.phase;

/** Records each submitted actor pose time rather than polling the state once per server tick. */
public final class TavernMotionChecks {
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/test/motion");
    private static final String CLIP = "femme_02_loop";
    private static final int PREVIEW_TICKS = 124;
    private static final double REWIND_EPSILON = .002;
    private static Probe probe;

    private TavernMotionChecks() {}

    static boolean motionSmoke() {
        return "1".equals(System.getenv("FEMME_MOTION_SMOKE"));
    }

    static void exercise(ClientGameTestContext test, TestSingleplayerContext world) {
        var anchors = TavernWalletChecks.state(test).anchors();
        TavernDoorChecks.moveTo(test, world, anchors.table().add(1.25, 0, 3.0), 155);
        TavernPlaythrough.aim(test, anchors.actor().add(0, 1.38, 0));
        double duration = test.computeOnClient(mc -> FemmeSceneRenderer.clipDuration(CLIP));
        if (duration < 4.95 || duration > 5.05) throw new AssertionError("Unexpected sideways loop duration: " + duration);

        Probe debug = new Probe("debug", "DEBUG_PREVIEW", duration, 0);
        test.runOnClient(mc -> probe = debug);
        debugCommand(test, world);
        phase(test, "BAR_FREE_ROAM");
        test.runOnClient(mc -> probe = null);
        write(test, debug);

        if ("1".equals(System.getenv("FEMME_MOTION_VIDEO"))) {
            captureFrontView(test, world, anchors);
        }
        Probe selection = recordRealSelection(test, world, duration);
        verify(debug, 5.25, true);
        verify(selection, 2, false);
    }

    private static void captureFrontView(ClientGameTestContext test, TestSingleplayerContext world, TableAnchors anchors) {
        world.getServer().runOnServer(server -> {
            if (!Tavern.seat(server.getPlayerList().getPlayers().getFirst())) {
                throw new AssertionError("Could not place the motion camera at the seat");
            }
        });
        test.waitFor(mc -> mc.player.position().subtract(anchors.seat()).horizontalDistance() < .08, 55);
        int formerFov = test.computeOnClient(mc -> mc.options.fov().get());
        test.runOnClient(mc -> mc.options.fov().set(42));
        try {
            TavernPlaythrough.aim(test, anchors.actor().add(0, 1.51, 0));
            EntryRecorder.installMotion();
            debugCommand(test, world);
            test.waitFor(mc -> "DEBUG_PREVIEW".equals(FemmeClient.snapshot().phase()) && FemmeClient.snapshot().seconds() > 1, 55);
            test.takeScreenshot("motion-front-loop");
            phase(test, "BAR_FREE_ROAM");
        } finally {
            test.runOnClient(mc -> mc.options.fov().set(formerFov));
        }
    }

    private static Probe recordRealSelection(ClientGameTestContext test, TestSingleplayerContext world, double duration) {
        var anchors = TavernWalletChecks.state(test).anchors();
        TavernDoorChecks.moveTo(test, world, anchors.table().add(0, 0, 3.08), 180);
        TavernPlaythrough.sit(test);
        TavernPlaythrough.click(test, anchors.point(0, 1.30, .62));
        TavernWalletChecks.confirmTurn(test);
        var choice = test.computeOnClient(mc -> selectionTime(FemmeClient.snapshot()));
        Probe result = new Probe("selection", "WAIT_PLAYER_PICK", duration, choice.offset);
        test.runOnClient(mc -> probe = result);
        world.getServer().runOnServer(server -> MatchFixture.seekMotionSelection(server.getPlayerList().getPlayers().getFirst(), choice.tick));
        test.waitFor(mc -> FemmeClient.snapshot().number("phaseTick", -1) == choice.tick
                && FemmeClient.snapshot().seconds() - choice.offset >= 2.9, 90);
        test.runOnClient(mc -> probe = null);
        write(test, result);
        return result;
    }

    private static SelectionTime selectionTime(FemmeSnapshot live) {
        // Only the test clock moves. The production idle selector still chooses the animation for this match.
        for (int phaseTick = 10; phaseTick < 2_250; phaseTick += 5) {
            var source = live.source().deepCopy();
            source.addProperty("phaseTick", phaseTick);
            var trial = FemmeSnapshot.read(source, live);
            var motion = FemmeChoreography.table(trial, "");
            if (CLIP.equals(motion.name()) && motion.time() < .45) {
                return new SelectionTime(phaseTick, trial.seconds() - motion.time());
            }
        }
        throw new AssertionError("The native cup wait did not select the sideways idle in any reachable cycle");
    }

    private static void debugCommand(ClientGameTestContext test, TestSingleplayerContext world) {
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withEntity(player), "femme debug clip " + CLIP);
            MatchFixture.extendMotionPreview(player, CLIP, PREVIEW_TICKS);
        });
        phase(test, "DEBUG_PREVIEW");
    }

    public static void actorSample(double animationSeconds) {
        Probe active = probe;
        if (active == null) return;
        var state = FemmeClient.snapshot();
        if (!active.phase.equals(state.phase()) || !CLIP.equals(FemmeChoreography.table(state, "").name())) return;
        var client = Minecraft.getInstance();
        if (client.player == null) return;
        double clock = state.seconds();
        double timeMs = (System.nanoTime() - active.started) / 1_000_000.0;
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        active.frames.add(new Frame(timeMs, client.player.tickCount, partial, clock, animationSeconds));
    }

    private static void write(ClientGameTestContext test, Probe result) {
        Path game = test.computeOnClient(mc -> mc.gameDirectory.toPath());
        Path directory = game.resolve("motion-traces");
        Path path = directory.resolve(result.route + "-" + System.currentTimeMillis() + ".json");
        try {
            Files.createDirectories(directory);
            var summary = summarize(result);
            var report = new Trace(CLIP, result.duration, summary, List.copyOf(result.frames));
            Files.writeString(path, new GsonBuilder().setPrettyPrinting().create().toJson(report));
            LOGGER.info("Native {} clip trace {} ({} frames, {} same-tick transitions, {} rewinds, max rewind {} ms, {} wrap crossings)",
                    result.route, path.toAbsolutePath(), summary.frames, summary.sameTick, summary.rewinds,
                    summary.maxRewind * 1_000, summary.wrapCrossings);
        } catch (IOException e) {
            throw new AssertionError("Could not save native motion trace", e);
        }
    }

    private static Summary summarize(Probe data) {
        int sameTick = 0, rewinds = 0, wraps = 0;
        double maxBack = 0, span = 0;
        Frame first = null, prev = null;
        int frames = 0;
        for (var frame : data.frames) {
            double local = frame.snapshotSeconds - data.offset;
            if (local < .25 || local > 5.95) continue;
            if (first == null) first = frame;
            span = frame.snapshotSeconds - first.snapshotSeconds;
            frames++;
            if (prev != null) {
                if (frame.clientTick == prev.clientTick) sameTick++;
                double back = prev.animationSeconds - frame.animationSeconds;
                if (back > REWIND_EPSILON) rewinds++;
                maxBack = Math.max(maxBack, back);
                if (prev.animationSeconds < data.duration && frame.animationSeconds >= data.duration) wraps++;
            }
            prev = frame;
        }
        return new Summary(frames, sameTick, rewinds, maxBack, wraps, span);
    }

    private static void verify(Probe probe, double minSpan, boolean requireWrap) {
        Summary summary = summarize(probe);
        if (summary.span < minSpan || summary.sameTick < 5 || requireWrap && summary.wrapCrossings == 0) {
            throw new AssertionError("Insufficient native samples to check the sideways loop: " + summary);
        }
        if (summary.rewinds > 0) {
            throw new AssertionError("The rendered sideways loop sampled backward while its phase clock advanced: " + summary);
        }
    }

    private static final class Probe {
        final String route;
        final String phase;
        final double duration;
        final double offset;
        final long started = System.nanoTime();
        final List<Frame> frames = new ArrayList<>();

        Probe(String route, String phase, double duration, double offset) {
            this.route = route;
            this.phase = phase;
            this.duration = duration;
            this.offset = offset;
        }
    }

    private record Frame(double wallMs, int clientTick, float partialTick, double snapshotSeconds, double animationSeconds) {}
    private record SelectionTime(int tick, double offset) {}
    private record Summary(int frames, int sameTick, int rewinds, double maxRewind, int wrapCrossings, double span) {}
    private record Trace(String clip, double clipSeconds, Summary summary, List<Frame> frames) {}
}

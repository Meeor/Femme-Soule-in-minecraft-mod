package kr.meeor.femme.client;

import kr.meeor.femme.RoundTimeline;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEventListener;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.sounds.SoundSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Observes sounds resolved by Minecraft and checks that they receive active mixer channels. */
final class TavernSoundProbe implements AutoCloseable, SoundEventListener {
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/test/audio");
    private static final String BELL = "minecraft:block.note_block.bell";
    private static TavernSoundProbe installed;

    static {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (installed != null) installed.confirmPlayback(client);
        });
    }

    private final ClientGameTestContext test;
    private final List<SoundSample> observed = new ArrayList<>();
    private final List<SoundSample> pending = new ArrayList<>();
    private final Map<String, String> latestPhaseOccurrences = new HashMap<>();

    TavernSoundProbe(ClientGameTestContext test) {
        this.test = test;
        test.runOnClient(client -> {
            if (installed != null) throw new AssertionError("A sound probe is already active");
            installed = this;
            client.getSoundManager().addListener(this);
        });
    }

    @Override public void onPlaySound(SoundInstance instance, WeighedSoundEvents event, float range) {
        FemmeSnapshot state = FemmeClient.snapshot();
        var player = Minecraft.getInstance().player;
        if (!state.active() || player == null) return;
        double time = state.seconds();
        String phase = state.phase();
        boolean right = "SCORE_RIGHT".equals(phase);
        String prefix = right ? "player" : "femme";
        int base = state.number(prefix + "Drunk", 0);
        // The board supplies its current count before the native listener receives the sound.
        int earlier = Math.abs(WorldTableUi.displayedScore(state, right, (time - .005) * 20) - base);
        int latest = Math.abs(WorldTableUi.displayedScore(state, right, time * 20) - base);
        var sample = new SoundSample(instance, state.text("eventId", ""), phase, occurrence(state), time, player.tickCount,
                earlier, latest);
        observed.add(sample);
        pending.add(sample);
    }

    private void confirmPlayback(Minecraft client) {
        FemmeSnapshot state = FemmeClient.snapshot();
        if (state.active()) latestPhaseOccurrences.put(state.phase(), occurrence(state));
        for (SoundSample sample : pending) {
            sample.active = client.getSoundManager().isActive(sample.instance);
        }
        pending.clear();
    }

    private static String occurrence(FemmeSnapshot state) {
        long start = state.source().get("age").getAsLong() - state.number("phaseTick", 0);
        return state.text("confinementId", "") + ':' + start;
    }

    void verifyBoards(FemmeSnapshot finalScores) {
        String turn = finalScores.text("eventId", "");
        int leftDelta = finalScores.number("femmeDelta", 0);
        int rightDelta = finalScores.number("playerDelta", 0);
        test.runOnClient(client -> {
            confirmPlayback(client);
            require(!turn.isEmpty(), "Score sounds could not be associated with a game turn");
            float firstLeft = verifyBoard(turn, "SCORE_LEFT", leftDelta);
            float firstRight = verifyBoard(turn, "SCORE_RIGHT", rightDelta);
            if (leftDelta != 0 && rightDelta != 0 && (leftDelta < 0) == (rightDelta < 0)) {
                require(Math.abs(firstLeft - firstRight) < .0001f,
                        "Right score board did not restart at the pitch for the same direction");
            }
            require(observed.stream().noneMatch(sound -> sound.turn.equals(turn) && sound.phase.equals("SCORE_RETURN") && sound.isBell()),
                    "Score return played an extra bell");
        });
    }

    private float verifyBoard(String turn, String phase, int delta) {
        var notes = observed.stream().filter(sound -> sound.turn.equals(turn) && sound.phase.equals(phase) && sound.isBell()).toList();
        if (delta == 0) {
            require(notes.isEmpty(), phase + " played a bell with no actual score movement: " + notes);
            return 0;
        }
        int points = Math.abs(delta);
        boolean descending = delta < 0;
        double starts = (RoundTimeline.BOARD_GLIDE_TICKS + RoundTimeline.BOARD_PAUSE_TICKS) / 20.0;
        double stops = starts + RoundTimeline.boardCountTicks(delta) / 20.0;
        int minSamples = points > 25 ? points - 4 : points;
        require(notes.size() >= minSamples && notes.size() <= points,
                phase + " produced " + notes.size() + " bells for " + delta + " points: " + notes);
        require(notes.stream().noneMatch(note -> note.time > stops + .055), phase + " played a bell during the quiet hold: " + notes);

        int capped = 0;
        int active = 0;
        int previousStep = 0;
        int previousTick = -1;
        float previousPitch = descending ? 2 : 0;
        for (SoundSample note : notes) {
            float pitch = note.instance.getPitch();
            int step = note.latest;
            if (Math.abs(pitch - expectedPitch(step, descending)) >= .0001f && note.earlier > previousStep
                    && Math.abs(pitch - expectedPitch(note.earlier, descending)) < .0001f) step = note.earlier;
            require(note.instance.getSource() == SoundSource.BLOCKS && note.instance.getVolume() > 0
                            && !note.instance.isLooping(), "Bell used an unexpected native sound configuration: " + note);
            require(step > previousStep && step <= points && Math.abs(pitch - expectedPitch(step, descending)) < .0001f
                            && (descending ? pitch <= previousPitch : pitch >= previousPitch) && note.gameTick >= previousTick,
                    phase + " bell did not match the next displayed point: " + note + " after step " + previousStep);
            require(note.time >= starts && note.time <= stops + .10,
                    phase + " bell played outside the count window: " + note);
            if (pitch == (descending ? .5f : 2f)) capped++;
            if (note.active) active++;
            previousStep = step;
            previousTick = note.gameTick;
            previousPitch = pitch;
        }

        require(previousStep == points, phase + " did not sound the final point: " + notes.getLast());
        require(notes.getFirst().latest == 1 && Math.abs(notes.getFirst().instance.getPitch() - expectedPitch(1, descending)) < .0001f,
                phase + " did not start at the first bell pitch: " + notes.getFirst());
        require(points < 27 || capped >= 2, phase + " did not sustain the pitch limit: " + capped + " bells");
        require(active >= notes.size() - 1, phase + " native mixer confirmed only " + active + " of " + notes.size() + " bells");
        LOGGER.info("{} delta={} heard={} nativeChannels={} capped={} playbackTicks={}–{} first={}s last={}s",
                phase, delta, notes.size(), active, capped, notes.getFirst().gameTick, notes.getLast().gameTick,
                notes.getFirst().time, notes.getLast().time);
        return notes.getFirst().instance.getPitch();
    }

    void verifyCue(String phase, String id, double expectedTime) {
        test.runOnClient(client -> {
            confirmPlayback(client);
            String occurrence = latestPhaseOccurrences.get(phase);
            var matches = observed.stream().filter(sound -> sound.phase.equals(phase)
                    && sound.occurrence.equals(occurrence)
                    && sound.instance.getIdentifier().toString().equals(id)).toList();
            require(matches.size() == 1 && matches.getFirst().active && Math.abs(matches.getFirst().time - expectedTime) < .18,
                    "Missing, repeated or mistimed " + id + " in " + phase + ": " + matches);
            LOGGER.info("{} {} active at {}s", phase, id, matches.getFirst().time);
        });
    }

    private static float expectedPitch(int step, boolean descending) {
        double change = Math.pow(2, (step - 1) / 12.0);
        return (float) (descending ? Math.max(.5, 2 / change) : Math.min(2, .5 * change));
    }

    private static void require(boolean condition, String error) {
        if (!condition) throw new AssertionError(error);
    }

    @Override public void close() {
        test.runOnClient(client -> {
            client.getSoundManager().removeListener(this);
            installed = null;
        });
    }

    private static final class SoundSample {
        final SoundInstance instance;
        final String turn;
        final String phase;
        final String occurrence;
        final double time;
        final int gameTick;
        final int earlier;
        final int latest;
        boolean active;

        SoundSample(SoundInstance instance, String turn, String phase, String occurrence, double time, int gameTick,
                    int earlier, int latest) {
            this.instance = instance;
            this.turn = turn;
            this.phase = phase;
            this.occurrence = occurrence;
            this.time = time;
            this.gameTick = gameTick;
            this.earlier = earlier;
            this.latest = latest;
        }

        boolean isBell() {
            return instance.getIdentifier().toString().equals(BELL);
        }

        @Override public String toString() {
            return "%s %.3fs tick %d step %d..%d pitch %.4f active=%b".formatted(instance.getIdentifier(), time, gameTick,
                    earlier, latest, instance.getPitch(), active);
        }
    }
}

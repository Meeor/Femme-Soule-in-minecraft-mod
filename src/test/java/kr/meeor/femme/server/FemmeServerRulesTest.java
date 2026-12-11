package kr.meeor.femme.server;

import com.google.gson.JsonObject;
import kr.meeor.femme.server.FemmeServer.Phase;
import net.minecraft.world.level.GameType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FemmeServerRulesTest {
    @Test
    void drinkingRulesAndBoundaries() {
        DrinkMatchChecks.main(new String[0]);
    }

    @Test
    void drinkRerollCooldownUsesSixActiveServerTicksPerPlayer() {
        var player = new FemmeServer.Session(null);
        var otherPlayer = new FemmeServer.Session(null);
        player.age = otherPlayer.age = 20;
        assertTrue(player.drinkRerollReady());

        player.recordDrinkReroll();
        assertFalse(player.drinkRerollReady());
        assertTrue(otherPlayer.drinkRerollReady());
        for (int elapsed = 1; elapsed < 6; elapsed++) {
            player.age = 20 + elapsed;
            assertFalse(player.drinkRerollReady());
        }
        player.age = 26;
        assertTrue(player.drinkRerollReady());

        player.recordDrinkReroll();
        player.age = 31;
        assertFalse(player.drinkRerollReady());
        player.age = 32;
        assertTrue(player.drinkRerollReady());
    }

    @Test
    void snapshotsRevealPreviewThenOnlyTheScoreBeingPresented() {
        Random random = new Random(41869);
        var match = new DrinkMatch(100, DrinkMatch.Difficulty.NORMAL);
        match.openTurn(random);
        var preview = snapshot(match, Phase.TURN_PREVIEW, 0).getAsJsonArray("previewBases");
        assertEquals(3, preview.size());
        assertEquals(preview, snapshot(match, Phase.WAIT_TURN_CONFIRM, 0).getAsJsonArray("previewBases"));
        match.shuffleForPick(random);
        for (Phase phase : new Phase[] {Phase.TURN_SHUFFLE, Phase.WAIT_CUP_ACTION, Phase.WAIT_LIGHT_PICK, Phase.WAIT_PLAYER_PICK}) {
            var hidden = snapshot(match, phase, 0);
            assertFalse(hidden.has("previewBases"));
            assertFalse(hidden.has("femmeDrinkClip"));
            if (phase != Phase.TURN_SHUFFLE) {
                assertEquals(1, hidden.get("cupModeRevision").getAsInt());
                assertEquals(0, hidden.get("litCount").getAsInt());
                assertTrue(hidden.getAsJsonArray("litStrengths").asList().stream().allMatch(value -> value.isJsonNull()));
            }
        }
        match.forceValues(1, 9, 9);
        match.forceMultiplier(3);
        match.forceDrunk(20, 140);
        match.pick(0);
        match.pickFemme(random);
        for (Phase phase : new Phase[] {Phase.FEMME_PICK, Phase.DRINK_ANIMATION}) {
            var state = snapshot(match, phase, 40);
            for (String hidden : new String[] {"previewBases", "playerBase", "femmeBase", "playerDelta", "femmeDelta",
                    "playerNominalDelta", "femmeNominalDelta", "result"}) {
                assertFalse(state.has(hidden), hidden);
            }
            assertEquals(3, state.get("multiplier").getAsInt());
        }
        assertFalse(snapshot(match, Phase.DRINK_ANIMATION, 39).has("eventId"));
        assertTrue(snapshot(match, Phase.DRINK_ANIMATION, 40).has("eventId"));
        var applied = match.commit();

        var left = snapshot(match, Phase.SCORE_LEFT, 0);
        assertEquals(20, left.get("playerDrunk").getAsInt());
        assertEquals(140, left.get("femmeDrunk").getAsInt());
        assertEquals(applied.femmeBase(), left.get("femmeBase").getAsInt());
        assertEquals(applied.femmeDelta(), left.get("femmeDelta").getAsInt());
        assertEquals(27, left.get("femmeNominalDelta").getAsInt());
        assertFalse(left.has("playerBase"));
        assertFalse(left.has("playerDelta"));
        assertFalse(left.has("playerNominalDelta"));
        assertFalse(left.has("result"));

        var right = snapshot(match, Phase.SCORE_RIGHT, 0);
        assertEquals(applied.femmeTotal(), right.get("femmeDrunk").getAsInt());
        assertEquals(20, right.get("playerDrunk").getAsInt());
        assertEquals(1, right.get("playerBase").getAsInt());
        assertEquals(3, right.get("playerDelta").getAsInt());
        assertEquals(3, right.get("playerNominalDelta").getAsInt());
        assertFalse(right.get("playerStrong").getAsBoolean());
        assertEquals(3, right.get("lastMultiplier").getAsInt());
        assertEquals(3, right.get("multiplier").getAsInt());
        assertFalse(right.has("result"));

        var returned = snapshot(match, Phase.SCORE_RETURN, 0);
        assertEquals(applied.playerTotal(), returned.get("playerDrunk").getAsInt());
        assertEquals(applied.femmeTotal(), returned.get("femmeDrunk").getAsInt());
        assertFalse(returned.has("result"));
        assertEquals("FEMME_DEFEAT", snapshot(match, Phase.FEMME_DEFEAT, 0).get("result").getAsString());
    }

    private static JsonObject snapshot(DrinkMatch match, Phase phase, int phaseTick) {
        var result = new JsonObject();
        FemmeServer.describeMatch(result, match, phase, phaseTick);
        return result;
    }

    @Test
    void eventDialogueCanChooseEveryLineExceptThePreviousOne() {
        assertEquals(List.of(
                "저기....좀더 즐겨보지 않을래?",
                "이번엔 도수를 더 늘려서 해보자~?",
                "달링~ 재미없지 않아~~? 더 놀아보자~~"
        ), FemmeServer.EVENT_DIALOGUE);
        int lineCount = 3;
        for (int previous = -1; previous < lineCount; previous++) {
            var selected = new HashSet<Integer>();
            int available = previous < 0 ? lineCount : lineCount - 1;
            for (int draw = 0; draw < available; draw++) {
                int nextDraw = draw;
                int index = FemmeServer.chooseEventDialogue(previous, new Random() {
                    @Override public int nextInt(int bound) {
                        assertEquals(available, bound);
                        return nextDraw;
                    }
                });
                assertTrue(index >= 0 && index < lineCount && index != previous);
                assertTrue(selected.add(index));
            }
            assertEquals(available, selected.size());
        }
    }

    @Test
    void confinementSurvivesRestartAndCountsEachMatchOnce(@TempDir Path world) throws IOException {
        Path file = world.resolve("femme/confinement.json");
        UUID player = UUID.randomUUID();
        var origin = new ConfinementStore.Origin("minecraft:overworld", 12.25, 76, -8.1, 54, 9);
        var entry = ConfinementStore.Entry.begin(origin, GameType.CREATIVE);
        var store = ConfinementStore.load(file);
        assertEquals(FemmeServer.Phase.DOOR_BLOCK, FemmeServer.exitPhase(entry));
        for (int victory = 1; victory <= 3; victory++) {
            var match = new DrinkMatch(100, DrinkMatch.Difficulty.NORMAL);
            var random = new Random(victory);
            match.openTurn(random);
            match.shuffleForPick(random);
            match.forceValues(1, 5, 5);
            match.forceDrunk(0, 149);
            match.pick(0);
            match.pickFemme(random);
            var win = match.commit().outcome();
            assertEquals(DrinkMatch.Outcome.FEMME_DEFEAT, win);
            entry = entry.counted(match, 100, DrinkMatch.Difficulty.NORMAL, win);
            assertSame(entry, entry.counted(match, 100, DrinkMatch.Difficulty.NORMAL, win));
            assertEquals(victory, entry.releaseWins());
            store.put(player, entry);
            store = ConfinementStore.load(file);
            assertEquals(entry, store.get(player));
            assertEquals(victory < 3 ? FemmeServer.Phase.DOOR_BLOCK : FemmeServer.Phase.RELEASE_CINEMATIC,
                    FemmeServer.exitPhase(store.get(player)));
        }
        assertTrue(entry.canRelease());
        var loss = new DrinkMatch(15, DrinkMatch.Difficulty.BABY);
        var random = new Random(4);
        loss.openTurn(random);
        loss.shuffleForPick(random);
        loss.forceValues(9, 1, 1);
        loss.forceDrunk(14, 0);
        loss.pick(0);
        loss.pickFemme(random);
        var result = loss.commit().outcome();
        assertEquals(DrinkMatch.Outcome.PLAYER_DEFEAT, result);
        var afterLoss = entry.counted(loss, 15, DrinkMatch.Difficulty.BABY, result);
        assertTrue(afterLoss.canRelease());
        assertEquals(1, afterLoss.losses());
        assertEquals(origin, afterLoss.origin());
        store.put(player, afterLoss);
        assertEquals(FemmeServer.Phase.RELEASE_CINEMATIC, FemmeServer.exitPhase(ConfinementStore.load(file).get(player)));
        store.remove(player);
        assertNull(ConfinementStore.load(file).get(player));
    }

    @Test
    void legacyEntryKeepsProgressAndRemembersModeOnFirstReconnect(@TempDir Path temporary) throws IOException {
        Path file = temporary.resolve("confinement.json");
        UUID player = UUID.randomUUID(), confinement = UUID.randomUUID();
        Files.writeString(file, """
                {"version":1,"players":{"%s":{"confinementId":"%s",
                "origin":{"dimension":"minecraft:overworld","x":3,"y":60,"z":-10,"yaw":2,"pitch":7},
                "wins":2,"losses":1,"releaseWins":2}}}
                """.formatted(player, confinement));
        var store = ConfinementStore.load(file);
        var old = store.get(player);
        assertNull(old.originalMode());
        assertEquals(500, store.wallet(player).coins());
        store.put(player, old.rememberOriginalMode(GameType.CREATIVE));
        var saved = ConfinementStore.load(file).get(player);
        assertEquals(GameType.CREATIVE, saved.originalMode());
        assertSame(saved, saved.rememberOriginalMode(GameType.SURVIVAL));
        assertEquals(confinement, saved.confinementId());
        assertEquals(old.origin(), saved.origin());
        assertEquals(2, saved.wins());
        assertEquals(1, saved.losses());
        assertEquals(2, saved.releaseWins());
    }

    @Test
    void walletFundsAreGrantedOnceCappedAndSavedPerPlayer(@TempDir Path temporary) throws IOException {
        Path file = temporary.resolve("femme/confinement.json");
        UUID player = UUID.randomUUID(), other = UUID.randomUUID();
        var store = ConfinementStore.load(file);
        var starting = store.wallet(player);
        assertEquals(500, starting.coins());
        assertThrows(IllegalArgumentException.class, () -> starting.changed("unaffordable", -501));

        var exhausted = starting.changed("exhaust", -500);
        assertEquals(0, exhausted.coins());
        assertEquals(-500, exhausted.change());
        store.putWallet(player, exhausted);
        store = ConfinementStore.load(file);
        assertEquals(exhausted, store.wallet(player));
        assertEquals(500, store.wallet(other).coins());
        assertSame(exhausted, exhausted.changed("exhaust", -500));

        var nearlyFull = exhausted.changed("fill", 2_980);
        var full = nearlyFull.changed("confirm", 50);
        assertEquals(3_000, full.coins());
        assertEquals(20, full.change());
        assertEquals(0, full.changed("drink", 500).change());
        store.putWallet(player, full);
        var origin = new ConfinementStore.Origin("minecraft:overworld", 0, 64, 0, 0, 0);
        store.put(player, ConfinementStore.Entry.begin(origin, GameType.SURVIVAL));
        store.remove(player);

        var reloaded = ConfinementStore.load(file);
        assertNull(reloaded.get(player));
        var restored = reloaded.wallet(player);
        assertEquals(full, restored);
        assertSame(restored, restored.changed("confirm", 50));
        assertEquals(500, reloaded.wallet(other).coins());
    }

    @Test
    void malformedStorageIsPreserved(@TempDir Path temporary) throws IOException {
        Path file = temporary.resolve("confinement.json");
        String broken = "{\"version\":1,\"players\":null}";
        Files.writeString(file, broken);
        assertThrows(IOException.class, () -> ConfinementStore.load(file));
        assertEquals(broken, Files.readString(file));
        assertFalse(Files.notExists(file));
    }
}

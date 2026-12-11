package kr.meeor.femme.server;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import net.minecraft.world.level.GameType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Stores confinement continuity and player wallets across all visits to this world. */
final class ConfinementStore {
    record Origin(String dimension, double x, double y, double z, float yaw, float pitch) {
        boolean valid() {
            return dimension != null && !dimension.isBlank() && Double.isFinite(x) && Double.isFinite(y)
                    && Double.isFinite(z) && Float.isFinite(yaw) && Float.isFinite(pitch);
        }
    }

    record Entry(UUID confinementId, Origin origin, int wins, int losses, int releaseWins, UUID lastCountedMatch,
                 String originalGameMode) {
        static Entry begin(Origin origin, GameType gameMode) {
            if (!origin.valid()) throw new IllegalArgumentException("Invalid return point");
            return new Entry(UUID.randomUUID(), origin, 0, 0, 0, null, gameMode.getSerializedName());
        }

        boolean valid() {
            return confinementId != null && origin != null && origin.valid()
                    && wins >= 0 && losses >= 0 && releaseWins >= 0 && releaseWins <= wins
                    && (originalGameMode == null || originalMode() != null);
        }

        GameType originalMode() {
            return originalGameMode == null ? null : GameType.byName(originalGameMode, null);
        }

        Entry rememberOriginalMode(GameType currentMode) {
            if (originalGameMode != null) return this;
            return new Entry(confinementId, origin, wins, losses, releaseWins, lastCountedMatch,
                    currentMode.getSerializedName());
        }

        boolean canRelease() {
            return releaseWins >= 3;
        }

        Entry counted(DrinkMatch match, int max, DrinkMatch.Difficulty difficulty, DrinkMatch.Outcome outcome) {
            if (match.id().equals(lastCountedMatch)) return this;
            return switch (outcome) {
                case CONTINUE, DRAW -> this;
                case FEMME_DEFEAT -> new Entry(confinementId, origin, increment(wins), losses,
                        DrinkMatch.qualifiesForRelease(max, difficulty, outcome) ? increment(releaseWins) : releaseWins,
                        match.id(), originalGameMode);
                case PLAYER_DEFEAT -> new Entry(confinementId, origin, wins, increment(losses), releaseWins, match.id(), originalGameMode);
            };
        }

        private static int increment(int value) {
            return value == Integer.MAX_VALUE ? value : value + 1;
        }
    }

    record Wallet(int coins, String eventId, int change) {
        static final int CAP = 3_000;
        static final Wallet NEW_PLAYER = new Wallet(500, "", 0);

        boolean valid() {
            return coins >= 0 && coins <= CAP && eventId != null && change >= -CAP && change <= CAP;
        }

        Wallet changed(String eventId, int requestedChange) {
            if (this.eventId.equals(eventId)) return this;
            long requestedBalance = (long) coins + requestedChange;
            if (requestedBalance < 0) throw new IllegalArgumentException("Insufficient coins");
            int nextBalance = (int) Math.min(CAP, requestedBalance);
            return new Wallet(nextBalance, eventId, nextBalance - coins);
        }
    }

    private record Document(int version, Map<UUID, Entry> players, Map<UUID, Wallet> wallets) {}

    private static final int FORMAT_VERSION = 1;
    private static final Gson GSON = new Gson();
    private final Path path;
    private Map<UUID, Entry> entries;
    private Map<UUID, Wallet> wallets;

    private ConfinementStore(Path path, Map<UUID, Entry> entries, Map<UUID, Wallet> wallets) {
        this.path = path;
        this.entries = entries;
        this.wallets = wallets;
    }

    static ConfinementStore load(Path file) throws IOException {
        if (Files.notExists(file)) return new ConfinementStore(file, Map.of(), Map.of());
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Document saved = GSON.fromJson(reader, Document.class);
            if (saved == null || saved.version != FORMAT_VERSION || saved.players == null
                    || saved.players.entrySet().stream().anyMatch(e -> e.getKey() == null || e.getValue() == null
                    || !e.getValue().valid())) {
                throw new IOException("Invalid Femme confinement data: " + file);
            }
            var wallets = saved.wallets == null ? Map.<UUID, Wallet>of() : saved.wallets;
            if (wallets.entrySet().stream().anyMatch(e -> e.getKey() == null || e.getValue() == null || !e.getValue().valid())) {
                throw new IOException("Invalid Femme wallet data: " + file);
            }
            return new ConfinementStore(file, saved.players, wallets);
        } catch (JsonParseException badJson) {
            throw new IOException("Cannot read Femme confinement data: " + file, badJson);
        }
    }

    Entry get(UUID player) {
        return entries.get(player);
    }

    Wallet wallet(UUID player) {
        return wallets.getOrDefault(player, Wallet.NEW_PLAYER);
    }

    void putWallet(UUID player, Wallet wallet) throws IOException {
        var next = new LinkedHashMap<>(wallets);
        next.put(player, wallet);
        write(entries, next);
    }

    void put(UUID player, Entry entry) throws IOException {
        var next = new LinkedHashMap<>(entries);
        next.put(player, entry);
        write(next, wallets);
    }

    void remove(UUID player) throws IOException {
        if (!entries.containsKey(player)) return;
        var next = new LinkedHashMap<>(entries);
        next.remove(player);
        write(next, wallets);
    }

    private void write(Map<UUID, Entry> nextEntries, Map<UUID, Wallet> nextWallets) throws IOException {
        Path directory = path.toAbsolutePath().getParent();
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, "confinement-", ".tmp");
        try {
            Files.writeString(temporary, GSON.toJson(new Document(FORMAT_VERSION, nextEntries, nextWallets)), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        entries = nextEntries;
        wallets = nextWallets;
    }
}

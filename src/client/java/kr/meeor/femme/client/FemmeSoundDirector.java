package kr.meeor.femme.client;

import kr.meeor.femme.RoundTimeline;
import kr.meeor.femme.TavernPath;
import kr.meeor.femme.model.FemmeSceneRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;

final class FemmeSoundDirector {
    private static final double SCENE_CUE_GRACE = 0.14;
    private static final double WALK_STEP_SECONDS = 0.34;
    private static final int SCORE_COUNT_START = RoundTimeline.BOARD_GLIDE_TICKS + RoundTimeline.BOARD_PAUSE_TICKS;
    private final ScoreBellProgress score = new ScoreBellProgress();
    private String scene = "";
    private int played;
    private SoundInstance previousBell;
    private SoundInstance latestBell;

    void tick(Minecraft client, FemmeSnapshot state, String scope, String previousPhase) {
        if (!state.active()) return;
        if (!scope.equals(scene)) {
            scene = scope;
            played = 0;
        }
        double seconds = state.seconds();
        boolean paused = client.isPaused();
        if (paused || client.gui.screen() != null) {
            String board = scoreSide(state);
            if (board != null) {
                int step = RoundTimeline.counted(seconds * 20, state.number(board + "Delta", 0));
                scoreNote(client, state, scope, seconds * 20, step, false);
            }
        }

        var cue = new SceneCues(client, seconds, state.number("phaseTick", 0) / 20.0, paused);
        Vec3 feet = client.player.position();
        Vec3 player = feet.add(0, 1.25, 0);
        TableAnchors anchors = state.anchors();
        Vec3 row = anchors == null ? player : anchors.cupRow();
        Vec3 actor = anchors == null ? player : anchors.actor();
        Vec3 stagedActor = actor.add(0, 1.1, 0);
        switch (state.phase()) {
            case "FEMME_SUMMON" -> {
                cue.blocks(0, 8 / 30.0, SoundEvents.ENDER_EYE_LAUNCH, actorPoint(player), .26f, .78f);
                cue.players(1, 1.60, SoundEvents.WOOD_STEP, actorPoint(feet), .26f, .89f);
            }
            case "HAND_GUIDE" -> cue.players(0, 1.00, SoundEvents.WOOL_HIT, handPoint(player), .37f, 1.08f);
            case "CORRIDOR_TRANSITION" -> cue.blocks(0, .18, SoundEvents.AMETHYST_BLOCK_RESONATE, player, .32f, .65f);
            case "CORRIDOR_TRAVEL" -> cue.walk(feet, seconds);
            case "BAR_ARRIVAL" -> {
                cue.blocks(0, .12, SoundEvents.AMETHYST_BLOCK_CHIME, row, .30f, .78f);
                cue.players(1, TavernPath.ARRIVAL_RELEASE_SECONDS, SoundEvents.WOOL_STEP, handPoint(player), .30f, 1.11f);
            }
            case "TURN_SETUP" -> {
                if ("SESSION_SETUP".equals(previousPhase)) {
                    cue.blocks(0, 0, SoundEvents.WOODEN_BUTTON_CLICK_ON, row, .32f, .96f);
                }
            }
            case "TURN_PREVIEW" -> cue.blocks(0, .03, SoundEvents.GLASS_PLACE, row, .34f, 1.25f);
            case "TURN_SHUFFLE" -> {
                cue.blocks(0, 0, SoundEvents.GLASS_STEP, row, .35f, .98f);
                double spread = (RoundTimeline.TURN_GATHER_TICKS + RoundTimeline.TURN_GATHER_HOLD_TICKS) / 20.0;
                cue.blocks(1, spread, SoundEvents.GLASS_HIT, row, .36f, 1.26f);
            }
            case "FEMME_PICK" -> {
                if (state.number("playerSlot", -1) >= 0) {
                    cue.blocks(0, 0, SoundEvents.WOOD_HIT, cupPoint(anchors, state.number("playerSlot", -1), row), .29f, 1.34f);
                }
            }
            case "DRINK_ANIMATION" -> drink(cue, state, row, player, anchors);
            case "FEMME_DEFEAT" -> {
                cue.blocks(0, .20, SoundEvents.NOTE_BLOCK_CHIME.value(), row, .39f, 1.08f);
                cue.players(1, 25 / 30.0, SoundEvents.PLAYER_BURP, stagedActor, .31f, .78f);
                double fall = FemmeSceneRenderer.clipDuration("defeat_vomit");
                cue.players(2, fall + 10 / 30.0, SoundEvents.WOOD_STEP, actor, .34f, .78f);
                cue.players(3, fall + 24 / 30.0, SoundEvents.WOOL_FALL, actor, .55f, .82f);
            }
            case "PLAYER_DEFEAT" -> cue.players(0, FemmeClient.HIT_TIME, SoundEvents.PLAYER_ATTACK_STRONG,
                    handPoint(player), .85f, .72f);
            case "DRAW" -> cue.blocks(0, .24, SoundEvents.NOTE_BLOCK_CHIME.value(), row, .34f, .79f);
            case "PLAYER_RESPAWN_IN_BAR" -> cue.blocks(0, .24, SoundEvents.AMETHYST_BLOCK_CHIME, row, .29f, .95f);
            case "DOOR_BLOCK" -> {
                cue.warp(0, .13, .56, stagedActor, exitPoint(anchors, feet, player));
                cue.players(2, FemmeChoreography.DOOR_HAND_CONTACT, SoundEvents.WOOL_HIT, handPoint(player), .37f, 1.08f);
            }
            case "HAND_GUIDE_BACK" -> {
                if (seconds < TavernPath.GUIDE_BACK_TRAVEL_SECONDS) cue.walk(feet, seconds);
                double release = TavernPath.GUIDE_BACK_TRAVEL_SECONDS + TavernPath.ARRIVAL_RELEASE_SECONDS;
                cue.players(19, release, SoundEvents.WOOL_STEP, handPoint(player), .30f, 1.11f);
                cue.warp(20, 4.19, 4.59, player, stagedActor);
            }
            case "RELEASE_CINEMATIC" -> {
                if ("pass".equals(state.text("releaseMethod", "door"))) {
                    cue.players(0, 18 / 30.0, SoundEvents.BOOK_PAGE_TURN, handPoint(player), .45f, 1.04f);
                    double farewell = FemmeSceneRenderer.clipDuration("rebirth_receive") + 25 / 30.0;
                    cue.blocks(1, farewell, SoundEvents.NOTE_BLOCK_CHIME.value(), stagedActor, .38f, .92f);
                } else {
                    Vec3 door = exitPoint(anchors, feet, player);
                    cue.warp(0, .13, .56, stagedActor, door);
                    cue.blocks(2, FemmeChoreography.DOOR_APPEAR + 25 / 30.0,
                            SoundEvents.NOTE_BLOCK_CHIME.value(), door, .38f, .92f);
                }
            }
            case "RETURN_TO_WORLD" -> cue.blocks(0, .34, SoundEvents.AMETHYST_BLOCK_RESONATE, player, .37f, .91f);
            default -> { }
        }
    }

    void scoreNote(Minecraft client, FemmeSnapshot state, String scope, double elapsed, int visibleStep, boolean visible) {
        String side = scoreSide(state);
        if (side == null || state.anchors() == null) return;
        int delta = state.number(side + "Delta", 0);
        int syncedStep = RoundTimeline.counted(state.number("phaseTick", 0), delta);
        boolean onTime = elapsed <= SCORE_COUNT_START + RoundTimeline.boardCountTicks(delta) + 1;
        int step = score.advance(scope, Math.abs(visibleStep), Math.abs(syncedStep), visible && onTime && !client.isPaused());
        if (step == 0) return;

        float pitch = ScoreBellProgress.pitch(step, delta < 0);
        float volume = .48f - .06f * (pitch - .5f) / 1.5f;
        var manager = client.getSoundManager();
        if (previousBell != null) manager.stop(previousBell);
        previousBell = latestBell;
        latestBell = at(SoundEvents.NOTE_BLOCK_BELL.value(), SoundSource.BLOCKS,
                state.anchors().scoreBoard("player".equals(side)), volume, pitch);
        manager.play(latestBell);
    }

    void clear(Minecraft client) {
        scene = "";
        played = 0;
        score.reset();
        var manager = client.getSoundManager();
        if (previousBell != null) manager.stop(previousBell);
        if (latestBell != null) manager.stop(latestBell);
        previousBell = null;
        latestBell = null;
    }

    void glassLit(Minecraft client, TableAnchors anchors, int slot) {
        if (anchors == null || client.isPaused()) return;
        client.getSoundManager().play(at(SoundEvents.FLINTANDSTEEL_USE, SoundSource.BLOCKS,
                anchors.cup(slot), .27f, 1.12f));
    }

    private static String scoreSide(FemmeSnapshot state) {
        return switch (state.phase()) {
            case "SCORE_LEFT" -> "femme";
            case "SCORE_RIGHT" -> "player";
            default -> null;
        };
    }

    private static void drink(SceneCues cue, FemmeSnapshot state, Vec3 row, Vec3 player, TableAnchors anchors) {
        Vec3 own = cupPoint(anchors, state.number("playerSlot", -1), row);
        cue.blocks(0, .70, SoundEvents.GLASS_HIT, own, .30f, 1.14f);
        cue.blocks(1, 34 / 30.0, SoundEvents.GLASS_HIT, row.lerp(player, .45), .40f, 1.24f);
        cue.players(2, 1.50, SoundEvents.GENERIC_DRINK.value(), player, .42f, .94f);
        boolean strong = "drink_strong".equals(state.text("femmeDrinkClip", ""));
        cue.blocks(3, (strong ? 88 : 89) / 30.0, SoundEvents.GLASS_PLACE, own, .32f, 1.06f);
        if (strong) {
            Vec3 theirs = cupPoint(anchors, state.number("femmeSlot", -1), row);
            cue.blocks(4, 132 / 30.0, SoundEvents.GLASS_PLACE, theirs, .32f, .94f);
        }
    }

    private static Vec3 actorPoint(Vec3 fallback) {
        Vec3 root = FemmeSceneRenderer.actorRootAnchor();
        return root == null ? fallback : root;
    }

    private static Vec3 handPoint(Vec3 fallback) {
        Vec3 hand = FemmeSceneRenderer.handAnchor();
        return hand == null ? fallback : hand;
    }

    private static Vec3 cupPoint(TableAnchors anchors, int slot, Vec3 fallback) {
        return anchors == null || slot < 0 || slot > 2 ? fallback : anchors.cup(slot);
    }

    private static Vec3 exitPoint(TableAnchors anchors, Vec3 feet, Vec3 fallback) {
        return anchors == null || anchors.exit() == null ? fallback : FemmeChoreography.doorStation(anchors, feet).add(0, 1.1, 0);
    }

    private static SimpleSoundInstance at(SoundEvent sound, SoundSource source, Vec3 point, float volume, float pitch) {
        return new SimpleSoundInstance(sound, source, volume, pitch, SoundInstance.createUnseededRandom(), point.x, point.y, point.z);
    }

    private final class SceneCues {
        private final Minecraft client;
        private final double seconds;
        private final double receivedAt;
        private final boolean paused;

        SceneCues(Minecraft client, double seconds, double receivedAt, boolean paused) {
            this.client = client;
            this.seconds = seconds;
            this.receivedAt = receivedAt;
            this.paused = paused;
        }

        void blocks(int id, double beat, SoundEvent sound, Vec3 point, float volume, float pitch) {
            emit(id, beat, sound, SoundSource.BLOCKS, point, volume, pitch);
        }

        void players(int id, double beat, SoundEvent sound, Vec3 point, float volume, float pitch) {
            emit(id, beat, sound, SoundSource.PLAYERS, point, volume, pitch);
        }

        void walk(Vec3 feet, double elapsed) {
            int step = Math.min(17, (int) (elapsed / WALK_STEP_SECONDS));
            players(step, step * WALK_STEP_SECONDS, SoundEvents.WOOD_STEP, feet, .20f, .88f + (step % 2) * .08f);
        }

        void warp(int id, double out, double in, Vec3 start, Vec3 end) {
            blocks(id, out, SoundEvents.ENDER_PEARL_THROW, start, .32f, .72f);
            blocks(id + 1, in, SoundEvents.ENDERMAN_TELEPORT, end, .40f, 1.19f);
        }

        private void emit(int id, double beat, SoundEvent sound, SoundSource source, Vec3 point, float volume, float pitch) {
            int flag = 1 << id;
            if (seconds < beat || (played & flag) != 0) return;
            played |= flag;
            if (!paused && receivedAt <= beat && seconds - beat < SCENE_CUE_GRACE) {
                client.getSoundManager().play(at(sound, source, point, volume, pitch));
            }
        }
    }
}

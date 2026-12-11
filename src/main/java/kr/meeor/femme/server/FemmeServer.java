package kr.meeor.femme.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import kr.meeor.femme.FemmeMod;
import kr.meeor.femme.FemmeNet;
import kr.meeor.femme.RoundTimeline;
import kr.meeor.femme.Tavern;
import kr.meeor.femme.TavernPath;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;

/** Authoritative player sessions. All entry points run on the logical server thread. */
public final class FemmeServer {
    enum Phase {
        IDLE(-1), ENTRY_PREPARE(60), FEMME_SUMMON(43), HAND_GUIDE(70), CORRIDOR_TRANSITION(30), CORRIDOR_READY(100),
        CORRIDOR_TRAVEL(112), BAR_ARRIVAL(80), SESSION_SETUP(-1), EVENT_REVEAL(24), WAIT_EVENT_CONFIRM(-1), TURN_SETUP(9),
        TURN_PREVIEW(RoundTimeline.TURN_PREVIEW_TICKS), WAIT_TURN_CONFIRM(-1), TURN_SHUFFLE(RoundTimeline.TURN_SHUFFLE_TICKS),
        WAIT_CUP_ACTION(-1), WAIT_LIGHT_PICK(-1), WAIT_PLAYER_PICK(-1), FEMME_PICK(21), DRINK_ANIMATION(74),
        SCORE_LEFT(-1), SCORE_RIGHT(-1), SCORE_RETURN(RoundTimeline.SCORE_RETURN_TICKS),
        FEMME_DEFEAT(70), PLAYER_DEFEAT(64),
        DRAW(32), DRAW_RESTART(10), BAR_FREE_ROAM(-1), PLAYER_RESPAWN_IN_BAR(12), DOOR_BLOCK(104),
        HAND_GUIDE_BACK(98), RELEASE_CINEMATIC(54), RETURN_TO_WORLD(16), DEBUG_PREVIEW(60);

        final int ticks;

        Phase(int ticks) {
            this.ticks = ticks;
        }

        boolean seated() {
            return switch (this) {
                case SESSION_SETUP, EVENT_REVEAL, WAIT_EVENT_CONFIRM, TURN_SETUP, TURN_PREVIEW, WAIT_TURN_CONFIRM,
                        TURN_SHUFFLE, WAIT_CUP_ACTION, WAIT_LIGHT_PICK, WAIT_PLAYER_PICK, FEMME_PICK,
                        DRINK_ANIMATION, SCORE_LEFT, SCORE_RIGHT, SCORE_RETURN, FEMME_DEFEAT, PLAYER_DEFEAT,
                        DRAW, DRAW_RESTART -> true;
                default -> false;
            };
        }

        boolean locked() {
            return switch (this) {
                case IDLE, BAR_FREE_ROAM, SESSION_SETUP, WAIT_EVENT_CONFIRM, TURN_SETUP, TURN_PREVIEW, WAIT_TURN_CONFIRM,
                        TURN_SHUFFLE, WAIT_LIGHT_PICK, WAIT_PLAYER_PICK -> false;
                default -> true;
            };
        }

        boolean entry() {
            return switch (this) {
                case ENTRY_PREPARE, FEMME_SUMMON, HAND_GUIDE, CORRIDOR_TRANSITION, CORRIDOR_READY,
                        CORRIDOR_TRAVEL, BAR_ARRIVAL -> true;
                default -> false;
            };
        }

        boolean turnEvent() {
            return this == EVENT_REVEAL || this == WAIT_EVENT_CONFIRM;
        }

        boolean cupAction() {
            return this == WAIT_CUP_ACTION || this == WAIT_LIGHT_PICK || this == WAIT_PLAYER_PICK;
        }
    }

    private enum PreviewAction {
        ACCEPT_EFFECT("accept_effect", Phase.WAIT_EVENT_CONFIRM), REROLL_EFFECT("reroll_effect", Phase.WAIT_EVENT_CONFIRM),
        CONFIRM("confirm", Phase.WAIT_TURN_CONFIRM), REROLL("reroll", Phase.WAIT_TURN_CONFIRM);

        final String command;
        final Phase phase;

        PreviewAction(String command, Phase phase) {
            this.command = command;
            this.phase = phase;
        }
    }

    static final class Session {
        ConfinementStore.Entry entry;
        Phase phase = Phase.IDLE;
        int phaseTick;
        int phaseTicks;
        int eventDialogue = -1;
        long age;
        long revision;
        private long nextDrinkRerollAge;
        long nextDrinkRewardAttempt;
        int max = DrinkMatch.DEFAULT_MAX;
        DrinkMatch.Difficulty difficulty = DrinkMatch.Difficulty.EASY;
        DrinkMatch match;
        ConfinementStore.Wallet walletBeforeDrink;
        boolean clientReady;
        boolean corridorReady;
        boolean scriptedDeath;
        boolean deathIssued;
        boolean exitWasNear;
        Tavern.Door sideDoor;
        boolean error;
        boolean returning;
        Vec3 lockPoint;
        float lockYaw;
        float lockPitch;
        HeldPass entryPass;
        HeldPass returnPass;
        String debugClip;
        String debugEffect;

        Session(ConfinementStore.Entry entry) {
            this.entry = entry;
        }

        boolean drinkRerollReady() {
            return age >= nextDrinkRerollAge;
        }

        void recordDrinkReroll() {
            nextDrinkRerollAge = age + RoundTimeline.TABLE_USE_COOLDOWN_TICKS;
        }
    }

    private record HeldPass(InteractionHand hand, int slot, ItemStack expected) {
        static HeldPass remember(ServerPlayer player, InteractionHand hand) {
            return new HeldPass(hand, player.getInventory().getSelectedSlot(), player.getItemInHand(hand).copyWithCount(1));
        }

        boolean matches(ServerPlayer player) {
            return (hand == InteractionHand.OFF_HAND || player.getInventory().getSelectedSlot() == slot)
                    && ItemStack.isSameItemSameComponents(player.getItemInHand(hand), expected);
        }

        void consume(ServerPlayer player) {
            player.getItemInHand(hand).shrink(1);
            player.inventoryMenu.broadcastChanges();
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("FemmeServer");
    private static final int DRINK_REACTION_TICK = 40;
    private static final int STRONG_DRINK_TICKS = 103;
    static final List<String> EVENT_DIALOGUE = List.of(
            "저기....좀더 즐겨보지 않을래?",
            "이번엔 도수를 더 늘려서 해보자~?",
            "달링~ 재미없지 않아~~? 더 놀아보자~~"
    );
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();
    private static final RandomGenerator RANDOM = RandomGenerator.getDefault();
    private static final RandomGenerator SHUFFLE_RANDOM = new SecureRandom();
    private static ConfinementStore storage;

    private FemmeServer() {}

    public static void init() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            try {
                storage = ConfinementStore.load(server.getWorldPath(LevelResource.ROOT).resolve("femme/confinement.json"));
            } catch (IOException failure) {
                storage = null;
                LOGGER.error("Could not open Femme confinement data", failure);
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            SESSIONS.clear();
            storage = null;
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.player;
            if (storage == null) return;
            ConfinementStore.Entry record = storage.get(player.getUUID());
            if (record == null) return;
            Session session = new Session(record.rememberOriginalMode(player.gameMode()));
            SESSIONS.put(player.getUUID(), session);
            if (session.entry != record && !persist(player, session.entry)) {
                session.error = true;
                return;
            }
            if (player.isAlive()) restoreTavern(player, session);
            else {
                session.phase = Phase.PLAYER_DEFEAT;
                session.deathIssued = true;
                if (Tavern.contains(player)) forceTavernSurvival(player);
                setImmediateRespawn(player, false);
            }
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayer player = handler.player;
            Session removed = SESSIONS.remove(player.getUUID());
            if (removed != null && Tavern.contains(player)) Tavern.closeEntrance(player);
            if (removed != null && removed.phase.entry() && !Tavern.contains(player) && clearEntry(player)) {
                restoreOriginalMode(player, removed.entry);
            }
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            Session session = current(newPlayer);
            if (session == null || session.error) return;
            if (!alive) restoreTavern(newPlayer, session);
            else if (Tavern.contains(newPlayer)) forceTavernSurvival(newPlayer);
        });
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (!(entity instanceof ServerPlayer player)) return true;
            Session session = current(player);
            return session == null || session.scriptedDeath || !session.phase.locked();
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (!(entity instanceof ServerPlayer player)) return;
            Session session = current(player);
            if (session != null) {
                if (session.entryPass != null) {
                    SESSIONS.remove(player.getUUID());
                    setImmediateRespawn(player, player.level().getGameRules().get(GameRules.IMMEDIATE_RESPAWN));
                    push(player, null);
                    return;
                }
                session.deathIssued = true;
                session.match = null;
                session.returnPass = null;
                setImmediateRespawn(player, false);
                push(player, session);
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(FemmeServer::tick);
        FemmeCommands.register();
    }

    public static boolean confined(ServerPlayer player) {
        return SESSIONS.containsKey(player.getUUID());
    }

    public static boolean locked(ServerPlayer player) {
        Session session = current(player);
        return session != null && player.isAlive() && session.phase.locked();
    }

    public static boolean seated(ServerPlayer player) {
        Session session = current(player);
        return session != null && player.isAlive() && session.phase.seated();
    }

    public static boolean enter(ServerPlayer player, InteractionHand hand) {
        if (storage == null || confined(player) || !player.isAlive() || player.isSpectator()
                || player.level().getServer().isHardcore() || !FemmeNet.compatible(player)
                || !player.getItemInHand(hand).is(FemmeMod.HELL_PASS)) return false;
        if (!Tavern.prepare(player)) return false;
        Tavern.warmArrival(player);
        var origin = new ConfinementStore.Origin(player.level().dimension().identifier().toString(),
                player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
        var record = ConfinementStore.Entry.begin(origin, player.gameMode());
        var session = new Session(record);
        session.entryPass = HeldPass.remember(player, hand);
        SESSIONS.put(player.getUUID(), session);
        setImmediateRespawn(player, false);
        phase(player, session, Phase.ENTRY_PREPARE);
        return true;
    }

    public static boolean door(ServerPlayer player) {
        Session session = current(player);
        if (session == null || session.phase != Phase.BAR_FREE_ROAM || !player.isAlive()
                || !Tavern.contains(player) || !Tavern.atExit(player)) return false;
        phase(player, session, exitPhase(session.entry));
        return true;
    }

    public static boolean sit(ServerPlayer player) {
        Session session = current(player);
        if (session == null || session.phase != Phase.BAR_FREE_ROAM || !player.isAlive()
                || !Tavern.canSit(player) || !Tavern.seat(player)) return false;
        session.match = null;
        phase(player, session, Phase.SESSION_SETUP);
        return true;
    }

    static Phase exitPhase(ConfinementStore.Entry record) {
        return record.canRelease() ? Phase.RELEASE_CINEMATIC : Phase.DOOR_BLOCK;
    }

    public static boolean rebirth(ServerPlayer player, InteractionHand hand) {
        Session session = current(player);
        if (session == null || session.phase != Phase.BAR_FREE_ROAM || !player.isAlive() || !Tavern.contains(player)
                || !Tavern.canGivePass(player) || !player.getItemInHand(hand).is(FemmeMod.REBIRTH_PASS)) return false;
        session.returnPass = HeldPass.remember(player, hand);
        phase(player, session, Phase.RELEASE_CINEMATIC, 79);
        return true;
    }

    public static void action(ServerPlayer player, String action, int value) {
        Session session = current(player);
        if (action.equals("sync")) {
            push(player, session);
            return;
        }
        if (session == null || !player.isAlive()) return;
        switch (action) {
            case "ready" -> {
                if (session.phase == Phase.ENTRY_PREPARE) session.clientReady = true;
            }
            case "setup_max" -> {
                if (session.phase == Phase.SESSION_SETUP && DrinkMatch.validMax(value)) {
                    session.max = value;
                    push(player, session);
                }
            }
            case "setup_difficulty" -> {
                var choices = DrinkMatch.Difficulty.values();
                if (session.phase == Phase.SESSION_SETUP && value >= 0 && value < choices.length) {
                    session.difficulty = choices[value];
                    push(player, session);
                }
            }
            case "start" -> {
                if (session.phase == Phase.SESSION_SETUP && Tavern.contains(player)) {
                    forceTavernSurvival(player);
                    if (player.gameMode() != GameType.SURVIVAL) {
                        notice(player, "서버에서 서바이벌로 전환할 수 없어 대결을 시작하지 못했습니다.");
                        return;
                    }
                    notice(player, "술 대결 패배 시 실제로 사망합니다. 아이템과 경험치에는 현재 월드 규칙이 적용됩니다.");
                    beginMatch(player, session, false);
                }
            }
            case "exit_setup" -> {
                if (session.phase == Phase.SESSION_SETUP) phase(player, session, Phase.BAR_FREE_ROAM);
            }
            case "resource_error" -> {
                if (session.phase.entry()) abortEntry(player, session, "모델이나 술집을 표시할 수 없어 입장을 취소했습니다.");
                else {
                    session.match = null;
                    session.returnPass = null;
                    phase(player, session, Phase.BAR_FREE_ROAM);
                }
            }
            default -> {
                if (action.startsWith("pick:")) pick(player, session, action, value);
                else if (action.startsWith("light:")) lightGlass(player, session, action, value);
                else if (action.startsWith("cup_mode:")) chooseCupMode(player, session, action, value);
                else if (session.phase == Phase.CORRIDOR_READY
                        && action.equals("ready_corridor:" + session.entry.confinementId()) && Tavern.contains(player)) {
                    session.corridorReady = true;
                } else if (value == 0) {
                    for (PreviewAction choice : PreviewAction.values()) {
                        if (action.startsWith(choice.command + ":")) {
                            decidePreview(player, session, action, choice);
                            break;
                        }
                    }
                }
            }
        }
    }

    private static void decidePreview(ServerPlayer player, Session session, String action, PreviewAction choice) {
        if (session.phase != choice.phase || session.match == null || !Tavern.contains(player)) return;
        if (choice == PreviewAction.REROLL && !session.drinkRerollReady()) return;
        DrinkMatch match = session.match;
        String turnKey = match.id() + ":" + match.turn();
        String scope = turnKey + ":" + match.previewRevision();
        if (!action.equals(choice.command + ":" + scope)) {
            push(player, session);
            return;
        }
        if (choice.phase == Phase.WAIT_EVENT_CONFIRM && !match.effectRerollAvailable()) return;
        if (choice == PreviewAction.ACCEPT_EFFECT) {
            phase(player, session, Phase.TURN_SETUP);
            return;
        }
        if (choice == PreviewAction.CONFIRM) {
            if (changeWallet(player, turnKey + ":confirm", DrinkMatch.CONFIRM_REWARD)) {
                match.shuffleForPick(SHUFFLE_RANDOM);
                phase(player, session, Phase.TURN_SHUFFLE);
            }
            return;
        }
        long price = choice == PreviewAction.REROLL_EFFECT ? DrinkMatch.EFFECT_REROLL_PRICE : match.rerollPrice();
        if (price > wallet(player).coins()) {
            push(player, session);
            return;
        }
        if (price > 0 && !changeWallet(player, turnKey + ":" + choice.command + ":" + match.previewRevision(), -(int) price)) return;
        if (choice == PreviewAction.REROLL_EFFECT) {
            match.rerollEffect(SHUFFLE_RANDOM);
        } else {
            match.reroll(SHUFFLE_RANDOM);
            session.recordDrinkReroll();
        }
        push(player, session);
    }

    private static void chooseCupMode(ServerPlayer player, Session session, String action, int mode) {
        DrinkMatch match = session.match;
        if (match == null || !session.phase.cupAction()) return;
        String expected = "cup_mode:" + match.id() + ":" + match.turn() + ":" + match.cupModeRevision();
        if (!action.equals(expected) || !Tavern.nearTable(player)) {
            push(player, session);
            return;
        }
        Phase next = null;
        if (session.phase == Phase.WAIT_CUP_ACTION) {
            if (mode == 1 && canLight(player, match)) next = Phase.WAIT_LIGHT_PICK;
            else if (mode == 2) next = Phase.WAIT_PLAYER_PICK;
        } else if (mode == 0) {
            next = Phase.WAIT_CUP_ACTION;
        }
        if (next == null) push(player, session);
        else enterCupMode(player, session, next);
    }

    private static boolean canLight(ServerPlayer player, DrinkMatch match) {
        int price = match.lightPrice();
        return price > 0 && price <= wallet(player).coins();
    }

    private static void enterCupMode(ServerPlayer player, Session session, Phase next) {
        session.match.advanceCupModeRevision();
        phase(player, session, next);
    }

    private static void pick(ServerPlayer player, Session session, String action, int slot) {
        if (session.phase != Phase.WAIT_PLAYER_PICK || session.match == null) {
            if (session.phase.cupAction()) push(player, session);
            return;
        }
        var match = session.match;
        String expected = "pick:" + match.id() + ":" + match.turn() + ":" + match.cupModeRevision();
        if (!action.equals(expected) || slot < 0 || slot > 2 || !Tavern.canPick(player, slot) || !match.pick(slot)) {
            push(player, session);
            return;
        }
        match.pickFemme(RANDOM);
        phase(player, session, Phase.FEMME_PICK);
    }

    private static void lightGlass(ServerPlayer player, Session session, String action, int slot) {
        if (session.phase != Phase.WAIT_LIGHT_PICK || session.match == null) {
            if (session.phase.cupAction()) push(player, session);
            return;
        }
        DrinkMatch match = session.match;
        String turnKey = match.id() + ":" + match.turn();
        int price = match.lightPrice();
        if (!action.equals("light:" + turnKey + ":" + match.litCount() + ":" + match.cupModeRevision()) || !match.canLight(slot)
                || !Tavern.canPick(player, slot) || price > wallet(player).coins()) {
            push(player, session);
            return;
        }
        if (!changeWallet(player, turnKey + ":light:" + slot, -price)) return;
        match.light(slot);
        enterCupMode(player, session, Phase.WAIT_CUP_ACTION);
    }

    private static void tick(MinecraftServer server) {
        for (UUID id : new ArrayList<>(SESSIONS.keySet())) {
            Session session = SESSIONS.get(id);
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (session == null || player == null || session.error) continue;
            boolean inTavern = Tavern.contains(player);
            if (inTavern && !session.returning) forceTavernSurvival(player);
            if (!player.isAlive() || session.deathIssued) continue;
            session.age++;
            session.phaseTick++;
            if (!session.phase.entry() && !session.returning && !inTavern) {
                restoreTavern(player, session);
                continue;
            }

            switch (session.phase) {
                case ENTRY_PREPARE -> {
                    pin(player, session);
                    if (session.clientReady) phase(player, session, Phase.FEMME_SUMMON);
                    else if (done(session)) abortEntry(player, session, "클라이언트 준비 시간이 초과되어 입장을 취소했습니다.");
                }
                case FEMME_SUMMON -> {
                    pin(player, session);
                    if (done(session)) phase(player, session, Phase.HAND_GUIDE);
                }
                case HAND_GUIDE -> {
                    pin(player, session);
                    if (done(session)) phase(player, session, Phase.CORRIDOR_TRANSITION);
                }
                case CORRIDOR_TRANSITION -> {
                    Tavern.approachTransition(player, session.lockPoint, session.lockYaw, progress(session));
                    if (done(session)) enterCorridor(player, session);
                }
                case CORRIDOR_READY -> {
                    pin(player, session);
                    if (session.corridorReady) phase(player, session, Phase.CORRIDOR_TRAVEL);
                    else if (done(session)) abortEntry(player, session, "복도를 표시할 준비가 끝나지 않아 입장을 취소했습니다.");
                }
                case CORRIDOR_TRAVEL -> {
                    Tavern.guide(player, progress(session));
                    if (done(session)) phase(player, session, Phase.BAR_ARRIVAL);
                }
                case BAR_ARRIVAL -> {
                    Tavern.arrive(player, progress(session));
                    if (done(session)) phase(player, session, Phase.BAR_FREE_ROAM);
                }
                case SESSION_SETUP, WAIT_EVENT_CONFIRM, WAIT_TURN_CONFIRM, WAIT_CUP_ACTION,
                        WAIT_LIGHT_PICK, WAIT_PLAYER_PICK -> pin(player, session);
                case EVENT_REVEAL -> {
                    pin(player, session);
                    if (done(session)) phase(player, session, Phase.WAIT_EVENT_CONFIRM);
                }
                case TURN_SETUP -> {
                    pin(player, session);
                    if (done(session)) phase(player, session, Phase.TURN_PREVIEW);
                }
                case TURN_PREVIEW -> {
                    pin(player, session);
                    if (done(session)) phase(player, session, Phase.WAIT_TURN_CONFIRM);
                }
                case TURN_SHUFFLE -> {
                    pin(player, session);
                    if (done(session)) phase(player, session, Phase.WAIT_CUP_ACTION);
                }
                case FEMME_PICK -> {
                    pin(player, session);
                    if (done(session)) {
                        phase(player, session, Phase.DRINK_ANIMATION,
                                session.match.femmeWillDrinkStrong() ? STRONG_DRINK_TICKS : Phase.DRINK_ANIMATION.ticks);
                    }
                }
                case DRINK_ANIMATION -> {
                    pin(player, session);
                    if (session.phaseTick == DRINK_REACTION_TICK) push(player, session);
                    if (done(session) && session.age >= session.nextDrinkRewardAttempt) finishDrinking(player, session);
                }
                case SCORE_LEFT -> {
                    pin(player, session);
                    if (done(session)) {
                        phase(player, session, Phase.SCORE_RIGHT, RoundTimeline.boardTicks(session.match.applied().playerDelta()));
                    }
                }
                case SCORE_RIGHT -> {
                    pin(player, session);
                    if (session.phaseTick == RoundTimeline.BOARD_GLIDE_TICKS + RoundTimeline.BOARD_PAUSE_TICKS) {
                        session.walletBeforeDrink = null;
                        push(player, session);
                    }
                    if (done(session)) phase(player, session, Phase.SCORE_RETURN);
                }
                case SCORE_RETURN -> {
                    pin(player, session);
                    if (done(session)) finishTurn(player, session);
                }
                case FEMME_DEFEAT -> {
                    pin(player, session);
                    if (done(session)) phase(player, session, Phase.BAR_FREE_ROAM);
                }
                case PLAYER_DEFEAT -> {
                    pin(player, session);
                    if (done(session)) scriptedDeath(player, session);
                }
                case DRAW -> {
                    pin(player, session);
                    if (done(session)) beginMatch(player, session, true);
                }
                case DRAW_RESTART -> {
                    pin(player, session);
                    if (done(session)) openTurnPresentation(player, session);
                }
                case BAR_FREE_ROAM -> {
                    boolean near = Tavern.atExit(player);
                    if (near && !session.exitWasNear) door(player);
                    session.exitWasNear = near;
                    if (session.phase == Phase.BAR_FREE_ROAM) updateSideDoor(player, session);
                }
                case PLAYER_RESPAWN_IN_BAR -> {
                    pin(player, session);
                    if (done(session)) phase(player, session, Phase.BAR_FREE_ROAM);
                }
                case DOOR_BLOCK -> {
                    pin(player, session);
                    if (done(session)) phase(player, session, Phase.HAND_GUIDE_BACK);
                }
                case HAND_GUIDE_BACK -> {
                    double walking = Math.min(1.0, session.phaseTick / (20.0 * TavernPath.GUIDE_BACK_TRAVEL_SECONDS));
                    Tavern.guideBack(player, session.lockPoint, session.lockYaw, walking);
                    if (done(session)) phase(player, session, Phase.BAR_FREE_ROAM);
                }
                case RELEASE_CINEMATIC -> {
                    pin(player, session);
                    if (done(session)) phase(player, session, Phase.RETURN_TO_WORLD);
                }
                case RETURN_TO_WORLD -> {
                    pin(player, session);
                    if (done(session)) finishReturn(player, session);
                }
                case DEBUG_PREVIEW -> {
                    pin(player, session);
                    if (done(session)) phase(player, session, Phase.BAR_FREE_ROAM);
                }
                case IDLE -> { }
            }
        }
    }

    private static boolean done(Session session) {
        return session.phaseTicks >= 0 && session.phaseTick >= session.phaseTicks;
    }

    private static double progress(Session session) {
        return Math.min(1.0, session.phaseTick / (double) session.phaseTicks);
    }

    private static void beginMatch(ServerPlayer player, Session session, boolean draw) {
        session.match = new DrinkMatch(session.max, session.difficulty);
        session.match.openTurn(RANDOM);
        if (draw) phase(player, session, Phase.DRAW_RESTART);
        else openTurnPresentation(player, session);
    }

    private static void openTurnPresentation(ServerPlayer player, Session session) {
        if (session.match.effectRerollAvailable()) {
            session.eventDialogue = chooseEventDialogue(session.eventDialogue, RANDOM);
            phase(player, session, Phase.EVENT_REVEAL);
        } else {
            phase(player, session, Phase.TURN_SETUP);
        }
    }

    static int chooseEventDialogue(int previousIndex, RandomGenerator random) {
        if (previousIndex < 0) return random.nextInt(EVENT_DIALOGUE.size());
        int next = random.nextInt(EVENT_DIALOGUE.size() - 1);
        return next < previousIndex ? next : next + 1;
    }

    private static void finishDrinking(ServerPlayer player, Session session) {
        DrinkMatch match = session.match;
        var previousWallet = wallet(player);
        String rewardEvent = match.id() + ":" + match.turn() + ":drink";
        if (!changeWallet(player, rewardEvent, match.playerDrinkReward())) {
            session.nextDrinkRewardAttempt = session.age + 20;
            return;
        }
        session.walletBeforeDrink = previousWallet;
        var applied = match.commit();
        phase(player, session, Phase.SCORE_LEFT, RoundTimeline.boardTicks(applied.femmeDelta()));
    }

    private static void finishTurn(ServerPlayer player, Session session) {
        var applied = session.match.applied();
        var next = session.entry.counted(session.match, session.max, session.difficulty, applied.outcome());
        if (next != session.entry) {
            if (!persist(player, next)) {
                session.match = null;
                phase(player, session, Phase.BAR_FREE_ROAM);
                return;
            }
            session.entry = next;
        }

        switch (applied.outcome()) {
            case CONTINUE -> {
                session.match.openTurn(RANDOM);
                openTurnPresentation(player, session);
            }
            case FEMME_DEFEAT -> phase(player, session, Phase.FEMME_DEFEAT);
            case PLAYER_DEFEAT -> phase(player, session, Phase.PLAYER_DEFEAT);
            case DRAW -> phase(player, session, Phase.DRAW);
        }
    }

    private static void scriptedDeath(ServerPlayer player, Session session) {
        if (session.deathIssued) return;
        if (player.gameMode() != GameType.SURVIVAL) {
            phase(player, session, Phase.BAR_FREE_ROAM);
            notice(player, "게임 모드가 바뀌어 사망 연출을 종료했습니다.");
            return;
        }
        session.deathIssued = true;
        session.scriptedDeath = true;
        setImmediateRespawn(player, false);
        try {
            player.kill(player.level());
        } finally {
            session.scriptedDeath = false;
        }
        if (player.isAlive()) {
            session.deathIssued = false;
            phase(player, session, Phase.BAR_FREE_ROAM);
            notice(player, "다른 서버 설정이 사망을 막아 경기 연출을 종료했습니다.");
        }
    }

    private static void enterCorridor(ServerPlayer player, Session session) {
        HeldPass pass = session.entryPass;
        if (pass == null || !pass.matches(player)) {
            abortEntry(player, session, "지옥 출입증을 확인할 수 없어 입장을 취소했습니다.");
        } else if (!persist(player, session.entry)) {
            abortEntry(player, session, "술집 입장을 저장하지 못해 출입증을 사용하지 않았습니다.");
        } else if (!Tavern.enter(player)) {
            abortEntry(player, session, "복도에 입장할 수 없어 입장을 취소했습니다.");
        } else if (!pass.matches(player)) {
            abortEntry(player, session, "이동 중 지옥 출입증이 바뀌어 입장을 취소했습니다.");
        } else {
            pass.consume(player);
            session.entryPass = null;
            forceTavernSurvival(player);
            phase(player, session, Phase.CORRIDOR_READY);
        }
    }

    private static void restoreTavern(ServerPlayer player, Session session) {
        session.match = null;
        session.deathIssued = false;
        session.returnPass = null;
        setImmediateRespawn(player, false);
        if (Tavern.prepare(player) && Tavern.roam(player)) {
            session.error = false;
            forceTavernSurvival(player);
            phase(player, session, Phase.PLAYER_RESPAWN_IN_BAR);
        } else if (!session.error) {
            session.error = true;
            LOGGER.warn("Could not restore Femme room for {}", player.getUUID());
            notice(player, "술집을 다시 열지 못했습니다. 관리자에게 /femme cancel을 요청하세요.");
            phase(player, session, Phase.IDLE);
        }
    }

    static boolean stop(ServerPlayer player) {
        Session session = current(player);
        if (session == null || !player.isAlive()) return false;
        return returnToOrigin(player, session, false);
    }

    private static void abortEntry(ServerPlayer player, Session session, String reason) {
        if (!stop(player)) {
            if (Tavern.contains(player) && session.entryPass == null) {
                restoreTavern(player, session);
            } else {
                session.error = true;
                phase(player, session, Phase.IDLE);
            }
        }
        notice(player, reason);
    }

    private static void finishReturn(ServerPlayer player, Session session) {
        if (!returnToOrigin(player, session, true)) {
            session.returnPass = null;
            if (!session.error) phase(player, session, Phase.BAR_FREE_ROAM);
        }
    }

    private static boolean returnToOrigin(ServerPlayer player, Session session, boolean consumePass) {
        HeldPass pass = consumePass ? session.returnPass : null;
        if (pass != null && !pass.matches(player)) {
            notice(player, "환생증을 확인할 수 없어 귀환이 취소되었습니다.");
            return false;
        }
        var origin = session.entry.origin();
        Identifier dimension = Identifier.tryParse(origin.dimension());
        ServerLevel level = dimension == null ? null : player.level().getServer()
                .getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
        Vec3 target = level == null ? null : safePoint(player, level, origin);
        boolean stillAtOrigin = level != null && player.level() == level
                && player.position().distanceToSqr(new Vec3(origin.x(), origin.y(), origin.z())) < 0.09;
        if (!stillAtOrigin && (target == null || !player.teleportTo(level, target.x, target.y, target.z,
                Set.of(), origin.yaw(), origin.pitch(), true))) {
            notice(player, "원래 위치 주변의 안전한 복귀 지점을 찾지 못했습니다.");
            return false;
        }
        if (pass != null && !pass.matches(player)) {
            restoreTavern(player, session);
            notice(player, "이동 중 환생증이 바뀌어 귀환을 취소했습니다.");
            return false;
        }
        session.returning = true;
        if (!clearEntry(player)) {
            session.returning = false;
            restoreTavern(player, session);
            return false;
        }
        if (pass != null) pass.consume(player);
        SESSIONS.remove(player.getUUID());
        restoreOriginalMode(player, session.entry);
        Tavern.cleanup(player);
        setImmediateRespawn(player, player.level().getGameRules().get(GameRules.IMMEDIATE_RESPAWN));
        push(player, null);
        return true;
    }

    private static Vec3 safePoint(ServerPlayer player, ServerLevel target, ConfinementStore.Origin origin) {
        Vec3 exact = new Vec3(origin.x(), origin.y(), origin.z());
        if (safe(player, target, exact)) return exact;
        BlockPos center = BlockPos.containing(exact);
        for (BlockPos candidate : BlockPos.withinBoxByManhattanDistance(center, 3, 4, 3)) {
            Vec3 point = Vec3.atBottomCenterOf(candidate);
            if (safe(player, target, point)) return point;
        }
        return null;
    }

    private static boolean safe(ServerPlayer player, ServerLevel level, Vec3 position) {
        BlockPos feet = BlockPos.containing(position);
        if (!level.getWorldBorder().isWithinBounds(feet) || !level.getFluidState(feet).isEmpty()
                || !level.getFluidState(feet.above()).isEmpty()) return false;
        AABB body = player.getBoundingBox().move(position.subtract(player.position()));
        return level.noCollision(player, body) && !level.noCollision(player, body.move(0, -0.24, 0));
    }

    private static void forceTavernSurvival(ServerPlayer player) {
        if (player.gameMode() != GameType.SURVIVAL) player.setGameMode(GameType.SURVIVAL);
    }

    private static void restoreOriginalMode(ServerPlayer player, ConfinementStore.Entry entry) {
        GameType original = entry.originalMode();
        if (original != null && player.gameMode() != original) player.setGameMode(original);
    }

    private static void setImmediateRespawn(ServerPlayer player, boolean immediate) {
        player.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.IMMEDIATE_RESPAWN, immediate ? 1 : 0));
    }

    private static void pin(ServerPlayer player, Session session) {
        player.setDeltaMovement(Vec3.ZERO);
        player.resetFallDistance();
        if (session.lockPoint != null && player.position().distanceToSqr(session.lockPoint) > 0.0004) {
            player.connection.teleport(session.lockPoint.x, session.lockPoint.y, session.lockPoint.z,
                    session.phase.locked() ? session.lockYaw : player.getYRot(),
                    session.phase.locked() ? session.lockPitch : player.getXRot());
        }
    }

    private static void phase(ServerPlayer player, Session session, Phase phase) {
        phase(player, session, phase, phase.ticks);
    }

    private static void updateSideDoor(ServerPlayer player, Session session) {
        if (session.sideDoor != null && Tavern.nearDoor(player, session.sideDoor, true)) return;
        if (Tavern.nearDoor(player, Tavern.Door.RESTROOM, false)) session.sideDoor = Tavern.Door.RESTROOM;
        else if (Tavern.nearDoor(player, Tavern.Door.FEMME_ROOM, false)) session.sideDoor = Tavern.Door.FEMME_ROOM;
        else session.sideDoor = null;
        if (session.sideDoor != null) Tavern.showDoorNotice(player, session.sideDoor);
    }

    private static void phase(ServerPlayer player, Session session, Phase phase, int ticks) {
        session.phase = phase;
        session.phaseTick = 0;
        session.phaseTicks = ticks;
        session.lockPoint = player.position();
        session.lockYaw = player.getYRot();
        session.lockPitch = player.getXRot();
        if (phase.locked()) {
            player.setShiftKeyDown(false);
            player.setSprinting(false);
            player.stopUsingItem();
        }
        if (phase == Phase.BAR_FREE_ROAM) {
            session.exitWasNear = Tavern.atExit(player);
            session.sideDoor = null;
        }
        push(player, session);
    }

    private static void push(ServerPlayer player, Session session) {
        JsonObject state = new JsonObject();
        state.addProperty("version", 1);
        state.addProperty("phase", session == null ? Phase.IDLE.name() : session.phase.name());
        var wallet = wallet(player);
        if (session != null && session.walletBeforeDrink != null
                && (session.phase == Phase.SCORE_LEFT || session.phase == Phase.SCORE_RIGHT)) {
            wallet = session.walletBeforeDrink;
        }
        state.addProperty("coins", wallet.coins());
        state.addProperty("coinEventId", wallet.eventId());
        state.addProperty("coinChange", wallet.change());
        if (session != null) {
            state.addProperty("phaseTick", session.phaseTick);
            state.addProperty("phaseTicks", session.phaseTicks);
            state.addProperty("age", session.age);
            state.addProperty("revision", ++session.revision);
            if (session.lockPoint != null) {
                state.addProperty("pathX", session.lockPoint.x);
                state.addProperty("pathY", session.lockPoint.y);
                state.addProperty("pathZ", session.lockPoint.z);
                state.addProperty("pathYaw", session.lockYaw);
            }
            state.addProperty("confinementId", session.entry.confinementId().toString());
            state.addProperty("playerMax", session.max);
            state.addProperty("femmeMax", session.difficulty.femmeMax(session.max));
            state.addProperty("difficulty", session.difficulty.name());
            state.addProperty("locked", session.phase.locked() && player.isAlive());
            state.addProperty("seated", session.phase.seated() && player.isAlive());
            state.addProperty("dead", session.deathIssued && !player.isAlive());
            state.addProperty("releaseMethod", session.returnPass == null ? "door" : "pass");
            state.addProperty("wins", session.entry.wins());
            state.addProperty("losses", session.entry.losses());
            state.addProperty("releaseWins", Math.min(3, session.entry.releaseWins()));
            state.addProperty("canRelease", session.entry.canRelease());
            state.addProperty("debugClip", session.debugClip);
            state.addProperty("debugEffect", session.debugEffect);
            state.add("anchors", Tavern.anchors(player));
            describeMatch(state, session.match, session.phase, session.phaseTick);
            if (session.phase.turnEvent() && session.eventDialogue >= 0) {
                state.addProperty("eventDialogue", EVENT_DIALOGUE.get(session.eventDialogue));
            }
            if (session.phase == Phase.WAIT_TURN_CONFIRM && session.match != null) {
                long price = session.match.rerollPrice();
                state.addProperty("canReroll", price <= wallet.coins());
            }
            if (session.phase == Phase.WAIT_EVENT_CONFIRM && session.match != null) {
                state.addProperty("canRerollEffect", session.match.effectRerollAvailable()
                        && DrinkMatch.EFFECT_REROLL_PRICE <= wallet.coins());
            }
            if ((session.phase == Phase.WAIT_CUP_ACTION || session.phase == Phase.WAIT_LIGHT_PICK) && session.match != null) {
                state.addProperty("lightPrice", session.match.lightPrice());
                state.addProperty("canLight", canLight(player, session.match));
            }
        }
        FemmeNet.send(player, state.toString());
    }

    static void describeMatch(JsonObject state, DrinkMatch match, Phase phase, int phaseTick) {
        var applied = match == null ? null : match.applied();
        int playerTotal = match == null ? 0 : match.playerDrunk();
        int femmeTotal = match == null ? 0 : match.femmeDrunk();
        if (applied != null) {
            if (phase == Phase.SCORE_LEFT || phase == Phase.SCORE_RIGHT) playerTotal -= applied.playerDelta();
            if (phase == Phase.SCORE_LEFT) femmeTotal -= applied.femmeDelta();
        }
        state.addProperty("turn", match == null ? 0 : match.turn());
        state.addProperty("multiplier", match == null ? 1 : match.multiplier());
        state.addProperty("playerDrunk", playerTotal);
        state.addProperty("femmeDrunk", femmeTotal);
        state.addProperty("playerSlot", match == null ? -1 : match.playerSlot());
        state.addProperty("femmeSlot", match == null ? -1 : match.femmeSlot());
        state.addProperty("matchId", match == null ? "" : match.id().toString());
        if (match == null) return;
        if (phase.turnEvent()) {
            state.addProperty("previewRevision", match.previewRevision());
            state.addProperty("effectRerollAvailable", match.effectRerollAvailable());
            state.addProperty("effectRerollPrice", DrinkMatch.EFFECT_REROLL_PRICE);
        }
        if (phase == Phase.TURN_PREVIEW || phase == Phase.WAIT_TURN_CONFIRM) {
            var preview = new JsonArray();
            for (int base : match.previewValues()) preview.add(base);
            state.add("previewBases", preview);
            state.addProperty("previewRevision", match.previewRevision());
            state.addProperty("freeRerolls", match.freeRerolls());
            state.addProperty("rerollPrice", match.rerollPrice());
        }
        if (phase.cupAction()) state.addProperty("cupModeRevision", match.cupModeRevision());
        if (phase.cupAction() || phase == Phase.FEMME_PICK || phase == Phase.DRINK_ANIMATION) {
            var litStrengths = new JsonArray();
            for (int slot = 0; slot < 3; slot++) litStrengths.add(match.litStrength(slot));
            state.add("litStrengths", litStrengths);
            state.addProperty("litCups", match.litCups());
            state.addProperty("litCount", match.litCount());
        }
        if (phase != Phase.DRINK_ANIMATION && applied == null) return;
        state.addProperty("femmeDrinkClip", match.femmeWillDrinkStrong() ? "drink_strong" : "drink_sequence");
        if (applied == null && phaseTick < DRINK_REACTION_TICK) return;
        state.addProperty("eventId", match.id() + ":" + match.turn());
        state.addProperty("playerStrong", match.playerWillDrinkStrong());
        state.addProperty("femmeStrong", match.femmeWillDrinkStrong());
        if (applied == null) return;
        state.addProperty("femmeBase", applied.femmeBase());
        state.addProperty("femmeDelta", applied.femmeDelta());
        state.addProperty("femmeNominalDelta", applied.femmeNominalDelta());
        state.addProperty("lastMultiplier", applied.multiplier());
        if (phase != Phase.SCORE_LEFT) {
            state.addProperty("playerBase", applied.playerBase());
            state.addProperty("playerDelta", applied.playerDelta());
            state.addProperty("playerNominalDelta", applied.playerNominalDelta());
        }
        if (phase == Phase.FEMME_DEFEAT || phase == Phase.PLAYER_DEFEAT || phase == Phase.DRAW) {
            state.addProperty("result", applied.outcome().name());
        }
    }

    private static boolean persist(ServerPlayer player, ConfinementStore.Entry record) {
        if (storage == null) return false;
        try {
            storage.put(player.getUUID(), record);
            return true;
        } catch (IOException failure) {
            LOGGER.error("Could not save confinement for {}", player.getUUID(), failure);
            notice(player, "술집 진행 상태를 저장하지 못했습니다.");
            return false;
        }
    }

    private static ConfinementStore.Wallet wallet(ServerPlayer player) {
        return storage == null ? ConfinementStore.Wallet.NEW_PLAYER : storage.wallet(player.getUUID());
    }

    private static boolean changeWallet(ServerPlayer player, String eventId, int amount) {
        if (storage == null) return false;
        var before = wallet(player);
        var after = before.changed(eventId, amount);
        if (before == after) return true;
        try {
            storage.putWallet(player.getUUID(), after);
            return true;
        } catch (IOException failure) {
            LOGGER.error("Could not save wallet for {}", player.getUUID(), failure);
            notice(player, "코인 기록을 저장하지 못했습니다.");
            return false;
        }
    }

    private static boolean clearEntry(ServerPlayer player) {
        if (storage == null) return false;
        try {
            storage.remove(player.getUUID());
            return true;
        } catch (IOException failure) {
            LOGGER.error("Could not clear confinement for {}", player.getUUID(), failure);
            notice(player, "술집 기록을 저장하지 못해 복귀가 완료되지 않았습니다.");
            return false;
        }
    }

    static Session current(ServerPlayer player) {
        return SESSIONS.get(player.getUUID());
    }

    static void debugPreview(ServerPlayer player, Session session, String clip, String effect) {
        session.debugClip = clip;
        session.debugEffect = effect;
        phase(player, session, Phase.DEBUG_PREVIEW);
    }

    private static void notice(ServerPlayer player, String message) {
        FemmeNet.notice(player, message);
    }
}

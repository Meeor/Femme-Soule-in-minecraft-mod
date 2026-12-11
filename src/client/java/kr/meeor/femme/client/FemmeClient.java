package kr.meeor.femme.client;

import com.google.gson.JsonParser;
import kr.meeor.femme.FemmeMod;
import kr.meeor.femme.FemmeNet;
import kr.meeor.femme.RoundTimeline;
import kr.meeor.femme.TavernPath;
import kr.meeor.femme.model.FemmeSceneRenderer;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FemmeClient implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("femme/client");
    private static final Identifier TAVERN = FemmeMod.id("tavern");
    private static final WorldTableUi UI = new WorldTableUi();
    static final double HIT_TIME = 46 / 20.0;
    private static final double PASSAGE_TURN_LEAD = 0.30;
    private static final double PASSAGE_TURN_END = 1.0;
    private static final double PASSAGE_LENGTH = 30 / 20.0;
    private static final FemmeSoundDirector SOUNDS = new FemmeSoundDirector();
    private static FemmeSnapshot snapshot = FemmeSnapshot.IDLE;
    private static CameraType originalCamera;
    private static Vec3 entryStart;
    private static Vec3 departureForward = new Vec3(0, 0, -1);
    private static Vec3 arrivalActorStart;
    private static String requestedPick = "";
    private static String previousPhase = "IDLE";
    private static int hoveredCup = -1;
    private static boolean loggedStage;
    private static boolean entryReady;
    private static boolean corridorReady;
    private static boolean loggedHandContact;
    private static boolean loggedPunchTarget;
    private static long lastPickNanos;
    private static int tableUseCooldown;
    private static boolean cupUseHeld;
    private static int pendingLightSlot = -1;
    private static long lightRequestNanos;

    @Override
    public void onInitializeClient() {
        FemmeSceneRenderer.initialize();
        ClientPresentation.register();
        ClientPlayNetworking.registerGlobalReceiver(FemmeNet.State.TYPE,
                (packet, context) -> context.client().execute(() -> receive(packet.json())));
        ClientPlayNetworking.registerGlobalReceiver(FemmeNet.Notice.TYPE,
                (packet, context) -> context.client().execute(() -> UI.showNotice(packet.text())));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> send("sync", 0));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            UI.clearNotice();
            clear(client);
        });
        ClientTickEvents.START_CLIENT_TICK.register(FemmeClient::suppressKeys);
        ClientTickEvents.END_CLIENT_TICK.register(FemmeClient::tick);
    }

    private static void receive(String raw) {
        Minecraft client = Minecraft.getInstance();
        try {
            FemmeSnapshot previous = snapshot;
            FemmeSnapshot received = FemmeSnapshot.read(JsonParser.parseString(raw).getAsJsonObject(), previous);
            if (!previous.phase().equals(received.phase())) previousPhase = previous.phase();
            if (!"PLAYER_DEFEAT".equals(received.phase())) loggedPunchTarget = false;
            snapshot = received;
            boolean enteringAim = received.cupAim() && "WAIT_CUP_ACTION".equals(previous.phase());
            if (!received.cupAim() || received.number("cupModeRevision", 0) != previous.number("cupModeRevision", 0)) {
                resetLight();
                cupUseHeld = enteringAim && client.options.keyUse.isDown();
            }
            int newlyLit = litCupMask() & ~previous.number("litCups", 0);
            if ("WAIT_LIGHT_PICK".equals(previous.phase()) && "WAIT_CUP_ACTION".equals(received.phase())
                    && previous.cupTurn().equals(received.cupTurn()) && newlyLit != 0
                    && received.text("coinEventId", "").contains(":light:")) {
                SOUNDS.glassLit(client, received.anchors(), Integer.numberOfTrailingZeros(newlyLit));
            }
            if (!received.active()) {
                clear(client);
                return;
            }
            if (!previous.active()) {
                originalCamera = client.options.getCameraType();
                client.options.setCameraType(CameraType.FIRST_PERSON);
            }
            if (received.entry() && !previous.entry() && client.player != null) {
                entryStart = client.player.position();
                departureForward = forward(received.source().has("pathYaw") ? received.source().get("pathYaw").getAsFloat()
                        : client.player.getYRot());
                loggedHandContact = false;
            }
            if (!"BAR_ARRIVAL".equals(received.phase())) arrivalActorStart = null;
            if (!"ENTRY_PREPARE".equals(received.phase())) entryReady = false;
            if (!"CORRIDOR_READY".equals(received.phase())) {
                corridorReady = false;
            }
            if (!key(received).equals(key(previous))) {
                requestedPick = "";
                if ("DRINK_ANIMATION".equals(received.phase())) ClientPresentation.beginDrink();
            }
            if (received.flag("seated") && received.anchors() != null && client.player != null
                    && (("WAIT_TURN_CONFIRM".equals(received.phase()) && "TURN_PREVIEW".equals(previous.phase()))
                    || enteringAim
                    || (!"SCORE_RETURN".equals(received.phase()) && "SCORE_RETURN".equals(previous.phase())))) {
                applyPlayerHeading(client, TableCamera.centered(received.anchors(), client.player.getEyePosition()));
            }
            if (received.flag("seated") && received.anchors() != null && client.player != null
                    && "WAIT_EVENT_CONFIRM".equals(received.phase()) && "EVENT_REVEAL".equals(previous.phase())) {
                applyPlayerHeading(client, TableCamera.eventCentered(received.anchors(), client.player.getEyePosition()));
            }
            if ("HAND_GUIDE_BACK".equals(previous.phase()) && "BAR_FREE_ROAM".equals(received.phase())
                    && received.anchors() != null && client.player != null && tavern()) {
                frame();
                Vec3 face = FemmeSceneRenderer.faceAnchor();
                if (face == null) face = received.anchors().actor().add(0, 1.55, 0);
                applyPlayerHeading(client, TableCamera.aim(client.player.getEyePosition(), face, 1));
            }
            ClientPresentation.onState(received, previous);
            if (client.player != null) UI.update(tavern() ? client.level : null, received,
                    hoveredCup, client.player.getGameProfile().name());
            syncChoiceScreen(client);
        } catch (RuntimeException problem) {
            LOGGER.warn("Ignoring invalid Femme state", problem);
        }
    }

    private static void applyPlayerHeading(Minecraft client, SeatedView view) {
        client.player.setYRot(view.yaw());
        client.player.setXRot(view.pitch());
        client.player.setOldRot();
    }

    static String visibleNotice() { return UI.visibleNotice(); }
    static long noticeSequence() { return UI.noticeSequence(); }
    static long visibleCoinBalance() { return UI.visibleCoinBalance(); }
    static String visibleTurnBanner() { return UI.visibleTurnBanner(); }
    static String visibleScoreGlass() { return UI.visibleScoreGlass(); }
    static String visibleEventDialogue() { return UI.visibleEventDialogue(); }
    static String visibleCupLabel(int slot) { return UI.visibleCupLabel(slot); }
    static boolean lightArmed() { return "WAIT_LIGHT_PICK".equals(snapshot.phase()); }

    static boolean canChooseCupLight() {
        return "WAIT_CUP_ACTION".equals(snapshot.phase()) && snapshot.flag("canLight");
    }

    public static int litCupMask() {
        return snapshot.number("litCups", 0) & 7;
    }

    static Vec2 eventButtonCenter(boolean decide) {
        return choiceButtonCenter(TableChoiceScreen.Menu.EVENT, decide);
    }

    static Vec2 cupActionButtonCenter(boolean drink) {
        return choiceButtonCenter(TableChoiceScreen.Menu.CUP, drink);
    }

    private static Vec2 choiceButtonCenter(TableChoiceScreen.Menu menu, boolean right) {
        return Minecraft.getInstance().gui.screen() instanceof TableChoiceScreen screen && screen.menu() == menu
                ? screen.buttonCenter(right) : null;
    }

    static void chooseEffect(boolean decide) {
        if (!"WAIT_EVENT_CONFIRM".equals(snapshot.phase()) || (!decide && !snapshot.flag("canRerollEffect"))) return;
        String selection = snapshot.turnSelection();
        if (!selection.isEmpty()) send((decide ? "accept_effect:" : "reroll_effect:") + selection, 0);
    }

    static void chooseCupAction(boolean drink) {
        if ("WAIT_CUP_ACTION".equals(snapshot.phase()) && (drink || canChooseCupLight())) sendCupMode(drink ? 2 : 1);
    }

    public static boolean cancelCupAim() {
        if (!snapshot.cupAim() || Minecraft.getInstance().gui.screen() != null) return false;
        sendCupMode(0);
        return true;
    }

    private static void sendCupMode(int mode) {
        String turn = snapshot.cupTurn();
        int revision = snapshot.number("cupModeRevision", 0);
        if (!turn.isEmpty() && revision > 0) send("cup_mode:" + turn + ":" + revision, mode);
    }

    private static void syncChoiceScreen(Minecraft client) {
        var open = client.gui.screen();
        TableChoiceScreen.Menu menu = switch (snapshot.phase()) {
            case "WAIT_EVENT_CONFIRM" -> TableChoiceScreen.Menu.EVENT;
            case "WAIT_CUP_ACTION" -> TableChoiceScreen.Menu.CUP;
            default -> null;
        };
        if (!tavern() || client.player == null) menu = null;
        if (open instanceof TableChoiceScreen screen && screen.menu() != menu)
            client.gui.setScreen(menu == null ? null : new TableChoiceScreen(UI, menu));
        else if (menu != null && open == null)
            client.gui.setScreen(new TableChoiceScreen(UI, menu));
    }

    private static void clear(Minecraft client) {
        snapshot = FemmeSnapshot.IDLE;
        syncChoiceScreen(client);
        if (originalCamera != null) {
            client.options.setCameraType(originalCamera);
            originalCamera = null;
        }
        entryStart = null;
        arrivalActorStart = null;
        loggedHandContact = false;
        loggedPunchTarget = false;
        requestedPick = "";
        previousPhase = "IDLE";
        hoveredCup = -1;
        loggedStage = false;
        entryReady = false;
        corridorReady = false;
        lastPickNanos = 0;
        tableUseCooldown = 0;
        resetLight();
        SOUNDS.clear(client);
        UI.clear();
        ClientPresentation.reset();
        FemmeSceneRenderer.clear();
        FemmeSceneRenderer.clearStage();
    }

    private static void tick(Minecraft client) {
        if (client.player == null || client.level == null) return;
        if (!client.options.keyUse.isDown()) cupUseHeld = false;
        if (pendingLightSlot >= 0 && System.nanoTime() - lightRequestNanos >= 1_200_000_000L) pendingLightSlot = -1;
        GuidedTravel.tick(client,snapshot);
        if ("ENTRY_PREPARE".equals(snapshot.phase()) && !entryReady
                && FemmeSceneRenderer.clipDuration("entry_summon") > 0) {
            entryReady = send("ready", 0);
        }
        boolean tavern = tavern();
        Vec3 eye = interactionEye(client);
        hoveredCup = snapshot.cupAim() && tavern ? rayCup(eye, aimEnd(client, eye)) : -1;
        UI.update(tavern ? client.level : null, snapshot, hoveredCup, client.player.getGameProfile().name());
        syncChoiceScreen(client);
        SOUNDS.tick(client, snapshot, key(snapshot), previousPhase);
    }

    static boolean corridorFrameLit(Minecraft client) {
        return client.player != null && corridorLoaded(client, snapshot.anchors());
    }

    static boolean corridorLinkInView(Minecraft client, boolean handSubmitted) {
        // F1 intentionally hides the native hand pass without changing corridor readiness.
        if (!client.gameRenderer.gameRenderState().guiRenderState.isHudHidden
                && (!handSubmitted || !(FemmeSceneRenderer.latestGuideGap() <= .075))) return false;
        Vec3 hand = FemmeSceneRenderer.handAnchor();
        if (hand == null) return false;
        var camera = client.gameRenderer.mainCamera();
        if (hand.subtract(camera.position()).dot(Vec3.directionFromRotation(camera.xRot(), camera.yRot())) <= 0) return false;
        Vec3 projected = client.gameRenderer.projectPointToScreen(hand);
        return Math.abs(projected.x) < .99 && Math.abs(projected.y) < .99;
    }

    static void announceCorridorReady(Minecraft client) {
        if (corridorReady || !"CORRIDOR_READY".equals(snapshot.phase())) return;
        if (send("ready_corridor:" + snapshot.text("confinementId", ""), 0)) {
            corridorReady = true;
            LOGGER.info("Femme corridor lit and ready at {} after first composited frame", client.player.blockPosition());
        }
    }

    private static boolean corridorLoaded(Minecraft client, TableAnchors anchors) {
        if (anchors == null || client.levelRenderer.nearbyVisibleSections().isEmpty()
                || FemmeSceneRenderer.clipDuration("entry_walk") <= 0) return false;
        return lit(client, client.player.blockPosition()) && lit(client, BlockPos.containing(anchors.actor()))
                && lit(client, BlockPos.containing(anchors.point(0, 0, 8)))
                && lit(client, BlockPos.containing(anchors.point(0, 0, 16)))
                && lit(client, BlockPos.containing(anchors.point(0, 0, 23)));
    }

    private static boolean lit(Minecraft client, BlockPos block) {
        SectionPos section = SectionPos.of(block);
        return client.level.hasChunk(section.x(), section.z())
                && client.level.getChunkSource().getLightEngine().lightOnInColumn(SectionPos.getZeroNode(section.x(), section.z()));
    }

    private static void suppressKeys(Minecraft client) {
        if (tableUseCooldown > 0) tableUseCooldown--;
        if (!snapshot.active() || client.player == null) return;
        Options options = client.options;
        options.setCameraType(CameraType.FIRST_PERSON);
        reset(options.keyTogglePerspective);
        if (!snapshot.movementLocked()) return;
        reset(options.keyUp, options.keyDown, options.keyLeft, options.keyRight, options.keyJump, options.keyShift,
                options.keySprint, options.keyDrop, options.keySwapOffhand, options.keyInventory, options.keyPickItem,
                options.keyAttack);
        reset(options.keyHotbarSlots);
        if (lookLocked()) reset(options.keyUse);
    }

    private static void reset(KeyMapping... keys) {
        for (KeyMapping key : keys) {
            key.setDown(false);
            while (key.consumeClick()) {
                // Discard presses recorded before a lock or during this tick.
            }
        }
    }

    public static boolean active() {
        return snapshot.active();
    }

    public static boolean lookLocked() {
        return snapshot.lookLocked();
    }

    public static boolean blocksInteraction() {
        return snapshot.movementLocked();
    }

    public static boolean atTable() {
        return snapshot.flag("seated");
    }

    static boolean tavern() {
        Minecraft client = Minecraft.getInstance();
        return client.level != null && TAVERN.equals(client.level.dimension().identifier());
    }

    static FemmeSnapshot snapshot() {
        return snapshot;
    }

    public static boolean use(Minecraft client) {
        if (!snapshot.active() || client.player == null || client.gui.screen() != null) return false;
        if (lookLocked()) return true;
        if (!tavern()) return blocksInteraction();
        Vec3 start = interactionEye(client);
        Vec3 end = aimEnd(client, start);
        WorldTableUi.Target target = UI.target();
        if (target != null) {
            sendTableAction(target.action(), target.value());
            return true;
        }
        if (snapshot.cupAim()) {
            if (cupUseHeld || pendingLightSlot >= 0) return true;
            cupUseHeld = true;
            int slot = rayCup(start, end);
            String turn = snapshot.cupTurn();
            int revision = snapshot.number("cupModeRevision", 0);
            if (turn.isEmpty() || revision < 1) return true;
            if (lightArmed()) {
                if (slot >= 0 && (litCupMask() & (1 << slot)) == 0 && snapshot.flag("canLight")) {
                    String light = "light:" + turn + ":" + snapshot.number("litCount", 0) + ":" + revision;
                    if (sendTableAction(light, slot)) {
                        pendingLightSlot = slot;
                        lightRequestNanos = System.nanoTime();
                    }
                }
                return true;
            }
            String attempt = key(snapshot);
            long now = System.nanoTime();
            if (slot >= 0 && (!attempt.equals(requestedPick) || now - lastPickNanos >= 350_000_000L)) {
                if (sendTableAction("pick:" + turn + ":" + revision, slot)) {
                    requestedPick = attempt;
                    lastPickNanos = now;
                }
            }
            return true;
        }
        return blocksInteraction();
    }

    private static void resetLight() {
        cupUseHeld = false;
        pendingLightSlot = -1;
        lightRequestNanos = 0;
    }

    private static String key(FemmeSnapshot state) {
        return state.text("confinementId", "") + ':' + state.text("matchId", "") + ':' + state.number("turn", 0)
                + ':' + state.phase();
    }

    static String hoveredSetupAction() {
        WorldTableUi.Target target = UI.target();
        return target == null ? "" : target.action();
    }

    private static boolean send(String action, int value) {
        if (!ClientPlayNetworking.canSend(FemmeNet.Action.TYPE)) return false;
        ClientPlayNetworking.send(new FemmeNet.Action(action, value));
        return true;
    }

    private static boolean sendTableAction(String action, int value) {
        if (tableUseCooldown > 0 || !send(action, value)) return false;
        tableUseCooldown = RoundTimeline.TABLE_USE_COOLDOWN_TICKS;
        return true;
    }

    static Vec3 interactionEye(Minecraft client) {
        Vec3 eye = client.player.getEyePosition();
        if (!snapshot.flag("seated") || !tavern()) return eye;
        Vec3 seated = TableCamera.eye(eye);
        return snapshot.turnEvent() ? TableCamera.eventEye(seated) : seated;
    }

    private static Vec3 aimEnd(Minecraft client, Vec3 eye) {
        return eye.add(client.player.getViewVector(1.0f).scale(3.5));
    }

    private static int rayCup(Vec3 from, Vec3 to) {
        TableAnchors table = snapshot.anchors();
        if (table == null) return -1;
        int best = -1;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (int i = 0; i < 3; i++) {
            Vec3 base = table.cup(i);
            AABB selection = new AABB(base.x - 0.20, base.y - 0.03, base.z - 0.20,
                    base.x + 0.20, base.y + 0.38, base.z + 0.20);
            Vec3 hit = selection.clip(from, to).orElse(null);
            if (hit != null && hit.distanceToSqr(from) < bestDistance) {
                bestDistance = hit.distanceToSqr(from);
                best = i;
            }
        }
        if (best < 0) return -1;
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.player == null) return -1;
        Vec3 point = from.add(to.subtract(from).normalize().scale(Math.sqrt(bestDistance)));
        var obstruction = client.level.clip(new ClipContext(from, point, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, client.player));
        return obstruction.getType() == HitResult.Type.MISS
                || from.distanceToSqr(obstruction.getLocation()) + 0.002 >= bestDistance ? best : -1;
    }

    public static void frame() {
        if (!snapshot.active()) return;
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.level == null) return;
        TableAnchors anchors = snapshot.anchors();
        double time = snapshot.seconds();
        boolean staged = tavern() && anchors != null;
        boolean drinking = "DRINK_ANIMATION".equals(snapshot.phase());
        FemmeSceneRenderer.setDrinkSlots(staged && drinking ? snapshot.number("playerSlot", -1) : -1,
                staged && drinking ? snapshot.number("femmeSlot", -1) : -1);
        FemmeSceneRenderer.setCupReveal(staged ? cupReveal(time) : -1);
        if (staged) {
            int selected = hoveredCup >= 0 ? hoveredCup : snapshot.number("playerSlot", -1);
            int mask = "SESSION_SETUP".equals(snapshot.phase()) || snapshot.turnEvent() ? 0 : 7;
            FemmeSceneRenderer.setStage(anchors.cupRow(), 0, selected, mask);
            if (!loggedStage) {
                loggedStage = true;
                LOGGER.info("Femme client stage ready at {}", anchors.table());
            }
        } else {
            FemmeSceneRenderer.clearStage();
        }

        if (snapshot.entry() || "HAND_GUIDE_BACK".equals(snapshot.phase())) {
            entryFrame(client, staged, time);
            return;
        }
        if (!staged) {
            FemmeSceneRenderer.setActor(Vec3.ZERO, 0, "femme_idle", 0, false);
            FemmeSceneRenderer.setFirstPerson("player_drink", 0, false);
            return;
        }

        String phase = snapshot.phase();
        FemmeChoreography.Motion motion = "PLAYER_DEFEAT".equals(phase)
                ? punchMotion(time) : FemmeChoreography.table(snapshot, previousPhase);
        Vec3 origin = anchors.actor();
        float yaw = 180;
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        FemmeChoreography.DoorPose door = isDoorScene() || ("RETURN_TO_WORLD".equals(phase)
                && "door".equals(snapshot.text("releaseMethod", "door")))
                ? FemmeChoreography.doorBlock(snapshot, anchors, client.player.getPosition(partial)) : null;
        if (door != null) {
            origin = door.origin();
            yaw = door.yaw();
            motion = door.motion();
        } else if ("PLAYER_DEFEAT".equals(phase)) {
            Vec3 eye = client.player.getEyePosition(partial);
            if (snapshot.flag("seated")) eye = TableCamera.eye(punchEye(eye, time));
            origin = punchOrigin(anchors, eye, time, yaw);
        }
        FemmeSceneRenderer.setActor(origin, yaw, motion.name(), motion.time(), true);
        int gazeSlot = "FEMME_PICK".equals(phase) ? snapshot.number("femmeSlot", -1) : hoveredCup;
        boolean idleGaze = snapshot.cupAim() && !motion.name().equals("idle_peek");
        Vec3 gaze = (idleGaze || "FEMME_PICK".equals(phase)) && gazeSlot >= 0 && gazeSlot < 3
                ? anchors.cup(gazeSlot).add(0, 0.09, 0)
                : ("SESSION_SETUP".equals(phase) ? client.player.getEyePosition() : null);
        if ("TURN_PREVIEW".equals(phase) || "WAIT_TURN_CONFIRM".equals(phase) || "TURN_SHUFFLE".equals(phase))
            gaze = anchors.cup(1).add(0, 0.09, 0);
        FemmeSceneRenderer.setGazeTarget(gaze, gaze == null ? 0 : gazeSlot >= 0 ? 0.53f : 0.23f);
        switch (phase) {
            case "DRINK_ANIMATION" -> FemmeSceneRenderer.setFirstPerson("player_drink", time, true);
            case "RELEASE_CINEMATIC" -> FemmeSceneRenderer.setFirstPerson("player_pass_offer", time,
                    "pass".equals(snapshot.text("releaseMethod", "")) && time < FemmeSceneRenderer.clipDuration("rebirth_receive"));
            case "DOOR_BLOCK" -> FemmeSceneRenderer.setFirstPerson("player_hand_offer",
                    door == null ? 0 : door.reachSeconds(), door != null && door.reachSeconds() >= 0);
            default -> FemmeSceneRenderer.setFirstPerson("player_hand_idle", time,
                    snapshot.flag("seated") && !snapshot.lookLocked());
        }
    }

    private static Vec3 punchEye(Vec3 eye, double time) {
        // Lift the player's gaze toward the incoming fist while Femme remains above the counter.
        double lift = smooth((time - (HIT_TIME - .45)) / .38);
        double settle = 1 - smooth((time - (HIT_TIME + .05)) / .45);
        return eye.add(0, .18 * lift * settle, 0);
    }

    private static Vec3 punchOrigin(TableAnchors anchors, Vec3 eye, double time, float yaw) {
        if (time <= HIT_TIME - 0.56) return anchors.actor();
        Vec3 fist = FemmeSceneRenderer.handOffset(yaw, "victory_punch", FemmeSceneRenderer.punchImpactSeconds());
        if (fist == null) return anchors.actor();
        Vec3 horizontal = anchors.actor().subtract(eye).multiply(1, 0, 1).normalize();
        if (horizontal.lengthSqr() < 0.01) horizontal = new Vec3(0, 0, -1);
        double top = Math.max(anchors.table().y + 1.015, eye.y - fist.y - 0.07);
        double verticalGap = top + fist.y - eye.y;
        double depth = Math.sqrt(Math.max(0.09, 0.40 * 0.40 - verticalGap * verticalGap));
        Vec3 apex = new Vec3(eye.x + horizontal.x * depth - fist.x, top,
                eye.z + horizontal.z * depth - fist.z);
        double advance = smooth((time - (HIT_TIME - 0.45)) / 0.45) * (1 - smooth((time - HIT_TIME) / 0.48));
        double rise = smooth((time - (HIT_TIME - 0.56)) / 0.40) * (1 - smooth((time - HIT_TIME - 0.14) / 0.50));
        Vec3 body = anchors.actor().lerp(apex, advance);
        if (time >= HIT_TIME && !loggedPunchTarget) {
            loggedPunchTarget = true;
            LOGGER.info("Femme punch target at impact: fist to eye={} blocks", apex.add(fist).distanceTo(eye));
        }
        return new Vec3(body.x, anchors.actor().y + (apex.y - anchors.actor().y) * rise, body.z);
    }

    private static FemmeChoreography.Motion punchMotion(double time) {
        double punch = FemmeSceneRenderer.punchImpactSeconds();
        if (time < HIT_TIME - punch) {
            double length = FemmeSceneRenderer.clipDuration("victory_windup");
            double lead = HIT_TIME - punch - length;
            if (time < lead) return new FemmeChoreography.Motion("idle_attention", time);
            return new FemmeChoreography.Motion("victory_windup", time - lead);
        }
        if (time <= HIT_TIME) {
            return new FemmeChoreography.Motion("victory_punch", Math.max(0, time - (HIT_TIME - punch)));
        }
        String retract = FemmeSceneRenderer.clipDuration("victory_recoil") > 0 ? "victory_recoil" : "victory_recover";
        return new FemmeChoreography.Motion(retract, time - HIT_TIME);
    }

    static float actorYaw(Vec3 direction) {
        return (float) Math.toDegrees(Math.atan2(-direction.x, -direction.z));
    }

    private static Vec3 forward(float yaw) {
        double radians = Math.toRadians(yaw);
        return new Vec3(-Math.sin(radians), 0, Math.cos(radians));
    }

    static Vec3 beside(Vec3 forward, double rightOffset) {
        return TavernPath.leadOffset(forward, rightOffset);
    }

    static double smooth(double value) {
        double t = Math.clamp(value, 0.0, 1.0);
        return t * t * (3 - 2 * t);
    }

    private static double cupReveal(double seconds) {
        double pop = FemmeSceneRenderer.CUP_POP_SECONDS;
        double preview = FemmeSceneRenderer.CUP_PREVIEW_SECONDS;
        return switch (snapshot.phase()) {
            case "TURN_SETUP" -> pop * Math.clamp(seconds * 20 / Math.max(1, snapshot.number("phaseTicks", 9)), 0, 1);
            case "TURN_PREVIEW" -> pop + Math.min(preview, seconds);
            case "WAIT_TURN_CONFIRM" -> pop + preview;
            case "TURN_SHUFFLE" -> pop + preview + Math.min(FemmeSceneRenderer.CUP_SHUFFLE_SECONDS, seconds);
            default -> -1;
        };
    }

    private static void entryFrame(Minecraft client, boolean staged, double time) {
        float partialTick = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        Vec3 player = client.player.getPosition(partialTick);
        Vec3 start = entryStart == null ? player : entryStart;
        String phase = snapshot.phase();
        String clip;
        String hand = "";
        double handTime = time;
        double seconds = time;
        Vec3 direction = staged ? new Vec3(0, 0, -1) : departureForward;
        float yaw = actorYaw(direction.scale(-1));
        double floor = staged ? snapshot.anchors().table().y : player.y;
        Vec3 root = player.add(beside(direction, -0.28));
        switch (phase) {
            case "ENTRY_PREPARE" -> clip = "entry_summon";
            case "FEMME_SUMMON" -> {
                FemmeChoreography.Motion entrance = FemmeChoreography.sequence(time, "entry_summon", "entry_approach");
                clip = entrance.name();
                seconds = entrance.time();
                double approach = clip.equals("entry_summon") ? 0
                        : smooth(seconds / Math.max(0.1, FemmeSceneRenderer.clipDuration("entry_approach")));
                root = start.add(beside(direction, 0.22).scale(1.0 + 0.70 * (1 - approach)));
            }
            case "HAND_GUIDE" -> {
                if (time < 3.2) {
                    clip = "entry_offer_hand";
                    root = player.add(beside(direction, 0.22));
                    hand = "player_hand_offer";
                } else {
                    clip = "entry_turn";
                    seconds = time - 3.2;
                    root = player.add(beside(direction, 0.22 - 0.50 * smooth(seconds / 1.3)));
                    hand = "player_hand_lead_walk";
                    handTime = seconds;
                }
            }
            case "CORRIDOR_TRANSITION" -> {
                clip = time < PASSAGE_TURN_END ? "entry_turn" : "entry_walk";
                hand = "player_hand_lead_walk";
                handTime = time + PASSAGE_TURN_LEAD;
                if (time < PASSAGE_TURN_END) {
                    seconds = time + PASSAGE_TURN_LEAD;
                    root = player.add(beside(direction, 0.22 - 0.50 * smooth(seconds / 1.3)));
                } else {
                    seconds = time - PASSAGE_TURN_END;
                }
            }
            case "CORRIDOR_READY" -> {
                clip = "entry_walk";
                seconds = PASSAGE_LENGTH - PASSAGE_TURN_END;
                hand = "player_hand_lead_walk";
                handTime = PASSAGE_LENGTH + PASSAGE_TURN_LEAD;
            }
            case "BAR_ARRIVAL" -> {
                double release = TavernPath.ARRIVAL_RELEASE_SECONDS;
                double length = Math.max(1, snapshot.number("phaseTicks", 80)) / 20.0;
                double route = Math.clamp((time - 1.16) / Math.max(0.6, length - 1.29), 0.0, 1.0);
                root = player.add(beside(direction, TavernPath.arrivalLeadSide(time)));
                if (staged && time >= release) {
                    TableAnchors anchors = snapshot.anchors();
                    if (arrivalActorStart == null) arrivalActorStart = new Vec3(root.x, floor, root.z);
                    root = TavernPath.arrivalActor(arrivalActorStart, anchors.table(), anchors.actor(), route);
                    if (time >= 1.16 && route < 0.995) {
                        Vec3 ahead = TavernPath.arrivalActor(arrivalActorStart, anchors.table(), anchors.actor(),
                                Math.min(1, route + 0.018));
                        float heading = actorYaw(ahead.subtract(root));
                        yaw = heading + (float) smooth((route - 0.72) / 0.27)
                                * net.minecraft.util.Mth.wrapDegrees(180 - heading);
                    }
                }
                if (time < 1.16) {
                    clip = "entry_release";
                } else if (route < 0.94) {
                    clip = "walk";
                    seconds = time - 1.16;
                } else {
                    clip = "idle_breath";
                    seconds = 0;
                }
                hand = "player_hand_release";
            }
            case "HAND_GUIDE_BACK" -> {
                TableAnchors anchors = snapshot.anchors();
                Vec3 pathStart = stagePathStart(player);
                double progress = Math.clamp(time / TavernPath.GUIDE_BACK_TRAVEL_SECONDS, 0.0, 1.0);
                double release = time - TavernPath.GUIDE_BACK_TRAVEL_SECONDS;
                if (staged && time >= 4.41) {
                    root = anchors.actor();
                    yaw = 180;
                    clip = "idle_breath";
                    seconds = time - 4.41;
                } else {
                    if (staged) {
                        direction = TavernPath.backDirection(pathStart, anchors.table(), progress);
                        root = TavernPath.backLeader(player, pathStart, anchors.table(), progress);
                        yaw = actorYaw(direction.scale(-1));
                    }
                    clip = release < 0 ? "entry_walk" : "entry_release";
                    seconds = release < 0 ? time : release;
                }
                hand = release < 0 ? "player_hand_lead_walk" : "player_hand_release";
                if (release >= 0) {
                    double contactBreak = TavernPath.ARRIVAL_RELEASE_SECONDS;
                    handTime = Math.min(release, contactBreak) + 2.2 * Math.max(0, release - contactBreak);
                }
            }
            case "CORRIDOR_TRAVEL" -> {
                clip = time < 0.55 ? "entry_walk" : time < 1.75 ? "entry_lead_hurry" : "entry_look_back";
                hand = time >= 0.55 && time < 1.75 ? "player_hand_lead_hurry" : "player_hand_lead_walk";
                if (time < 0.55) {
                    seconds = time + PASSAGE_LENGTH - PASSAGE_TURN_END;
                    handTime = time + PASSAGE_LENGTH + PASSAGE_TURN_LEAD;
                }
                double duration = snapshot.number("phaseTicks", 112) / 20.0;
                root = player.add(beside(direction, TavernPath.corridorLeadSide(time, duration)));
            }
            default -> {
                clip = "entry_walk";
                hand = "player_hand_lead_walk";
            }
        }
        FemmeSceneRenderer.setGazeTarget(null, 0);
        Vec3 authored = FemmeSceneRenderer.rootOffset(yaw, clip, seconds);
        Vec3 origin = authored == null ? new Vec3(root.x, floor, root.z)
                : new Vec3(root.x - authored.x, floor, root.z - authored.z);
        boolean visible = !"ENTRY_PREPARE".equals(phase);
        FemmeSceneRenderer.setActor(origin, yaw, clip, seconds, visible);
        FemmeSceneRenderer.setFirstPerson(hand.isEmpty() ? "player_hand_offer" : hand, handTime, !hand.isEmpty());
        if ("HAND_GUIDE".equals(phase) && time >= 1.0 && !loggedHandContact) {
            Vec3 grip = FemmeSceneRenderer.handAnchor();
            if (grip != null) {
                loggedHandContact = true;
                LOGGER.info("Femme guide contact: horizontal roots={}, grip to eye={}",
                        Math.hypot(root.x - player.x, root.z - player.z), grip.distanceTo(client.player.getEyePosition(partialTick)));
            }
        }
    }

    private static Vec3 stagePathStart(Vec3 fallback) {
        var state = snapshot.source();
        return state.has("pathX") && state.has("pathY") && state.has("pathZ")
                ? new Vec3(state.get("pathX").getAsDouble(), state.get("pathY").getAsDouble(), state.get("pathZ").getAsDouble())
                : fallback;
    }

    private static boolean isDoorScene() {
        return "DOOR_BLOCK".equals(snapshot.phase()) || ("RELEASE_CINEMATIC".equals(snapshot.phase())
                && "door".equals(snapshot.text("releaseMethod", "door")));
    }

    public static float doorGlitch() {
        double time = snapshot.seconds();
        if (isDoorScene()) {
            if (time < 0.30) return (float) smooth(time / 0.30);
            if (time < 0.48) return 1;
            return (float) (1 - smooth((time - 0.48) / 0.34));
        }
        if ("HAND_GUIDE_BACK".equals(snapshot.phase())) {
            if (time < 4.07) return 0;
            if (time < 4.30) return (float) smooth((time - 4.07) / 0.23);
            if (time < 4.52) return 1;
            return (float) (1 - smooth((time - 4.52) / 0.34));
        }
        return 0;
    }

    public static SeatedView seatedView(Vec3 eye, float yaw, float pitch) {
        if (!snapshot.flag("seated") || snapshot.anchors() == null || !tavern()) return null;
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || !client.player.isAlive()) return null;
        if ("PLAYER_DEFEAT".equals(snapshot.phase())) eye = punchEye(eye, snapshot.seconds());
        return TableCamera.view(snapshot, eye, yaw, pitch, "SESSION_SETUP".equals(previousPhase),
                "WAIT_EVENT_CONFIRM".equals(previousPhase));
    }

    public record SeatedView(Vec3 position, float yaw, float pitch, float fovScale, float roundZoom,
                             boolean controlledRotation) {
        public float fieldOfView(float vanillaFov) {
            return net.minecraft.util.Mth.lerp(roundZoom, vanillaFov * fovScale, TableCamera.ROUND_FOV);
        }
    }

    public static Vec3 cameraTarget() {
        if (!lookLocked()) return null;
        if ("PLAYER_DEFEAT".equals(snapshot.phase())) {
            if (snapshot.seconds() > HIT_TIME + 0.04) {
                Vec3 withdrawing = FemmeSceneRenderer.handAnchor();
                if (withdrawing != null) return withdrawing;
            }
            return FemmeSceneRenderer.handAnchor("victory_punch", FemmeSceneRenderer.punchImpactSeconds());
        }
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) return null;
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        TableAnchors anchors = snapshot.anchors();
        if ("FEMME_DEFEAT".equals(snapshot.phase()) && anchors != null) return anchors.actor().add(0, 1.05, 0);
        if ("DOOR_BLOCK".equals(snapshot.phase()) || "RELEASE_CINEMATIC".equals(snapshot.phase())) {
            if ("RELEASE_CINEMATIC".equals(snapshot.phase()) && "pass".equals(snapshot.text("releaseMethod", ""))
                    && snapshot.seconds() >= 0.25 && snapshot.seconds() < 0.9) {
                return FemmeSceneRenderer.handAnchor();
            }
            Vec3 face = FemmeSceneRenderer.faceAnchor();
            if ("DOOR_BLOCK".equals(snapshot.phase()) && face != null) {
                Vec3 hand = FemmeSceneRenderer.handAnchor();
                if (hand != null) {
                    double time = snapshot.seconds();
                    double down = smooth((time - 3.38) / 0.45) * (1 - smooth((time - 4.31) / 0.54));
                    return face.lerp(hand, down);
                }
            }
            return face;
        }
        Vec3 eye = client.player.getEyePosition(partial);
        Vec3 face = FemmeSceneRenderer.faceAnchor();
        Vec3 hand = FemmeSceneRenderer.handAnchor();
        if ("HAND_GUIDE".equals(snapshot.phase())) {
            double time = snapshot.seconds();
            if (face != null && hand != null) {
                double down = smooth((time - 0.54) / 0.42) * (1 - smooth((time - 2.05) / 0.55));
                Vec3 attention = face.lerp(hand, down);
                return attention.lerp(eye.add(departureForward.scale(4)), smooth((time - 3.2) / 0.7));
            }
        }
        if (!snapshot.entry() && !"HAND_GUIDE_BACK".equals(snapshot.phase())) return null;
        if ("FEMME_SUMMON".equals(snapshot.phase()) && face != null) return face;
        Vec3 direction = tavern() ? new Vec3(0, 0, -1) : departureForward;
        Vec3 point = eye.add(direction.scale(4.0)).add(0, -0.08, 0);
        if (face != null) {
            double focus = switch (snapshot.phase()) {
                case "CORRIDOR_TRANSITION", "CORRIDOR_READY" -> .44;
                case "CORRIDOR_TRAVEL" -> .44 - .14 * smooth(snapshot.seconds() / .35);
                default -> 0;
            };
            point = point.lerp(face, focus);
        }
        if (hand != null && tavern()) {
            double linkFocus = switch (snapshot.phase()) {
                case "CORRIDOR_READY" -> .16;
                case "CORRIDOR_TRAVEL" -> .16 * (1 - smooth(snapshot.seconds() / .35));
                default -> 0;
            };
            if (linkFocus > 0) point = point.lerp(hand, linkFocus);
        }
        if ("CORRIDOR_TRAVEL".equals(snapshot.phase()) && face != null && hand != null) {
            double duration = snapshot.number("phaseTicks", 112) / 20.0;
            double towardCompanion = smooth((snapshot.seconds() - (duration - 1.36)) / .86);
            point = point.lerp(face.lerp(hand, .40), towardCompanion);
        }
        if ("BAR_ARRIVAL".equals(snapshot.phase()) && face != null && tavern()) {
            double released = smooth((snapshot.seconds() - TavernPath.ARRIVAL_RELEASE_SECONDS) / .24);
            Vec3 attention = hand == null ? face : face.lerp(hand, .40 * (1 - released));
            Vec3 destination = eye.add(client.player.getViewVector(partial).scale(4));
            point = attention.lerp(destination, smooth((snapshot.seconds() - 3.32) / 0.64));
        }
        if ("HAND_GUIDE_BACK".equals(snapshot.phase()) && anchors != null && tavern()) {
            point = face == null ? anchors.actor().add(0, 1.6, 0) : face;
        }
        return point;
    }

    public static float cameraAimWeight() {
        if (!"PLAYER_DEFEAT".equals(snapshot.phase())) return 1;
        double t = Math.clamp(snapshot.seconds() / 0.42, 0.0, 1.0);
        return (float) (t * t * (3 - 2 * t));
    }

    public static boolean exactCameraAim() {
        return "PLAYER_DEFEAT".equals(snapshot.phase()) && snapshot.seconds() >= HIT_TIME - 0.25
                && snapshot.seconds() <= HIT_TIME + 0.04;
    }

    public static float cameraHandoffWeight() {
        return "HAND_GUIDE_BACK".equals(snapshot.phase()) ? (float) smooth((snapshot.seconds() - 4.60) / 0.28) : 0;
    }

    static void scoreNote(FemmeSnapshot state, double elapsed, int visibleStep) {
        String scope = key(state);
        if (state != snapshot && !scope.equals(key(snapshot))) return;
        SOUNDS.scoreNote(Minecraft.getInstance(), state, scope, elapsed, visibleStep, true);
    }
}


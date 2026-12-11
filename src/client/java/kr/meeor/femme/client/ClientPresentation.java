package kr.meeor.femme.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import kr.meeor.femme.FemmeMod;
import kr.meeor.femme.model.FemmeSceneRenderer;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.slf4j.LoggerFactory;
import org.joml.Matrix4f;

public final class ClientPresentation {
    private static final Identifier WATER = FemmeMod.id("tavern_water");
    private static final Identifier WATER_LOW = FemmeMod.id("tavern_water_low");
    private static final double IMPACT = 46 / 20.0;
    private static final long CORRIDOR_REVEAL_GRACE_NANOS = 120_000_000L;
    public static final int SCENE_UNIFORM_BYTES = 128;
    private static final Matrix4f inverseViewProjection = new Matrix4f();
    private static final long animationClockOrigin = System.nanoTime();
    private static final PassageFrame passageFrame = new PassageFrame();
    private static long pinkStart;
    private static long passageStart;
    private static long firstLitCorridorFrame;
    private static boolean handSubmitted;
    private static boolean incomingFrameReady;
    private static String lastEvent = "";
    private static boolean reducedEffects;
    private static String waterAmount = "normal";

    private ClientPresentation() {
    }

    static void register() {
        loadPreferences();
        for (Identifier id : List.of(VanillaHudElements.HOTBAR, VanillaHudElements.HEALTH_BAR,
                VanillaHudElements.ARMOR_BAR, VanillaHudElements.FOOD_BAR, VanillaHudElements.AIR_BAR,
                VanillaHudElements.MOUNT_HEALTH, VanillaHudElements.INFO_BAR, VanillaHudElements.EXPERIENCE_LEVEL,
                VanillaHudElements.HELD_ITEM_TOOLTIP, VanillaHudElements.MOB_EFFECTS, VanillaHudElements.BOSS_BAR)) {
            HudElementRegistry.replaceElement(id, original -> (graphics, delta) -> {
                if (!FemmeClient.active()) original.extractRenderState(graphics, delta);
            });
        }
        HudElementRegistry.replaceElement(VanillaHudElements.CHAT, original -> (graphics, delta) -> {
            if (!FemmeClient.active() || Minecraft.getInstance().gui.screen() instanceof ChatScreen)
                original.extractRenderState(graphics, delta);
        });
        HudElementRegistry.replaceElement(VanillaHudElements.CROSSHAIR, original -> (graphics, delta) -> {
            if (!FemmeClient.lookLocked()) original.extractRenderState(graphics, delta);
        });
        HudElementRegistry.addLast(FemmeMod.id("cinematic_overlay"), ClientPresentation::overlay);
    }

    private static void loadPreferences() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("femme-client.properties");
        Properties preferences = new Properties();
        if (Files.isRegularFile(file)) {
            try (Reader reader = Files.newBufferedReader(file)) {
                preferences.load(reader);
            } catch (IOException exception) {
                LoggerFactory.getLogger("femme/client").warn("Could not read {}", file, exception);
            }
        }
        reducedEffects = Boolean.parseBoolean(System.getProperty("femme.reducedEffects",
                preferences.getProperty("reducedEffects", "false")));
        waterAmount = System.getProperty("femme.tavernDistortion",
                preferences.getProperty("tavernDistortion", reducedEffects ? "low" : "normal"));
    }

    public static Identifier tavernDistortion() {
        var state = FemmeClient.snapshot();
        if (!state.active() || (!state.entry() && !FemmeClient.tavern())) return null;
        return "low".equalsIgnoreCase(waterAmount) ? WATER_LOW : WATER;
    }

    private static boolean crossingDimensions(String phase) {
        return "CORRIDOR_TRANSITION".equals(phase) || "CORRIDOR_READY".equals(phase) || "CORRIDOR_TRAVEL".equals(phase);
    }

    public static boolean crossingDimensions() {
        return crossingDimensions(FemmeClient.snapshot().phase());
    }

    public static boolean loadingFrameAvailable() {
        FemmeSnapshot state = FemmeClient.snapshot();
        return crossingDimensions(state.phase()) && passageFrame.available(state);
    }

    public static boolean drawLoadingPassage(GuiGraphicsExtractor gui) {
        FemmeSnapshot state = FemmeClient.snapshot();
        return crossingDimensions(state.phase()) && passageFrame.draw(gui, state,
                Minecraft.getInstance().gui.screen() instanceof LevelLoadingScreen, passageStart);
    }

    public static void captureGuideFrame(RenderTarget source) {
        FemmeSnapshot state = FemmeClient.snapshot();
        if (!"HAND_GUIDE".equals(state.phase()) && !"CORRIDOR_TRANSITION".equals(state.phase())) return;
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.gui.screen() instanceof LevelLoadingScreen || FemmeClient.tavern()
                || !Double.isFinite(FemmeSceneRenderer.latestGuideGap())) return;
        passageFrame.capture(source, state);
    }

    public static void checkIncomingPassageFrame() {
        FemmeSnapshot state = FemmeClient.snapshot();
        Minecraft client = Minecraft.getInstance();
        if ("CORRIDOR_READY".equals(state.phase()) || "CORRIDOR_TRAVEL".equals(state.phase())) {
            if (!canShowIncoming(client) || !FemmeClient.corridorFrameLit(client)) return;
            FemmeClient.announceCorridorReady(client);
            if (!incomingFrameReady) {
                long now = System.nanoTime();
                if (firstLitCorridorFrame == 0) firstLitCorridorFrame = now;
                boolean linked = FemmeClient.corridorLinkInView(client, handSubmitted);
                if (linked || "CORRIDOR_TRAVEL".equals(state.phase()) || now - firstLitCorridorFrame >= CORRIDOR_REVEAL_GRACE_NANOS) {
                    incomingFrameReady = true;
                    LoggerFactory.getLogger("femme/passage").info("Femme corridor live view released in {} at {}s (grip visible={})",
                            state.phase(), state.seconds(), linked);
                }
            }
        }
    }

    public static void beginPassageRenderFrame() {
        handSubmitted = false;
    }

    public static void markPassageHandSubmitted() {
        handSubmitted = true;
    }

    public static void finishPassageFrame(boolean worldComposited) {
        passageFrame.finishWarmupFrame();
        String phase = FemmeClient.snapshot().phase();
        if ("HAND_GUIDE".equals(phase) || "CORRIDOR_TRANSITION".equals(phase) || "CORRIDOR_READY".equals(phase)) return;
        if ("CORRIDOR_TRAVEL".equals(phase) && (!worldComposited || !incomingFrameReady
                || !canShowIncoming(Minecraft.getInstance()))) return;
        releasePassageFrame();
    }

    public static void releasePassageFrame() {
        passageFrame.finishWarmupFrame();
        passageFrame.clear();
    }

    private static boolean canShowIncoming(Minecraft client) {
        return FemmeClient.tavern() && !(client.gui.screen() instanceof LevelLoadingScreen)
                && client.gameRenderer.gameRenderState().shouldRenderLevel;
    }

    public static void writeScene(java.nio.ByteBuffer data) {
        FemmeSnapshot state = FemmeClient.snapshot();
        String phase = state.phase();
        double seconds = state.seconds();
        boolean death = "PLAYER_DEFEAT".equals(phase);
        double pink = pinkStart == 0 ? -1 : (System.nanoTime()-pinkStart) / 1.0e9;
        double red = death && seconds >= IMPACT ? (reducedEffects ? .53 : .78) : 0;
        double black = death ? ease((seconds-2.48)/.52) : 0;
        if ("PLAYER_RESPAWN_IN_BAR".equals(phase)) black = 1-ease(seconds/.57);
        if ("DRAW".equals(phase)) black = ease((seconds-1)/.6);
        if ("DRAW_RESTART".equals(phase)) black = 1-ease(seconds/.5);
        if ("RETURN_TO_WORLD".equals(phase)) black = ease(seconds/.7);
        double turnGlow = state.number("multiplier",1)>1 && "TURN_SETUP".equals(phase) ? Math.sin(Math.PI*ease(seconds/.45)) : 0;
        double intoxication = (double)state.number("playerDrunk",0) / Math.max(1,state.number("playerMax",45));
        data.putFloat((float)pink).putFloat((float)red).putFloat((float)black).putFloat(reducedEffects ? .65f : 1f);
        data.putFloat("off".equalsIgnoreCase(waterAmount) ? 0 : 1).putFloat((float)Math.min(1,intoxication))
                .putFloat((float)turnGlow).putFloat(death ? (float)ease(seconds/2.2) : 0);
        double gate = switch (phase) {
            case "CORRIDOR_TRANSITION" -> ease(seconds / (state.number("phaseTicks",30)/20.0));
            case "CORRIDOR_READY" -> 1;
            case "CORRIDOR_TRAVEL" -> 1-ease(seconds/1.3);
            default -> 0;
        };
        float passageTime = passageStart == 0 ? 0 : (System.nanoTime() - passageStart) * 1.e-9f;
        float roomTime = (System.nanoTime() - animationClockOrigin) * 1.e-9f;
        data.putFloat((float)gate).putFloat(FemmeClient.tavern() ? 1 : 0).putFloat(passageTime).putFloat(roomTime);
        var camera = Minecraft.getInstance().gameRenderer.mainCamera();
        var anchor = state.anchors();
        if (anchor == null || !FemmeClient.tavern()) {
            data.putFloat(0).putFloat(0).putFloat(0).putFloat(0);
            inverseViewProjection.identity();
        } else {
            var eye = camera.position().subtract(anchor.table());
            data.putFloat((float)eye.x).putFloat((float)eye.y).putFloat((float)eye.z)
                    .putFloat(RenderSystem.getDevice().getDeviceInfo().isZZeroToOne() ? 1 : -1);
            camera.getViewRotationProjectionMatrix(inverseViewProjection).invert();
        }
        inverseViewProjection.get(data.position(), data);
        data.position(data.position() + 64);
    }

    static void beginDrink() {
        pinkStart = 0;
    }

    static void onState(FemmeSnapshot current, FemmeSnapshot previous) {
        if ("CORRIDOR_TRANSITION".equals(current.phase()) && !current.phase().equals(previous.phase())) {
            passageStart = System.nanoTime();
            firstLitCorridorFrame = 0;
            incomingFrameReady = false;
        }
        String event = current.text("eventId", "");
        if ("DRINK_ANIMATION".equals(current.phase()) && !event.isEmpty() && !event.equals(lastEvent) && current.flag("playerStrong")) {
            lastEvent = event;
            pinkStart = System.nanoTime();
        }
        if (!"DRINK_ANIMATION".equals(current.phase())) pinkStart = 0;
    }

    static void reset() {
        pinkStart = 0;
        passageStart = 0;
        firstLitCorridorFrame = 0;
        incomingFrameReady = false;
        lastEvent = "";
    }

    private static void overlay(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        FemmeSnapshot snapshot = FemmeClient.snapshot();
        String phase = snapshot.phase();
        if ("ENTRY_PREPARE".equals(phase) || "FEMME_SUMMON".equals(phase) || "HAND_GUIDE".equals(phase)) {
            passageFrame.warmup(graphics, snapshot);
        }
        // Keep a HUD fallback if the GPU backend or an active resource pack rejects the custom pass.
        Identifier shader = tavernDistortion();
        boolean composed = shader != null && net.minecraft.client.Minecraft.getInstance().gameRenderer
                .getAppliedPostEffects().contains(shader);
        if ("PLAYER_DEFEAT".equals(phase)) {
            if (!composed) death(graphics, snapshot.seconds());
            return;
        }
        if ("PLAYER_RESPAWN_IN_BAR".equals(phase)) {
            double time = snapshot.seconds();
            if (!composed) fill(graphics, 0x000000, (int) Math.round(255 * (1 - ease(time / 0.57))));
            return;
        }
        if (crossingDimensions(phase)) {
            Minecraft client = Minecraft.getInstance();
            boolean tavern = FemmeClient.tavern();
            boolean awaitIncomingFrame = client.level == null
                    || ("CORRIDOR_TRANSITION".equals(phase) && tavern)
                    || (("CORRIDOR_READY".equals(phase) || "CORRIDOR_TRAVEL".equals(phase))
                        && (!incomingFrameReady || !canShowIncoming(client)));
            if (awaitIncomingFrame && !(client.gui.screen() instanceof LevelLoadingScreen)) drawLoadingPassage(graphics);
            return;
        }
        if ("RETURN_TO_WORLD".equals(phase)) {
            if (!composed) fill(graphics, 0x000000, (int) Math.round(255 * ease(snapshot.seconds() / .7)));
            return;
        }
        if ("DEBUG_PREVIEW".equals(phase)) {
            switch (snapshot.text("debugEffect", "")) {
                case "pink" -> {
                    if (snapshot.seconds() < 1.6) pink(graphics, snapshot.seconds());
                }
                case "death" -> death(graphics, snapshot.seconds() + 1.9);
                case "black" -> fill(graphics, 0x000000, 255);
                case "draw" -> fill(graphics, 0x110b16, 96);
                default -> {
                }
            }
            return;
        }
        if (pinkStart != 0) {
            double time = (System.nanoTime() - pinkStart) / 1_000_000_000.0;
            if (time >= 1.6) pinkStart = 0;
            else if (!composed) pink(graphics, time);
        }
    }

    private static void death(GuiGraphicsExtractor graphics, double seconds) {
        if (seconds < IMPACT) return;
        int redAlpha = reducedEffects ? 135 : 190;
        fill(graphics, 0x981d38, redAlpha);
        int shade = (int) Math.round(255 * ease((seconds - 2.48) / 0.52));
        fill(graphics, 0x000000, shade);
    }

    private static void pink(GuiGraphicsExtractor graphics, double elapsed) {
        int maxOpacity = reducedEffects ? 170 : 255;
        if (elapsed < 0.1) {
            fill(graphics, 0xffc5dd, (int) Math.round(maxOpacity * ease(elapsed / 0.1)));
            return;
        }
        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        double centerX = width / 2.0;
        double centerY = height / 2.0;
        double diagonal = Math.hypot(centerX, centerY);
        double radius = (diagonal + 2) * ease((elapsed - 0.1) / 1.5);
        int stride = Math.max(1, height / 128);
        int color = (maxOpacity << 24) | 0xffc5dd;
        for (int y = 0; y < height; y += stride) {
            int bottom = Math.min(height, y + stride);
            double row = y + (bottom - y) / 2.0 - centerY;
            if (Math.abs(row) >= radius) {
                graphics.fill(0, y, width, bottom, color);
                continue;
            }
            double inside = Math.sqrt(radius * radius - row * row);
            int left = Math.clamp((int) Math.floor(centerX - inside), 0, width);
            int right = Math.clamp((int) Math.ceil(centerX + inside), 0, width);
            if (left > 0) graphics.fill(0, y, left, bottom, color);
            if (right < width) graphics.fill(right, y, width, bottom, color);
        }
    }

    private static void fill(GuiGraphicsExtractor graphics, int rgb, int alpha) {
        if (alpha > 0) {
            graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), (Math.min(255, alpha) << 24) | rgb);
        }
    }

    private static double ease(double value) {
        double t = Math.clamp(value, 0.0, 1.0);
        return t * t * (3 - 2 * t);
    }
}


package kr.meeor.femme.client;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import kr.meeor.femme.FemmeMod;
import kr.meeor.femme.RoundTimeline;
import kr.meeor.femme.model.FemmeSceneRenderer;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Screen-space tavern HUD. World anchors only tell the HUD where a visible prop is. */
final class WorldTableUi {
    private static final String[] DIFFICULTIES = {"응애", "쉬움", "보통", "어려움", "매우 어려움", "극악"};
    private static final int[] MAX_CHANGES = {-100, -10, -1, 1, 10, 100};
    private static final int PAPER = 0xffffefdd, GOLD = 0xffffe998, PINK = 0xffffa8cc, MINT = 0xffabebe0;
    private static final int INK = 0xf5211423;
    private static final Identifier COIN = FemmeMod.id("hud/coin");
    private static final Identifier SCOREBOARD = FemmeMod.id("hud/scoreboard");
    private static final Identifier CHOICE = FemmeMod.id("hud/choice");
    private static final Identifier DIALOGUE = FemmeMod.id("hud/dialogue");
    private static final NumberFormat COIN_FORMAT = NumberFormat.getIntegerInstance(Locale.ROOT);
    private static final FontDescription MISANS = new FontDescription.Resource(FemmeMod.id("misans"));

    private final List<Control> controls = new ArrayList<>();
    private FemmeSnapshot state = FemmeSnapshot.IDLE;
    private String notice = "";
    private String lastDrawnNotice = "";
    private String lastDrawnTurn = "";
    private String lastDrawnScoreGlass = "";
    private String lastDrawnEventDialogue = "";
    private final String[] lastDrawnCupLabels = {"", "", ""};
    private long noticeExpires;
    private long noticeSequence;
    private long lastDrawnCoins = -1;
    private String coinEvent = "";
    private long coinChange;
    private long coinChangeExpires;
    private long effectResultExpires;
    private int hover;
    private String playerName;

    WorldTableUi() {
        HudElementRegistry.addLast(FemmeMod.id("table_hud"), this::render);
    }

    void update(ClientLevel level, FemmeSnapshot next, int hovered, String name) {
        if (level == null || !next.active()) { clear(); return; }
        String event = next.text("coinEventId", "");
        if (!event.equals(coinEvent)) {
            if (state.active() && !event.isEmpty()) {
                coinChange = next.longNumber("coinChange", 0);
                coinChangeExpires = System.nanoTime() + 1_100_000_000L;
                if (coinChange < 0 && event.contains(":reroll_effect:")) effectResultExpires = coinChangeExpires;
            }
            coinEvent = event;
        }
        if (!state.phase().equals(next.phase()) || state.number("previewRevision", 0) != next.number("previewRevision", 0))
            controls.clear();
        state = next;
        hover = hovered;
        playerName = name;
        if (!usesControls()) controls.clear();
    }

    void clear() {
        controls.clear();
        state = FemmeSnapshot.IDLE;
        lastDrawnCoins = -1;
        lastDrawnTurn = "";
        lastDrawnScoreGlass = "";
        lastDrawnEventDialogue = "";
        Arrays.fill(lastDrawnCupLabels, "");
        coinEvent = "";
        coinChange = 0;
        coinChangeExpires = 0;
        effectResultExpires = 0;
    }

    void showNotice(String message) {
        notice = message;
        noticeExpires = System.nanoTime() + 4_500_000_000L;
        noticeSequence++;
    }

    void clearNotice() {
        notice = "";
        lastDrawnNotice = "";
    }

    String visibleNotice() { return lastDrawnNotice; }
    long noticeSequence() { return noticeSequence; }
    long visibleCoinBalance() { return lastDrawnCoins; }
    String visibleTurnBanner() { return lastDrawnTurn; }
    String visibleScoreGlass() { return lastDrawnScoreGlass; }
    String visibleEventDialogue() { return lastDrawnEventDialogue; }
    String visibleCupLabel(int slot) { return slot >= 0 && slot < lastDrawnCupLabels.length ? lastDrawnCupLabels[slot] : ""; }

    private boolean usesControls() {
        return "SESSION_SETUP".equals(state.phase()) || "WAIT_TURN_CONFIRM".equals(state.phase());
    }

    Target target() {
        if (!usesControls()) return null;
        Control closest = null;
        for (Control control : controls) {
            if (control.hovered() && (closest == null || control.distance() < closest.distance())) closest = control;
        }
        return closest == null ? null : closest.target();
    }

    private void render(GuiGraphicsExtractor gui, DeltaTracker tracker) {
        controls.clear();
        lastDrawnNotice = "";
        lastDrawnTurn = "";
        lastDrawnScoreGlass = "";
        lastDrawnEventDialogue = "";
        Arrays.fill(lastDrawnCupLabels, "");
        lastDrawnCoins = -1;
        if (System.nanoTime() >= noticeExpires) notice = "";
        var mc = Minecraft.getInstance();
        boolean table = state.active() && state.anchors() != null && !state.entry();
        if ((!table && notice.isEmpty()) || mc.player == null || mc.level == null || mc.gui.screen() != null) return;
        // Use the game window aspect with a constant vertical design space at every GUI scale.
        float scale = gui.guiHeight() / 290f;
        int w = Math.round(gui.guiWidth() / scale), h = 290;
        var pose = gui.pose();
        pose.pushMatrix();
        pose.scale(scale, scale);
        try {
            if (table) {
                renderTable(gui, w, h);
                wallet(gui, state);
            }
            if (!notice.isEmpty()) {
                int captionHeight = state.turnEvent() ? h - 62 : table && !"BAR_FREE_ROAM".equals(state.phase()) ? h - 33 : h;
                caption(gui, w, captionHeight, notice, true);
                lastDrawnNotice = notice;
            }
        } finally {
            pose.popMatrix();
        }
    }

    private void renderTable(GuiGraphicsExtractor gui, int w, int h) {
        switch (state.phase()) {
            case "SESSION_SETUP" -> setup(gui, w, h);
            case "EVENT_REVEAL", "WAIT_EVENT_CONFIRM" -> eventPortrait(gui, w, h, state);
            case "BAR_FREE_ROAM" -> {
                glasses(gui, w, h);
                var mc = Minecraft.getInstance();
                var stool = net.minecraft.core.BlockPos.containing(state.anchors().point(0, 0, 2));
                if (mc.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit && hit.getBlockPos().equals(stool)
                        && notice.isEmpty()) caption(gui, w, h, "의자에 우클릭해 대결 시작", false);
            }
            case "DOOR_BLOCK" -> {
                if (state.seconds() >= 1.25 && state.seconds() < 2.67)
                    caption(gui, w, h, "너는 지옥에 갇힌 거야. 돌아갈 수 없어.", true);
            }
            case "PLAYER_RESPAWN_IN_BAR", "RETURN_TO_WORLD", "RELEASE_CINEMATIC", "HAND_GUIDE_BACK",
                 "PLAYER_DEFEAT", "DEBUG_PREVIEW" -> { }
            default -> match(gui, w, h);
        }
    }

    private void setup(GuiGraphicsExtractor gui, int w, int h) {
        int current = state.number("playerMax", 45), difficulty = state.difficulty();
        setupLabel(gui, w, h, -1.03, 1.97, .05, "최대 취기  " + current, MINT, null);
        for (int i = 0; i < MAX_CHANGES.length; i++) {
            int d = MAX_CHANGES[i], value = Math.clamp(current + d, 15, 999);
            if (current == value) continue;
            setupLabel(gui, w, h, -1.03 + (i % 3 - 1) * .22, i < 3 ? 1.72 : 1.51, .05,
                    (d > 0 ? "+" : "") + d, PAPER, new Target("setup_max", value));
        }
        setupLabel(gui, w, h, 1.03, 1.97, .05, "난이도", PINK, null);
        setupLabel(gui, w, h, 1.03, 1.72, .05, DIFFICULTIES[difficulty], PAPER, null);
        setupLabel(gui, w, h, 1.03, 1.51, .05, "팜수르 최대  " + state.number("femmeMax", current), PINK, null);
        if (difficulty > 0) setupLabel(gui, w, h, .72, 1.72, .05, "‹", PAPER, new Target("setup_difficulty", difficulty - 1));
        if (difficulty < DIFFICULTIES.length - 1) setupLabel(gui, w, h, 1.34, 1.72, .05, "›", PAPER, new Target("setup_difficulty", difficulty + 1));
        setupLabel(gui, w, h, 0, 1.30, .62, "대결 시작", PINK, new Target("start", 0));
        caption(gui, w, h, "패배 시 사망 · 이 월드의 아이템 드롭 규칙 적용", false);
    }

    private void setupLabel(GuiGraphicsExtractor gui, int w, int h, double x, double y, double z,
                            String label, int color, Target action) {
        Point p = project(state.anchors().point(x, y, z), w, h);
        if (p == null || !p.visible(w, h, 32)) return;
        Component message = styled(label);
        boolean hangul = label.chars().anyMatch(letter -> letter >= '가' && letter <= '힣');
        float size = hangul ? 1.17f : action == null ? .93f : .88f;
        int half = Math.max(7, Math.round(Minecraft.getInstance().font.width(message) * size / 2) + (hangul ? 5 : 3));
        int vertical = hangul ? 9 : 7;
        int dx = p.x - w / 2, dy = p.y - h / 2;
        boolean enabled = action != null && action.enabled();
        boolean selected = enabled && Math.abs(dx) <= half && Math.abs(dy) <= vertical;
        if (enabled) controls.add(new Control(action, selected, dx * dx + dy * dy));
        int tint = action != null && !enabled ? 0xffa08a95 : 0xffffffff;
        gui.blitSprite(RenderPipelines.GUI_TEXTURED, CHOICE, p.x - half, p.y - vertical, half * 2 + 1, vertical * 2 + 1, tint);
        if (selected) {
            gui.fill(p.x - half + 2, p.y - vertical + 2, p.x + half - 1, p.y + vertical - 1, 0x30dcaa68);
            gui.fill(p.x - half + 2, p.y + vertical - 1, p.x + half - 1, p.y + vertical, GOLD);
        }
        text(gui, message, p.x, p.y, size, selected ? GOLD : color, false);
    }

    private void match(GuiGraphicsExtractor gui, int w, int h) {
        double elapsed = state.seconds() * 20;
        boolean left = "SCORE_LEFT".equals(state.phase()), right = "SCORE_RIGHT".equals(state.phase());
        boolean returning = "SCORE_RETURN".equals(state.phase());
        float glide = (float) FemmeClient.smooth(elapsed / RoundTimeline.BOARD_GLIDE_TICKS);
        float leftFocus = left ? glide : right ? 1 - glide : 0;
        float rightFocus = right ? glide : returning ? 1 - glide : 0;
        board(gui, w, h, false, leftFocus, rightFocus);
        board(gui, w, h, true, rightFocus, leftFocus);
        glasses(gui, w, h);
        if ((left || right) && elapsed >= RoundTimeline.BOARD_GLIDE_TICKS + RoundTimeline.BOARD_PAUSE_TICKS)
            tallyGlass(gui, w, h, right);
        turnBanner(gui, w, state, false);
        if ("WAIT_TURN_CONFIRM".equals(state.phase())) chooseTurn(gui, w, h);
        String words = switch (state.phase()) {
            case "WAIT_LIGHT_PICK" -> "불붙일 잔을 우클릭 · Esc 취소";
            case "WAIT_PLAYER_PICK" -> "마실 잔을 우클릭 · Esc 취소";
            case "FEMME_PICK" -> "팜수르가 잔을 고르는 중";
            case "DRAW", "DRAW_RESTART" -> "무승부";
            case "FEMME_DEFEAT" -> "팜수르 패배";
            case "DRINK_ANIMATION" -> {
                double t = state.seconds();
                boolean strong = "drink_strong".equals(state.text("femmeDrinkClip", ""));
                yield strong ? (t >= 2.34 && t <= 3.55 ? "맛있다!" : "")
                        : t >= 1.8 && t < 2.2 ? "음?" : t >= 2.2 && t < 3.25 ? "물인가~" : "";
            }
            default -> "";
        };
        if (!words.isEmpty()) caption(gui, w, h, words, "DRINK_ANIMATION".equals(state.phase()));
    }

    private void turnBanner(GuiGraphicsExtractor gui, int w, FemmeSnapshot snapshot, boolean event) {
        int multiplier = snapshot.number("lastMultiplier", snapshot.number("multiplier", 1));
        lastDrawnTurn = event && multiplier > 1 ? "이번 턴 " + effectName(multiplier) + " ×" + multiplier
                : "턴 " + snapshot.number("turn", 1) + (multiplier > 1 ? " · " + effectName(multiplier) : "");
        Component message = styled(lastDrawnTurn);
        int width = Minecraft.getInstance().font.width(message);
        float size = Math.min(1.17f, Math.max(1, w - 28f) / Math.max(1, width));
        int half = Math.round(width * size / 2) + 8;
        gui.blitSprite(RenderPipelines.GUI_TEXTURED, CHOICE, w / 2 - half, 5, 2 * half, 23);
        if (event && System.nanoTime() < effectResultExpires) gui.fill(w / 2 - half + 8, 26, w / 2 + half - 8, 27, GOLD);
        text(gui, message, w / 2, 16, size, multiplier > 1 ? GOLD : PAPER, false);
    }

    void drawChoiceScreen(GuiGraphicsExtractor gui, TableChoiceScreen.Menu menu) {
        FemmeSnapshot snapshot = FemmeClient.snapshot();
        float scale = gui.guiHeight() / 290f;
        int width = Math.round(gui.guiWidth() / scale);
        var pose = gui.pose();
        pose.pushMatrix();
        pose.scale(scale, scale);
        try {
            if (menu == TableChoiceScreen.Menu.EVENT) eventPortrait(gui, width, 290, snapshot);
            else match(gui, width, 290);
            wallet(gui, snapshot);
        } finally {
            pose.popMatrix();
        }
    }

    private void eventPortrait(GuiGraphicsExtractor gui, int w, int h, FemmeSnapshot snapshot) {
        turnBanner(gui, w, snapshot, true);
        String speech = snapshot.text("eventDialogue", "");
        lastDrawnEventDialogue = speech.isBlank() ? "저기....좀더 즐겨보지 않을래?" : speech;
        caption(gui, w, h, lastDrawnEventDialogue, true);
    }

    static void drawChoiceButton(GuiGraphicsExtractor gui, int x, int y, int width, int height, Component label,
                                 String detail, boolean enabled, boolean highlighted) {
        gui.blitSprite(RenderPipelines.GUI_TEXTURED, CHOICE, x, y, width, height, enabled ? 0xffffffff : 0xffa08a95);
        if (enabled && highlighted) gui.fill(x + 3, y + 3, x + width - 3, y + height - 3, 0x37dcaa68);
        var font = Minecraft.getInstance().font;
        float scale = height / 36f;
        float inner = Math.max(1, width - 12f * scale);
        int labelY = y + Math.round(height * (detail.isEmpty() ? .5f : .33f));
        text(gui, label, x + width / 2, labelY,
                Math.min(1.25f * scale, inner / Math.max(1, font.width(label))),
                enabled ? highlighted ? GOLD : PAPER : 0xffad90a4, false);
        if (!detail.isEmpty()) {
            Component cost = styled(detail);
            text(gui, cost, x + width / 2, y + Math.round(height * .71f),
                    Math.min(scale, inner / Math.max(1, font.width(cost))), enabled ? GOLD : 0xffad90a4, false);
        }
    }

    private static String effectName(int multiplier) {
        return switch (multiplier) {
            case 1 -> "일반";
            case 2 -> "더블";
            case 3 -> "트리플";
            default -> "배율";
        };
    }

    private void chooseTurn(GuiGraphicsExtractor gui, int w, int h) {
        String selection = state.turnSelection();
        if (selection.isEmpty()) return;
        boolean allowed = state.flag("canReroll");
        Target reroll = new Target("reroll:" + selection, 0, allowed);
        setupLabel(gui, w, h, -.48, 1.70, .12, "다시 굴리기", allowed ? MINT : 0xffad90a4, reroll);
        setupLabel(gui, w, h, .48, 1.70, .12, "결정", GOLD, new Target("confirm:" + selection, 0));

        int free = state.number("freeRerolls", 0);
        long price = state.longNumber("rerollPrice", 0);
        String cost = free > 0 ? "다시 굴리기 · 무료 " + free + "회"
                : "다시 굴리기 · " + coinNumber(price) + "코인" + (allowed ? "" : " · 잔액 부족");
        caption(gui, w, h, cost, false);
    }

    private void wallet(GuiGraphicsExtractor gui, FemmeSnapshot snapshot) {
        long balance = snapshot.longNumber("coins", -1);
        if (balance < 0) return;

        int x = 8, y = 117;
        Component amount = styled(coinNumber(balance));
        int amountWidth = Minecraft.getInstance().font.width(amount);
        int right = x + 34 + amountWidth;
        gui.blitSprite(RenderPipelines.GUI_TEXTURED, CHOICE, x, y, right - x, 28);
        gui.blitSprite(RenderPipelines.GUI_TEXTURED, COIN, x + 4, y + 4, 20, 20);
        text(gui, amount, x + 27 + amountWidth / 2, y + 14, 1.1f, GOLD, false);
        if (coinChange != 0 && System.nanoTime() < coinChangeExpires) {
            String signed = (coinChange > 0 ? "+" : "") + coinNumber(coinChange);
            text(gui, styled(signed), (x + right) / 2, y + 35, 0.9f, coinChange > 0 ? MINT : PINK, true);
        }
        lastDrawnCoins = balance;
    }

    private static String coinNumber(long amount) {
        return COIN_FORMAT.format(amount);
    }

    private void board(GuiGraphicsExtractor gui, int w, int h, boolean player, float focus, float otherFocus) {
        // The passive board slides out while the camera crosses the table. The focused board lands
        // at the optical center, and remains upright even during the room distortion.
        int side = player ? 1 : -1;
        float dock = w / 2f + side * (w / 2f - 36);
        int x = Math.round(dock + (w / 2f - dock) * focus + side * 73 * otherFocus);
        if (x < -55 || x > w + 55) return;
        int y = Math.round(h * (.27f + .19f * focus));
        float size = 1 + .83f * focus;
        var pose = gui.pose();
        pose.pushMatrix();
        pose.translate(x, y);
        pose.scale(size, size);
        int accent = player ? MINT : PINK;
        gui.blitSprite(RenderPipelines.GUI_TEXTURED, SCOREBOARD, -32, -34, 64, 68);
        gui.fill(-10, 10, 11, 11, accent);
        Component title = styled(player ? playerName : "팜수르");
        text(gui, title, 0, -14, Math.min(.92f, 52f / Math.max(1, Minecraft.getInstance().font.width(title))), accent, false);
        String prefix = player ? "player" : "femme";
        double elapsed = state.seconds() * 20;
        int value = displayedScore(state, player, elapsed);
        int before = state.number(prefix + "Drunk", 0);
        boolean decreasing = false;
        if ((player ? "SCORE_RIGHT" : "SCORE_LEFT").equals(state.phase())) {
            decreasing = value < before;
            FemmeClient.scoreNote(state, elapsed, value - before);
        }
        int max = state.number(prefix + "Max", 45);
        text(gui, styled(Integer.toString(value)), 0, 1, 1.85f, decreasing ? MINT : value >= max ? PINK : PAPER, false);
        text(gui, styled(Integer.toString(max)), 0, 19, 1.12f, PAPER, false);
        pose.popMatrix();
    }

    static int displayedScore(FemmeSnapshot state, boolean player, double phaseTicks) {
        String prefix = player ? "player" : "femme";
        int base = state.number(prefix + "Drunk", 0);
        if (!(player ? "SCORE_RIGHT" : "SCORE_LEFT").equals(state.phase())) return base;
        return base + RoundTimeline.counted(phaseTicks, state.number(prefix + "Delta", 0));
    }

    private void glasses(GuiGraphicsExtractor gui, int w, int h) {
        Point[] drawn = new Point[3];
        for (int i = 0; i < drawn.length; i++) {
            var cup = FemmeSceneRenderer.cupVisual(i);
            if (cup == null || cup.scale() < .05f) continue;
            Point rim = cup.playerHeld() ? handRim(w, h) : project(cup.labelAnchor(), w, h);
            if (rim == null || !rim.visible(w, h, 0)) continue;
            if ("BAR_FREE_ROAM".equals(state.phase()) && hiddenByWall(cup.labelAnchor())) continue;
            boolean lit = (state.number("litCups", 0) & (1 << i)) != 0;
            int labelOffset = cup.held() ? 12 : lit ? 21 : 15;
            Point p = new Point(rim.x, rim.y - labelOffset);
            boolean overlap = false;
            for (int j = 0; j < i; j++) {
                if (drawn[j] != null && Math.abs(p.x - drawn[j].x) < 9 && Math.abs(p.y - drawn[j].y) < 11) overlap = true;
            }
            if (overlap) continue;
            drawn[i] = p;
            String value = "?";
            if (("TURN_PREVIEW".equals(state.phase()) || "WAIT_TURN_CONFIRM".equals(state.phase()))
                    && state.source().get("previewBases") instanceof com.google.gson.JsonArray bases
                    && bases.size() == 3) {
                value = Integer.toString(bases.get(i).getAsInt() * state.number("multiplier", 1));
            } else if (lit
                    && state.source().get("litStrengths") instanceof com.google.gson.JsonArray strengths
                    && strengths.size() == 3 && strengths.get(i).isJsonPrimitive()) {
                value = strengths.get(i).getAsString();
            }
            boolean selected = state.cupAim() && hover == i
                    && (!"WAIT_LIGHT_PICK".equals(state.phase()) || (state.number("litCups", 0) & (1 << i)) == 0);
            int color = value.startsWith("-") ? MINT : selected ? PAPER : GOLD;
            text(gui, styled(value), p.x, p.y, selected ? 2.0f : 1.75f, color, true);
            lastDrawnCupLabels[i] = value;
        }
    }

    private static Point handRim(int w, int h) {
        Vec3 v = FemmeSceneRenderer.playerCupLabelInView();
        if (v == null || v.z >= -.015) return null;
        var renderer = Minecraft.getInstance().gameRenderer;
        double fov = renderer.gameRenderState().levelRenderState.cameraRenderState.hudFov;
        double factor = h / (2 * Math.tan(Math.toRadians(fov / 2)) * -v.z);
        return new Point((int)Math.round(w / 2.0 + v.x * factor), (int)Math.round(h / 2.0 - v.y * factor));
    }

    private static boolean hiddenByWall(Vec3 rim) {
        var mc = Minecraft.getInstance();
        Vec3 eye = mc.gameRenderer.mainCamera().position();
        var hit = mc.level.clip(new ClipContext(eye, rim, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getLocation().distanceTo(rim) > .05;
    }

    private static Point project(Vec3 pos, int w, int h) {
        var renderer = Minecraft.getInstance().gameRenderer;
        var camera = renderer.mainCamera();
        Vec3 forward = Vec3.directionFromRotation(camera.xRot(), camera.yRot());
        if (pos.subtract(camera.position()).dot(forward) <= .04) return null;
        Vec3 p = renderer.projectPointToScreen(pos);
        if (!Double.isFinite(p.x) || !Double.isFinite(p.y)) return null;
        return new Point((int)Math.round((1 + p.x) * w / 2), (int)Math.round((1 - p.y) * h / 2));
    }

    private void tallyGlass(GuiGraphicsExtractor gui, int w, int h, boolean player) {
        String side = player ? "player" : "femme";
        if (!state.source().has(side + "Base")) return;
        int base = state.number(side + "Base", 0);
        int multiplier = state.number("lastMultiplier", state.number("multiplier", 1));
        int strength = state.number(side + "NominalDelta", base * multiplier);
        lastDrawnScoreGlass = Integer.toString(strength);

        int width = 70;
        int left = player ? w - 13 - width : 13, y = h - 33;
        int cx = left + 16, center = left + (width + 28) / 2;
        gui.blitSprite(RenderPipelines.GUI_TEXTURED, CHOICE, left, y - 17, width, 35);
        gui.fill(left, y + 17, left + width, y + 18, player ? MINT : PINK);
        // Shot glass silhouette, narrowed foot, translucent rim and a pink fill line.
        for (int row = 0; row < 21; row++) {
            int radius = 8 - row / 6;
            gui.fill(cx-radius, y-11+row, cx+radius+1, y-10+row, PAPER);
            if (row > 1 && row < 18)
                gui.fill(cx-radius+1, y-11+row, cx+radius, y-10+row, row < 6 ? 0xff55324c : strength < 0 ? 0xff438b86 : 0xffda498d);
        }
        text(gui, styled("도수"), center, y - 7, .9f, PAPER, false);
        text(gui, styled(lastDrawnScoreGlass), center, y + 7, 1.4f, strength < 0 ? MINT : GOLD, false);
    }

    private static void caption(GuiGraphicsExtractor gui, int w, int h, String words, boolean speech) {
        Component message = styled(words);
        int width = Minecraft.getInstance().font.width(message);
        float scale = Math.min(speech ? 1.45f : 1f, Math.max(1, w - 48f) / Math.max(1, width));
        int half = Math.round(width * scale / 2) + 17;
        int y = h - (speech ? 29 : 17);
        gui.blitSprite(RenderPipelines.GUI_TEXTURED, DIALOGUE, w / 2 - half, y - 12, half * 2, 24);
        text(gui, message, w / 2, y, scale, PAPER, false);
    }

    static Component styled(String words) {
        var line = Component.empty();
        int start = 0;
        while (start < words.length()) {
            boolean custom = usesMiSans(words.charAt(start));
            int end = start + 1;
            while (end < words.length() && usesMiSans(words.charAt(end)) == custom) end++;
            var run = Component.literal(words.substring(start, end));
            if (custom) run.withStyle(style -> style.withFont(MISANS));
            line.append(run);
            start = end;
        }
        return line;
    }

    private static boolean usesMiSans(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '?';
    }

    private static void text(GuiGraphicsExtractor gui, Component message, int x, int y, float size, int color, boolean outline) {
        var font = Minecraft.getInstance().font;
        var pose = gui.pose();
        pose.pushMatrix();
        pose.translate(x, y);
        pose.scale(size, size);
        int left = -font.width(message) / 2, top = -5;
        if (outline) {
            gui.text(font, message, left-1, top, INK, false);
            gui.text(font, message, left+1, top, INK, false);
            gui.text(font, message, left, top-1, INK, false);
            gui.text(font, message, left, top+1, INK, false);
        }
        gui.text(font, message, left, top, color, false);
        pose.popMatrix();
    }

    record Target(String action, int value, boolean enabled) {
        Target(String action, int value) { this(action, value, true); }
    }
    private record Control(Target target, boolean hovered, int distance) {}
    private record Point(int x, int y) {
        boolean visible(int w, int h, int margin) {
            return x >= -margin && x <= w + margin && y >= -margin && y <= h + margin;
        }
    }
}

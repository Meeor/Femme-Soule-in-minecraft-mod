package kr.meeor.femme.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.phys.Vec2;

/** Native pointer and keyboard controls over the live tavern scene. */
final class TableChoiceScreen extends Screen {
    enum Menu {
        EVENT("이번 턴 효과", "다시 굴리기", "결정"),
        CUP("잔 확인", "잔에 불붙이기", "잔 선택하기");

        final String title;
        final String left;
        final String right;

        Menu(String title, String left, String right) {
            this.title = title;
            this.left = left;
            this.right = right;
        }
    }

    private final WorldTableUi table;
    private final Menu menu;
    private ChoiceButton left;
    private ChoiceButton right;

    TableChoiceScreen(WorldTableUi table, Menu menu) {
        super(Component.literal(menu.title));
        this.table = table;
        this.menu = menu;
    }

    Menu menu() { return menu; }

    @Override
    protected void init() {
        float scale = height / 290f;
        int gap = Math.max(8, Math.round(14 * scale));
        int buttonWidth = Math.min(Math.round(120 * scale), Math.max(1, (width - gap - 16) / 2));
        int buttonHeight = Math.max(20, Math.round(36 * scale));
        int y = Math.round((menu == Menu.EVENT ? 201 : 242) * scale);
        left = addRenderableWidget(new ChoiceButton(width / 2 - gap / 2 - buttonWidth, y, buttonWidth, buttonHeight, menu, false));
        right = addRenderableWidget(new ChoiceButton(width / 2 + (gap + 1) / 2, y, buttonWidth, buttonHeight, menu, true));
    }

    Vec2 buttonCenter(boolean decide) {
        ChoiceButton button = decide ? right : left;
        return button == null ? null : new Vec2(button.getX() + button.getWidth() / 2f, button.getY() + button.getHeight() / 2f);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor gui, int mouseX, int mouseY, float delta) {
        left.active = menu == Menu.EVENT ? FemmeClient.snapshot().flag("canRerollEffect") : FemmeClient.canChooseCupLight();
        table.drawChoiceScreen(gui, menu);
        super.extractRenderState(gui, mouseX, mouseY, delta);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor gui, int mouseX, int mouseY, float delta) { }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    private static final class ChoiceButton extends Button {
        private final Menu menu;
        private final boolean decide;

        ChoiceButton(int x, int y, int width, int height, Menu menu, boolean decide) {
            super(x, y, width, height, WorldTableUi.styled(decide ? menu.right : menu.left), ignored -> {
                if (menu == Menu.EVENT) FemmeClient.chooseEffect(decide);
                else FemmeClient.chooseCupAction(decide);
            }, DEFAULT_NARRATION);
            this.menu = menu;
            this.decide = decide;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor gui, int mouseX, int mouseY, float delta) {
            WorldTableUi.drawChoiceButton(gui, getX(), getY(), getWidth(), getHeight(), getMessage(),
                    cost(), active, isHoveredOrFocused());
        }

        @Override
        protected MutableComponent createNarrationMessage() {
            var message = super.createNarrationMessage();
            String detail = cost();
            return detail.isEmpty() ? message : message.append(". ").append(detail);
        }

        private String cost() {
            if (decide) return "";
            String priceKey = menu == Menu.EVENT ? "effectRerollPrice" : "lightPrice";
            long price = FemmeClient.snapshot().longNumber(priceKey, 0);
            if (menu == Menu.CUP && price == 0) return "모두 확인함";
            return price + "코인" + (active ? "" : " · 잔액 부족");
        }
    }
}

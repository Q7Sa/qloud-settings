package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;

//? if <=1.19.2 {
/*import com.mojang.blaze3d.vertex.PoseStack;*/
//?} elif <26.1 {
/*import net.minecraft.client.gui.GuiGraphics;*/
//?} else {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?}

//? if >=1.21.11 {
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
//?}

/**
 * Base animated screen with smooth ease-out entrance, interpolated tab/scroll motion,
 * animated status banners, and version-agnostic input/render hooks.
 */
public abstract class AnimatedQloudScreen extends Screen {
    protected final Screen parent;
    private long openedAtMs;
    private long lastFrameMs;
    private String bannerText;
    private int bannerColor = 0xFF2DD4BF;
    private long bannerExpiresAtMs;

    protected double scrollOffset;
    protected double targetScrollOffset;

    protected AnimatedQloudScreen(Component title, Screen parent) {
        super(title);
        this.parent = parent;
    }

    @Override
    protected void init() {
        if (openedAtMs == 0L) {
            openedAtMs = System.currentTimeMillis();
            lastFrameMs = openedAtMs;
        }
        super.init();
    }

    protected <T extends AbstractWidget> T addQloudWidget(T widget) {
        return addRenderableWidget(widget);
    }

    protected void showBanner(String message, int color) {
        this.bannerText = message;
        this.bannerColor = color;
        this.bannerExpiresAtMs = System.currentTimeMillis() + 3500L;
    }

    protected float entranceProgress() {
        long elapsed = Math.max(0L, System.currentTimeMillis() - openedAtMs);
        float t = Math.min(1.0f, elapsed / 260.0f);
        return 1.0f - (float) Math.pow(1.0f - t, 3.0);
    }

    protected int slideOffsetY() {
        return Math.round((1.0f - entranceProgress()) * 14.0f);
    }

    protected float pulse(float speedHz) {
        double phase = (System.currentTimeMillis() % 60_000L) / 1000.0 * speedHz * Math.PI * 2.0;
        return (float) (0.5 + 0.5 * Math.sin(phase));
    }

    protected abstract void renderContent(UiCanvas canvas, int mouseX, int mouseY, float dtSeconds);

    protected boolean onMouseClick(double mouseX, double mouseY, int button) {
        return false;
    }

    protected boolean onMouseScroll(double mouseX, double mouseY, double deltaY) {
        return false;
    }

    protected boolean onKeyPress(int keyCode) {
        return false;
    }

    private void drawFrame(UiCanvas canvas, int mouseX, int mouseY) {
        long now = System.currentTimeMillis();
        float dt = Math.min(0.1f, Math.max(0.001f, (now - lastFrameMs) / 1000.0f));
        lastFrameMs = now;

        scrollOffset += (targetScrollOffset - scrollOffset) * Math.min(1.0, dt * 14.0);

        canvas.fill(0, 0, width, height, 0xEC090D16);
        canvas.fill(0, 0, width, 2, 0xFF38BDF8);

        renderContent(canvas, mouseX, mouseY, dt);

        if (bannerText != null && now < bannerExpiresAtMs) {
            int bw = Math.min(width - 40, Math.max(200, canvas.textWidth(bannerText) + 28));
            int bx = (width - bw) / 2;
            int by = height - 34;
            canvas.fillCard(bx, by, bw, 22, 0xF0111827, bannerColor, bannerColor);
            canvas.drawCenteredText(bannerText, width / 2, by + 7, 0xFFF8FAFC);
        }
    }

    @Override
    public void onClose() {
        McCompat.setScreen(parent);
    }

    //? if <=1.19.2 {
    /*@Override
    public void render(PoseStack graphics, int mouseX, int mouseY, float partialTick) {
        drawFrame(new UiCanvas(graphics, font), mouseX, mouseY);
        super.render(graphics, mouseX, mouseY, partialTick);
    }*/
    //?} elif <=1.20.1 {
    /*@Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        drawFrame(new UiCanvas(graphics, font), mouseX, mouseY);
        super.render(graphics, mouseX, mouseY, partialTick);
    }*/
    //?} elif <26.1 {
    /*@Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Custom backdrop is drawn in drawFrame
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        drawFrame(new UiCanvas(graphics, font), mouseX, mouseY);
        super.render(graphics, mouseX, mouseY, partialTick);
    }*/
    //?} else {
    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        drawFrame(new UiCanvas(graphics, font), mouseX, mouseY);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }
    //?}

    //? if <=1.21.1 {
    /*@Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (onMouseClick(mouseX, mouseY, button)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }*/
    //?} else {
    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (onMouseClick(event.x(), event.y(), event.button())) {
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }
    //?}

    //? if <=1.20.1 {
    /*@Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (onMouseScroll(mouseX, mouseY, delta)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }*/
    //?} else {
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (onMouseScroll(mouseX, mouseY, scrollY)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }
    //?}

    //? if <=1.21.1 {
    /*@Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (onKeyPress(keyCode)) {
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }*/
    //?} else {
    @Override
    public boolean keyPressed(KeyEvent event) {
        if (onKeyPress(event.key())) {
            return true;
        }
        return super.keyPressed(event);
    }
    //?}
}

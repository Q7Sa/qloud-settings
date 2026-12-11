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

    protected boolean onMouseRelease(double mouseX, double mouseY, int button) {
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

        canvas.fill(0, 0, width, height, QloudTheme.BACKDROP);
        canvas.fill(0, 0, width, 2, QloudTheme.BRAND_BLUE);

        renderContent(canvas, mouseX, mouseY, dt);

        if (bannerText != null && now < bannerExpiresAtMs) {
            int maxBannerW = Math.max(180, width - 28);
            var lines = canvas.wrapLines(bannerText, maxBannerW - 24);
            int bw = maxBannerW;
            if (lines.size() == 1) {
                bw = Math.min(maxBannerW, Math.max(180, canvas.textWidth(lines.get(0)) + 28));
            }
            int bh = 12 + lines.size() * 11;
            int bx = (width - bw) / 2;
            int by = Math.max(40, height - 42 - bh);
            canvas.fillCard(bx, by, bw, bh, QloudTheme.BAR_BG, bannerColor, bannerColor);
            for (int i = 0; i < lines.size(); i++) {
                canvas.drawCenteredText(lines.get(i), width / 2, by + 6 + i * 11, QloudTheme.TEXT_PRIMARY);
            }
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
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (onMouseRelease(mouseX, mouseY, button)) {
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }*/
    //?} else {
    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (onMouseClick(event.x(), event.y(), event.button())) {
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (onMouseRelease(event.x(), event.y(), event.button())) {
            return true;
        }
        return super.mouseReleased(event);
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

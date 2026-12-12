package net.q7sa.qloudsettings.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

//? if <=1.19.2 {
/*import com.mojang.blaze3d.vertex.PoseStack;*/
//?} elif <26.1 {
/*import net.minecraft.client.gui.GuiGraphics;*/
//?} else {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?}

//? if >=1.21.11 {
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.MouseButtonEvent;
//?}

import java.util.Objects;

/**
 * Unified custom-drawn modern button with normal, hover, pressed, and keyboard-focus states
 * across MC 1.19.2 – 26.3, optionally displaying the Layered Counter mark on the left.
 */
public class QloudButton extends AbstractButton {
    public enum Variant {
        PRIMARY,
        SECONDARY,
        SUCCESS,
        WARNING,
        DANGER,
        TAB,
        TAB_ACTIVE
    }

    private final Runnable onPressAction;
    private final Variant variant;
    private final String iconNamespace;
    private final String iconPath;

    private boolean mouseDown;
    private long clickPulseUntilMs;

    public QloudButton(int x, int y, int width, int height, Component label, Variant variant, Runnable onPressAction) {
        this(x, y, width, height, label, variant, null, null, onPressAction);
    }

    public QloudButton(
            int x,
            int y,
            int width,
            int height,
            Component label,
            Variant variant,
            String iconNamespace,
            String iconPath,
            Runnable onPressAction
    ) {
        super(x, y, width, height, label);
        this.variant = Objects.requireNonNull(variant, "variant");
        this.iconNamespace = iconNamespace;
        this.iconPath = iconPath;
        this.onPressAction = Objects.requireNonNull(onPressAction, "onPressAction");
    }

    /** Icon-only buttons draw just the centered icon; the message stays for narration and tooltips. */
    protected boolean iconOnly() {
        return false;
    }

    protected void triggerPress() {
        clickPulseUntilMs = System.currentTimeMillis() + 120L;
        onPressAction.run();
    }

    protected void drawModernButton(UiCanvas canvas, boolean hovered, boolean focused) {
        int bx = widgetX();
        int by = widgetY();
        int bw = this.width;
        int bh = this.height;

        if (!hovered && mouseDown) {
            mouseDown = false;
        }
        boolean pressed = this.active && ((mouseDown && hovered) || System.currentTimeMillis() < clickPulseUntilMs);

        int bg;
        int border;
        int fg;

        if (!this.active) {
            bg = QloudTheme.SURFACE_DEEP;
            border = QloudTheme.BORDER_SUBTLE;
            fg = QloudTheme.TEXT_DIM;
        } else {
            switch (variant) {
                case PRIMARY -> {
                    bg = pressed ? QloudTheme.BRAND_BLUE_PRESSED : (hovered ? QloudTheme.BRAND_BLUE_HOVER : QloudTheme.BRAND_BLUE);
                    border = focused ? QloudTheme.BRAND_PALE : (hovered ? QloudTheme.BRAND_PALE : QloudTheme.BRAND_SOFT);
                    fg = QloudTheme.TEXT_PRIMARY;
                }
                case SUCCESS -> {
                    bg = pressed ? 0xFF064E3B : (hovered ? QloudTheme.SUCCESS_BG_HOVER : QloudTheme.SUCCESS_BG);
                    border = focused ? QloudTheme.BRAND_PALE : (hovered ? 0xFF6EE7B7 : 0xFF34D399);
                    fg = QloudTheme.SUCCESS_TEXT;
                }
                case WARNING -> {
                    bg = pressed ? 0xFF451A03 : (hovered ? QloudTheme.WARNING_BG_HOVER : QloudTheme.WARNING_BG);
                    border = focused ? QloudTheme.BRAND_PALE : (hovered ? 0xFFFDE68A : QloudTheme.WARNING_GOLD);
                    fg = QloudTheme.WARNING_TEXT;
                }
                case DANGER -> {
                    bg = pressed ? 0xFF450A0A : (hovered ? QloudTheme.DANGER_BG_HOVER : QloudTheme.DANGER_BG);
                    border = focused ? QloudTheme.BRAND_PALE : (hovered ? 0xFFFCA5A5 : QloudTheme.DANGER);
                    fg = QloudTheme.DANGER_TEXT;
                }
                case TAB_ACTIVE -> {
                    bg = pressed ? QloudTheme.BRAND_BLUE_PRESSED : (hovered ? 0xFF1F3470 : 0xFF172554);
                    border = focused ? QloudTheme.BRAND_PALE : QloudTheme.BRAND_BLUE;
                    fg = QloudTheme.TEXT_PRIMARY;
                }
                case TAB -> {
                    bg = pressed ? QloudTheme.SURFACE_DEEP : (hovered ? QloudTheme.SURFACE_HOVER : QloudTheme.BRAND_INK);
                    border = focused ? QloudTheme.FOCUS_RING : (hovered ? QloudTheme.BRAND_SOFT : QloudTheme.BORDER_SUBTLE);
                    fg = hovered ? QloudTheme.TEXT_PRIMARY : QloudTheme.TEXT_SECONDARY;
                }
                default -> { // SECONDARY
                    bg = pressed ? QloudTheme.SURFACE_DEEP : (hovered ? QloudTheme.SURFACE_HOVER : QloudTheme.BRAND_INK);
                    border = focused ? QloudTheme.FOCUS_RING : (hovered ? QloudTheme.BRAND_SOFT : QloudTheme.BORDER_CONTROL);
                    fg = hovered ? QloudTheme.TEXT_PRIMARY : QloudTheme.TEXT_SECONDARY;
                }
            }
        }

        int yOffset = pressed ? 1 : 0;
        canvas.fill(bx, by, bx + bw, by + bh, bg);
        canvas.outline(bx, by, bw, bh, border);
        if (focused && this.active) {
            // Secondary crisp keyboard-focus halo inside the border
            canvas.outline(bx + 1, by + 1, Math.max(2, bw - 2), Math.max(2, bh - 2), QloudTheme.FOCUS_RING);
        }
        if (variant == Variant.TAB_ACTIVE && this.active) {
            canvas.fill(bx + 2, by + bh - 2, bx + bw - 2, by + bh, QloudTheme.BRAND_BLUE);
        }

        boolean hasIcon = iconNamespace != null && iconPath != null;
        int iconSize = 12;
        int gap = hasIcon ? 5 : 0;
        String text = canvas.trimToWidth(getMessage().getString(), Math.max(12, bw - (hasIcon ? 14 + iconSize + gap : 12)));
        int textW = canvas.textWidth(text);
        int contentW = (hasIcon ? iconSize + gap : 0) + textW;
        int startX = bx + (bw - contentW) / 2;
        int textY = by + (bh - 8) / 2 + yOffset;

        if (hasIcon && iconOnly()) {
            // Square icon button (e.g. Sync now): the label is kept only for narration/tooltip.
            canvas.drawTexture(iconNamespace, iconPath, bx + (bw - iconSize) / 2, by + (bh - iconSize) / 2 + yOffset, iconSize, iconSize);
        } else if (hasIcon) {
            canvas.drawTexture(iconNamespace, iconPath, startX, by + (bh - iconSize) / 2 + yOffset, iconSize, iconSize);
            canvas.drawText(text, startX + iconSize + gap, textY, fg);
        } else {
            canvas.drawText(text, startX, textY, fg);
        }
    }

    protected int widgetX() {
        //? if <=1.19.2 {
        /*return this.x;*/
        //?} else {
        return this.getX();
        //?}
    }

    protected int widgetY() {
        //? if <=1.19.2 {
        /*return this.y;*/
        //?} else {
        return this.getY();
        //?}
    }

    //? if <=1.21.1 {
    /*@Override
    public void onPress() {
        triggerPress();
    }

    @Override
    public void onClick(double mouseX, double mouseY) {
        this.mouseDown = true;
        super.onClick(mouseX, mouseY);
    }

    @Override
    public void onRelease(double mouseX, double mouseY) {
        this.mouseDown = false;
        super.onRelease(mouseX, mouseY);
    }*/
    //?} else {
    @Override
    public void onPress(InputWithModifiers input) {
        triggerPress();
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        this.mouseDown = true;
        super.onClick(event, doubleClick);
    }

    @Override
    public void onRelease(MouseButtonEvent event) {
        this.mouseDown = false;
        super.onRelease(event);
    }
    //?}

    //? if <=1.19.2 {
    /*@Override
    public void renderButton(PoseStack graphics, int mouseX, int mouseY, float partialTick) {
        drawModernButton(new UiCanvas(graphics, Minecraft.getInstance().font), this.isHovered, this.isFocused());
    }

    @Override
    public void updateNarration(NarrationElementOutput output) {
        this.defaultButtonNarrationText(output);
    }*/
    //?} elif <=1.21.1 {
    /*@Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        drawModernButton(new UiCanvas(graphics, Minecraft.getInstance().font), this.isHovered, this.isFocused());
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        this.defaultButtonNarrationText(output);
    }*/
    //?} elif <26.1 {
    /*@Override
    protected void renderContents(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        drawModernButton(new UiCanvas(graphics, Minecraft.getInstance().font), this.isHovered, this.isFocused());
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        this.defaultButtonNarrationText(output);
    }*/
    //?} else {
    @Override
    protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        drawModernButton(new UiCanvas(graphics, Minecraft.getInstance().font), this.isHovered, this.isFocused());
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        this.defaultButtonNarrationText(output);
    }
    //?}
}

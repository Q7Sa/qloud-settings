package net.q7sa.qloudsettings.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

//? if <=1.19.2 {
/*import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.resources.ResourceLocation;*/
//?} elif <=1.21.1 {
/*import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;*/
//?} elif <26.1 {
/*import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;*/
//?} else {
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
//?}

/**
 * Unified 2D drawing wrapper over {@code PoseStack} (1.19.2), {@code GuiGraphics} (1.20–1.21),
 * and {@code GuiGraphicsExtractor} (26.1+).
 */
public final class UiCanvas {
    private final Font font;
    //? if <=1.19.2 {
    /*private final PoseStack graphics;*/
    //?} elif <26.1 {
    /*private final GuiGraphics graphics;*/
    //?} else {
    private final GuiGraphicsExtractor graphics;
    //?}

    //? if <=1.19.2 {
    /*public UiCanvas(PoseStack graphics, Font font) {*/
    //?} elif <26.1 {
    /*public UiCanvas(GuiGraphics graphics, Font font) {*/
    //?} else {
    public UiCanvas(GuiGraphicsExtractor graphics, Font font) {
    //?}
        this.graphics = graphics;
        this.font = font;
    }

    public Font font() {
        return font;
    }

    public void fill(int x1, int y1, int x2, int y2, int argb) {
        //? if <=1.19.2 {
        /*GuiComponent.fill(graphics, x1, y1, x2, y2, argb);*/
        //?} else {
        graphics.fill(x1, y1, x2, y2, argb);
        //?}
    }

    public void outline(int x, int y, int width, int height, int argb) {
        fill(x, y, x + width, y + 1, argb);
        fill(x, y + height - 1, x + width, y + height, argb);
        fill(x, y + 1, x + 1, y + height - 1, argb);
        fill(x + width - 1, y + 1, x + width, y + height - 1, argb);
    }

    public void fillCard(int x, int y, int width, int height, int bgColor, int borderColor, int accentColor) {
        fill(x, y, x + width, y + height, bgColor);
        outline(x, y, width, height, borderColor);
        if (accentColor != 0) {
            fill(x, y, x + 3, y + height, accentColor);
        }
    }

    public void drawText(String text, int x, int y, int argb) {
        //? if <=1.19.2 {
        /*GuiComponent.drawString(graphics, font, text, x, y, argb);*/
        //?} elif <26.1 {
        /*graphics.drawString(font, text, x, y, argb);*/
        //?} else {
        graphics.text(font, text, x, y, argb);
        //?}
    }

    public void drawText(Component text, int x, int y, int argb) {
        //? if <=1.19.2 {
        /*GuiComponent.drawString(graphics, font, text, x, y, argb);*/
        //?} elif <26.1 {
        /*graphics.drawString(font, text, x, y, argb);*/
        //?} else {
        graphics.text(font, text, x, y, argb);
        //?}
    }

    public void drawTexture(String namespace, String path, int x, int y, int width, int height) {
        //? if <=1.19.2 {
        /*RenderSystem.setShaderTexture(0, new ResourceLocation(namespace, path));
        RenderSystem.enableBlend();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        GuiComponent.blit(graphics, x, y, 0.0F, 0.0F, width, height, width, height);*/
        //?} elif <=1.20.1 {
        /*graphics.blit(new ResourceLocation(namespace, path), x, y, 0.0F, 0.0F, width, height, width, height);*/
        //?} elif <=1.21.1 {
        /*graphics.blit(ResourceLocation.fromNamespaceAndPath(namespace, path), x, y, 0.0F, 0.0F, width, height, width, height);*/
        //?} else {
        graphics.blit(RenderPipelines.GUI_TEXTURED, Identifier.fromNamespaceAndPath(namespace, path), x, y, 0.0F, 0.0F, width, height, width, height);
        //?}
    }

    public void drawCenteredText(Component text, int centerX, int y, int argb) {
        //? if <=1.19.2 {
        /*GuiComponent.drawCenteredString(graphics, font, text, centerX, y, argb);*/
        //?} elif <26.1 {
        /*graphics.drawCenteredString(font, text, centerX, y, argb);*/
        //?} else {
        graphics.centeredText(font, text, centerX, y, argb);
        //?}
    }

    public void drawCenteredText(String text, int centerX, int y, int argb) {
        //? if <=1.19.2 {
        /*GuiComponent.drawCenteredString(graphics, font, text, centerX, y, argb);*/
        //?} elif <26.1 {
        /*graphics.drawCenteredString(font, text, centerX, y, argb);*/
        //?} else {
        graphics.centeredText(font, text, centerX, y, argb);
        //?}
    }

    public int textWidth(String text) {
        return font.width(text);
    }

    public String trimToWidth(String text, int maxWidth) {
        if (text == null || font.width(text) <= maxWidth) {
            return text == null ? "" : text;
        }
        String ellipsis = "...";
        int target = Math.max(0, maxWidth - font.width(ellipsis));
        return font.plainSubstrByWidth(text, target) + ellipsis;
    }

    public List<String> wrapLines(String text, int maxWidth) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return lines;
        }
        int safeWidth = Math.max(32, maxWidth);
        for (String rawLine : text.split("\n", -1)) {
            if (rawLine.isEmpty()) {
                lines.add("");
                continue;
            }
            String remaining = rawLine;
            while (!remaining.isEmpty()) {
                if (font.width(remaining) <= safeWidth) {
                    lines.add(remaining);
                    break;
                }
                String fit = font.plainSubstrByWidth(remaining, safeWidth);
                if (fit.isEmpty()) {
                    fit = remaining.substring(0, 1);
                } else if (fit.length() < remaining.length()) {
                    int lastSpace = fit.lastIndexOf(' ');
                    if (lastSpace > fit.length() / 3) {
                        fit = fit.substring(0, lastSpace);
                    }
                }
                lines.add(fit.stripTrailing());
                remaining = remaining.substring(fit.length()).stripLeading();
            }
        }
        return lines;
    }

    public void enableScissor(int x1, int y1, int x2, int y2) {
        int left = Math.min(x1, x2);
        int right = Math.max(x1, x2);
        int top = Math.min(y1, y2);
        int bottom = Math.max(y1, y2);
        //? if <=1.19.2 {
        /*var window = Minecraft.getInstance().getWindow();
        double scale = window.getGuiScale();
        int sx = (int) Math.floor(left * scale);
        int sw = (int) Math.max(0, Math.ceil((right - left) * scale));
        int sh = (int) Math.max(0, Math.ceil((bottom - top) * scale));
        int sy = (int) Math.max(0, window.getHeight() - Math.ceil(bottom * scale));
        RenderSystem.enableScissor(sx, sy, sw, sh);*/
        //?} else {
        graphics.enableScissor(left, top, right, bottom);
        //?}
    }

    public void disableScissor() {
        //? if <=1.19.2 {
        /*RenderSystem.disableScissor();*/
        //?} else {
        graphics.disableScissor();
        //?}
    }

    public void drawInlineControl(
            int x,
            int y,
            int width,
            int height,
            String label,
            int bg,
            int border,
            int fg,
            boolean hovered,
            boolean pressed,
            boolean focused
    ) {
        int drawBg = pressed ? darken(bg) : (hovered ? brighten(bg) : bg);
        int drawBorder = focused ? QloudTheme.FOCUS_RING : (hovered ? QloudTheme.BRAND_PALE : border);
        fill(x, y, x + width, y + height, drawBg);
        outline(x, y, width, height, drawBorder);
        if (focused) {
            outline(x + 1, y + 1, Math.max(2, width - 2), Math.max(2, height - 2), QloudTheme.FOCUS_RING);
        }
        String text = trimToWidth(label, Math.max(10, width - 8));
        drawCenteredText(text, x + width / 2, y + (height - 8) / 2 + (pressed ? 1 : 0), fg);
    }

    public void drawStyledEditBoxFrame(int x, int y, int width, int height, EditBox box, boolean hovered) {
        boolean focused = box != null && box.isFocused();
        int border = focused ? QloudTheme.BRAND_SOFT : (hovered ? QloudTheme.BORDER_CONTROL : QloudTheme.BORDER_SUBTLE);
        fill(x, y, x + width, y + height, QloudTheme.INPUT_BG);
        outline(x, y, width, height, border);
    }

    public void drawScrollbar(int trackX, int topY, int bottomY, double scrollOffset, int maxScroll) {
        if (maxScroll <= 0 || bottomY - topY < 20) {
            return;
        }
        int trackH = bottomY - topY;
        fill(trackX, topY, trackX + 3, bottomY, 0x601E293B);
        double ratio = Math.min(1.0, Math.max(0.0, scrollOffset / maxScroll));
        int thumbH = Math.max(18, (int) Math.round(trackH * (trackH / (double) (trackH + maxScroll))));
        int thumbY = topY + (int) Math.round((trackH - thumbH) * ratio);
        fill(trackX, thumbY, trackX + 3, thumbY + thumbH, QloudTheme.BRAND_BLUE);
    }

    private static int brighten(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.min(255, ((argb >>> 16) & 0xFF) + 18);
        int g = Math.min(255, ((argb >>> 8) & 0xFF) + 18);
        int b = Math.min(255, (argb & 0xFF) + 18);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int darken(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.max(0, ((argb >>> 16) & 0xFF) - 18);
        int g = Math.max(0, ((argb >>> 8) & 0xFF) - 18);
        int b = Math.max(0, (argb & 0xFF) - 18);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}

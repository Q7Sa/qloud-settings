package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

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
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "...";
        int target = Math.max(0, maxWidth - font.width(ellipsis));
        return font.plainSubstrByWidth(text, target) + ellipsis;
    }
}

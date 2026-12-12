package net.q7sa.qloudsettings.ui;

import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

/**
 * Modern check-mark toggle in the Qloud style: a 12 px box (brand blue + white check when on)
 * followed by its label. Click, Enter or Space toggles it.
 */
public final class QloudCheckbox extends QloudButton {
    private static final int BOX = 12;

    private final Consumer<Boolean> onToggle;
    private boolean checked;

    public QloudCheckbox(int x, int y, int width, int height, Component label, boolean checked, Consumer<Boolean> onToggle) {
        super(x, y, width, height, label, Variant.SECONDARY, () -> { });
        this.checked = checked;
        this.onToggle = onToggle;
    }

    public boolean checked() {
        return checked;
    }

    @Override
    protected void triggerPress() {
        super.triggerPress();
        checked = !checked;
        onToggle.accept(checked);
    }

    @Override
    protected void drawModernButton(UiCanvas canvas, boolean hovered, boolean focused) {
        int bx = widgetX();
        int by = widgetY();
        int bw = this.width;
        int bh = this.height;

        if (hovered || focused) {
            canvas.fill(bx, by, bx + bw, by + bh, QloudTheme.SURFACE_HOVER);
        }
        if (focused) {
            canvas.outline(bx, by, bw, bh, QloudTheme.FOCUS_RING);
        }

        int boxX = bx + 4;
        int boxY = by + (bh - BOX) / 2;
        if (checked) {
            canvas.fill(boxX, boxY, boxX + BOX, boxY + BOX, hovered ? QloudTheme.BRAND_BLUE_HOVER : QloudTheme.BRAND_BLUE);
            canvas.outline(boxX, boxY, BOX, BOX, QloudTheme.BRAND_PALE);
            canvas.drawTexture("qloudsettings", "textures/gui/check_icon.png", boxX + 1, boxY + 1, BOX - 2, BOX - 2);
        } else {
            canvas.fill(boxX, boxY, boxX + BOX, boxY + BOX, QloudTheme.BRAND_INK);
            canvas.outline(boxX, boxY, BOX, BOX, hovered ? QloudTheme.BRAND_SOFT : QloudTheme.BORDER_CONTROL);
        }

        int textX = boxX + BOX + 6;
        String text = canvas.trimToWidth(getMessage().getString(), Math.max(12, bx + bw - 4 - textX));
        int fg = !this.active ? QloudTheme.TEXT_DIM : (hovered ? QloudTheme.TEXT_PRIMARY : QloudTheme.TEXT_SECONDARY);
        canvas.drawText(text, textX, by + (bh - 8) / 2, fg);
    }
}

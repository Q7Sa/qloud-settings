package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.core.mods.GoldenConfigAccessor;
import net.q7sa.qloudsettings.core.mods.GoldenControl;
import net.q7sa.qloudsettings.core.mods.KnownModEntry;
import net.q7sa.qloudsettings.service.QloudService;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tailored Golden-tier editor rendering custom toggles, sliders, and enum cyclers
 * directly from {@code known-mods.json} and saving atomically in the unified modern style.
 */
public final class QloudGoldenModScreen extends AnimatedQloudScreen {
    private static final int ROW_STRIDE = 44;

    private final QloudService service;
    private final KnownModEntry modEntry;
    private final Map<String, String> values = new LinkedHashMap<>();

    private int pressedIndex = -1;
    private int focusedIndex = -1;

    public QloudGoldenModScreen(Screen parent, QloudService service, KnownModEntry modEntry) {
        super(Component.literal(modEntry.name() + " — Golden Controls"), parent);
        this.service = service;
        this.modEntry = modEntry;
        try {
            this.values.putAll(GoldenConfigAccessor.readValues(service.gameDir(), modEntry));
        } catch (IOException ignored) {
            for (GoldenControl ctrl : modEntry.controls()) {
                this.values.put(ctrl.keyPath(), ctrl.defaultValue());
            }
        }
    }

    @Override
    protected void init() {
        super.init();
        clearWidgets();
        int panelW = Math.min(500, width - 24);
        int x = (width - panelW) / 2;
        int bottomY = height - 29;
        int backW = 92;
        int saveW = Math.min(156, panelW - backW - 12);

        addQloudWidget(new QloudButton(
                x, bottomY, backW, 20,
                Component.translatable("qloudsettings.common.back"),
                QloudButton.Variant.SECONDARY,
                this::onClose
        ));
        addQloudWidget(new QloudButton(
                x + panelW - saveW, bottomY, saveW, 20,
                Component.translatable("qloudsettings.golden.save"),
                QloudButton.Variant.PRIMARY,
                this::saveConfig
        ));
    }

    private void saveConfig() {
        try {
            GoldenConfigAccessor.writeValues(service.gameDir(), modEntry, values);
            showBanner("Saved " + modEntry.name() + " config atomically.", QloudTheme.WARNING_GOLD);
        } catch (IOException e) {
            showBanner("Save failed: " + e.getMessage(), QloudTheme.DANGER);
        }
    }

    @Override
    protected boolean onMouseScroll(double mouseX, double mouseY, double deltaY) {
        int listTop = 64;
        int listBottom = height - 42;
        int viewH = Math.max(40, listBottom - listTop);
        int maxScroll = Math.max(0, modEntry.controls().size() * ROW_STRIDE - viewH);
        targetScrollOffset = Math.max(0.0, Math.min(maxScroll, targetScrollOffset - deltaY * 24.0));
        return true;
    }

    @Override
    protected boolean onMouseClick(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return false;
        }
        int panelW = Math.min(500, width - 24);
        int x = (width - panelW) / 2;
        int listTop = 64;
        int listBottom = height - 42;
        if (mouseY < listTop || mouseY > listBottom) {
            focusedIndex = -1;
            return false;
        }
        int curY = listTop - (int) Math.round(scrollOffset);
        int ctrlW = Math.min(126, Math.max(92, panelW / 4));
        int ctrlX = x + panelW - ctrlW - 8;

        List<GoldenControl> controls = modEntry.controls();
        for (int i = 0; i < controls.size(); i++) {
            GoldenControl ctrl = controls.get(i);
            int rowY = curY;
            curY += ROW_STRIDE;
            if (mouseY < rowY + 6 || mouseY > rowY + 30 || mouseX < ctrlX || mouseX > ctrlX + ctrlW) {
                continue;
            }
            pressedIndex = i;
            focusedIndex = i;
            applyControlClick(ctrl, (mouseX - ctrlX) / (double) ctrlW);
            return true;
        }
        focusedIndex = -1;
        return false;
    }

    @Override
    protected boolean onMouseRelease(double mouseX, double mouseY, int button) {
        if (pressedIndex != -1) {
            pressedIndex = -1;
            return true;
        }
        return false;
    }

    @Override
    protected boolean onKeyPress(int keyCode) {
        List<GoldenControl> controls = modEntry.controls();
        if (controls.isEmpty()) {
            return false;
        }
        // Up=265, Down=264, Left=263, Right=262, Enter=257, Space=32
        if (keyCode == 264) { // Down
            focusedIndex = (focusedIndex + 1) % controls.size();
            return true;
        }
        if (keyCode == 265) { // Up
            focusedIndex = focusedIndex <= 0 ? controls.size() - 1 : focusedIndex - 1;
            return true;
        }
        if (focusedIndex >= 0 && focusedIndex < controls.size()) {
            GoldenControl ctrl = controls.get(focusedIndex);
            if (keyCode == 257 || keyCode == 32) {
                applyControlClick(ctrl, 0.5);
                return true;
            }
            if ((ctrl.type() == GoldenControl.ControlType.SLIDER || ctrl.type() == GoldenControl.ControlType.NUMBER)
                    && (keyCode == 262 || keyCode == 263)) {
                adjustNumeric(ctrl, keyCode == 262 ? 1 : -1);
                return true;
            }
        }
        return false;
    }

    private void adjustNumeric(GoldenControl ctrl, int dir) {
        double min = ctrl.min() != null ? ctrl.min() : 0.0;
        double max = ctrl.max() != null ? ctrl.max() : 100.0;
        double step = ctrl.step() != null ? ctrl.step() : 1.0;
        double parsed;
        try {
            parsed = Double.parseDouble(values.getOrDefault(ctrl.keyPath(), ctrl.defaultValue()));
        } catch (NumberFormatException e) {
            parsed = min;
        }
        double next = Math.max(min, Math.min(max, Math.round((parsed + dir * step) / step) * step));
        String formatted = step < 1.0
                ? String.format(java.util.Locale.ROOT, "%.2f", next)
                : Long.toString(Math.round(next));
        values.put(ctrl.keyPath(), formatted);
    }

    private void applyControlClick(GoldenControl ctrl, double clickRatio) {
        String current = values.getOrDefault(ctrl.keyPath(), ctrl.defaultValue());
        switch (ctrl.type()) {
            case TOGGLE -> {
                boolean next = !"true".equalsIgnoreCase(current);
                values.put(ctrl.keyPath(), Boolean.toString(next));
            }
            case ENUM -> {
                List<String> opts = ctrl.options();
                if (!opts.isEmpty()) {
                    int idx = opts.indexOf(current);
                    values.put(ctrl.keyPath(), opts.get((idx + 1) % opts.size()));
                }
            }
            case SLIDER, NUMBER -> {
                double min = ctrl.min() != null ? ctrl.min() : 0.0;
                double max = ctrl.max() != null ? ctrl.max() : 100.0;
                double step = ctrl.step() != null ? ctrl.step() : 1.0;
                double ratio = Math.max(0.0, Math.min(1.0, clickRatio));
                double rawVal = min + ratio * (max - min);
                double snapped = Math.round(rawVal / step) * step;
                snapped = Math.max(min, Math.min(max, snapped));
                String formatted = step < 1.0
                        ? String.format(java.util.Locale.ROOT, "%.2f", snapped)
                        : Long.toString(Math.round(snapped));
                values.put(ctrl.keyPath(), formatted);
            }
        }
    }

    @Override
    protected void renderContent(UiCanvas canvas, int mouseX, int mouseY, float dtSeconds) {
        int panelW = Math.min(500, width - 24);
        int x = (width - panelW) / 2;
        int y = 10 + slideOffsetY();

        canvas.fillCard(x, y, panelW, 44, QloudTheme.SURFACE, QloudTheme.WARNING, QloudTheme.WARNING_GOLD);
        canvas.drawTexture("qloudsettings", "textures/gui/logo_icon.png", x + 10, y + 7, 14, 14);
        canvas.drawText(canvas.trimToWidth("GOLDEN TIER · " + modEntry.name(), panelW - 38), x + 28, y + 10, QloudTheme.WARNING_TEXT);
        canvas.drawText(canvas.trimToWidth(modEntry.description(), panelW - 24), x + 12, y + 27, QloudTheme.TEXT_MUTED);

        int listTop = y + 52;
        int listBottom = height - 42;
        int viewH = Math.max(40, listBottom - listTop);
        int maxScroll = Math.max(0, modEntry.controls().size() * ROW_STRIDE - viewH);
        if (targetScrollOffset > maxScroll) {
            targetScrollOffset = maxScroll;
        }
        int curY = listTop - (int) Math.round(scrollOffset);
        int ctrlW = Math.min(126, Math.max(92, panelW / 4));
        int ctrlX = x + panelW - ctrlW - 8;

        canvas.enableScissor(x - 2, listTop, x + panelW + 6, listBottom);
        List<GoldenControl> controls = modEntry.controls();
        for (int i = 0; i < controls.size(); i++) {
            GoldenControl ctrl = controls.get(i);
            if (curY + 36 >= listTop && curY <= listBottom) {
                boolean rowHover = mouseX >= x && mouseX <= x + panelW && mouseY >= curY && mouseY <= curY + 36;
                boolean ctrlHover = mouseX >= ctrlX && mouseX <= ctrlX + ctrlW
                        && mouseY >= curY + 8 && mouseY <= curY + 28 && mouseY >= listTop && mouseY <= listBottom;
                boolean ctrlPressed = pressedIndex == i && ctrlHover;
                boolean ctrlFocused = focusedIndex == i;

                canvas.fillCard(
                        x, curY, panelW, 36,
                        rowHover ? QloudTheme.SURFACE_HOVER : QloudTheme.SURFACE,
                        ctrlFocused ? QloudTheme.FOCUS_RING : (rowHover ? QloudTheme.WARNING : QloudTheme.BORDER_SUBTLE),
                        QloudTheme.WARNING_GOLD
                );
                canvas.drawText(canvas.trimToWidth(ctrl.label() + " [" + ctrl.section() + "]", panelW - ctrlW - 26), x + 10, curY + 7, QloudTheme.TEXT_PRIMARY);
                canvas.drawText(canvas.trimToWidth(ctrl.description(), panelW - ctrlW - 26), x + 10, curY + 21, QloudTheme.TEXT_MUTED);

                String val = values.getOrDefault(ctrl.keyPath(), ctrl.defaultValue());
                renderControlWidget(canvas, ctrl, val, ctrlX, curY + 8, ctrlW, ctrlHover, ctrlPressed, ctrlFocused);
            }
            curY += ROW_STRIDE;
        }
        canvas.disableScissor();
        canvas.drawScrollbar(x + panelW + 2, listTop, listBottom, scrollOffset, maxScroll);

        canvas.fill(0, height - 36, width, height, QloudTheme.BAR_BG);
        canvas.fill(0, height - 37, width, height - 36, QloudTheme.BORDER_SUBTLE);
    }

    private static void renderControlWidget(
            UiCanvas canvas,
            GoldenControl ctrl,
            String val,
            int x,
            int y,
            int w,
            boolean hovered,
            boolean pressed,
            boolean focused
    ) {
        switch (ctrl.type()) {
            case TOGGLE -> {
                boolean on = "true".equalsIgnoreCase(val);
                canvas.drawInlineControl(
                        x, y, w, 20,
                        on ? "ON" : "OFF",
                        on ? QloudTheme.SUCCESS_BG : QloudTheme.BRAND_INK,
                        on ? 0xFF34D399 : QloudTheme.BORDER_CONTROL,
                        on ? QloudTheme.SUCCESS_TEXT : QloudTheme.TEXT_MUTED,
                        hovered, pressed, focused
                );
            }
            case ENUM -> canvas.drawInlineControl(
                    x, y, w, 20,
                    val,
                    QloudTheme.BRAND_INK,
                    QloudTheme.BRAND_BLUE,
                    QloudTheme.BRAND_PALE,
                    hovered, pressed, focused
            );
            case SLIDER, NUMBER -> {
                double min = ctrl.min() != null ? ctrl.min() : 0.0;
                double max = ctrl.max() != null ? ctrl.max() : 100.0;
                double parsed;
                try {
                    parsed = Double.parseDouble(val);
                } catch (NumberFormatException e) {
                    parsed = min;
                }
                double ratio = max > min ? Math.max(0.0, Math.min(1.0, (parsed - min) / (max - min))) : 0.0;
                canvas.fill(x, y, x + w, y + 20, QloudTheme.INPUT_BG);
                int fillW = (int) Math.round((w - 2) * ratio);
                if (fillW > 0) {
                    canvas.fill(x + 1, y + 1, x + 1 + fillW, y + 19,
                            pressed ? QloudTheme.BRAND_BLUE_PRESSED : (hovered ? QloudTheme.BRAND_BLUE_HOVER : QloudTheme.BRAND_BLUE));
                }
                canvas.outline(x, y, w, 20, focused ? QloudTheme.FOCUS_RING : (hovered ? QloudTheme.BRAND_PALE : QloudTheme.BORDER_CONTROL));
                if (focused) {
                    canvas.outline(x + 1, y + 1, Math.max(2, w - 2), 18, QloudTheme.FOCUS_RING);
                }
                canvas.drawCenteredText(val, x + w / 2, y + 6 + (pressed ? 1 : 0), QloudTheme.TEXT_PRIMARY);
            }
        }
    }
}

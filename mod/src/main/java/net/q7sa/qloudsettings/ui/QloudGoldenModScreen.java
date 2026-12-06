package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;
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
 * directly from {@code known-mods.json} and saving atomically.
 */
public final class QloudGoldenModScreen extends AnimatedQloudScreen {
    private final QloudService service;
    private final KnownModEntry modEntry;
    private final Map<String, String> values = new LinkedHashMap<>();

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
        int panelW = Math.min(480, width - 32);
        int x = (width - panelW) / 2;
        int bottomY = height - 38;

        addQloudWidget(McCompat.createButton(
                x, bottomY, 110, 22,
                Component.translatable("qloudsettings.common.back"),
                this::onClose
        ));
        addQloudWidget(McCompat.createButton(
                x + panelW - 150, bottomY, 150, 22,
                Component.translatable("qloudsettings.golden.save"),
                this::saveConfig
        ));
    }

    private void saveConfig() {
        try {
            GoldenConfigAccessor.writeValues(service.gameDir(), modEntry, values);
            showBanner("Saved " + modEntry.name() + " config atomically.", 0xFFFBBF24);
        } catch (IOException e) {
            showBanner("Save failed: " + e.getMessage(), 0xFFEF4444);
        }
    }

    @Override
    protected boolean onMouseScroll(double mouseX, double mouseY, double deltaY) {
        int maxScroll = Math.max(0, modEntry.controls().size() * 44 - (height - 140));
        targetScrollOffset = Math.max(0.0, Math.min(maxScroll, targetScrollOffset - deltaY * 24.0));
        return true;
    }

    @Override
    protected boolean onMouseClick(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return false;
        }
        int panelW = Math.min(480, width - 32);
        int x = (width - panelW) / 2;
        int listTop = 66;
        int listBottom = height - 48;
        if (mouseY < listTop || mouseY > listBottom) {
            return false;
        }
        int curY = listTop - (int) Math.round(scrollOffset);
        int ctrlX = x + panelW - 134;
        int ctrlW = 122;

        for (GoldenControl ctrl : modEntry.controls()) {
            int rowY = curY;
            curY += 42;
            if (mouseY < rowY + 6 || mouseY > rowY + 32 || mouseX < ctrlX || mouseX > ctrlX + ctrlW) {
                continue;
            }
            String current = values.getOrDefault(ctrl.keyPath(), ctrl.defaultValue());
            switch (ctrl.type()) {
                case TOGGLE -> {
                    boolean next = !"true".equalsIgnoreCase(current);
                    values.put(ctrl.keyPath(), Boolean.toString(next));
                    return true;
                }
                case ENUM -> {
                    List<String> opts = ctrl.options();
                    if (!opts.isEmpty()) {
                        int idx = opts.indexOf(current);
                        String next = opts.get((idx + 1) % opts.size());
                        values.put(ctrl.keyPath(), next);
                    }
                    return true;
                }
                case SLIDER, NUMBER -> {
                    double min = ctrl.min() != null ? ctrl.min() : 0.0;
                    double max = ctrl.max() != null ? ctrl.max() : 100.0;
                    double step = ctrl.step() != null ? ctrl.step() : 1.0;
                    double ratio = Math.max(0.0, Math.min(1.0, (mouseX - ctrlX) / (double) ctrlW));
                    double rawVal = min + ratio * (max - min);
                    double snapped = Math.round(rawVal / step) * step;
                    snapped = Math.max(min, Math.min(max, snapped));
                    String formatted = step < 1.0
                            ? String.format(java.util.Locale.ROOT, "%.2f", snapped)
                            : Long.toString(Math.round(snapped));
                    values.put(ctrl.keyPath(), formatted);
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    protected void renderContent(UiCanvas canvas, int mouseX, int mouseY, float dtSeconds) {
        int panelW = Math.min(480, width - 32);
        int x = (width - panelW) / 2;
        int y = 16 + slideOffsetY();

        canvas.fillCard(x, y, panelW, 40, 0xF0111827, 0xFFF59E0B, 0xFFFBBF24);
        canvas.drawText("GOLDEN TIER · " + modEntry.name(), x + 12, y + 8, 0xFFFDE68A);
        canvas.drawText(canvas.trimToWidth(modEntry.description(), panelW - 24), x + 12, y + 23, 0xFF94A3B8);

        int listTop = 66;
        int listBottom = height - 48;
        int curY = listTop - (int) Math.round(scrollOffset);
        int ctrlX = x + panelW - 134;
        int ctrlW = 122;

        for (GoldenControl ctrl : modEntry.controls()) {
            if (curY + 38 >= listTop && curY <= listBottom) {
                boolean hovered = mouseX >= x && mouseX <= x + panelW && mouseY >= curY && mouseY <= curY + 36;
                canvas.fillCard(
                        x, curY, panelW, 36,
                        hovered ? 0xEE172033 : 0xE60F172A,
                        hovered ? 0xFFF59E0B : 0xFF1E293B,
                        0xFFFBBF24
                );
                canvas.drawText(ctrl.label() + " [" + ctrl.section() + "]", x + 10, curY + 7, 0xFFF8FAFC);
                canvas.drawText(canvas.trimToWidth(ctrl.description(), panelW - ctrlW - 30), x + 10, curY + 21, 0xFF94A3B8);

                String val = values.getOrDefault(ctrl.keyPath(), ctrl.defaultValue());
                renderControlWidget(canvas, ctrl, val, ctrlX, curY + 8, ctrlW);
            }
            curY += 42;
        }
    }

    private static void renderControlWidget(UiCanvas canvas, GoldenControl ctrl, String val, int x, int y, int w) {
        switch (ctrl.type()) {
            case TOGGLE -> {
                boolean on = "true".equalsIgnoreCase(val);
                canvas.fillCard(x, y, w, 20, on ? 0xFF065F46 : 0xFF1E293B, on ? 0xFF34D399 : 0xFF475569, 0);
                canvas.drawCenteredText(on ? "ON" : "OFF", x + w / 2, y + 6, on ? 0xFFECFDF5 : 0xFF94A3B8);
            }
            case ENUM -> {
                canvas.fillCard(x, y, w, 20, 0xFF1E293B, 0xFF38BDF8, 0);
                canvas.drawCenteredText(canvas.trimToWidth(val, w - 10), x + w / 2, y + 6, 0xFFE0F2FE);
            }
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
                canvas.fillCard(x, y, w, 20, 0xFF0F172A, 0xFF475569, 0);
                int fillW = (int) Math.round((w - 2) * ratio);
                if (fillW > 0) {
                    canvas.fill(x + 1, y + 1, x + 1 + fillW, y + 19, 0xFF0284C7);
                }
                canvas.drawCenteredText(val, x + w / 2, y + 6, 0xFFF8FAFC);
            }
        }
    }
}

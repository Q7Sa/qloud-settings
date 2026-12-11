package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.core.diff.SettingChange;
import net.q7sa.qloudsettings.core.storage.LocalProfile;
import net.q7sa.qloudsettings.service.QloudService;

import java.io.IOException;
import java.util.List;

/**
 * Interactive diff preview shown before applying a profile, highlighting added/modified/removed
 * settings and whether each requires a reload or restart.
 */
public final class QloudDiffPreviewScreen extends AnimatedQloudScreen {
    private final QloudService service;
    private final LocalProfile profile;
    private final List<SettingChange> changes;

    public QloudDiffPreviewScreen(Screen parent, QloudService service, LocalProfile profile, List<SettingChange> changes) {
        super(Component.translatable("qloudsettings.diff.title"), parent);
        this.service = service;
        this.profile = profile;
        this.changes = changes;
    }

    @Override
    protected void init() {
        super.init();
        clearWidgets();
        int panelW = Math.min(500, width - 24);
        int x = (width - panelW) / 2;
        int bottomY = height - 29;
        int backW = 92;
        int applyW = Math.min(180, panelW - backW - 12);

        addQloudWidget(new QloudButton(
                x, bottomY, backW, 20,
                Component.translatable("qloudsettings.common.back"),
                QloudButton.Variant.SECONDARY,
                this::onClose
        ));
        addQloudWidget(new QloudButton(
                x + panelW - applyW, bottomY, applyW, 20,
                Component.translatable("qloudsettings.diff.apply_btn"),
                QloudButton.Variant.PRIMARY,
                this::applyNow
        ));
    }

    private void applyNow() {
        try {
            QloudService.ApplyOutcome outcome = service.applyProfile(profile);
            McCompat.showToast(
                    Component.translatable("qloudsettings.toast.applied_title"),
                    Component.literal(profile.name() + " (" + outcome.appliedCount() + " settings)")
            );
            onClose();
        } catch (IOException e) {
            showBanner("Apply failed: " + e.getMessage(), QloudTheme.DANGER);
        }
    }

    @Override
    protected boolean onMouseScroll(double mouseX, double mouseY, double deltaY) {
        int listTop = 64;
        int listBottom = height - 42;
        int viewH = Math.max(40, listBottom - listTop);
        int maxScroll = Math.max(0, changes.size() * 30 - viewH);
        targetScrollOffset = Math.max(0.0, Math.min(maxScroll, targetScrollOffset - deltaY * 24.0));
        return true;
    }

    @Override
    protected void renderContent(UiCanvas canvas, int mouseX, int mouseY, float dtSeconds) {
        int panelW = Math.min(500, width - 24);
        int x = (width - panelW) / 2;
        int y = 10 + slideOffsetY();

        canvas.fillCard(x, y, panelW, 44, QloudTheme.SURFACE, QloudTheme.BORDER_CONTROL, QloudTheme.BRAND_BLUE);
        canvas.drawTexture("qloudsettings", "textures/gui/logo_icon.png", x + 10, y + 7, 14, 14);
        String headerText = Component.translatable("qloudsettings.diff.header", profile.name(), changes.size()).getString();
        canvas.drawText(canvas.trimToWidth(headerText, panelW - 38), x + 28, y + 10, QloudTheme.TEXT_PRIMARY);
        String note = Component.translatable("qloudsettings.diff.backup_note").getString();
        canvas.drawText(canvas.trimToWidth(note, panelW - 22), x + 12, y + 27, QloudTheme.TEXT_MUTED);

        int listTop = y + 52;
        int listBottom = height - 42;
        int viewH = Math.max(40, listBottom - listTop);

        if (changes.isEmpty()) {
            canvas.fillCard(x, listTop, panelW, 44, QloudTheme.SURFACE, QloudTheme.BORDER_SUBTLE, 0xFF2DD4BF);
            canvas.drawCenteredText(Component.translatable("qloudsettings.diff.no_changes"), width / 2, listTop + 18, QloudTheme.TEXT_MUTED);
        } else {
            int maxScroll = Math.max(0, changes.size() * 30 - viewH);
            if (targetScrollOffset > maxScroll) {
                targetScrollOffset = maxScroll;
            }
            int curY = listTop - (int) Math.round(scrollOffset);
            canvas.enableScissor(x - 2, listTop, x + panelW + 6, listBottom);
            for (SettingChange change : changes) {
                if (curY + 24 >= listTop && curY <= listBottom) {
                    int accent = switch (change.type()) {
                        case ADDED -> QloudTheme.SUCCESS;
                        case MODIFIED -> QloudTheme.WARNING;
                        case REMOVED -> QloudTheme.DANGER;
                    };
                    String prefix = switch (change.type()) {
                        case ADDED -> "+ ";
                        case MODIFIED -> "~ ";
                        case REMOVED -> "- ";
                    };
                    boolean hovered = mouseX >= x && mouseX <= x + panelW && mouseY >= curY && mouseY <= curY + 24;
                    canvas.fillCard(
                            x, curY, panelW, 24,
                            hovered ? QloudTheme.SURFACE_HOVER : QloudTheme.SURFACE,
                            hovered ? QloudTheme.BORDER_CONTROL : QloudTheme.BORDER_SUBTLE,
                            accent
                    );
                    String modeBadge = "[" + change.applyMode().wireName() + "]";
                    int badgeW = canvas.textWidth(modeBadge);
                    String summary = prefix + change.key() + ": "
                            + (change.oldValue() == null ? "∅" : change.oldValue())
                            + " -> "
                            + (change.newValue() == null ? "∅" : change.newValue());
                    canvas.drawText(canvas.trimToWidth(summary, panelW - badgeW - 26), x + 10, curY + 8, QloudTheme.TEXT_SECONDARY);
                    canvas.drawText(modeBadge, x + panelW - badgeW - 8, curY + 8, QloudTheme.TEXT_MUTED);
                }
                curY += 30;
            }
            canvas.disableScissor();
            canvas.drawScrollbar(x + panelW + 2, listTop, listBottom, scrollOffset, maxScroll);
        }

        // Fixed footer bar so scrolled rows never bleed behind Back/Apply
        canvas.fill(0, height - 36, width, height, QloudTheme.BAR_BG);
        canvas.fill(0, height - 37, width, height - 36, QloudTheme.BORDER_SUBTLE);
    }
}

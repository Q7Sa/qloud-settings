package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.core.mods.KnownModEntry;
import net.q7sa.qloudsettings.core.mods.ModCompatibilityScanner;
import net.q7sa.qloudsettings.core.mods.SupportTier;
import net.q7sa.qloudsettings.core.storage.LocalBackupStore;
import net.q7sa.qloudsettings.core.storage.LocalProfile;
import net.q7sa.qloudsettings.core.sync.SyncEngine;
import net.q7sa.qloudsettings.service.QloudService;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Primary animated hub for Qloud Settings:
 * <ul>
 *   <li><b>Profiles &amp; Backups:</b> Save, switch with diff preview, apply remote updates, and restore backups.</li>
 *   <li><b>Mods (Golden / Silver / Dirt):</b> Opt-in mod sync with custom controls for Golden mods.</li>
 *   <li><b>Cloud &amp; Support:</b> Account link, pending device/recovery unlock, browser approval, self-host URL, and Support.</li>
 * </ul>
 */
public final class QloudMainScreen extends AnimatedQloudScreen {
    private enum Tab {
        PROFILES("Profiles"),
        MODS("Mods"),
        CLOUD("Cloud & Support");

        final String label;

        Tab(String label) {
            this.label = label;
        }
    }

    private enum TierFilter {
        ALL("All"),
        GOLDEN("Golden"),
        SILVER("Silver"),
        DIRT("Dirt");

        final String label;

        TierFilter(String label) {
            this.label = label;
        }
    }

    private final QloudService service;
    private Tab activeTab = Tab.PROFILES;
    private float tabIndicatorX;
    private TierFilter tierFilter = TierFilter.ALL;

    private List<LocalProfile> profiles = List.of();
    private List<LocalBackupStore.BackupEntry> backups = List.of();
    private List<ModCompatibilityScanner.DetectedMod> detectedMods = List.of();
    private List<QloudService.DeviceListItem> cloudDevices = List.of();

    private EditBox inputBox;
    private String recoveryKeyNotice;
    private boolean showSupportDetails;
    private int staleSecretsCount;

    public QloudMainScreen(Screen parent, QloudService service) {
        super(Component.translatable("qloudsettings.name"), parent);
        this.service = service;
        refreshData();
    }

    private void refreshData() {
        try {
            profiles = service.listProfiles();
            backups = service.listBackups();
            detectedMods = service.scanInstalledMods();
            staleSecretsCount = service.countOtherSecretFiles();
        } catch (IOException e) {
            showBanner("Failed to read local data: " + e.getMessage(), 0xFFEF4444);
        }
    }

    @Override
    protected void init() {
        super.init();
        clearWidgets();
        int panelW = Math.min(520, width - 28);
        int x = (width - panelW) / 2;

        int tabW = panelW / 3;
        for (int i = 0; i < Tab.values().length; i++) {
            Tab tab = Tab.values()[i];
            addQloudWidget(McCompat.createButton(
                    x + i * tabW, 18, tabW - 4, 20,
                    Component.literal(tab.label),
                    () -> switchTab(tab)
            ));
        }

        if (activeTab == Tab.PROFILES) {
            inputBox = new EditBox(font, x, 48, panelW - 140, 20, Component.literal("Profile name"));
            inputBox.setMaxLength(48);
            inputBox.setValue("My Profile");
            addQloudWidget(inputBox);

            addQloudWidget(McCompat.createButton(
                    x + panelW - 132, 48, 132, 20,
                    Component.translatable("qloudsettings.profiles.save_current"),
                    this::saveCurrentProfile
            ));

            LocalProfile remoteUpdate = service.pendingRemoteUpdate();
            if (remoteUpdate != null) {
                addQloudWidget(McCompat.createButton(
                        x + panelW - 166, height - 34, 166, 20,
                        Component.literal("Review Remote Update"),
                        () -> reviewRemoteProfile(remoteUpdate)
                ));
            }
        } else if (activeTab == Tab.MODS) {
            boolean modSyncOn = service.config().modConfigSyncEnabled();
            addQloudWidget(McCompat.createButton(
                    x, 48, 200, 20,
                    Component.literal("Mod Config Sync: " + (modSyncOn ? "ON" : "OFF (Default)")),
                    () -> {
                        try {
                            service.updateConfig(service.config().withModConfigSyncEnabled(!modSyncOn));
                            init();
                        } catch (IOException e) {
                            showBanner(e.getMessage(), 0xFFEF4444);
                        }
                    }
            ));

            int fx = x + 208;
            int fw = (panelW - 208) / 4;
            for (TierFilter filter : TierFilter.values()) {
                addQloudWidget(McCompat.createButton(
                        fx, 48, fw - 2, 20,
                        Component.literal(filter.label),
                        () -> {
                            tierFilter = filter;
                            targetScrollOffset = 0;
                        }
                ));
                fx += fw;
            }
        } else if (activeTab == Tab.CLOUD) {
            boolean trusted = service.config().isTrusted();
            boolean pending = service.config().isPendingApproval();

            if (pending) {
                addQloudWidget(McCompat.createButton(
                        x, 48, 170, 20,
                        Component.literal("Check Approval Status"),
                        this::checkPendingApproval
                ));
                inputBox = new EditBox(font, x + 178, 48, panelW - 318, 20, Component.literal("Recovery Key"));
                inputBox.setMaxLength(120);
                addQloudWidget(inputBox);
                addQloudWidget(McCompat.createButton(
                        x + panelW - 132, 48, 132, 20,
                        Component.literal("Unlock w/ Key"),
                        this::unlockWithRecoveryKey
                ));
            } else {
                addQloudWidget(McCompat.createButton(
                        x, 48, 170, 20,
                        Component.literal(trusted ? "Pull Cloud Profiles" : "Link Minecraft Account"),
                        () -> {
                            if (trusted) {
                                triggerPullProfiles();
                            } else {
                                triggerLinkAccount();
                            }
                        }
                ));

                inputBox = new EditBox(font, x + 178, 48, panelW - 318, 20, Component.literal("Code or Server URL"));
                inputBox.setMaxLength(120);
                String customUrl = service.config().customServerUrl();
                inputBox.setValue(trusted ? "" : (customUrl == null ? "" : customUrl));
                addQloudWidget(inputBox);

                addQloudWidget(McCompat.createButton(
                        x + panelW - 132, 48, 132, 20,
                        Component.literal(trusted ? "Approve Web Code" : "Save Custom URL"),
                        () -> {
                            if (trusted) {
                                approveBrowserCode();
                            } else {
                                saveCustomServerUrl();
                            }
                        }
                ));

                if (trusted) {
                    addQloudWidget(McCompat.createButton(
                            x + 178, 76, 150, 20,
                            Component.literal("Refresh Devices"),
                            this::refreshCloudDevices
                    ));
                }
            }

            addQloudWidget(McCompat.createButton(
                    x, 76, 170, 20,
                    Component.translatable("qloudsettings.cloud.support_btn"),
                    () -> showSupportDetails = !showSupportDetails
            ));

            if (staleSecretsCount > 0) {
                int cleanX = trusted ? x + 336 : x + 178;
                int cleanW = Math.min(176, (x + panelW) - cleanX);
                if (cleanW >= 110) {
                    addQloudWidget(McCompat.createButton(
                            cleanX, 76, cleanW, 20,
                            Component.literal("Clean Stale Secrets (" + staleSecretsCount + ")"),
                            () -> {
                                try {
                                    int cleaned = service.cleanOtherSecretFiles();
                                    staleSecretsCount = service.countOtherSecretFiles();
                                    showBanner("Removed " + cleaned + " stale secret file(s).", 0xFF22C55E);
                                    init();
                                } catch (IOException e) {
                                    showBanner("Cleanup failed: " + e.getMessage(), 0xFFEF4444);
                                }
                            }
                    ));
                }
            }
        }

        addQloudWidget(McCompat.createButton(
                x, height - 34, 100, 20,
                Component.translatable("qloudsettings.common.close"),
                this::onClose
        ));
    }

    private void switchTab(Tab next) {
        this.activeTab = next;
        this.targetScrollOffset = 0;
        this.scrollOffset = 0;
        if (next == Tab.CLOUD && service.config().isTrusted()) {
            refreshCloudDevices();
        }
        init();
    }

    private void saveCurrentProfile() {
        String name = inputBox != null ? inputBox.getValue().trim() : "";
        if (name.isEmpty()) {
            showBanner("Enter a profile name first.", 0xFFF59E0B);
            return;
        }
        try {
            LocalProfile saved = service.saveCurrentAsProfile(name, "Captured in-game");
            refreshData();
            showBanner("Saved profile '" + saved.name() + "'", 0xFF22C55E);
        } catch (IOException e) {
            showBanner("Save failed: " + e.getMessage(), 0xFFEF4444);
        }
    }

    private void reviewRemoteProfile(LocalProfile remoteProfile) {
        try {
            var diff = service.previewApply(remoteProfile);
            McCompat.setScreen(new QloudDiffPreviewScreen(this, service, remoteProfile, diff));
        } catch (IOException e) {
            showBanner("Preview failed: " + e.getMessage(), 0xFFEF4444);
        }
    }

    private void triggerLinkAccount() {
        showBanner("Verifying with Mojang session server...", 0xFF38BDF8);
        service.linkAccountAsync().whenComplete((outcome, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err != null) {
                    showBanner("Link failed: " + err.getMessage(), 0xFFEF4444);
                } else if (outcome.pendingApproval()) {
                    showBanner("Device pending approval! Fingerprint: " + outcome.fingerprint(), 0xFFF59E0B);
                    init();
                } else {
                    recoveryKeyNotice = outcome.recoveryKey();
                    service.startSseIfLinked(() -> McCompat.showToast(
                            Component.translatable("qloudsettings.toast.remote_title"),
                            Component.translatable("qloudsettings.toast.remote_body")
                    ));
                    showBanner("Account linked! Save your one-time recovery key below.", 0xFF22C55E);
                    init();
                }
            });
        });
    }

    private void checkPendingApproval() {
        service.checkPendingApprovalAsync().whenComplete((trusted, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err != null) {
                    showBanner("Check failed: " + err.getMessage(), 0xFFEF4444);
                } else if (Boolean.TRUE.equals(trusted)) {
                    service.startSseIfLinked(() -> McCompat.showToast(
                            Component.translatable("qloudsettings.toast.remote_title"),
                            Component.translatable("qloudsettings.toast.remote_body")
                    ));
                    triggerPullProfiles();
                    showBanner("Device approved & vault unlocked!", 0xFF22C55E);
                    init();
                } else {
                    showBanner("Still waiting for approval from a linked device.", 0xFFF59E0B);
                }
            });
        });
    }

    private void unlockWithRecoveryKey() {
        String key = inputBox != null ? inputBox.getValue().trim() : "";
        if (key.isEmpty()) {
            showBanner("Paste your recovery key first.", 0xFFF59E0B);
            return;
        }
        service.recoverWithKeyAsync(key).whenComplete((ignored, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err != null) {
                    showBanner("Recovery failed: " + err.getMessage(), 0xFFEF4444);
                } else {
                    service.startSseIfLinked(() -> McCompat.showToast(
                            Component.translatable("qloudsettings.toast.remote_title"),
                            Component.translatable("qloudsettings.toast.remote_body")
                    ));
                    triggerPullProfiles();
                    showBanner("Device unlocked with recovery key!", 0xFF22C55E);
                    init();
                }
            });
        });
    }

    private void triggerPullProfiles() {
        showBanner("Checking cloud profiles...", 0xFF38BDF8);
        service.pullCloudProfilesAsync().whenComplete((outcome, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err != null) {
                    showBanner("Pull failed: " + err.getMessage(), 0xFFEF4444);
                } else {
                    refreshData();
                    if (outcome.updatedProfiles().isEmpty()) {
                        showBanner("Cloud profiles are up to date.", 0xFF2DD4BF);
                    } else {
                        showBanner("Pulled " + outcome.updatedProfiles().size() + " updated profile(s)!", 0xFF22C55E);
                    }
                    init();
                }
            });
        });
    }

    private void refreshCloudDevices() {
        service.listDevicesAsync().whenComplete((list, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err == null) {
                    cloudDevices = list;
                }
            });
        });
    }

    private void approveBrowserCode() {
        String code = inputBox != null ? inputBox.getValue().trim() : "";
        if (code.isEmpty()) {
            showBanner("Enter the code shown on the web dashboard.", 0xFFF59E0B);
            return;
        }
        service.approveBrowserCodeAsync(code).whenComplete((ignored, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err != null) {
                    showBanner("Approval failed: " + err.getMessage(), 0xFFEF4444);
                } else {
                    showBanner("Approved browser device " + code.toUpperCase(), 0xFF22C55E);
                    refreshCloudDevices();
                }
            });
        });
    }

    private void saveCustomServerUrl() {
        String url = inputBox != null ? inputBox.getValue().trim() : "";
        try {
            service.updateConfig(service.config().withCustomServerUrl(url));
            showBanner(url.isEmpty() ? "Cleared custom server URL." : "Saved custom server URL.", 0xFF2DD4BF);
        } catch (IOException e) {
            showBanner("Failed to save URL: " + e.getMessage(), 0xFFEF4444);
        }
    }

    @Override
    protected boolean onMouseScroll(double mouseX, double mouseY, double deltaY) {
        targetScrollOffset = Math.max(0.0, targetScrollOffset - deltaY * 24.0);
        return true;
    }

    @Override
    protected boolean onMouseClick(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return false;
        }
        int panelW = Math.min(520, width - 28);
        int x = (width - panelW) / 2;
        int listTop = 78;
        int listBottom = height - 44;
        if (mouseY < listTop || mouseY > listBottom) {
            return false;
        }

        if (activeTab == Tab.PROFILES) {
            return handleProfileListClick(x, panelW, listTop, mouseX, mouseY);
        }
        if (activeTab == Tab.MODS) {
            return handleModListClick(x, panelW, listTop, mouseX, mouseY);
        }
        if (activeTab == Tab.CLOUD) {
            return handleCloudDeviceClick(x, panelW, mouseX, mouseY);
        }
        return false;
    }

    private boolean handleCloudDeviceClick(int x, int panelW, double mouseX, double mouseY) {
        int curY = 198;
        for (QloudService.DeviceListItem dev : cloudDevices) {
            if ("pending".equals(dev.trust())) {
                if (mouseY >= curY + 4 && mouseY <= curY + 24 && mouseX >= x + panelW - 88 && mouseX <= x + panelW - 8) {
                    service.approvePendingDeviceAsync(dev.id(), dev.x25519PubB64()).whenComplete((ignored, err) -> {
                        if (minecraft != null) {
                            minecraft.execute(() -> {
                                if (err != null) {
                                    showBanner("Approve failed: " + err.getMessage(), 0xFFEF4444);
                                } else {
                                    showBanner("Approved " + dev.deviceName() + " (" + dev.fingerprint() + ")", 0xFF22C55E);
                                    refreshCloudDevices();
                                }
                            });
                        }
                    });
                    return true;
                }
                curY += 32;
            }
        }
        return false;
    }

    private boolean handleProfileListClick(int x, int panelW, int listTop, double mouseX, double mouseY) {
        int curY = listTop - (int) Math.round(scrollOffset);
        for (LocalProfile profile : profiles) {
            int rowY = curY;
            curY += 44;
            if (mouseY < rowY || mouseY > rowY + 38) {
                continue;
            }
            if (mouseX >= x + panelW - 140 && mouseX <= x + panelW - 74) {
                try {
                    var diff = service.previewApply(profile);
                    McCompat.setScreen(new QloudDiffPreviewScreen(this, service, profile, diff));
                } catch (IOException e) {
                    showBanner(e.getMessage(), 0xFFEF4444);
                }
                return true;
            }
            if (mouseX >= x + panelW - 68 && mouseX <= x + panelW - 8) {
                service.exportPortableShareJson(profile).thenAccept(json -> {
                    if (minecraft != null) {
                        minecraft.execute(() -> {
                            minecraft.keyboardHandler.setClipboard(json);
                            showBanner("Copied portable profile JSON to clipboard.", 0xFF38BDF8);
                        });
                    }
                });
                return true;
            }
        }
        curY += 18;
        for (LocalBackupStore.BackupEntry backup : backups) {
            int rowY = curY;
            curY += 32;
            if (mouseY >= rowY && mouseY <= rowY + 26 && mouseX >= x + panelW - 88 && mouseX <= x + panelW - 8) {
                try {
                    service.restoreBackup(backup);
                    showBanner("Restored backup: " + backup.reason(), 0xFF22C55E);
                } catch (IOException e) {
                    showBanner("Restore failed: " + e.getMessage(), 0xFFEF4444);
                }
                return true;
            }
        }
        return false;
    }

    private boolean handleModListClick(int x, int panelW, int listTop, double mouseX, double mouseY) {
        List<ModCompatibilityScanner.DetectedMod> filtered = filteredMods();
        int curY = listTop - (int) Math.round(scrollOffset);
        for (ModCompatibilityScanner.DetectedMod mod : filtered) {
            int rowY = curY;
            curY += 46;
            if (mouseY < rowY || mouseY > rowY + 40) {
                continue;
            }
            if (mod.tier() == SupportTier.GOLDEN
                    && mouseX >= x + panelW - 188 && mouseX <= x + panelW - 92) {
                KnownModEntry entry = service.knownModsRegistry().get(mod.modId()).orElse(null);
                if (entry != null) {
                    McCompat.setScreen(new QloudGoldenModScreen(this, service, entry));
                }
                return true;
            }
            if (mod.tier() != SupportTier.DIRT && mouseX >= x + panelW - 86 && mouseX <= x + panelW - 8) {
                try {
                    service.toggleModEnabled(mod.modId());
                    init();
                } catch (IOException e) {
                    showBanner(e.getMessage(), 0xFFEF4444);
                }
                return true;
            }
        }
        return false;
    }

    private List<ModCompatibilityScanner.DetectedMod> filteredMods() {
        if (tierFilter == TierFilter.ALL) {
            return detectedMods;
        }
        List<ModCompatibilityScanner.DetectedMod> out = new ArrayList<>();
        for (ModCompatibilityScanner.DetectedMod mod : detectedMods) {
            if (mod.tier().name().equals(tierFilter.name())) {
                out.add(mod);
            }
        }
        return out;
    }

    @Override
    protected void renderContent(UiCanvas canvas, int mouseX, int mouseY, float dtSeconds) {
        int panelW = Math.min(520, width - 28);
        int x = (width - panelW) / 2;
        int tabW = panelW / 3;
        float targetX = x + activeTab.ordinal() * tabW;
        if (tabIndicatorX == 0f) {
            tabIndicatorX = targetX;
        } else {
            tabIndicatorX += (targetX - tabIndicatorX) * Math.min(1.0f, dtSeconds * 16.0f);
        }
        canvas.fill(Math.round(tabIndicatorX), 40, Math.round(tabIndicatorX) + tabW - 4, 42, 0xFF38BDF8);

        int listTop = 78 + slideOffsetY();
        int listBottom = height - 44;

        switch (activeTab) {
            case PROFILES -> renderProfilesTab(canvas, x, panelW, listTop, listBottom, mouseX, mouseY);
            case MODS -> renderModsTab(canvas, x, panelW, listTop, listBottom, mouseX, mouseY);
            case CLOUD -> renderCloudTab(canvas, x, panelW, listTop + 26);
        }
    }

    private void renderProfilesTab(UiCanvas canvas, int x, int panelW, int listTop, int listBottom, int mouseX, int mouseY) {
        int curY = listTop - (int) Math.round(scrollOffset);
        String activeId = service.config().activeProfileId();
        LocalProfile remotePending = service.pendingRemoteUpdate();

        if (remotePending != null && curY <= listBottom) {
            canvas.fillCard(x, curY, panelW, 28, 0xF0064E3B, 0xFF2DD4BF, 0xFF2DD4BF);
            canvas.drawText(
                    "Cloud update ready for '" + remotePending.name() + "' — click 'Review Remote Update' below.",
                    x + 10, curY + 10, 0xFFCCFBF1
            );
            curY += 34;
        }

        if (profiles.isEmpty()) {
            canvas.fillCard(x, curY, panelW, 42, 0xE60F172A, 0xFF1E293B, 0xFF38BDF8);
            canvas.drawCenteredText("No saved profiles yet. Name one above and click Save Current.", width / 2, curY + 16, 0xFF94A3B8);
            curY += 50;
        } else {
            for (LocalProfile profile : profiles) {
                if (curY + 38 >= listTop && curY <= listBottom) {
                    boolean active = profile.id().equals(activeId);
                    boolean hovered = mouseX >= x && mouseX <= x + panelW && mouseY >= curY && mouseY <= curY + 38;
                    canvas.fillCard(
                            x, curY, panelW, 38,
                            hovered ? 0xEE172033 : 0xE60F172A,
                            active ? 0xFF2DD4BF : 0xFF1E293B,
                            active ? 0xFF2DD4BF : 0xFF38BDF8
                    );
                    canvas.drawText(profile.name() + (active ? "  [ACTIVE]" : ""), x + 10, curY + 7, 0xFFF8FAFC);
                    canvas.drawText(
                            profile.settings().size() + " keys · " + profile.history().size() + " snapshots",
                            x + 10, curY + 22, 0xFF94A3B8
                    );

                    canvas.fillCard(x + panelW - 140, curY + 9, 66, 20, 0xFF0369A1, 0xFF38BDF8, 0);
                    canvas.drawCenteredText("Apply", x + panelW - 107, curY + 15, 0xFFF8FAFC);

                    canvas.fillCard(x + panelW - 68, curY + 9, 60, 20, 0xFF1E293B, 0xFF475569, 0);
                    canvas.drawCenteredText("Export", x + panelW - 38, curY + 15, 0xFFE2E8F0);
                }
                curY += 44;
            }
        }

        if (curY >= listTop && curY <= listBottom) {
            canvas.drawText("Automatic Local Backups (Latest 10)", x, curY + 4, 0xFF94A3B8);
        }
        curY += 18;

        for (LocalBackupStore.BackupEntry backup : backups) {
            if (curY + 26 >= listTop && curY <= listBottom) {
                canvas.fillCard(x, curY, panelW, 26, 0xE00F172A, 0xFF1E293B, 0xFF64748B);
                canvas.drawText(canvas.trimToWidth(backup.reason(), panelW - 106), x + 10, curY + 9, 0xFFCBD5E1);
                canvas.fillCard(x + panelW - 88, curY + 4, 80, 18, 0xFF1E293B, 0xFF38BDF8, 0);
                canvas.drawCenteredText("Restore", x + panelW - 48, curY + 9, 0xFFE0F2FE);
            }
            curY += 32;
        }
    }

    private void renderModsTab(UiCanvas canvas, int x, int panelW, int listTop, int listBottom, int mouseX, int mouseY) {
        List<ModCompatibilityScanner.DetectedMod> filtered = filteredMods();
        int curY = listTop - (int) Math.round(scrollOffset);
        float goldShimmer = pulse(1.2f);
        int goldBorder = goldShimmer > 0.5f ? 0xFFFBBF24 : 0xFFD97706;

        for (ModCompatibilityScanner.DetectedMod mod : filtered) {
            if (curY + 40 >= listTop && curY <= listBottom) {
                int accent = switch (mod.tier()) {
                    case GOLDEN -> goldBorder;
                    case SILVER -> 0xFFCBD5E1;
                    case DIRT -> 0xFF92400E;
                };
                boolean hovered = mouseX >= x && mouseX <= x + panelW && mouseY >= curY && mouseY <= curY + 40;
                canvas.fillCard(x, curY, panelW, 40, hovered ? 0xEE172033 : 0xE60F172A, accent, accent);
                canvas.drawText("[" + mod.tier().displayName().toUpperCase() + "] " + mod.name() + " v" + mod.version(), x + 10, curY + 7, 0xFFF8FAFC);
                canvas.drawText(canvas.trimToWidth(mod.description(), panelW - 205), x + 10, curY + 22, 0xFF94A3B8);

                if (mod.tier() == SupportTier.GOLDEN) {
                    canvas.fillCard(x + panelW - 188, curY + 10, 94, 20, 0xFF78350F, 0xFFFBBF24, 0);
                    canvas.drawCenteredText("Controls", x + panelW - 141, curY + 16, 0xFFFEF3C7);
                }

                if (mod.tier() == SupportTier.DIRT) {
                    canvas.fillCard(x + panelW - 86, curY + 10, 78, 20, 0xFF292524, 0xFF78716C, 0);
                    canvas.drawCenteredText("Locked", x + panelW - 47, curY + 16, 0xFFA8A29E);
                } else {
                    boolean enabled = service.config().enabledModIds().contains(mod.modId());
                    canvas.fillCard(
                            x + panelW - 86, curY + 10, 78, 20,
                            enabled ? 0xFF065F46 : 0xFF1E293B,
                            enabled ? 0xFF34D399 : 0xFF475569,
                            0
                    );
                    canvas.drawCenteredText(enabled ? "Synced" : "Off", x + panelW - 47, curY + 16, 0xFFF8FAFC);
                }
            }
            curY += 46;
        }
    }

    private void renderCloudTab(UiCanvas canvas, int x, int panelW, int topY) {
        var cfg = service.config();
        var manifest = service.currentManifestOrFallback();
        String activeApi = SyncEngine.resolveApiUrl(cfg);

        int accent = cfg.isTrusted() ? 0xFF22C55E : (cfg.isPendingApproval() ? 0xFFF59E0B : 0xFF64748B);
        canvas.fillCard(x, topY, panelW, 92, 0xE60F172A, 0xFF1E293B, accent);
        if (cfg.isTrusted()) {
            canvas.drawText("Status: Trusted E2E Vault (" + cfg.linkedAccountName() + ")", x + 12, topY + 10, 0xFF86EFAC);
            canvas.drawText("Device: " + cfg.deviceName() + " · API: " + (activeApi != null ? activeApi : "unconfigured"), x + 12, topY + 26, 0xFFCBD5E1);
            canvas.drawText("Encryption: X25519 + HKDF-SHA256 + AES-256-GCM (Secrets stored outside config/)", x + 12, topY + 42, 0xFF94A3B8);
            if (staleSecretsCount > 0) {
                canvas.drawText(
                        "Found " + staleSecretsCount + " stale secret file(s) from moved/deleted instance folders.",
                        x + 12, topY + 58, 0xFFFDE68A
                );
            }
        } else if (cfg.isPendingApproval()) {
            canvas.drawText("Status: Pending Approval (" + cfg.linkedAccountName() + ")", x + 12, topY + 10, 0xFFFDE68A);
            canvas.drawText("Fingerprint: " + service.currentDeviceFingerprint(), x + 12, topY + 26, 0xFFFEF3C7);
            canvas.drawText("Approve on another linked device OR paste your Recovery Key above.", x + 12, topY + 42, 0xFF94A3B8);
            canvas.drawText("Moved/renamed this instance? Path changed -> new pending device.", x + 12, topY + 58, 0xFFFDBA74);
        } else {
            canvas.drawText("Status: Offline Local-Only Mode (Zero network traffic)", x + 12, topY + 10, 0xFFF8FAFC);
            canvas.drawText(
                    activeApi != null
                            ? "API Target: " + activeApi
                            : "Official manifest keys not configured — enter Custom Server URL above",
                    x + 12, topY + 26, activeApi != null ? 0xFF94A3B8 : 0xFFFBBF24
            );
            canvas.drawText("Web Dashboard: " + (manifest.web() != null ? manifest.web() : "https://qloud.q7sa.net"), x + 12, topY + 42, 0xFF94A3B8);
            canvas.drawText("Note: moving an instance folder creates a new path identity requiring approval.", x + 12, topY + 58, 0xFF64748B);
        }

        int nextY = topY + 100;
        if (recoveryKeyNotice != null) {
            canvas.fillCard(x, nextY, panelW, 44, 0xF0451A03, 0xFFF59E0B, 0xFFFBBF24);
            canvas.drawText("SAVE RECOVERY KEY (shown once — no operator recovery):", x + 12, nextY + 8, 0xFFFDE68A);
            canvas.drawText(recoveryKeyNotice, x + 12, nextY + 24, 0xFFFFFFFF);
            nextY += 52;
        }

        if (cfg.isTrusted()) {
            for (QloudService.DeviceListItem dev : cloudDevices) {
                if ("pending".equals(dev.trust())) {
                    canvas.fillCard(x, nextY, panelW, 28, 0xE61E1B4B, 0xFFF59E0B, 0xFFF59E0B);
                    canvas.drawText("Pending: " + dev.deviceName() + " [" + dev.fingerprint() + "]", x + 10, nextY + 10, 0xFFFDE68A);
                    canvas.fillCard(x + panelW - 88, nextY + 4, 80, 20, 0xFF065F46, 0xFF34D399, 0);
                    canvas.drawCenteredText("Approve", x + panelW - 48, nextY + 10, 0xFFECFDF5);
                    nextY += 32;
                }
            }
        }

        if (showSupportDetails) {
            canvas.fillCard(x, nextY, panelW, 56, 0xE60F172A, 0xFF2DD4BF, 0xFF2DD4BF);
            canvas.drawText("Support Qloud Settings (100% optional, zero features locked):", x + 12, nextY + 10, 0xFF99F6E4);
            canvas.drawText("Donations help cover homelab storage, domain, and backups: " + manifest.donateUrl(), x + 12, nextY + 28, 0xFFE2E8F0);
        }
    }
}

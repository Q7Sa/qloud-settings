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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Passive-first hub for Qloud Settings:
 * <ul>
 *   <li><b>Sync:</b> One-click Enable Cloud Sync, auto-apply vs ask toggle, undo last sync, and recovery key tools.</li>
 *   <li><b>Advanced:</b> Optional Profiles &amp; Backups, Golden/Silver/Dirt Mods, Custom Server URL, Devices, and legacy cleanup.</li>
 * </ul>
 */
public final class QloudMainScreen extends AnimatedQloudScreen {
    private enum Tab {
        SYNC("Sync"),
        ADVANCED("Advanced");

        final String label;

        Tab(String label) {
            this.label = label;
        }
    }

    private enum AdvancedSection {
        PROFILES("Profiles & Backups"),
        MODS("Mods"),
        SERVER_DEVICES("Server & Devices");

        final String label;

        AdvancedSection(String label) {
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
    private Tab activeTab = Tab.SYNC;
    private AdvancedSection advancedSection = AdvancedSection.PROFILES;
    private float tabIndicatorX;
    private TierFilter tierFilter = TierFilter.ALL;

    private List<LocalProfile> profiles = List.of();
    private List<LocalBackupStore.BackupEntry> backups = List.of();
    private List<ModCompatibilityScanner.DetectedMod> detectedMods = List.of();
    private List<QloudService.DeviceListItem> cloudDevices = List.of();

    private EditBox inputBox;
    private String recoveryKeyNotice;
    private boolean savingRecoveryKey;
    private boolean showSupportDetails;
    private int staleSecretsCount;
    private boolean pendingAutoEnableSync;

    public QloudMainScreen(Screen parent, QloudService service) {
        this(parent, service, false);
    }

    public QloudMainScreen(Screen parent, QloudService service, boolean startEnableSync) {
        super(Component.translatable("qloudsettings.name"), parent);
        this.service = service;
        this.pendingAutoEnableSync = startEnableSync;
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
        inputBox = null;

        int panelW = Math.min(520, width - 28);
        int x = (width - panelW) / 2;

        int tabW = 92;
        int tabStartX = x + panelW - tabW * Tab.values().length;
        for (int i = 0; i < Tab.values().length; i++) {
            Tab tab = Tab.values()[i];
            addQloudWidget(McCompat.createButton(
                    tabStartX + i * tabW, 6, tabW - 4, 18,
                    Component.literal(tab.label),
                    () -> switchTab(tab)
            ));
        }

        if (activeTab == Tab.SYNC) {
            initSyncTab(x, panelW);
        } else {
            initAdvancedTab(x, panelW);
        }

        addQloudWidget(McCompat.createButton(
                x, height - 34, 100, 20,
                Component.translatable("qloudsettings.common.close"),
                this::onClose
        ));

        if (pendingAutoEnableSync) {
            pendingAutoEnableSync = false;
            triggerLinkAccount();
        }
    }

    private void initSyncTab(int x, int panelW) {
        boolean trusted = service.config().isTrusted();
        boolean pending = service.config().isPendingApproval();

        if (pending) {
            addQloudWidget(McCompat.createButton(
                    x, 38, 168, 20,
                    Component.literal("Check Approval Status"),
                    this::checkPendingApproval
            ));
            inputBox = new EditBox(font, x + 174, 38, panelW - 312, 20, Component.literal("Recovery Key"));
            inputBox.setMaxLength(120);
            addQloudWidget(inputBox);
            addQloudWidget(McCompat.createButton(
                    x + panelW - 132, 38, 132, 20,
                    Component.literal("Unlock w/ Key"),
                    this::unlockWithRecoveryKey
            ));
        } else if (!trusted) {
            addQloudWidget(McCompat.createButton(
                    x, 38, 178, 20,
                    Component.literal("Enable Cloud Sync"),
                    this::triggerLinkAccount
            ));
            addQloudWidget(McCompat.createButton(
                    x + 186, 38, 154, 20,
                    Component.literal("Advanced Settings"),
                    () -> {
                        activeTab = Tab.ADVANCED;
                        advancedSection = AdvancedSection.SERVER_DEVICES;
                        init();
                    }
            ));
            addQloudWidget(McCompat.createButton(
                    x + panelW - 132, 38, 132, 20,
                    Component.translatable("qloudsettings.cloud.support_btn"),
                    () -> showSupportDetails = !showSupportDetails
            ));
        } else {
            boolean autoApply = service.config().autoApplyRemote();
            boolean hasUndo = service.hasUndoableAutoSync();

            addQloudWidget(McCompat.createButton(
                    x, 38, 112, 20,
                    Component.literal("Sync Now"),
                    this::triggerPullProfiles
            ));
            addQloudWidget(McCompat.createButton(
                    x + 118, 38, 168, 20,
                    Component.literal(autoApply ? "Apply: Automatically" : "Apply: Ask First"),
                    () -> toggleAutoApply(!autoApply)
            ));
            if (hasUndo) {
                addQloudWidget(McCompat.createButton(
                        x + 292, 38, 118, 20,
                        Component.literal("Undo Last Sync"),
                        this::triggerUndoAutoSync
                ));
            }
            addQloudWidget(McCompat.createButton(
                    x + panelW - 102, 38, 102, 20,
                    Component.translatable("qloudsettings.cloud.support_btn"),
                    () -> showSupportDetails = !showSupportDetails
            ));

            if (recoveryKeyNotice != null) {
                addQloudWidget(McCompat.createButton(
                        x, 64, 148, 20,
                        Component.literal("Copy Recovery Key"),
                        () -> {
                            McCompat.copyToClipboard(recoveryKeyNotice);
                            showBanner("Copied recovery key to clipboard.", 0xFF22C55E);
                        }
                ));
                addQloudWidget(McCompat.createButton(
                        x + 154, 64, 156, 20,
                        Component.literal("Save Key to File..."),
                        this::saveRecoveryKeyFile
                ));
                addQloudWidget(McCompat.createButton(
                        x + 316, 64, 82, 20,
                        Component.literal("Dismiss"),
                        () -> {
                            recoveryKeyNotice = null;
                            init();
                        }
                ));
            } else if (!autoApply && service.pendingRemoteUpdate() != null) {
                LocalProfile remote = service.pendingRemoteUpdate();
                addQloudWidget(McCompat.createButton(
                        x, 64, 178, 20,
                        Component.literal("Review Remote Update"),
                        () -> reviewRemoteProfile(remote)
                ));
            } else if (service.pendingJoinDevice() != null) {
                QloudService.DeviceListItem pendingDev = service.pendingJoinDevice();
                addQloudWidget(McCompat.createButton(
                        x, 64, 198, 20,
                        Component.literal("Approve New PC (" + pendingDev.deviceName() + ")"),
                        () -> McCompat.setScreen(new QloudPendingDeviceScreen(this, service, pendingDev))
                ));
                addQloudWidget(McCompat.createButton(
                        x + 206, 64, 80, 20,
                        Component.literal("Ignore"),
                        () -> {
                            service.ignorePendingJoinDevice(pendingDev.id());
                            init();
                        }
                ));
            }
        }
    }

    private void initAdvancedTab(int x, int panelW) {
        int secW = panelW / 3;
        for (int i = 0; i < AdvancedSection.values().length; i++) {
            AdvancedSection sec = AdvancedSection.values()[i];
            addQloudWidget(McCompat.createButton(
                    x + i * secW, 36, secW - 4, 18,
                    Component.literal((sec == advancedSection ? "• " : "") + sec.label),
                    () -> {
                        advancedSection = sec;
                        targetScrollOffset = 0;
                        scrollOffset = 0;
                        if (sec == AdvancedSection.SERVER_DEVICES && service.config().isTrusted()) {
                            refreshCloudDevices();
                        }
                        init();
                    }
            ));
        }

        if (advancedSection == AdvancedSection.PROFILES) {
            inputBox = new EditBox(font, x, 60, panelW - 140, 20, Component.literal("Profile name"));
            inputBox.setMaxLength(48);
            inputBox.setValue("My Profile");
            addQloudWidget(inputBox);

            addQloudWidget(McCompat.createButton(
                    x + panelW - 132, 60, 132, 20,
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
        } else if (advancedSection == AdvancedSection.MODS) {
            boolean modSyncOn = service.config().modConfigSyncEnabled();
            addQloudWidget(McCompat.createButton(
                    x, 60, 200, 20,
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
                        fx, 60, fw - 2, 20,
                        Component.literal(filter.label),
                        () -> {
                            tierFilter = filter;
                            targetScrollOffset = 0;
                        }
                ));
                fx += fw;
            }
        } else if (advancedSection == AdvancedSection.SERVER_DEVICES) {
            boolean trusted = service.config().isTrusted();
            String customUrl = service.config().customServerUrl();
            if (trusted) {
                inputBox = new EditBox(font, x, 60, panelW - 224, 20, Component.literal("Web Code or Server URL"));
                inputBox.setMaxLength(120);
                inputBox.setValue(customUrl == null ? "" : customUrl);
                addQloudWidget(inputBox);

                addQloudWidget(McCompat.createButton(
                        x + panelW - 218, 60, 118, 20,
                        Component.literal("Approve Web Code"),
                        this::approveBrowserCode
                ));
                addQloudWidget(McCompat.createButton(
                        x + panelW - 94, 60, 94, 20,
                        Component.literal("Save URL"),
                        this::saveCustomServerUrl
                ));
                addQloudWidget(McCompat.createButton(
                        x, 86, 130, 20,
                        Component.literal("Refresh Devices"),
                        this::refreshCloudDevices
                ));
            } else {
                inputBox = new EditBox(font, x, 60, panelW - 140, 20, Component.literal("Custom Server URL"));
                inputBox.setMaxLength(120);
                inputBox.setValue(customUrl == null ? "" : customUrl);
                addQloudWidget(inputBox);

                addQloudWidget(McCompat.createButton(
                        x + panelW - 132, 60, 132, 20,
                        Component.literal("Save Custom URL"),
                        this::saveCustomServerUrl
                ));
            }

            if (staleSecretsCount > 0) {
                int cleanX = trusted ? x + 138 : x;
                addQloudWidget(McCompat.createButton(
                        cleanX, 86, 178, 20,
                        Component.literal("Clean Legacy Secrets (" + staleSecretsCount + ")"),
                        () -> {
                            try {
                                int cleaned = service.cleanOtherSecretFiles();
                                staleSecretsCount = service.countOtherSecretFiles();
                                showBanner("Removed " + cleaned + " legacy secret file(s).", 0xFF22C55E);
                                init();
                            } catch (IOException e) {
                                showBanner("Cleanup failed: " + e.getMessage(), 0xFFEF4444);
                            }
                        }
                ));
            }
        }
    }

    private void switchTab(Tab next) {
        this.activeTab = next;
        this.targetScrollOffset = 0;
        this.scrollOffset = 0;
        if (next == Tab.ADVANCED && advancedSection == AdvancedSection.SERVER_DEVICES && service.config().isTrusted()) {
            refreshCloudDevices();
        }
        init();
    }

    private void toggleAutoApply(boolean enabled) {
        try {
            service.updateConfig(service.config().withAutoApplyRemote(enabled));
            showBanner(
                    enabled ? "Auto-apply enabled: changes apply silently." : "Ask mode enabled: review updates before applying.",
                    0xFF2DD4BF
            );
            init();
        } catch (IOException e) {
            showBanner("Failed to save preference: " + e.getMessage(), 0xFFEF4444);
        }
    }

    private void triggerUndoAutoSync() {
        try {
            if (service.undoLastAutoSync()) {
                refreshData();
                showBanner("Reverted last automatic sync and pushed undo.", 0xFF22C55E);
                init();
            } else {
                showBanner("Nothing to undo.", 0xFFF59E0B);
            }
        } catch (IOException e) {
            showBanner("Undo failed: " + e.getMessage(), 0xFFEF4444);
        }
    }

    private void saveRecoveryKeyFile() {
        if (recoveryKeyNotice == null || savingRecoveryKey) {
            return;
        }
        savingRecoveryKey = true;
        final String keyToSave = recoveryKeyNotice;
        final Path defaultPath = service.defaultRecoveryKeySavePath();
        showBanner("Choose where to save your recovery key (avoid cloud-synced folders)...", 0xFF38BDF8);
        McCompat.showSaveFileDialogAsync(
                "Save Qloud Recovery Key (keep offline)",
                defaultPath,
                "*.txt",
                "Text files (*.txt)"
        ).thenApplyAsync(chosenOpt -> chosenOpt.map(chosen -> {
            try {
                return service.saveRecoveryKeyToFile(keyToSave, chosen);
            } catch (IOException e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        })).whenComplete((savedOpt, err) -> {
            if (minecraft == null) {
                savingRecoveryKey = false;
                return;
            }
            minecraft.execute(() -> {
                savingRecoveryKey = false;
                if (err != null) {
                    Throwable cause = err.getCause() != null ? err.getCause() : err;
                    showBanner("Save failed: " + cause.getMessage(), 0xFFEF4444);
                } else if (savedOpt.isEmpty()) {
                    showBanner("Recovery key save cancelled.", 0xFF94A3B8);
                } else {
                    Path savedPath = savedOpt.get();
                    if (QloudService.looksLikeCloudSyncedPath(savedPath)) {
                        showBanner("Saved to " + savedPath.getFileName() + " — WARNING: cloud-synced folder detected! Move offline.", 0xFFF59E0B);
                    } else {
                        showBanner("Saved recovery key to " + savedPath.getFileName() + " (keep offline).", 0xFF22C55E);
                    }
                }
            });
        });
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
        showBanner("Enabling Qloud Sync via Mojang session...", 0xFF38BDF8);
        service.linkAccountAsync().whenComplete((outcome, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err != null) {
                    showBanner("Enable failed: " + err.getMessage(), 0xFFEF4444);
                } else if (outcome.pendingApproval()) {
                    showBanner("New PC pending approval! Fingerprint: " + outcome.fingerprint(), 0xFFF59E0B);
                    init();
                } else {
                    recoveryKeyNotice = outcome.recoveryKey();
                    Runnable askToast = () -> McCompat.showToast(
                            Component.translatable("qloudsettings.toast.remote_title"),
                            Component.translatable("qloudsettings.toast.remote_body")
                    );
                    service.startSseIfLinked(askToast);
                    refreshData();
                    showBanner("Cloud Sync enabled! Save your one-time recovery key below.", 0xFF22C55E);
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
                    Runnable askToast = () -> McCompat.showToast(
                            Component.translatable("qloudsettings.toast.remote_title"),
                            Component.translatable("qloudsettings.toast.remote_body")
                    );
                    service.startSseIfLinked(askToast);
                    service.runStartupSync(askToast);
                    showBanner("PC approved & passive sync unlocked!", 0xFF22C55E);
                    init();
                } else {
                    showBanner("Still waiting for approval from another PC or Recovery Key.", 0xFFF59E0B);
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
                    Runnable askToast = () -> McCompat.showToast(
                            Component.translatable("qloudsettings.toast.remote_title"),
                            Component.translatable("qloudsettings.toast.remote_body")
                    );
                    service.startSseIfLinked(askToast);
                    service.runStartupSync(askToast);
                    showBanner("Unlocked with recovery key! Passive sync active.", 0xFF22C55E);
                    init();
                }
            });
        });
    }

    private void triggerPullProfiles() {
        showBanner("Syncing with cloud vault...", 0xFF38BDF8);
        service.pullCloudProfilesAsync().whenComplete((outcome, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err != null) {
                    showBanner("Sync failed: " + err.getMessage(), 0xFFEF4444);
                } else {
                    refreshData();
                    if (outcome.updatedProfiles().isEmpty()) {
                        showBanner("Settings are up to date.", 0xFF2DD4BF);
                    } else {
                        showBanner("Synced " + outcome.updatedProfiles().size() + " remote update(s)!", 0xFF22C55E);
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
        if (code.isEmpty() || code.startsWith("http")) {
            showBanner("Enter the short link code shown on the web dashboard.", 0xFFF59E0B);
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
        if (button != 0 || activeTab != Tab.ADVANCED) {
            return false;
        }
        int panelW = Math.min(520, width - 28);
        int x = (width - panelW) / 2;
        int listBottom = height - 44;

        if (advancedSection == AdvancedSection.PROFILES) {
            int listTop = 88;
            if (mouseY >= listTop && mouseY <= listBottom) {
                return handleProfileListClick(x, panelW, listTop, mouseX, mouseY);
            }
        } else if (advancedSection == AdvancedSection.MODS) {
            int listTop = 88;
            if (mouseY >= listTop && mouseY <= listBottom) {
                return handleModListClick(x, panelW, listTop, mouseX, mouseY);
            }
        } else if (advancedSection == AdvancedSection.SERVER_DEVICES) {
            return handleCloudDeviceClick(x, panelW, mouseX, mouseY);
        }
        return false;
    }

    private boolean handleCloudDeviceClick(int x, int panelW, double mouseX, double mouseY) {
        int curY = 184;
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
        if (service.pendingRemoteUpdate() != null) {
            curY += 34;
        }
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
                    McCompat.copyToClipboard(json);
                    if (minecraft != null) {
                        minecraft.execute(() -> showBanner("Copied portable profile JSON to clipboard.", 0xFF38BDF8));
                    }
                });
                return true;
            }
        }
        if (profiles.isEmpty()) {
            curY += 50;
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
            if (mod.tier() == SupportTier.GOLDEN && mouseX >= x + panelW - 188 && mouseX <= x + panelW - 94) {
                KnownModEntry entry = service.knownModsRegistry().mods().get(mod.modId());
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

        // Branded header bar with the Layered Counter mark next to the mod title
        canvas.drawTexture("qloudsettings", "textures/gui/logo_icon.png", x, 7, 16, 16);
        canvas.drawText(Component.translatable("qloudsettings.name"), x + 21, 11, 0xFFF8FAFC);

        int tabW = 92;
        int tabStartX = x + panelW - tabW * Tab.values().length;
        float targetX = tabStartX + activeTab.ordinal() * tabW;
        if (tabIndicatorX == 0f) {
            tabIndicatorX = targetX;
        } else {
            tabIndicatorX += (targetX - tabIndicatorX) * Math.min(1.0f, dtSeconds * 16.0f);
        }
        canvas.fill(Math.round(tabIndicatorX), 25, Math.round(tabIndicatorX) + tabW - 4, 27, 0xFF3B6CF6);
        canvas.fill(x, 29, x + panelW, 30, 0xFF1E293B);

        if (activeTab == Tab.SYNC) {
            renderSyncTab(canvas, x, panelW, 66 + slideOffsetY());
        } else {
            int listTop = 88 + slideOffsetY();
            int listBottom = height - 44;
            switch (advancedSection) {
                case PROFILES -> renderProfilesTab(canvas, x, panelW, listTop, listBottom, mouseX, mouseY);
                case MODS -> renderModsTab(canvas, x, panelW, listTop, listBottom, mouseX, mouseY);
                case SERVER_DEVICES -> renderServerDevicesTab(canvas, x, panelW, 114 + slideOffsetY());
            }
        }
    }

    private void renderSyncTab(UiCanvas canvas, int x, int panelW, int baseTopY) {
        var cfg = service.config();
        var manifest = service.currentManifestOrFallback();
        String activeApi = SyncEngine.resolveApiUrl(cfg);
        boolean hasExtraRow = cfg.isTrusted() && (recoveryKeyNotice != null
                || (!cfg.autoApplyRemote() && service.pendingRemoteUpdate() != null)
                || service.pendingJoinDevice() != null);
        int topY = hasExtraRow ? baseTopY + 26 : baseTopY;

        int accent = cfg.isTrusted() ? 0xFF22C55E : (cfg.isPendingApproval() ? 0xFFF59E0B : 0xFF3B6CF6);
        canvas.fillCard(x, topY, panelW, 84, 0xE60F172A, 0xFF1E293B, accent);

        if (cfg.isTrusted()) {
            int queuedCount = cfg.queuedLaunchSettings().size();
            canvas.drawText("Passive Sync Active (" + cfg.linkedAccountName() + ")", x + 12, topY + 12, 0xFF86EFAC);
            canvas.drawText(
                    "Changes in Minecraft Options sync automatically across your instances & PCs.",
                    x + 12, topY + 30, 0xFFE2E8F0
            );
            canvas.drawText(
                    "Hardware settings stay per-device · Mode: "
                            + (cfg.autoApplyRemote() ? "Apply automatically" : "Ask before applying")
                            + (queuedCount > 0 ? " · " + queuedCount + " queued for launch" : ""),
                    x + 12, topY + 48, 0xFF94A3B8
            );
            canvas.drawText("API: " + (activeApi != null ? activeApi : "unconfigured"), x + 12, topY + 64, 0xFF64748B);
        } else if (cfg.isPendingApproval()) {
            canvas.drawText("Waiting for PC Approval (" + cfg.linkedAccountName() + ")", x + 12, topY + 12, 0xFFFDE68A);
            canvas.drawText("PC Fingerprint: " + service.currentDeviceFingerprint(), x + 12, topY + 30, 0xFFFEF3C7);
            canvas.drawText("Approve the popup on your linked PC, or paste your Recovery Key above.", x + 12, topY + 48, 0xFF94A3B8);
            canvas.drawText("Extra Prism instances on an approved PC unlock automatically.", x + 12, topY + 64, 0xFF64748B);
        } else {
            canvas.drawText("Local-Only Mode (Cloud sync off)", x + 12, topY + 12, 0xFFF8FAFC);
            canvas.drawText(
                    "Click 'Enable Cloud Sync' above to encrypt & sync your settings everywhere.",
                    x + 12, topY + 30, 0xFFE2E8F0
            );
            canvas.drawText(
                    activeApi != null
                            ? "Ready to connect: " + activeApi
                            : "Official manifest keys not configured yet — set Custom Server URL in Advanced.",
                    x + 12, topY + 48, activeApi != null ? 0xFF2DD4BF : 0xFFFBBF24
            );
            canvas.drawText("Zero network requests until you click Enable Cloud Sync.", x + 12, topY + 64, 0xFF64748B);
        }

        int nextY = topY + 92;
        if (cfg.isTrusted() && service.pendingJoinDevice() != null) {
            QloudService.DeviceListItem pd = service.pendingJoinDevice();
            canvas.fillCard(x, nextY, panelW, 42, 0xE61E1B4B, 0xFFF59E0B, 0xFFF59E0B);
            canvas.drawText("New PC wants to join: " + pd.deviceName(), x + 12, nextY + 8, 0xFFFDE68A);
            canvas.drawText("Fingerprint: " + pd.fingerprint() + " (use Approve New PC above)", x + 12, nextY + 24, 0xFFE2E8F0);
            nextY += 50;
        }
        if (recoveryKeyNotice != null) {
            canvas.fillCard(x, nextY, panelW, 60, 0xF0451A03, 0xFFF59E0B, 0xFFFBBF24);
            canvas.drawText("SAVE RECOVERY KEY (shown once — use Copy or Save Key above):", x + 12, nextY + 8, 0xFFFDE68A);
            canvas.drawText(recoveryKeyNotice, x + 12, nextY + 24, 0xFFFFFFFF);
            canvas.drawText("Do not save in a cloud-synced folder (OneDrive, Dropbox, iCloud, Google Drive).", x + 12, nextY + 42, 0xFFFCA5A5);
            nextY += 68;
        }

        if (showSupportDetails) {
            canvas.fillCard(x, nextY, panelW, 56, 0xE60F172A, 0xFF2DD4BF, 0xFF2DD4BF);
            canvas.drawText("Support Qloud Settings (100% optional, zero features locked):", x + 12, nextY + 10, 0xFF99F6E4);
            canvas.drawText("Donations help cover homelab storage, domain, and backups: " + manifest.donateUrl(), x + 12, nextY + 28, 0xFFE2E8F0);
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

    private void renderServerDevicesTab(UiCanvas canvas, int x, int panelW, int topY) {
        var cfg = service.config();
        var manifest = service.currentManifestOrFallback();
        String activeApi = SyncEngine.resolveApiUrl(cfg);

        canvas.fillCard(x, topY, panelW, 62, 0xE60F172A, 0xFF1E293B, cfg.isTrusted() ? 0xFF22C55E : 0xFF64748B);
        canvas.drawText(
                "API: " + (activeApi != null ? activeApi : "not configured") + " · Web: "
                        + (manifest.web() != null ? manifest.web() : "https://qloud.q7sa.net"),
                x + 10, topY + 10, 0xFFCBD5E1
        );
        canvas.drawText("Device ID: " + (cfg.deviceId() != null ? cfg.deviceId() : "unlinked")
                + " · Fingerprint: " + service.currentDeviceFingerprint(), x + 10, topY + 26, 0xFF94A3B8);
        canvas.drawText(
                "Secrets file: per-account UUID (shared by all instances on this PC)",
                x + 10, topY + 42, 0xFF64748B
        );

        int nextY = topY + 70;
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
    }
}

package net.q7sa.qloudsettings.service;

import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.core.crypto.VaultCrypto;
import net.q7sa.qloudsettings.core.diff.OptionsDiff;
import net.q7sa.qloudsettings.core.diff.SettingChange;
import net.q7sa.qloudsettings.core.json.MiniJson;
import net.q7sa.qloudsettings.core.manifest.ManifestVerifier;
import net.q7sa.qloudsettings.core.manifest.ServiceManifest;
import net.q7sa.qloudsettings.core.mods.KnownModsRegistry;
import net.q7sa.qloudsettings.core.mods.ModCompatibilityScanner;
import net.q7sa.qloudsettings.core.mods.SecretScrubber;
import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.options.OptionsParser;
import net.q7sa.qloudsettings.core.options.OptionsWriter;
import net.q7sa.qloudsettings.core.registry.ApplyMode;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.registry.ScopeOverrides;
import net.q7sa.qloudsettings.core.registry.SettingScope;
import net.q7sa.qloudsettings.core.storage.AtomicFileWriter;
import net.q7sa.qloudsettings.core.storage.ClientConfig;
import net.q7sa.qloudsettings.core.storage.ClientConfigStore;
import net.q7sa.qloudsettings.core.storage.DeviceSecrets;
import net.q7sa.qloudsettings.core.storage.LocalBackupStore;
import net.q7sa.qloudsettings.core.storage.LocalProfile;
import net.q7sa.qloudsettings.core.storage.LocalProfileStore;
import net.q7sa.qloudsettings.core.storage.PathSafety;
import net.q7sa.qloudsettings.core.storage.SecretStore;
import net.q7sa.qloudsettings.core.sync.MojangSessionClient;
import net.q7sa.qloudsettings.core.sync.OfflineSyncQueue;
import net.q7sa.qloudsettings.core.sync.QloudApiClient;
import net.q7sa.qloudsettings.core.sync.SyncEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Base64;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Coordinates local profiles, automatic backups, Golden/Silver/Dirt mod scanning,
 * and opt-in end-to-end encrypted cloud sync.
 * Zero network traffic occurs until the user explicitly links an account.
 */
public final class QloudService {
    private static final Logger LOGGER = LoggerFactory.getLogger("qloudsettings");

    private final Path gameDir;
    private final KeyRegistry keyRegistry;
    private final KnownModsRegistry knownModsRegistry;
    private final ClientConfigStore configStore;
    private final SecretStore secretStore;
    private final LocalProfileStore profileStore;
    private final LocalBackupStore backupStore;
    private final OfflineSyncQueue syncQueue;
    private final SyncEngine syncEngine;

    private ClientConfig config;
    private DeviceSecrets secrets;
    private QloudApiClient.SseHandle sseHandle;
    private volatile String latestRemoteNotice;

    public QloudService(Path gameDir, KeyRegistry keyRegistry, KnownModsRegistry knownModsRegistry) throws IOException {
        this.gameDir = gameDir;
        this.keyRegistry = keyRegistry;
        this.knownModsRegistry = knownModsRegistry;
        this.configStore = ClientConfigStore.forGameDir(gameDir);
        this.secretStore = SecretStore.forGameDir(gameDir);
        this.profileStore = LocalProfileStore.forGameDir(gameDir);
        this.backupStore = LocalBackupStore.forGameDir(gameDir);
        this.syncQueue = OfflineSyncQueue.forGameDir(gameDir);
        this.syncEngine = new SyncEngine(syncQueue);
        this.config = configStore.loadAndMigrateSecrets(secretStore);
        this.secrets = secretStore.load();
    }

    public Path gameDir() {
        return gameDir;
    }

    public KeyRegistry keyRegistry() {
        return keyRegistry;
    }

    public KnownModsRegistry knownModsRegistry() {
        return knownModsRegistry;
    }

    public synchronized ClientConfig config() {
        return config;
    }

    public synchronized DeviceSecrets secrets() {
        return secrets;
    }

    public synchronized void updateConfig(ClientConfig next) throws IOException {
        this.config = next;
        configStore.save(next);
    }

    public synchronized void updateSecrets(DeviceSecrets next) throws IOException {
        this.secrets = next;
        secretStore.save(next);
    }

    public void startSseIfLinked(Runnable onRemoteUpdate) {
        if (!config.isTrusted() || secrets.deviceToken() == null || sseHandle != null) {
            return;
        }
        String apiUrl = SyncEngine.resolveApiUrl(config);
        if (apiUrl == null) {
            return;
        }
        QloudApiClient api = new QloudApiClient(QloudApiClient.createDefaultHttpClient(), apiUrl);
        sseHandle = api.subscribeEvents(
                secrets.deviceToken(),
                data -> {
                    latestRemoteNotice = data;
                    if (onRemoteUpdate != null) {
                        onRemoteUpdate.run();
                    }
                },
                err -> LOGGER.debug("SSE background status: {}", err.getMessage())
        );
    }

    public String pollRemoteNotice() {
        String notice = latestRemoteNotice;
        latestRemoteNotice = null;
        return notice;
    }

    public OptionsDocument readCurrentOptions() throws IOException {
        Path optionsPath = McCompat.getOptionsFile();
        if (!Files.isRegularFile(optionsPath)) {
            return OptionsDocument.empty();
        }
        return OptionsParser.parse(optionsPath);
    }

    public List<LocalProfile> listProfiles() throws IOException {
        return profileStore.listProfiles();
    }

    public List<LocalBackupStore.BackupEntry> listBackups() throws IOException {
        return backupStore.listBackups();
    }

    public List<ModCompatibilityScanner.DetectedMod> scanInstalledMods() throws IOException {
        return ModCompatibilityScanner.scan(
                gameDir,
                McCompat.getInstalledMods(),
                readCurrentOptions(),
                knownModsRegistry
        );
    }

    public LocalProfile saveCurrentAsProfile(String name, String description) throws IOException {
        OptionsDocument current = readCurrentOptions();
        int dataVersion = current.dataVersion().orElse(0);

        Map<String, String> syncableSettings = new LinkedHashMap<>();
        ScopeOverrides overrides = ScopeOverrides.of(config.scopeOverrides());
        for (Map.Entry<String, String> e : current.toMap().entrySet()) {
            SettingScope scope = keyRegistry.effectiveScope(e.getKey(), overrides);
            if (scope != SettingScope.NEVER_SYNC) {
                syncableSettings.put(e.getKey(), e.getValue());
            }
        }

        Map<String, String> modConfigs = new LinkedHashMap<>();
        Map<String, String> modVersions = new LinkedHashMap<>();
        if (config.modConfigSyncEnabled()) {
            List<ModCompatibilityScanner.DetectedMod> detected = scanInstalledMods();
            for (ModCompatibilityScanner.DetectedMod mod : detected) {
                if (!config.enabledModIds().contains(mod.modId())) {
                    continue;
                }
                modVersions.put(mod.modId(), mod.version());
                for (String relPath : mod.configFiles()) {
                    Path file = PathSafety.resolveSafeRelative(
                            gameDir, relPath, knownModsRegistry.blockedPaths(), knownModsRegistry.blockedExtensions()
                    );
                    if (Files.isRegularFile(file)) {
                        byte[] bytes = Files.readAllBytes(file);
                        PathSafety.validatePayloadSize(bytes);
                        String raw = new String(bytes, StandardCharsets.UTF_8);
                        SecretScrubber.ScrubResult scrubbed = SecretScrubber.scrub(
                                relPath, raw, knownModsRegistry, mod.stripKeys()
                        );
                        modConfigs.put(relPath, scrubbed.sanitizedContent());
                    }
                }
            }
        }

        LocalProfile saved = profileStore.saveSnapshot(
                null,
                name,
                description,
                dataVersion,
                syncableSettings,
                config.scopeOverrides(),
                modConfigs,
                modVersions,
                "Saved from game"
        );
        updateConfig(config.withActiveProfileId(saved.id()));

        if (config.isTrusted()) {
            String baseSnap = saved.history().size() >= 2
                    ? saved.history().get(saved.history().size() - 2).snapshotId()
                    : null;
            syncEngine.scheduleProfilePush(config, secrets, saved, baseSnap, null, err ->
                    LOGGER.warn("Offline queued sync for {}: {}", saved.name(), err));
        }
        return saved;
    }

    public List<SettingChange> previewApply(LocalProfile profile) throws IOException {
        OptionsDocument current = readCurrentOptions();
        OptionsDocument target = buildTargetOptionsDocument(current, profile);
        return OptionsDiff.diff(
                current,
                target,
                keyRegistry,
                EnumSet.of(SettingScope.GLOBAL, SettingScope.PER_DEVICE, SettingScope.PER_VERSION),
                ScopeOverrides.of(config.scopeOverrides())
        );
    }

    public record ApplyOutcome(int appliedCount, boolean needsReload, boolean needsRestart, List<String> warnings) {
    }

    public ApplyOutcome applyProfile(LocalProfile profile) throws IOException {
        OptionsDocument current = readCurrentOptions();
        String currentRaw = OptionsWriter.writeToString(current);
        backupStore.createBackup("Before applying " + profile.name(), currentRaw, Map.of());

        List<SettingChange> changes = previewApply(profile);
        OptionsDocument updated = current;
        boolean needsReload = false;
        boolean needsRestart = false;
        int count = 0;

        for (SettingChange change : changes) {
            if (change.applyMode() == ApplyMode.NEVER_APPLY) {
                continue;
            }
            if (change.type() == SettingChange.ChangeType.REMOVED) {
                continue;
            }
            if (!keyRegistry.validate(change.key(), change.newValue()).valid()) {
                continue;
            }
            updated = updated.withSetting(change.key(), change.newValue());
            count++;
            if (change.applyMode() == ApplyMode.RESOURCE_RELOAD) {
                needsReload = true;
            } else if (change.applyMode() == ApplyMode.RESTART_REQUIRED) {
                needsRestart = true;
            }
        }

        AtomicFileWriter.writeBytes(McCompat.getOptionsFile(), OptionsWriter.writeToBytes(updated));

        List<String> warnings = new java.util.ArrayList<>();
        if (config.modConfigSyncEnabled() && !profile.modConfigs().isEmpty()) {
            Map<String, String> installedVersions = new LinkedHashMap<>();
            for (var mod : McCompat.getInstalledMods()) {
                installedVersions.put(mod.modId(), mod.version());
            }
            for (var entry : profile.modVersions().entrySet()) {
                ModCompatibilityScanner.checkVersionWarning(
                        entry.getKey(), entry.getValue(), installedVersions.get(entry.getKey())
                ).ifPresent(warnings::add);
            }
            for (Map.Entry<String, String> cfg : profile.modConfigs().entrySet()) {
                String rel = cfg.getKey();
                if (!PathSafety.isAllowedModConfigPath(rel)) {
                    continue;
                }
                byte[] bytes = cfg.getValue().getBytes(StandardCharsets.UTF_8);
                PathSafety.validatePayloadSize(bytes);
                Path dest = PathSafety.resolveSafeRelative(
                        gameDir, rel, knownModsRegistry.blockedPaths(), knownModsRegistry.blockedExtensions()
                );
                AtomicFileWriter.writeBytes(dest, bytes);
                count++;
            }
        }

        updateConfig(config.withActiveProfileId(profile.id()));
        McCompat.reloadOptionsLive(needsReload);
        return new ApplyOutcome(count, needsReload, needsRestart, List.copyOf(warnings));
    }

    public void restoreBackup(LocalBackupStore.BackupEntry entry) throws IOException {
        OptionsDocument current = readCurrentOptions();
        backupStore.createBackup("Before backup restore", OptionsWriter.writeToString(current), Map.of());
        AtomicFileWriter.writeString(McCompat.getOptionsFile(), entry.optionsTxt());
        McCompat.reloadOptionsLive(false);
    }

    public void toggleModEnabled(String modId) throws IOException {
        Set<String> next = new LinkedHashSet<>(config.enabledModIds());
        if (!next.add(modId)) {
            next.remove(modId);
        }
        updateConfig(config.withEnabledModIds(next));
    }

    public ServiceManifest currentManifestOrFallback() {
        if (config.cachedManifestJson() != null && !config.cachedManifestJson().isBlank()) {
            try {
                return ServiceManifest.fromJson(config.cachedManifestJson());
            } catch (RuntimeException ignored) {
                // Fall back below
            }
        }
        return new ServiceManifest(
                1,
                1L,
                java.time.Instant.now(),
                java.time.Instant.now().plusSeconds(86400L * 90L),
                List.of("https://qloud-api.q7sa.net"),
                "https://qloud.q7sa.net",
                "ok",
                null,
                "0.1.0",
                "https://ko-fi.com/q7sa",
                null,
                null,
                null
        );
    }

    /**
     * Explicit user-triggered account linking via Mojang hasJoined + E2E vault key generation.
     * Returns the one-time Recovery Key to show the player.
     */
    public CompletableFuture<String> linkAccountAsync() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                var http = QloudApiClient.createDefaultHttpClient();
                if (config.customServerUrl() == null || config.customServerUrl().isBlank()) {
                    ManifestVerifier verifier = ManifestVerifier.defaultVerifier();
                    verifier.fetchLatestFromBootstrap(http, ManifestVerifier.DEFAULT_BOOTSTRAP_URLS, config.lastManifestSerial())
                            .ifPresent(verified -> {
                                try {
                                    updateConfig(config.withCachedManifest(verified.manifest().serial(), verified.rawJson()));
                                } catch (IOException ignored) {
                                }
                            });
                }

                String apiUrl = SyncEngine.resolveApiUrl(config);
                if (apiUrl == null) {
                    throw new IllegalStateException("Official manifest signing keys are not configured; set a Custom Server URL.");
                }
                QloudApiClient api = new QloudApiClient(http, apiUrl);
                String nonce = api.requestChallenge();

                McCompat.UserSessionInfo session = McCompat.getUserSession();
                new MojangSessionClient(http).joinServer(session.accessToken(), session.uuid(), nonce);

                KeyPair x25519 = VaultCrypto.generateX25519KeyPair();
                String pubB64 = Base64.getEncoder().encodeToString(VaultCrypto.exportRawPublicKey(x25519.getPublic()));
                String privB64 = Base64.getEncoder().encodeToString(x25519.getPrivate().getEncoded());

                QloudApiClient.AuthTokens tokens = api.verifyChallenge(
                        session.uuid(),
                        session.username(),
                        nonce,
                        config.deviceName(),
                        pubB64
                );

                byte[] vaultKey = secrets.hasVaultKey()
                        ? Base64.getDecoder().decode(secrets.vaultKeyBase64())
                        : VaultCrypto.generateVaultKey();
                String vaultB64 = Base64.getEncoder().encodeToString(vaultKey);
                String recoveryKey = VaultCrypto.encodeRecoveryKey(vaultKey);

                updateSecrets(new DeviceSecrets(
                        vaultB64,
                        privB64,
                        pubB64,
                        tokens.deviceToken(),
                        tokens.refreshToken()
                ));
                updateConfig(config.withCloudAccount(
                        true,
                        "trusted",
                        tokens.deviceId(),
                        config.deviceName(),
                        tokens.uuid(),
                        tokens.username()
                ));
                return recoveryKey;
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        });
    }

    public CompletableFuture<Void> approveBrowserCodeAsync(String code) {
        return CompletableFuture.runAsync(() -> {
            try {
                if (!config.isTrusted() || !secrets.hasVaultKey()) {
                    throw new IllegalStateException("Link your Minecraft account first.");
                }
                String cleanCode = code.trim().toUpperCase();
                String apiUrl = SyncEngine.resolveApiUrl(config);
                if (apiUrl == null) {
                    throw new IllegalStateException("Official manifest signing keys are not configured; set a Custom Server URL.");
                }
                QloudApiClient api = new QloudApiClient(QloudApiClient.createDefaultHttpClient(), apiUrl);
                Map<String, Object> pending = api.getPendingLink(secrets.deviceToken(), cleanCode);
                String targetPubB64 = (String) pending.get("x25519PubB64");
                if (targetPubB64 == null || targetPubB64.isBlank()) {
                    throw new IllegalStateException("Pending link is missing device X25519 public key.");
                }
                byte[] vaultKey = Base64.getDecoder().decode(secrets.vaultKeyBase64());
                VaultCrypto.WrappedVaultKey wrapped = VaultCrypto.wrapVaultKey(
                        vaultKey, Base64.getDecoder().decode(targetPubB64)
                );
                Map<String, Object> wrappedObj = new LinkedHashMap<>();
                wrappedObj.put("ephemeralPubB64", wrapped.ephemeralPubB64());
                wrappedObj.put("nonceB64", wrapped.nonceB64());
                wrappedObj.put("ciphertextB64", wrapped.ciphertextB64());
                api.approveLinkCode(secrets.deviceToken(), cleanCode, wrappedObj);
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        });
    }

    public CompletableFuture<String> exportPortableShareJson(LocalProfile profile) {
        return CompletableFuture.supplyAsync(() -> {
            Map<String, String> portable = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : profile.settings().entrySet()) {
                SettingScope scope = keyRegistry.effectiveScope(e.getKey(), ScopeOverrides.empty());
                if (scope == SettingScope.GLOBAL && keyRegistry.validate(e.getKey(), e.getValue()).valid()) {
                    portable.put(e.getKey(), e.getValue());
                }
            }
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("name", profile.name());
            doc.put("dataVersion", profile.dataVersion());
            doc.put("settings", portable);
            return MiniJson.stringify(doc);
        });
    }

    private OptionsDocument buildTargetOptionsDocument(OptionsDocument current, LocalProfile profile) {
        OptionsDocument target = current;
        ScopeOverrides overrides = ScopeOverrides.of(config.scopeOverrides());
        for (Map.Entry<String, String> e : profile.settings().entrySet()) {
            SettingScope scope = keyRegistry.effectiveScope(e.getKey(), overrides);
            if (scope == SettingScope.NEVER_SYNC || scope == SettingScope.PER_DEVICE) {
                continue;
            }
            if (keyRegistry.validate(e.getKey(), e.getValue()).valid()) {
                target = target.withSetting(e.getKey(), e.getValue());
            }
        }
        return target;
    }

    public void shutdown() {
        if (sseHandle != null) {
            sseHandle.close();
        }
        syncEngine.shutdown();
    }
}

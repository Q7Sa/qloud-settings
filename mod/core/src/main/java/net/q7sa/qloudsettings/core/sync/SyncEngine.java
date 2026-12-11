package net.q7sa.qloudsettings.core.sync;

import net.q7sa.qloudsettings.core.crypto.VaultCrypto;
import net.q7sa.qloudsettings.core.diff.MergeResult;
import net.q7sa.qloudsettings.core.diff.ThreeWayMerge;
import net.q7sa.qloudsettings.core.json.MiniJson;
import net.q7sa.qloudsettings.core.manifest.ManifestVerifier;
import net.q7sa.qloudsettings.core.manifest.ServiceManifest;
import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.options.OptionsParser;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.registry.ScopeOverrides;
import net.q7sa.qloudsettings.core.registry.SettingScope;
import net.q7sa.qloudsettings.core.storage.ClientConfig;
import net.q7sa.qloudsettings.core.storage.ClientConfigStore;
import net.q7sa.qloudsettings.core.storage.DeviceSecrets;
import net.q7sa.qloudsettings.core.storage.LocalProfile;
import net.q7sa.qloudsettings.core.storage.LocalProfileStore;
import net.q7sa.qloudsettings.core.storage.SecretStore;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Coordinates debounced encrypted pushes, cloud pulls with AAD verification,
 * 409 conflict 3-way merge, refresh-token rotation, and offline queueing.
 * Never initiates network activity unless {@link ClientConfig#isTrusted()} is true.
 */
public final class SyncEngine {
    public static final int FULL_SNAPSHOT_INTERVAL = 20;

    private final OfflineSyncQueue queue;
    private final HttpClient http;
    private final ScheduledExecutorService scheduler;
    private ScheduledFuture<?> pendingDebounce;
    private int saveCounter;

    public SyncEngine(OfflineSyncQueue queue) {
        this(queue, QloudApiClient.createDefaultHttpClient());
    }

    public SyncEngine(OfflineSyncQueue queue, HttpClient http) {
        this.queue = Objects.requireNonNull(queue, "queue");
        this.http = Objects.requireNonNull(http, "http");
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "qloud-sync");
            t.setDaemon(true);
            return t;
        });
    }

    public record PushOutcome(
            boolean synced,
            String headSnapshotId,
            LocalProfile finalProfile,
            int conflictMergeCount
    ) {
    }

    public record PullOutcome(
            boolean notModified,
            String etag,
            List<LocalProfile> updatedProfiles,
            List<String> warnings,
            Map<String, String> snapshotIds,
            Map<String, Instant> snapshotCreatedAt
    ) {
        public PullOutcome(
                boolean notModified,
                String etag,
                List<LocalProfile> updatedProfiles,
                List<String> warnings
        ) {
            this(notModified, etag, updatedProfiles, warnings, Map.of(), Map.of());
        }
    }

    @FunctionalInterface
    public interface ApiCall<T> {
        T execute(QloudApiClient api, String token) throws IOException, InterruptedException;
    }

    public synchronized void scheduleProfilePush(
            ClientConfigStore configStore,
            SecretStore secretStore,
            LocalProfileStore profileStore,
            KeyRegistry registry,
            LocalProfile profile,
            Consumer<PushOutcome> onSynced,
            Consumer<String> onOfflineQueued
    ) {
        scheduleProfilePush(configStore, secretStore, profileStore, registry, profile, null, onSynced, onOfflineQueued);
    }

    public synchronized void scheduleProfilePush(
            ClientConfigStore configStore,
            SecretStore secretStore,
            LocalProfileStore profileStore,
            KeyRegistry registry,
            LocalProfile profile,
            Consumer<String> beforePutSnapshotId,
            Consumer<PushOutcome> onSynced,
            Consumer<String> onOfflineQueued
    ) {
        if (pendingDebounce != null) {
            pendingDebounce.cancel(false);
        }
        pendingDebounce = scheduler.schedule(() -> {
            try {
                ClientConfig cfg = configStore.load();
                DeviceSecrets sec = secretStore.load();
                if (!cfg.isTrusted() || !sec.hasVaultKey() || sec.deviceToken() == null) {
                    return;
                }
                PushOutcome outcome = pushOrQueue(
                        cfg, sec, configStore, secretStore, profileStore, registry, profile, beforePutSnapshotId
                );
                if (onSynced != null) {
                    onSynced.accept(outcome);
                }
            } catch (Exception e) {
                if (onOfflineQueued != null) {
                    onOfflineQueued.accept(e.getMessage());
                }
            }
        }, 1200L, TimeUnit.MILLISECONDS);
    }

    public PushOutcome pushOrQueue(
            ClientConfig config,
            DeviceSecrets secrets,
            ClientConfigStore configStore,
            SecretStore secretStore,
            LocalProfileStore profileStore,
            KeyRegistry registry,
            LocalProfile profile
    ) throws IOException {
        return pushOrQueue(config, secrets, configStore, secretStore, profileStore, registry, profile, null);
    }

    public PushOutcome pushOrQueue(
            ClientConfig config,
            DeviceSecrets secrets,
            ClientConfigStore configStore,
            SecretStore secretStore,
            LocalProfileStore profileStore,
            KeyRegistry registry,
            LocalProfile profile,
            Consumer<String> beforePutSnapshotId
    ) throws IOException {
        if (!config.isTrusted() || !secrets.hasVaultKey()) {
            return new PushOutcome(false, null, profile, 0);
        }

        String profileId = normalizeProfileId(profile.id());
        String baseSnapshotId = config.remoteHeads().get(profileId);
        byte[] vaultKey = Base64.getDecoder().decode(secrets.vaultKeyBase64());
        boolean fullSnapshot = (saveCounter % FULL_SNAPSHOT_INTERVAL) == 0;
        saveCounter++;
        String kind = fullSnapshot ? "full" : "delta";

        String apiUrl = resolveApiUrl(config);
        if (apiUrl == null || secrets.deviceToken() == null) {
            enqueueOffline(profileId, baseSnapshotId, fullSnapshot, profile, config.modConfigSyncEnabled());
            return new PushOutcome(false, baseSnapshotId, profile, 0);
        }

        QloudApiClient api = new QloudApiClient(http, apiUrl);
        try {
            return pushWithConflictRetry(
                    api, config, secrets, configStore, secretStore, profileStore, registry,
                    profile, profileId, baseSnapshotId, kind, vaultKey, beforePutSnapshotId
            );
        } catch (QloudApiClient.ApiException e) {
            if (e.statusCode() == 403 && "device_pending".equals(e.errorCode())) {
                throw new IOException("Device is still pending approval.", e);
            }
            enqueueOffline(profileId, baseSnapshotId, fullSnapshot, profile, config.modConfigSyncEnabled());
            throw new IOException("Queued offline: " + e.getMessage(), e);
        } catch (Exception e) {
            enqueueOffline(profileId, baseSnapshotId, fullSnapshot, profile, config.modConfigSyncEnabled());
            throw new IOException("Queued offline: " + e.getMessage(), e);
        }
    }

    private PushOutcome pushWithConflictRetry(
            QloudApiClient api,
            ClientConfig config,
            DeviceSecrets secrets,
            ClientConfigStore configStore,
            SecretStore secretStore,
            LocalProfileStore profileStore,
            KeyRegistry registry,
            LocalProfile localProfile,
            String profileId,
            String baseSnapshotId,
            String kind,
            byte[] vaultKey,
            Consumer<String> beforePutSnapshotId
    ) throws IOException, InterruptedException {
        LocalProfile currentLocal = localProfile;
        String baseId = baseSnapshotId;
        int conflictsMerged = 0;

        for (int attempt = 0; attempt < 2; attempt++) {
            String snapshotId = VaultCrypto.newSnapshotId();
            if (beforePutSnapshotId != null) {
                // Register client-generated ID before the HTTP PUT so an early SSE echo is ignored.
                beforePutSnapshotId.accept(snapshotId);
            }
            byte[] plaintext = serializeProfilePayload(currentLocal, config.modConfigSyncEnabled());
            String aad = VaultCrypto.snapshotAad(profileId, snapshotId, baseId, currentLocal.dataVersion());
            VaultCrypto.EncryptedPayload enc = VaultCrypto.encryptItem(vaultKey, "profile:" + profileId, aad, plaintext);

            final String fBaseId = baseId;
            final LocalProfile fLocal = currentLocal;
            QloudApiClient.PutSnapshotResult res = callWithRefresh(api, secrets, secretStore, (client, token) ->
                    client.putSnapshot(
                            token,
                            profileId,
                            snapshotId,
                            fBaseId,
                            kind,
                            fLocal.dataVersion(),
                            enc.nonceB64(),
                            enc.ciphertextB64(),
                            fLocal.name()
                    ));

            if (!res.conflict()) {
                String head = res.profile() != null ? res.profile().headSnapshotId() : snapshotId;
                configStore.save(config.withRemoteHead(profileId, head));
                return new PushOutcome(true, head, currentLocal, conflictsMerged);
            }

            // 409 Conflict -> pull currentHeadSnapshotId, decrypt, 3-way merge, retry once.
            String remoteHeadId = res.currentHeadSnapshotId();
            if (remoteHeadId == null || attempt == 1) {
                throw new IOException("Unresolved snapshot conflict on profile " + profileId);
            }

            LocalProfile remoteProfile = fetchAndDecryptSnapshot(
                    api, secrets, secretStore, registry, profileId, currentLocal.name(), remoteHeadId, vaultKey
            );
            OptionsDocument baseDoc = toOptionsDocument(
                    findBaseSettings(currentLocal, baseId)
            );
            OptionsDocument localDoc = toOptionsDocument(currentLocal.settings());
            OptionsDocument remoteDoc = toOptionsDocument(remoteProfile.settings());

            MergeResult merge = ThreeWayMerge.merge(
                    baseDoc,
                    localDoc,
                    remoteDoc,
                    registry,
                    EnumSet.of(SettingScope.GLOBAL, SettingScope.PER_DEVICE, SettingScope.PER_VERSION),
                    ScopeOverrides.of(config.scopeOverrides())
            );
            conflictsMerged = merge.conflicts().size();

            Map<String, String> mergedModConfigs = new LinkedHashMap<>(remoteProfile.modConfigs());
            mergedModConfigs.putAll(currentLocal.modConfigs());
            Map<String, String> mergedModVersions = new LinkedHashMap<>(remoteProfile.modVersions());
            mergedModVersions.putAll(currentLocal.modVersions());

            currentLocal = profileStore.saveSnapshot(
                    currentLocal.id(),
                    currentLocal.name(),
                    currentLocal.description(),
                    Math.max(currentLocal.dataVersion(), remoteProfile.dataVersion()),
                    merge.mergedDocument().toMap(),
                    currentLocal.scopeOverrides(),
                    mergedModConfigs,
                    mergedModVersions,
                    "Merged with remote snapshot " + remoteHeadId
            );
            baseId = remoteHeadId;
            config = config.withRemoteHead(profileId, remoteHeadId);
            configStore.save(config);
            secrets = secretStore.load();
        }
        throw new IOException("Exhausted snapshot conflict retries");
    }

    public PullOutcome pullUpdates(
            ClientConfig config,
            DeviceSecrets secrets,
            ClientConfigStore configStore,
            SecretStore secretStore,
            LocalProfileStore profileStore,
            KeyRegistry registry,
            String ifNoneMatch
    ) throws IOException, InterruptedException {
        if (!config.isTrusted() || !secrets.hasVaultKey()) {
            return new PullOutcome(true, ifNoneMatch, List.of(), List.of(), Map.of(), Map.of());
        }
        String apiUrl = resolveApiUrl(config);
        if (apiUrl == null || secrets.deviceToken() == null) {
            return new PullOutcome(true, ifNoneMatch, List.of(), List.of(), Map.of(), Map.of());
        }

        QloudApiClient api = new QloudApiClient(http, apiUrl);
        QloudApiClient.ProfilesResponse resp = callWithRefresh(
                api, secrets, secretStore, (client, token) -> client.getProfiles(token, ifNoneMatch)
        );
        if (resp.notModified()) {
            return new PullOutcome(true, resp.etag(), List.of(), List.of(), Map.of(), Map.of());
        }

        DeviceSecrets latestSecrets = secretStore.load();
        byte[] vaultKey = Base64.getDecoder().decode(latestSecrets.vaultKeyBase64());
        ClientConfig updatedConfig = config;
        List<LocalProfile> updatedProfiles = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Map<String, String> pulledSnapshotIds = new LinkedHashMap<>();
        Map<String, Instant> pulledTimestamps = new LinkedHashMap<>();

        for (QloudApiClient.RemoteProfileSummary summary : resp.profiles()) {
            String remoteHead = summary.headSnapshotId();
            if (remoteHead == null) {
                continue;
            }
            String knownHead = updatedConfig.remoteHeads().get(summary.profileId());
            if (remoteHead.equals(knownHead) && profileStore.getProfile(summary.profileId()).isPresent()) {
                continue;
            }

            try {
                LocalProfile decrypted = fetchAndDecryptSnapshot(
                        api, latestSecrets, secretStore, registry,
                        summary.profileId(), summary.profileName(), remoteHead, vaultKey
                );
                LocalProfile saved = profileStore.saveSnapshot(
                        decrypted.id(),
                        decrypted.name(),
                        decrypted.description(),
                        decrypted.dataVersion(),
                        decrypted.settings(),
                        decrypted.scopeOverrides(),
                        decrypted.modConfigs(),
                        decrypted.modVersions(),
                        "Synced from cloud (" + remoteHead + ")"
                );
                updatedProfiles.add(saved);
                pulledSnapshotIds.put(saved.id(), remoteHead);
                pulledTimestamps.put(saved.id(), decrypted.updatedAt());
                updatedConfig = updatedConfig.withRemoteHead(summary.profileId(), remoteHead);
            } catch (Exception e) {
                warnings.add("Failed to decrypt " + summary.profileId() + ": " + e.getMessage());
            }
        }

        if (!updatedConfig.equals(config)) {
            configStore.save(updatedConfig);
        }
        return new PullOutcome(
                false,
                resp.etag(),
                List.copyOf(updatedProfiles),
                List.copyOf(warnings),
                Map.copyOf(pulledSnapshotIds),
                Map.copyOf(pulledTimestamps)
        );
    }

    @SuppressWarnings("unchecked")
    public LocalProfile fetchAndDecryptSnapshot(
            QloudApiClient api,
            DeviceSecrets secrets,
            SecretStore secretStore,
            KeyRegistry registry,
            String profileId,
            String profileName,
            String snapshotId,
            byte[] vaultKey
    ) throws IOException, InterruptedException {
        QloudApiClient.SnapshotPayload payload = callWithRefresh(
                api, secrets, secretStore, (client, token) -> client.getSnapshot(token, profileId, snapshotId)
        );
        QloudApiClient.SnapshotMeta meta = payload.meta();
        String expectedAad = VaultCrypto.snapshotAad(
                profileId,
                meta.snapshotId(),
                meta.baseSnapshotId(),
                meta.dataVersion()
        );
        byte[] plainBytes = VaultCrypto.decryptItem(
                vaultKey,
                "profile:" + profileId,
                expectedAad,
                new VaultCrypto.EncryptedPayload(payload.nonceB64(), payload.ciphertextB64())
        );

        Map<String, Object> root = MiniJson.parseObject(new String(plainBytes, StandardCharsets.UTF_8));
        int dataVersion = root.get("dataVersion") instanceof Number n ? n.intValue() : meta.dataVersion();

        Map<String, String> validatedSettings = new LinkedHashMap<>();
        if (root.get("settings") instanceof Map<?, ?> rawSettings) {
            for (Map.Entry<?, ?> entry : rawSettings.entrySet()) {
                String k = String.valueOf(entry.getKey());
                String v = String.valueOf(entry.getValue());
                if (registry.validate(k, v).valid()) {
                    validatedSettings.put(k, v);
                }
            }
        }

        Map<String, String> modConfigs = readStringMap(root.get("modConfigs"));
        Map<String, String> modVersions = readStringMap(root.get("modVersions"));
        String name = root.get("name") instanceof String s && !s.isBlank() ? s : profileName;
        Instant remoteTime = parseInstantOrNow(meta.createdAt());

        return new LocalProfile(
                profileId,
                name,
                "Synced from Qloud",
                remoteTime,
                remoteTime,
                dataVersion,
                validatedSettings,
                Map.of(),
                modConfigs,
                modVersions,
                List.of()
        );
    }

    public <T> T callWithRefresh(
            QloudApiClient api,
            DeviceSecrets initialSecrets,
            SecretStore secretStore,
            ApiCall<T> call
    ) throws IOException, InterruptedException {
        DeviceSecrets latest = secretStore.load();
        DeviceSecrets current = latest.hasTokens() ? latest : initialSecrets;
        String usedToken = current.deviceToken();
        try {
            return call.execute(api, usedToken);
        } catch (QloudApiClient.ApiException e) {
            if (e.statusCode() != 401 || current.refreshToken() == null || current.refreshToken().isBlank()) {
                throw e;
            }
            DeviceSecrets updated = secretStore.refreshTokensLocked(usedToken, refreshTok -> {
                QloudApiClient.RefreshTokens rotated = api.refreshTokens(refreshTok);
                return new SecretStore.TokenPair(rotated.deviceToken(), rotated.refreshToken());
            });
            return call.execute(api, updated.deviceToken());
        }
    }

    public static String normalizeProfileId(String id) {
        return LocalProfileStore.sanitizeId(id);
    }

    public static String resolveApiUrl(ClientConfig config) {
        if (config.customServerUrl() != null && !config.customServerUrl().isBlank()) {
            return QloudApiClient.normalizeBaseUrl(config.customServerUrl());
        }
        if (!ManifestVerifier.hasConfiguredKeys()) {
            return null;
        }
        if (config.cachedManifestJson() != null && !config.cachedManifestJson().isBlank()) {
            try {
                return QloudApiClient.normalizeBaseUrl(
                        ServiceManifest.fromJson(config.cachedManifestJson()).api().get(0)
                );
            } catch (RuntimeException ignored) {
                return "https://qloud-api.q7sa.net";
            }
        }
        return "https://qloud-api.q7sa.net";
    }

    private void enqueueOffline(
            String profileId,
            String baseSnapshotId,
            boolean fullSnapshot,
            LocalProfile profile,
            boolean modConfigSyncEnabled
    ) throws IOException {
        byte[] payload = serializeProfilePayload(profile, modConfigSyncEnabled);
        queue.enqueue(new OfflineSyncQueue.QueuedUpload(
                profileId,
                baseSnapshotId,
                fullSnapshot,
                new String(payload, StandardCharsets.UTF_8),
                Instant.now()
        ));
    }

    private static byte[] serializeProfilePayload(LocalProfile profile, boolean includeModConfigs) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", normalizeProfileId(profile.id()));
        body.put("name", profile.name());
        body.put("dataVersion", profile.dataVersion());
        body.put("settings", profile.settings());
        body.put("modConfigs", includeModConfigs ? profile.modConfigs() : Map.of());
        body.put("modVersions", profile.modVersions());
        return MiniJson.stringify(body).getBytes(StandardCharsets.UTF_8);
    }

    private static Map<String, String> findBaseSettings(LocalProfile profile, String baseSnapshotId) {
        if (baseSnapshotId != null) {
            for (LocalProfile.ProfileSnapshotMeta snap : profile.history()) {
                if (snap.snapshotId().equals(baseSnapshotId) || snap.summary().contains(baseSnapshotId)) {
                    return snap.settings();
                }
            }
        }
        return Map.of();
    }

    private static OptionsDocument toOptionsDocument(Map<String, String> map) {
        if (map == null || map.isEmpty()) {
            return OptionsDocument.empty();
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            sb.append(e.getKey()).append(':').append(e.getValue()).append('\n');
        }
        return OptionsParser.parse(sb.toString());
    }

    private static Map<String, String> readStringMap(Object raw) {
        Map<String, String> result = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                result.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
        }
        return result;
    }

    private static Instant parseInstantOrNow(String iso) {
        if (iso == null || iso.isBlank()) {
            return Instant.now();
        }
        try {
            return Instant.parse(iso);
        } catch (RuntimeException e) {
            return Instant.now();
        }
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }
}

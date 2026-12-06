package net.q7sa.qloudsettings.core.sync;

import com.sun.net.httpserver.HttpServer;
import net.q7sa.qloudsettings.core.crypto.VaultCrypto;
import net.q7sa.qloudsettings.core.json.MiniJson;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.storage.ClientConfig;
import net.q7sa.qloudsettings.core.storage.ClientConfigStore;
import net.q7sa.qloudsettings.core.storage.DeviceSecrets;
import net.q7sa.qloudsettings.core.storage.LocalProfile;
import net.q7sa.qloudsettings.core.storage.LocalProfileStore;
import net.q7sa.qloudsettings.core.storage.SecretStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SyncProtocolIntegrationTest {
    @TempDir
    Path tempDir;

    @Test
    @SuppressWarnings("unchecked")
    void pushPullConflictMergeAndRefreshRotationWorkEndToEnd() throws Exception {
        Map<String, Map<String, Object>> snapshotsById = new ConcurrentHashMap<>();
        Map<String, String> headByProfile = new ConcurrentHashMap<>();
        AtomicInteger refreshCount = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/auth/refresh", ex -> {
            refreshCount.incrementAndGet();
            byte[] resp = MiniJson.stringify(Map.of(
                    "deviceToken", "tok-refreshed",
                    "refreshToken", "ref-rotated"
            )).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });

        server.createContext("/v1/profiles", ex -> {
            String path = ex.getRequestURI().getPath();
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (!"Bearer tok-refreshed".equals(auth) && !"Bearer tok-valid".equals(auth)) {
                byte[] resp = "{\"error\":\"unauthorized\"}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(401, resp.length);
                ex.getResponseBody().write(resp);
                ex.close();
                return;
            }

            if ("GET".equals(ex.getRequestMethod()) && "/v1/profiles".equals(path)) {
                List<Map<String, Object>> list = headByProfile.entrySet().stream().map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("profileId", e.getKey());
                    m.put("profileName", "PvP");
                    m.put("headSnapshotId", e.getValue());
                    m.put("updatedAt", Instant.now().toString());
                    return m;
                }).toList();
                byte[] resp = MiniJson.stringify(Map.of("profiles", list)).getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("ETag", "\"etag-1\"");
                ex.sendResponseHeaders(200, resp.length);
                ex.getResponseBody().write(resp);
                ex.close();
                return;
            }

            String[] parts = path.split("/");
            if ("PUT".equals(ex.getRequestMethod()) && parts.length == 5 && "snapshots".equals(parts[4])) {
                String profileId = parts[3];
                String reqStr = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, Object> req = MiniJson.parseObject(reqStr);
                String snapId = (String) req.get("snapshotId");
                String baseId = (String) req.get("baseSnapshotId");
                String currentHead = headByProfile.get(profileId);
                if (!java.util.Objects.equals(baseId, currentHead)) {
                    byte[] resp = MiniJson.stringify(Map.of(
                            "error", "conflict",
                            "currentHeadSnapshotId", currentHead
                    )).getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(409, resp.length);
                    ex.getResponseBody().write(resp);
                    ex.close();
                    return;
                }

                Map<String, Object> stored = new LinkedHashMap<>();
                stored.put("snapshotId", snapId);
                stored.put("profileId", profileId);
                stored.put("baseSnapshotId", baseId);
                stored.put("kind", req.get("kind"));
                stored.put("dataVersion", req.get("dataVersion"));
                stored.put("byteSize", 64);
                stored.put("sourceDeviceId", "dev_a");
                stored.put("createdAt", Instant.now().toString());
                stored.put("nonceB64", req.get("nonceB64"));
                stored.put("ciphertextB64", req.get("ciphertextB64"));
                snapshotsById.put(snapId, stored);
                headByProfile.put(profileId, snapId);

                Map<String, Object> prof = Map.of(
                        "profileId", profileId,
                        "profileName", req.getOrDefault("profileName", profileId),
                        "headSnapshotId", snapId,
                        "updatedAt", Instant.now().toString()
                );
                byte[] resp = MiniJson.stringify(Map.of("snapshot", stored, "profile", prof))
                        .getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, resp.length);
                ex.getResponseBody().write(resp);
                ex.close();
                return;
            }

            if ("GET".equals(ex.getRequestMethod()) && parts.length == 6 && "snapshots".equals(parts[4])) {
                Map<String, Object> stored = snapshotsById.get(parts[5]);
                byte[] resp = MiniJson.stringify(stored).getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, resp.length);
                ex.getResponseBody().write(resp);
                ex.close();
                return;
            }

            ex.sendResponseHeaders(404, 0);
            ex.close();
        });
        server.start();

        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            KeyRegistry registry = KeyRegistry.loadDefault();
            byte[] vaultKey = VaultCrypto.generateVaultKey();
            String vaultB64 = Base64.getEncoder().encodeToString(vaultKey);
            KeyPair kp = VaultCrypto.generateX25519KeyPair();

            // Device A pushes initial snapshot (with expired token -> tests refresh rotation)
            Path gameA = tempDir.resolve("gameA");
            ClientConfigStore cfgStoreA = ClientConfigStore.forGameDir(gameA);
            SecretStore secStoreA = new SecretStore(tempDir.resolve("secA.json"));
            LocalProfileStore profStoreA = LocalProfileStore.forGameDir(gameA);
            SyncEngine engineA = new SyncEngine(OfflineSyncQueue.forGameDir(gameA));

            ClientConfig cfgA = ClientConfig.defaults()
                    .withCustomServerUrl(baseUrl)
                    .withCloudAccount(true, "trusted", "dev_a", "PC-A", "uuid", "Q7Sa");
            DeviceSecrets secA = new DeviceSecrets(vaultB64, "", "", "tok-expired", "ref-initial");
            cfgStoreA.save(cfgA);
            secStoreA.save(secA);

            LocalProfile profA = profStoreA.saveSnapshot(
                    "pvp", "PvP", "", 4820,
                    Map.of("fov", "0.3", "autoJump", "false"),
                    Map.of(), Map.of(), Map.of(), "initial"
            );

            SyncEngine.PushOutcome push1 = engineA.pushOrQueue(
                    cfgA, secA, cfgStoreA, secStoreA, profStoreA, registry, profA
            );
            assertTrue(push1.synced());
            assertEquals(1, refreshCount.get());
            assertEquals("ref-rotated", secStoreA.load().refreshToken());
            assertEquals(push1.headSnapshotId(), cfgStoreA.load().remoteHeads().get("pvp"));

            // Device B pulls & decrypts from cloud (verifying contract AAD)
            Path gameB = tempDir.resolve("gameB");
            ClientConfigStore cfgStoreB = ClientConfigStore.forGameDir(gameB);
            SecretStore secStoreB = new SecretStore(tempDir.resolve("secB.json"));
            LocalProfileStore profStoreB = LocalProfileStore.forGameDir(gameB);
            SyncEngine engineB = new SyncEngine(OfflineSyncQueue.forGameDir(gameB));

            ClientConfig cfgB = ClientConfig.defaults()
                    .withCustomServerUrl(baseUrl)
                    .withCloudAccount(true, "trusted", "dev_b", "PC-B", "uuid", "Q7Sa");
            DeviceSecrets secB = new DeviceSecrets(
                    vaultB64,
                    Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded()),
                    Base64.getEncoder().encodeToString(VaultCrypto.exportRawPublicKey(kp.getPublic())),
                    "tok-valid",
                    "ref-b"
            );
            cfgStoreB.save(cfgB);
            secStoreB.save(secB);

            SyncEngine.PullOutcome pullB = engineB.pullUpdates(
                    cfgB, secB, cfgStoreB, secStoreB, profStoreB, registry, null
            );
            assertEquals(1, pullB.updatedProfiles().size());
            LocalProfile pulled = pullB.updatedProfiles().get(0);
            assertEquals("0.3", pulled.settings().get("fov"));
            assertEquals("false", pulled.settings().get("autoJump"));

            // Device B updates toggleSprint and pushes; Device A simultaneously edits mouseSensitivity on stale base -> 409 conflict -> 3-way merge
            LocalProfile profBEdit = profStoreB.saveSnapshot(
                    "pvp", "PvP", "", 4820,
                    Map.of("fov", "0.3", "autoJump", "false", "toggleSprint", "true"),
                    Map.of(), Map.of(), Map.of(), "B edit"
            );
            SyncEngine.PushOutcome pushB = engineB.pushOrQueue(
                    cfgStoreB.load(), secB, cfgStoreB, secStoreB, profStoreB, registry, profBEdit
            );
            assertTrue(pushB.synced());

            // Device A still thinks head is push1, edits mouseSensitivity
            LocalProfile profAEdit = profStoreA.saveSnapshot(
                    "pvp", "PvP", "", 4820,
                    Map.of("fov", "0.3", "autoJump", "false", "mouseSensitivity", "0.75"),
                    Map.of(), Map.of(), Map.of(), "A edit"
            );
            SyncEngine.PushOutcome pushAConflict = engineA.pushOrQueue(
                    cfgStoreA.load(), secStoreA.load(), cfgStoreA, secStoreA, profStoreA, registry, profAEdit
            );
            assertTrue(pushAConflict.synced());
            assertEquals("0.75", pushAConflict.finalProfile().settings().get("mouseSensitivity"));
            assertEquals("true", pushAConflict.finalProfile().settings().get("toggleSprint"));

            engineA.shutdown();
            engineB.shutdown();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void parsesDevicePendingSseEventForNewPcPopup() throws Exception {
        KeyPair newPc = VaultCrypto.generateX25519KeyPair();
        String pubB64 = Base64.getEncoder().encodeToString(VaultCrypto.exportRawPublicKey(newPc.getPublic()));
        String payload = MiniJson.stringify(Map.of(
                "type", "device.pending",
                "deviceId", "dev_laptop",
                "deviceName", "Travel Laptop",
                "x25519PubB64", pubB64,
                "createdAt", "2026-12-07T01:10:00Z"
        ));

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/events", ex -> {
            byte[] sseBytes = (": connected\n\n" + "data: " + payload + "\n\n").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            ex.sendResponseHeaders(200, sseBytes.length);
            ex.getResponseBody().write(sseBytes);
            ex.close();
        });
        server.start();
        try {
            QloudApiClient api = new QloudApiClient(
                    QloudApiClient.createDefaultHttpClient(),
                    "http://127.0.0.1:" + server.getAddress().getPort()
            );
            var received = new java.util.concurrent.CompletableFuture<QloudApiClient.SseEvent>();
            QloudApiClient.SseHandle handle = api.subscribeEvents("tok-valid", evt -> {
                if ("device.pending".equals(evt.type())) {
                    received.complete(evt);
                }
            }, err -> {});
            QloudApiClient.SseEvent evt = received.get(5, java.util.concurrent.TimeUnit.SECONDS);
            handle.close();

            assertEquals("dev_laptop", evt.deviceId());
            assertEquals("Travel Laptop", evt.deviceName());
            assertEquals(pubB64, evt.x25519PubB64());
            assertEquals("2026-12-07T01:10:00Z", evt.createdAt());
        } finally {
            server.stop(0);
        }
    }
}

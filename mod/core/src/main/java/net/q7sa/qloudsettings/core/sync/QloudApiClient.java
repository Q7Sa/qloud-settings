package net.q7sa.qloudsettings.core.sync;

import net.q7sa.qloudsettings.core.crypto.VaultCrypto;
import net.q7sa.qloudsettings.core.json.MiniJson;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Pure JDK {@link HttpClient} client implementing API contract v1.1.
 * Never opens any connection unless explicitly invoked after user account linking.
 */
public final class QloudApiClient {
    private final HttpClient http;
    private final String baseUrl;

    public QloudApiClient(HttpClient http, String baseUrl) {
        this.http = Objects.requireNonNull(http, "http");
        this.baseUrl = normalizeBaseUrl(Objects.requireNonNull(baseUrl, "baseUrl"));
    }

    public static String normalizeBaseUrl(String raw) {
        String s = raw.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.endsWith("/v1")) {
            s = s.substring(0, s.length() - 3);
        }
        return s;
    }

    public static HttpClient createDefaultHttpClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public static final class ApiException extends IOException {
        private final int statusCode;
        private final String errorCode;

        public ApiException(int statusCode, String errorCode, String message) {
            super(message);
            this.statusCode = statusCode;
            this.errorCode = errorCode;
        }

        public int statusCode() {
            return statusCode;
        }

        public String errorCode() {
            return errorCode;
        }
    }

    public record AuthTokens(
            String deviceId,
            String deviceToken,
            String refreshToken,
            String uuid,
            String username,
            String trust,
            boolean accountIsNew
    ) {
    }

    public record RefreshTokens(String deviceToken, String refreshToken) {
    }

    public record SelfDeviceInfo(
            String id,
            String deviceName,
            String trust,
            VaultCrypto.WrappedVaultKey wrappedVaultKey
    ) {
    }

    public record DeviceSummary(
            String id,
            String deviceName,
            String x25519PubB64,
            String trust,
            String createdAt,
            String lastSeenAt
    ) {
    }

    public record LinkRequestResult(String linkId, String code, String pollSecret, String expiresAt) {
    }

    public record RemoteProfileSummary(
            String profileId,
            String profileName,
            String headSnapshotId,
            String updatedAt
    ) {
    }

    public record ProfilesResponse(boolean notModified, String etag, List<RemoteProfileSummary> profiles) {
    }

    public record SnapshotMeta(
            String snapshotId,
            String profileId,
            String baseSnapshotId,
            String kind,
            int dataVersion,
            int byteSize,
            String sourceDeviceId,
            String createdAt
    ) {
    }

    public record SnapshotPayload(SnapshotMeta meta, String nonceB64, String ciphertextB64) {
    }

    public record PutSnapshotResult(
            boolean conflict,
            boolean duplicate,
            String currentHeadSnapshotId,
            SnapshotMeta snapshot,
            RemoteProfileSummary profile
    ) {
    }

    public record SseEvent(
            String type,
            String profileId,
            String snapshotId,
            String sourceDeviceId,
            String deviceId,
            String deviceName,
            String x25519PubB64,
            String createdAt
    ) {
    }

    public String requestChallenge() throws IOException, InterruptedException {
        Map<String, Object> resp = sendJson("POST", "/v1/auth/challenge", Map.of(), null);
        return (String) resp.get("nonce");
    }

    public AuthTokens verifyChallenge(
            String uuid,
            String username,
            String nonce,
            String deviceName,
            String x25519PubB64,
            String recoveryVerifierB64
    ) throws IOException, InterruptedException {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("uuid", uuid);
        req.put("username", username);
        req.put("nonce", nonce);
        req.put("deviceName", deviceName);
        req.put("x25519PubB64", x25519PubB64);
        if (recoveryVerifierB64 != null && !recoveryVerifierB64.isBlank()) {
            req.put("recoveryVerifierB64", recoveryVerifierB64);
        }

        Map<String, Object> resp = sendJson("POST", "/v1/auth/verify", req, null);
        return new AuthTokens(
                (String) resp.get("deviceId"),
                (String) resp.get("deviceToken"),
                (String) resp.get("refreshToken"),
                (String) resp.get("uuid"),
                (String) resp.get("username"),
                (String) resp.getOrDefault("trust", "trusted"),
                Boolean.TRUE.equals(resp.get("accountIsNew"))
        );
    }

    public RefreshTokens refreshTokens(String refreshToken) throws IOException, InterruptedException {
        Map<String, Object> req = Map.of("refreshToken", refreshToken);
        Map<String, Object> resp = sendJson("POST", "/v1/auth/refresh", req, null);
        return new RefreshTokens((String) resp.get("deviceToken"), (String) resp.get("refreshToken"));
    }

    @SuppressWarnings("unchecked")
    public SelfDeviceInfo getSelfDevice(String token) throws IOException, InterruptedException {
        Map<String, Object> resp = getJson("/v1/devices/self", token);
        VaultCrypto.WrappedVaultKey wrapped = null;
        if (resp.get("wrappedVaultKey") instanceof Map<?, ?> w) {
            wrapped = new VaultCrypto.WrappedVaultKey(
                    String.valueOf(w.get("ephemeralPubB64")),
                    String.valueOf(w.get("nonceB64")),
                    String.valueOf(w.get("ciphertextB64"))
            );
        }
        return new SelfDeviceInfo(
                (String) resp.get("id"),
                (String) resp.get("deviceName"),
                (String) resp.get("trust"),
                wrapped
        );
    }

    public String recoverWithVerifier(String token, String recoveryVerifierB64)
            throws IOException, InterruptedException {
        Map<String, Object> resp = sendJson(
                "POST",
                "/v1/auth/recover",
                Map.of("recoveryVerifierB64", recoveryVerifierB64),
                token
        );
        return (String) resp.get("trust");
    }

    @SuppressWarnings("unchecked")
    public List<DeviceSummary> listDevices(String token) throws IOException, InterruptedException {
        Map<String, Object> resp = getJson("/v1/devices", token);
        List<DeviceSummary> out = new ArrayList<>();
        if (resp.get("devices") instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> m = (Map<String, Object>) item;
                out.add(new DeviceSummary(
                        (String) m.get("id"),
                        (String) m.get("deviceName"),
                        (String) m.get("x25519PubB64"),
                        (String) m.getOrDefault("trust", "trusted"),
                        (String) m.get("createdAt"),
                        (String) m.get("lastSeenAt")
                ));
            }
        }
        return List.copyOf(out);
    }

    public void approvePendingDevice(String token, String deviceId, VaultCrypto.WrappedVaultKey wrappedVaultKey)
            throws IOException, InterruptedException {
        Map<String, Object> wrappedObj = new LinkedHashMap<>();
        wrappedObj.put("ephemeralPubB64", wrappedVaultKey.ephemeralPubB64());
        wrappedObj.put("nonceB64", wrappedVaultKey.nonceB64());
        wrappedObj.put("ciphertextB64", wrappedVaultKey.ciphertextB64());
        sendJson("POST", "/v1/devices/" + deviceId + "/approve", Map.of("wrappedVaultKey", wrappedObj), token);
    }

    public Map<String, Object> getPendingLink(String token, String code) throws IOException, InterruptedException {
        return getJson("/v1/link/pending/" + code, token);
    }

    public void approveLinkCode(String token, String code, VaultCrypto.WrappedVaultKey wrappedVaultKey)
            throws IOException, InterruptedException {
        Map<String, Object> wrappedObj = new LinkedHashMap<>();
        wrappedObj.put("ephemeralPubB64", wrappedVaultKey.ephemeralPubB64());
        wrappedObj.put("nonceB64", wrappedVaultKey.nonceB64());
        wrappedObj.put("ciphertextB64", wrappedVaultKey.ciphertextB64());

        Map<String, Object> req = new LinkedHashMap<>();
        req.put("code", code);
        req.put("wrappedVaultKey", wrappedObj);
        sendJson("POST", "/v1/link/approve", req, token);
    }

    public LinkRequestResult requestLink(String deviceName, String x25519PubB64)
            throws IOException, InterruptedException {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("deviceName", deviceName);
        req.put("x25519PubB64", x25519PubB64);
        Map<String, Object> resp = sendJson("POST", "/v1/link/request", req, null);
        return new LinkRequestResult(
                (String) resp.get("linkId"),
                (String) resp.get("code"),
                (String) resp.get("pollSecret"),
                (String) resp.get("expiresAt")
        );
    }

    @SuppressWarnings("unchecked")
    public ProfilesResponse getProfiles(String token, String ifNoneMatch) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/profiles"))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token)
                .GET();
        if (ifNoneMatch != null && !ifNoneMatch.isBlank()) {
            builder.header("If-None-Match", ifNoneMatch);
        }
        HttpResponse<String> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() == 304) {
            return new ProfilesResponse(true, ifNoneMatch, List.of());
        }
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw toApiException("GET", "/v1/profiles", resp);
        }
        String etag = resp.headers().firstValue("ETag").orElse(null);
        Map<String, Object> parsed = MiniJson.parseObject(resp.body());
        List<RemoteProfileSummary> profiles = new ArrayList<>();
        if (parsed.get("profiles") instanceof List<?> list) {
            for (Object item : list) {
                profiles.add(parseProfileSummary((Map<String, Object>) item));
            }
        }
        return new ProfilesResponse(false, etag, List.copyOf(profiles));
    }

    @SuppressWarnings("unchecked")
    public PutSnapshotResult putSnapshot(
            String token,
            String profileId,
            String snapshotId,
            String baseSnapshotId,
            String kind,
            int dataVersion,
            String nonceB64,
            String ciphertextB64,
            String profileName
    ) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("snapshotId", snapshotId);
        body.put("baseSnapshotId", baseSnapshotId);
        body.put("kind", kind);
        body.put("dataVersion", dataVersion);
        body.put("nonceB64", nonceB64);
        body.put("ciphertextB64", ciphertextB64);
        if (profileName != null && !profileName.isBlank()) {
            body.put("profileName", profileName);
        }

        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/profiles/" + profileId + "/snapshots"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .PUT(HttpRequest.BodyPublishers.ofString(MiniJson.stringify(body), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() == 409) {
            Map<String, Object> err = resp.body().isBlank() ? Map.of() : MiniJson.parseObject(resp.body());
            String code = (String) err.getOrDefault("error", "conflict");
            if ("duplicate_snapshot".equals(code)) {
                return new PutSnapshotResult(false, true, null, null, null);
            }
            return new PutSnapshotResult(true, false, (String) err.get("currentHeadSnapshotId"), null, null);
        }
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw toApiException("PUT", "/v1/profiles/" + profileId + "/snapshots", resp);
        }
        Map<String, Object> parsed = MiniJson.parseObject(resp.body());
        SnapshotMeta snap = parseSnapshotMeta((Map<String, Object>) parsed.get("snapshot"));
        RemoteProfileSummary prof = parseProfileSummary((Map<String, Object>) parsed.get("profile"));
        return new PutSnapshotResult(false, false, prof.headSnapshotId(), snap, prof);
    }

    @SuppressWarnings("unchecked")
    public List<SnapshotMeta> listSnapshots(String token, String profileId) throws IOException, InterruptedException {
        Map<String, Object> resp = getJson("/v1/profiles/" + profileId + "/snapshots", token);
        List<SnapshotMeta> out = new ArrayList<>();
        if (resp.get("snapshots") instanceof List<?> list) {
            for (Object item : list) {
                out.add(parseSnapshotMeta((Map<String, Object>) item));
            }
        }
        return List.copyOf(out);
    }

    public SnapshotPayload getSnapshot(String token, String profileId, String snapshotId)
            throws IOException, InterruptedException {
        Map<String, Object> resp = getJson("/v1/profiles/" + profileId + "/snapshots/" + snapshotId, token);
        SnapshotMeta meta = parseSnapshotMeta(resp);
        return new SnapshotPayload(meta, (String) resp.get("nonceB64"), (String) resp.get("ciphertextB64"));
    }

    public String createPublicShare(
            String token,
            String profileName,
            int dataVersion,
            Map<String, String> portableVanillaSettings
    ) throws IOException, InterruptedException {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("name", profileName);
        req.put("dataVersion", dataVersion);
        req.put("settings", portableVanillaSettings);
        Map<String, Object> resp = sendJson("POST", "/v1/shares", req, token);
        return (String) resp.get("url");
    }

    public SseHandle subscribeEvents(
            String token,
            Consumer<SseEvent> onEvent,
            Consumer<Throwable> onError
    ) {
        AtomicBoolean active = new AtomicBoolean(true);
        CompletableFuture.runAsync(() -> {
            long backoffMs = 1_000L;
            while (active.get()) {
                try {
                    HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/events"))
                            .timeout(Duration.ofSeconds(90))
                            .header("Authorization", "Bearer " + token)
                            .header("Accept", "text/event-stream")
                            .GET()
                            .build();
                    HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
                    if (resp.statusCode() == 200) {
                        backoffMs = 1_000L;
                        try (BufferedReader reader = new BufferedReader(
                                new InputStreamReader(resp.body(), StandardCharsets.UTF_8)
                        )) {
                            String line;
                            while (active.get() && (line = reader.readLine()) != null) {
                                if (line.startsWith("data:")) {
                                    String raw = line.substring("data:".length()).trim();
                                    if (!raw.isEmpty()) {
                                        try {
                                            Map<String, Object> evt = MiniJson.parseObject(raw);
                                            onEvent.accept(new SseEvent(
                                                    (String) evt.get("type"),
                                                    (String) evt.get("profileId"),
                                                    (String) evt.get("snapshotId"),
                                                    (String) evt.get("sourceDeviceId"),
                                                    (String) evt.get("deviceId"),
                                                    (String) evt.get("deviceName"),
                                                    (String) evt.get("x25519PubB64"),
                                                    (String) evt.get("createdAt")
                                            ));
                                        } catch (RuntimeException ignored) {
                                        }
                                    }
                                }
                            }
                        }
                    } else if (resp.statusCode() == 401 || resp.statusCode() == 403) {
                        active.set(false);
                        onError.accept(new ApiException(resp.statusCode(), "unauthorized", "SSE rejected: HTTP " + resp.statusCode()));
                        return;
                    }
                } catch (Exception e) {
                    if (active.get()) {
                        onError.accept(e);
                    }
                }
                if (!active.get()) {
                    return;
                }
                try {
                    Thread.sleep(backoffMs);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    return;
                }
                backoffMs = Math.min(backoffMs * 2, 30_000L);
            }
        });
        return () -> active.set(false);
    }

    @FunctionalInterface
    public interface SseHandle {
        void close();
    }

    private Map<String, Object> getJson(String path, String bearerToken) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (bearerToken != null && !bearerToken.isBlank()) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        HttpResponse<String> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw toApiException("GET", path, resp);
        }
        return resp.body().isBlank() ? Map.of() : MiniJson.parseObject(resp.body());
    }

    private Map<String, Object> sendJson(String method, String path, Map<String, Object> body, String bearerToken)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(MiniJson.stringify(body), StandardCharsets.UTF_8));
        if (bearerToken != null && !bearerToken.isBlank()) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        HttpResponse<String> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw toApiException(method, path, resp);
        }
        return resp.body().isBlank() ? Map.of() : MiniJson.parseObject(resp.body());
    }

    private static ApiException toApiException(String method, String path, HttpResponse<String> resp) {
        String errorCode = "http_" + resp.statusCode();
        String msg = method + " " + path + " failed with HTTP " + resp.statusCode();
        if (resp.body() != null && !resp.body().isBlank()) {
            try {
                Map<String, Object> err = MiniJson.parseObject(resp.body());
                if (err.get("error") instanceof String e) {
                    errorCode = e;
                }
                if (err.get("message") instanceof String m) {
                    msg = m;
                } else {
                    msg = errorCode;
                }
            } catch (RuntimeException ignored) {
                msg = msg + ": " + resp.body();
            }
        }
        return new ApiException(resp.statusCode(), errorCode, msg);
    }

    private static RemoteProfileSummary parseProfileSummary(Map<String, Object> m) {
        return new RemoteProfileSummary(
                (String) m.get("profileId"),
                (String) m.get("profileName"),
                (String) m.get("headSnapshotId"),
                (String) m.get("updatedAt")
        );
    }

    private static SnapshotMeta parseSnapshotMeta(Map<String, Object> m) {
        return new SnapshotMeta(
                (String) m.get("snapshotId"),
                (String) m.get("profileId"),
                (String) m.get("baseSnapshotId"),
                (String) m.getOrDefault("kind", "full"),
                m.get("dataVersion") instanceof Number n ? n.intValue() : 0,
                m.get("byteSize") instanceof Number n ? n.intValue() : 0,
                (String) m.get("sourceDeviceId"),
                (String) m.get("createdAt")
        );
    }
}

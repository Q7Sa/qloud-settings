package net.q7sa.qloudsettings.core.sync;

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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Pure JDK {@link HttpClient} client for the Qloud Settings HTTPS API and SSE event stream.
 * Never opens any connection unless explicitly invoked after user account linking.
 */
public final class QloudApiClient {
    private final HttpClient http;
    private final String baseUrl;

    public QloudApiClient(HttpClient http, String baseUrl) {
        this.http = Objects.requireNonNull(http, "http");
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public static HttpClient createDefaultHttpClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public record AuthTokens(String deviceId, String deviceToken, String refreshToken, String uuid, String username) {
    }

    public record LinkRequestResult(String linkId, String code, String expiresAt) {
    }

    public record ProfilesResponse(boolean notModified, String etag, List<Map<String, Object>> profiles) {
    }

    public String requestChallenge() throws IOException, InterruptedException {
        Map<String, Object> resp = postJson("/v1/auth/challenge", Map.of(), null);
        return (String) resp.get("nonce");
    }

    public AuthTokens verifyChallenge(
            String uuid,
            String username,
            String nonce,
            String deviceName,
            String x25519PubB64
    ) throws IOException, InterruptedException {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("uuid", uuid);
        req.put("username", username);
        req.put("nonce", nonce);
        req.put("deviceName", deviceName);
        req.put("x25519PubB64", x25519PubB64);

        Map<String, Object> resp = postJson("/v1/auth/verify", req, null);
        return new AuthTokens(
                (String) resp.get("deviceId"),
                (String) resp.get("deviceToken"),
                (String) resp.get("refreshToken"),
                (String) resp.get("uuid"),
                (String) resp.get("username")
        );
    }

    public Map<String, Object> getPendingLink(String token, String code) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/link/pending/" + code))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("GET /v1/link/pending failed with HTTP " + resp.statusCode() + ": " + resp.body());
        }
        return MiniJson.parseObject(resp.body());
    }

    public void approveLinkCode(String token, String code, Map<String, Object> wrappedVaultKey)
            throws IOException, InterruptedException {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("code", code);
        req.put("wrappedVaultKey", wrappedVaultKey);
        postJson("/v1/link/approve", req, token);
    }

    public LinkRequestResult requestLink(String deviceName, String x25519PubB64)
            throws IOException, InterruptedException {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("deviceName", deviceName);
        req.put("x25519PubB64", x25519PubB64);
        Map<String, Object> resp = postJson("/v1/link/request", req, null);
        return new LinkRequestResult(
                (String) resp.get("linkId"),
                (String) resp.get("code"),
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
            throw new IOException("GET /v1/profiles failed with HTTP " + resp.statusCode() + ": " + resp.body());
        }
        String etag = resp.headers().firstValue("ETag").orElse(null);
        Map<String, Object> parsed = MiniJson.parseObject(resp.body());
        List<Map<String, Object>> profiles = (List<Map<String, Object>>) parsed.getOrDefault("profiles", List.of());
        return new ProfilesResponse(false, etag, profiles);
    }

    public Map<String, Object> putSnapshot(
            String token,
            String profileId,
            Map<String, Object> payload
    ) throws IOException, InterruptedException {
        return putJson("/v1/profiles/" + profileId + "/snapshots", payload, token);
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
        Map<String, Object> resp = postJson("/v1/shares", req, token);
        return (String) resp.get("url");
    }

    public SseHandle subscribeEvents(
            String token,
            Consumer<String> onEventLine,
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
                                    onEventLine.accept(line.substring("data:".length()).trim());
                                }
                            }
                        }
                    } else if (resp.statusCode() == 401 || resp.statusCode() == 403) {
                        active.set(false);
                        onError.accept(new SecurityException("SSE rejected with HTTP " + resp.statusCode()));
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

    private Map<String, Object> postJson(String path, Map<String, Object> body, String bearerToken)
            throws IOException, InterruptedException {
        return sendJson("POST", path, body, bearerToken);
    }

    private Map<String, Object> putJson(String path, Map<String, Object> body, String bearerToken)
            throws IOException, InterruptedException {
        return sendJson("PUT", path, body, bearerToken);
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
            throw new IOException(method + " " + path + " failed with HTTP " + resp.statusCode() + ": " + resp.body());
        }
        return resp.body().isBlank() ? Map.of() : MiniJson.parseObject(resp.body());
    }
}

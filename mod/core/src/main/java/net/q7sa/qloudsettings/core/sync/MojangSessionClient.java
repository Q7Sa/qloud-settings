package net.q7sa.qloudsettings.core.sync;

import net.q7sa.qloudsettings.core.json.MiniJson;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Calls Mojang's official {@code /session/minecraft/join} endpoint directly from the client.
 * Minecraft access tokens are never sent to Qloud Settings servers.
 */
public final class MojangSessionClient {
    private static final URI JOIN_URI = URI.create("https://sessionserver.mojang.com/session/minecraft/join");
    private final HttpClient http;

    public MojangSessionClient(HttpClient http) {
        this.http = Objects.requireNonNull(http, "http");
    }

    public void joinServer(String accessToken, String uuidWithoutDashes, String serverId)
            throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("accessToken", accessToken);
        body.put("selectedProfile", uuidWithoutDashes.replace("-", ""));
        body.put("serverId", serverId);

        HttpRequest request = HttpRequest.newBuilder(JOIN_URI)
                .timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MiniJson.stringify(body), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 204 && response.statusCode() != 200) {
            throw new IOException("Mojang session join failed with HTTP " + response.statusCode() + ": " + response.body());
        }
    }
}

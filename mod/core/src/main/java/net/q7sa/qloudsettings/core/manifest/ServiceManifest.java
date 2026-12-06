package net.q7sa.qloudsettings.core.manifest;

import net.q7sa.qloudsettings.core.json.MiniJson;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Signed service manifest enabling zero-update server relocation and domain migration.
 */
public record ServiceManifest(
        int schema,
        long serial,
        Instant issued,
        Instant expires,
        List<String> api,
        String web,
        String status,
        String message,
        String minModVersion,
        String donateUrl,
        String registryUrl,
        String registrySha256,
        String nextPrimaryPublicKeyB64
) {
    @SuppressWarnings("unchecked")
    public static ServiceManifest fromJson(String json) {
        Map<String, Object> root = MiniJson.parseObject(json);
        int schema = ((Number) Objects.requireNonNull(root.get("schema"), "schema")).intValue();
        long serial = ((Number) Objects.requireNonNull(root.get("serial"), "serial")).longValue();
        Instant issued = Instant.parse((String) Objects.requireNonNull(root.get("issued"), "issued"));
        Instant expires = Instant.parse((String) Objects.requireNonNull(root.get("expires"), "expires"));

        List<String> api = new ArrayList<>();
        if (root.get("api") instanceof List<?> list) {
            for (Object o : list) {
                api.add(String.valueOf(o));
            }
        }
        if (api.isEmpty()) {
            throw new IllegalArgumentException("Manifest must specify at least one API URL");
        }

        return new ServiceManifest(
                schema,
                serial,
                issued,
                expires,
                List.copyOf(api),
                (String) root.get("web"),
                (String) root.getOrDefault("status", "ok"),
                (String) root.get("message"),
                (String) root.get("minModVersion"),
                (String) root.get("donateUrl"),
                (String) root.get("registryUrl"),
                (String) root.get("registrySha256"),
                (String) root.get("nextPrimaryPublicKey")
        );
    }
}

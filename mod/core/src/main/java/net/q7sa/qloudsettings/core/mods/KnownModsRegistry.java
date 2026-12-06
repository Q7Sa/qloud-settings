package net.q7sa.qloudsettings.core.mods;

import net.q7sa.qloudsettings.core.json.MiniJson;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Registry of curated Golden mods, Dirt exclusions, secret-key denylist patterns, and blocked paths.
 */
public final class KnownModsRegistry {
    public static final String DEFAULT_RESOURCE = "/net/q7sa/qloudsettings/core/registry/known-mods.json";

    private final int schemaVersion;
    private final List<String> secretKeyPatterns;
    private final List<String> blockedPaths;
    private final List<String> blockedExtensions;
    private final Map<String, KnownModEntry> mods;

    private KnownModsRegistry(
            int schemaVersion,
            List<String> secretKeyPatterns,
            List<String> blockedPaths,
            List<String> blockedExtensions,
            Map<String, KnownModEntry> mods
    ) {
        this.schemaVersion = schemaVersion;
        this.secretKeyPatterns = List.copyOf(secretKeyPatterns);
        this.blockedPaths = List.copyOf(blockedPaths);
        this.blockedExtensions = List.copyOf(blockedExtensions);
        this.mods = Map.copyOf(mods);
    }

    public static KnownModsRegistry loadDefault() throws IOException {
        try (InputStream in = KnownModsRegistry.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) {
                throw new IOException("Missing bundled known-mods resource: " + DEFAULT_RESOURCE);
            }
            return fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    public static KnownModsRegistry load(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        return fromJson(Files.readString(path, StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    public static KnownModsRegistry fromJson(String json) {
        Map<String, Object> root = MiniJson.parseObject(json);
        int schemaVersion = ((Number) Objects.requireNonNull(root.get("schemaVersion"), "schemaVersion")).intValue();
        List<String> secretKeyPatterns = toStringList(root.get("secretKeyPatterns"));
        List<String> blockedPaths = toStringList(root.get("blockedPaths"));
        List<String> blockedExtensions = toStringList(root.get("blockedExtensions"));

        Map<String, KnownModEntry> mods = new LinkedHashMap<>();
        if (root.get("mods") instanceof Map<?, ?> rawMods) {
            for (Map.Entry<?, ?> entry : rawMods.entrySet()) {
                String modId = String.valueOf(entry.getKey());
                Map<String, Object> obj = (Map<String, Object>) entry.getValue();
                mods.put(modId, parseModEntry(modId, obj));
            }
        }
        return new KnownModsRegistry(schemaVersion, secretKeyPatterns, blockedPaths, blockedExtensions, mods);
    }

    @SuppressWarnings("unchecked")
    private static KnownModEntry parseModEntry(String modId, Map<String, Object> obj) {
        String name = (String) obj.getOrDefault("name", modId);
        SupportTier tier = SupportTier.fromWire((String) Objects.requireNonNull(obj.get("tier"), "tier"));
        String configPath = (String) obj.get("configPath");
        String format = (String) obj.get("format");
        List<String> stripKeys = toStringList(obj.get("stripKeys"));
        String description = (String) obj.getOrDefault("description", "");
        String reason = (String) obj.getOrDefault("reason", "");

        List<GoldenControl> controls = new ArrayList<>();
        if (obj.get("controls") instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> c = (Map<String, Object>) item;
                controls.add(new GoldenControl(
                        (String) c.getOrDefault("section", "General"),
                        (String) Objects.requireNonNull(c.get("keyPath"), "keyPath"),
                        (String) Objects.requireNonNull(c.get("label"), "label"),
                        (String) c.getOrDefault("description", ""),
                        GoldenControl.ControlType.fromWire((String) Objects.requireNonNull(c.get("type"), "type")),
                        toStringList(c.get("options")),
                        c.get("min") instanceof Number n ? n.doubleValue() : null,
                        c.get("max") instanceof Number n ? n.doubleValue() : null,
                        c.get("step") instanceof Number n ? n.doubleValue() : null,
                        c.get("defaultValue") != null ? String.valueOf(c.get("defaultValue")) : ""
                ));
            }
        }
        return new KnownModEntry(modId, name, tier, configPath, format, stripKeys, description, reason, controls);
    }

    private static List<String> toStringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                out.add(String.valueOf(o));
            }
        }
        return out;
    }

    public int schemaVersion() {
        return schemaVersion;
    }

    public List<String> secretKeyPatterns() {
        return secretKeyPatterns;
    }

    public List<String> blockedPaths() {
        return blockedPaths;
    }

    public List<String> blockedExtensions() {
        return blockedExtensions;
    }

    public Map<String, KnownModEntry> mods() {
        return mods;
    }

    public Optional<KnownModEntry> get(String modId) {
        return Optional.ofNullable(mods.get(modId));
    }
}

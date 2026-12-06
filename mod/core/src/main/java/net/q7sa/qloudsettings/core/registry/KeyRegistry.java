package net.q7sa.qloudsettings.core.registry;

import net.q7sa.qloudsettings.core.json.MiniJson;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Canonical registry of {@code options.txt} keys, default scopes, value constraints, and aliases.
 */
public final class KeyRegistry {
    public static final String DEFAULT_RESOURCE = "/net/q7sa/qloudsettings/core/registry/options-keys.json";
    public static final int MAX_VALUE_LENGTH = 8192;
    public static final int MAX_KEYBIND_LENGTH = 256;

    private final int schemaVersion;
    private final List<PrefixRule> prefixRules;
    private final Map<String, KeyDefinition> keys;
    private final Map<String, String> aliasToCanonical;

    private KeyRegistry(
            int schemaVersion,
            List<PrefixRule> prefixRules,
            Map<String, KeyDefinition> keys,
            Map<String, String> aliasToCanonical
    ) {
        this.schemaVersion = schemaVersion;
        this.prefixRules = List.copyOf(prefixRules);
        this.keys = Map.copyOf(keys);
        this.aliasToCanonical = Map.copyOf(aliasToCanonical);
    }

    public static KeyRegistry loadDefault() throws IOException {
        try (InputStream in = KeyRegistry.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) {
                throw new IOException("Missing bundled registry resource: " + DEFAULT_RESOURCE);
            }
            return load(in);
        }
    }

    public static KeyRegistry load(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        return fromJson(Files.readString(path, StandardCharsets.UTF_8));
    }

    public static KeyRegistry load(InputStream in) throws IOException {
        Objects.requireNonNull(in, "in");
        return fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    public static KeyRegistry fromJson(String json) {
        Map<String, Object> root = MiniJson.parseObject(json);
        int schemaVersion = ((Number) Objects.requireNonNull(root.get("schemaVersion"), "schemaVersion")).intValue();

        List<PrefixRule> prefixRules = new ArrayList<>();
        Object rawRules = root.get("prefixRules");
        if (rawRules instanceof List<?> ruleList) {
            for (Object item : ruleList) {
                Map<String, Object> ruleObj = (Map<String, Object>) item;
                String prefix = (String) Objects.requireNonNull(ruleObj.get("prefix"), "prefix");
                prefixRules.add(new PrefixRule(prefix, parseDefinition(ruleObj)));
            }
        }

        Map<String, KeyDefinition> keys = new LinkedHashMap<>();
        Map<String, String> aliasToCanonical = new LinkedHashMap<>();
        Map<String, Object> rawKeys = (Map<String, Object>) Objects.requireNonNull(root.get("keys"), "keys");
        for (Map.Entry<String, Object> entry : rawKeys.entrySet()) {
            String key = entry.getKey();
            KeyDefinition def = parseDefinition((Map<String, Object>) entry.getValue());
            keys.put(key, def);
            for (String alias : def.aliases()) {
                aliasToCanonical.put(alias, key);
            }
        }

        return new KeyRegistry(schemaVersion, prefixRules, keys, aliasToCanonical);
    }

    @SuppressWarnings("unchecked")
    private static KeyDefinition parseDefinition(Map<String, Object> obj) {
        SettingScope scope = SettingScope.fromWire((String) Objects.requireNonNull(obj.get("scope"), "scope"));
        ValueType type = ValueType.fromWire((String) Objects.requireNonNull(obj.get("type"), "type"));
        ApplyMode applyMode = obj.containsKey("applyMode")
                ? ApplyMode.fromWire((String) obj.get("applyMode"))
                : ApplyMode.LIVE;
        Double min = obj.get("min") instanceof Number n ? n.doubleValue() : null;
        Double max = obj.get("max") instanceof Number n ? n.doubleValue() : null;

        Set<String> allowed = new LinkedHashSet<>();
        if (obj.get("allowedValues") instanceof List<?> list) {
            for (Object v : list) {
                allowed.add(String.valueOf(v));
            }
        }

        List<String> aliases = new ArrayList<>();
        if (obj.get("aliases") instanceof List<?> list) {
            for (Object v : list) {
                aliases.add(String.valueOf(v));
            }
        }

        return new KeyDefinition(scope, type, min, max, allowed, applyMode, aliases);
    }

    public int schemaVersion() {
        return schemaVersion;
    }

    public List<PrefixRule> prefixRules() {
        return prefixRules;
    }

    public Map<String, KeyDefinition> keys() {
        return keys;
    }

    public String canonicalKey(String key) {
        Objects.requireNonNull(key, "key");
        return aliasToCanonical.getOrDefault(key, key);
    }

    public Optional<KeyDefinition> resolveDefinition(String key) {
        if (key == null || key.isEmpty()) {
            return Optional.empty();
        }
        String canonical = canonicalKey(key);
        KeyDefinition exact = keys.get(canonical);
        if (exact != null) {
            return Optional.of(exact);
        }
        for (PrefixRule rule : prefixRules) {
            if (canonical.startsWith(rule.prefix()) && canonical.length() > rule.prefix().length()) {
                return Optional.of(rule.definition());
            }
        }
        return Optional.empty();
    }

    public boolean isKnownKey(String key) {
        return resolveDefinition(key).isPresent();
    }

    public SettingScope effectiveScope(String key, ScopeOverrides overrides) {
        Objects.requireNonNull(overrides, "overrides");
        String canonical = canonicalKey(key);
        Optional<SettingScope> override = overrides.get(canonical);
        if (override.isPresent()) {
            return override.get();
        }
        return resolveDefinition(canonical)
                .map(KeyDefinition::scope)
                .orElse(SettingScope.NEVER_SYNC);
    }

    public ApplyMode applyMode(String key) {
        return resolveDefinition(key)
                .map(KeyDefinition::applyMode)
                .orElse(ApplyMode.NEVER_APPLY);
    }

    public ValidationResult validate(String key, String rawValue) {
        if (key == null || key.isEmpty()) {
            return ValidationResult.error("Key must not be empty");
        }
        if (rawValue == null) {
            return ValidationResult.error("Value must not be null for key " + key);
        }
        if (rawValue.length() > MAX_VALUE_LENGTH) {
            return ValidationResult.error("Value exceeds max length (" + MAX_VALUE_LENGTH + ") for key " + key);
        }
        if (hasControlChars(rawValue)) {
            return ValidationResult.error("Value contains disallowed control characters for key " + key);
        }

        Optional<KeyDefinition> maybeDef = resolveDefinition(key);
        if (maybeDef.isEmpty()) {
            return ValidationResult.error("Unknown key: " + key);
        }

        KeyDefinition def = maybeDef.get();
        return switch (def.type()) {
            case BOOLEAN -> ("true".equals(rawValue) || "false".equals(rawValue))
                    ? ValidationResult.ok()
                    : ValidationResult.error("Expected boolean (true/false) for " + key + ", got: " + rawValue);
            case INTEGER -> validateInteger(key, rawValue, def);
            case DOUBLE -> validateDouble(key, rawValue, def);
            case ENUM -> validateEnum(key, rawValue, def);
            case JSON_ARRAY -> validateJsonArray(key, rawValue);
            case KEYBIND -> (rawValue.isEmpty() || rawValue.length() > MAX_KEYBIND_LENGTH)
                    ? ValidationResult.error("Invalid keybind length for " + key)
                    : ValidationResult.ok();
            case STRING -> ValidationResult.ok();
        };
    }

    public static String stripOuterQuotes(String rawValue) {
        if (rawValue != null && rawValue.length() >= 2 && rawValue.startsWith("\"") && rawValue.endsWith("\"")) {
            return rawValue.substring(1, rawValue.length() - 1);
        }
        return rawValue;
    }

    private static ValidationResult validateEnum(String key, String rawValue, KeyDefinition def) {
        if (def.allowedValues().isEmpty()) {
            return ValidationResult.ok();
        }
        String comparable = stripOuterQuotes(rawValue);
        if (!def.allowedValues().contains(comparable)) {
            return ValidationResult.error("Value '" + rawValue + "' not in allowed values for " + key);
        }
        return ValidationResult.ok();
    }

    private static ValidationResult validateInteger(String key, String rawValue, KeyDefinition def) {
        final long parsed;
        try {
            if (!rawValue.equals(rawValue.trim())) {
                return ValidationResult.error("Whitespace not allowed in integer for " + key);
            }
            parsed = Long.parseLong(rawValue);
        } catch (NumberFormatException e) {
            return ValidationResult.error("Invalid integer for " + key + ": " + rawValue);
        }
        if (def.min() != null && parsed < def.min()) {
            return ValidationResult.error("Integer " + parsed + " below min " + def.min() + " for " + key);
        }
        if (def.max() != null && parsed > def.max()) {
            return ValidationResult.error("Integer " + parsed + " above max " + def.max() + " for " + key);
        }
        return ValidationResult.ok();
    }

    private static ValidationResult validateDouble(String key, String rawValue, KeyDefinition def) {
        final double parsed;
        try {
            if (!rawValue.equals(rawValue.trim())) {
                return ValidationResult.error("Whitespace not allowed in double for " + key);
            }
            parsed = Double.parseDouble(rawValue);
        } catch (NumberFormatException e) {
            return ValidationResult.error("Invalid double for " + key + ": " + rawValue);
        }
        if (Double.isNaN(parsed) || Double.isInfinite(parsed)) {
            return ValidationResult.error("Non-finite double not allowed for " + key);
        }
        if (def.min() != null && parsed < def.min()) {
            return ValidationResult.error("Double " + parsed + " below min " + def.min() + " for " + key);
        }
        if (def.max() != null && parsed > def.max()) {
            return ValidationResult.error("Double " + parsed + " above max " + def.max() + " for " + key);
        }
        return ValidationResult.ok();
    }

    private static ValidationResult validateJsonArray(String key, String rawValue) {
        try {
            Object parsed = MiniJson.parse(rawValue);
            if (!(parsed instanceof List<?>)) {
                return ValidationResult.error("Expected JSON array for " + key);
            }
            return ValidationResult.ok();
        } catch (RuntimeException e) {
            return ValidationResult.error("Invalid JSON array for " + key + ": " + e.getMessage());
        }
    }

    private static boolean hasControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0' || (c < 0x20 && c != '\t')) {
                return true;
            }
        }
        return false;
    }
}

package net.q7sa.qloudsettings.core.mods;

import net.q7sa.qloudsettings.core.json.MiniJson;
import net.q7sa.qloudsettings.core.storage.AtomicFileWriter;
import net.q7sa.qloudsettings.core.storage.PathSafety;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Reads and updates individual settings inside Golden mod config files (JSON, JSON5-lines, or .properties)
 * for the tailored Golden Mod UI.
 */
public final class GoldenConfigAccessor {
    private GoldenConfigAccessor() {
    }

    public static Map<String, String> readValues(Path gameDir, KnownModEntry entry) throws IOException {
        Objects.requireNonNull(gameDir, "gameDir");
        Objects.requireNonNull(entry, "entry");
        Map<String, String> values = new LinkedHashMap<>();
        for (GoldenControl ctrl : entry.controls()) {
            values.put(ctrl.keyPath(), ctrl.defaultValue());
        }
        if (entry.configPath() == null) {
            return values;
        }
        Path file = PathSafety.resolveSafeRelative(gameDir, entry.configPath());
        if (!Files.isRegularFile(file)) {
            return values;
        }
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        String fmt = entry.format() == null ? "json" : entry.format().toLowerCase();

        if ("json".equals(fmt)) {
            try {
                Map<String, Object> root = MiniJson.parseObject(raw);
                for (GoldenControl ctrl : entry.controls()) {
                    Object found = readNested(root, ctrl.keyPath());
                    if (found != null) {
                        values.put(ctrl.keyPath(), String.valueOf(found));
                    }
                }
                return values;
            } catch (RuntimeException ignored) {
                // Fall back to key-value line parsing below.
            }
        }

        for (String line : raw.split("\r?\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) {
                continue;
            }
            int sep = "properties".equals(fmt) ? trimmed.indexOf('=') : trimmed.indexOf(':');
            if (sep <= 0) {
                continue;
            }
            String key = trimmed.substring(0, sep).trim().replace("\"", "");
            String val = trimmed.substring(sep + 1).trim();
            if (val.endsWith(",")) {
                val = val.substring(0, val.length() - 1).trim();
            }
            if (val.startsWith("\"") && val.endsWith("\"") && val.length() >= 2) {
                val = val.substring(1, val.length() - 1);
            }
            if (values.containsKey(key)) {
                values.put(key, val);
            }
        }
        return values;
    }

    @SuppressWarnings("unchecked")
    public static void writeValues(Path gameDir, KnownModEntry entry, Map<String, String> updatedValues) throws IOException {
        Objects.requireNonNull(gameDir, "gameDir");
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(updatedValues, "updatedValues");
        if (entry.configPath() == null) {
            return;
        }

        Path file = PathSafety.resolveSafeRelative(gameDir, entry.configPath());
        String fmt = entry.format() == null ? "json" : entry.format().toLowerCase();

        if ("json".equals(fmt)) {
            Map<String, Object> root = new LinkedHashMap<>();
            if (Files.isRegularFile(file)) {
                try {
                    root = new LinkedHashMap<>(MiniJson.parseObject(Files.readString(file, StandardCharsets.UTF_8)));
                } catch (RuntimeException ignored) {
                    root = new LinkedHashMap<>();
                }
            }
            for (GoldenControl ctrl : entry.controls()) {
                String rawVal = updatedValues.get(ctrl.keyPath());
                if (rawVal != null) {
                    writeNested(root, ctrl.keyPath(), coerceJsonValue(ctrl, rawVal));
                }
            }
            AtomicFileWriter.writeString(file, MiniJson.stringify(root));
            return;
        }

        if ("properties".equals(fmt)) {
            Map<String, String> props = new LinkedHashMap<>();
            if (Files.isRegularFile(file)) {
                for (String line : Files.readString(file, StandardCharsets.UTF_8).split("\r?\n")) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                        continue;
                    }
                    int eq = trimmed.indexOf('=');
                    if (eq > 0) {
                        props.put(trimmed.substring(0, eq).trim(), trimmed.substring(eq + 1).trim());
                    }
                }
            }
            for (GoldenControl ctrl : entry.controls()) {
                String rawVal = updatedValues.get(ctrl.keyPath());
                if (rawVal != null) {
                    props.put(ctrl.keyPath(), rawVal);
                }
            }
            StringBuilder sb = new StringBuilder("# Saved by Qloud Settings\n");
            for (Map.Entry<String, String> e : props.entrySet()) {
                sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
            }
            AtomicFileWriter.writeString(file, sb.toString());
            return;
        }

        // json5 / fallback: serialize clean JSON object with updated keys
        Map<String, Object> root = new LinkedHashMap<>();
        for (GoldenControl ctrl : entry.controls()) {
            String rawVal = updatedValues.get(ctrl.keyPath());
            if (rawVal != null) {
                root.put(ctrl.keyPath(), coerceJsonValue(ctrl, rawVal));
            }
        }
        AtomicFileWriter.writeString(file, MiniJson.stringify(root));
    }

    private static Object coerceJsonValue(GoldenControl ctrl, String rawVal) {
        return switch (ctrl.type()) {
            case TOGGLE -> Boolean.parseBoolean(rawVal);
            case SLIDER, NUMBER -> {
                if (ctrl.step() != null && ctrl.step() < 1.0) {
                    yield Double.parseDouble(rawVal);
                }
                if (rawVal.contains(".")) {
                    double d = Double.parseDouble(rawVal);
                    if (Math.floor(d) == d) {
                        yield (long) d;
                    }
                    yield d;
                }
                yield Long.parseLong(rawVal);
            }
            case ENUM -> rawVal;
        };
    }

    private static Object readNested(Map<String, Object> root, String keyPath) {
        String[] parts = keyPath.split("\\.");
        Object cur = root;
        for (String part : parts) {
            if (!(cur instanceof Map<?, ?> map)) {
                return null;
            }
            cur = map.get(part);
        }
        return cur;
    }

    @SuppressWarnings("unchecked")
    private static void writeNested(Map<String, Object> root, String keyPath, Object value) {
        String[] parts = keyPath.split("\\.");
        Map<String, Object> cur = root;
        for (int i = 0; i < parts.length - 1; i++) {
            Object next = cur.get(parts[i]);
            if (next instanceof Map<?, ?> existing) {
                Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) existing);
                cur.put(parts[i], copy);
                cur = copy;
            } else {
                Map<String, Object> child = new LinkedHashMap<>();
                cur.put(parts[i], child);
                cur = child;
            }
        }
        cur.put(parts[parts.length - 1], value);
    }
}

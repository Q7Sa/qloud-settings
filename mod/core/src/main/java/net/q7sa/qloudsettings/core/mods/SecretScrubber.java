package net.q7sa.qloudsettings.core.mods;

import net.q7sa.qloudsettings.core.json.MiniJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Client-side secret denylist scrubber that strips API keys, tokens, passwords, and webhooks
 * from mod config files before compression or encryption.
 */
public final class SecretScrubber {
    public static final String REDACTED = "[REDACTED_BY_QLOUD]";
    private static final Pattern LINE_KV_PATTERN = Pattern.compile("^(\\s*[\"']?([A-Za-z0-9_.-]+)[\"']?\\s*[:=]\\s*)(.*)$");

    private SecretScrubber() {
    }

    public record ScrubResult(String sanitizedContent, List<String> strippedKeys) {
    }

    public static ScrubResult scrub(
            String fileName,
            String content,
            KnownModsRegistry registry,
            List<String> extraStripKeys
    ) {
        Objects.requireNonNull(fileName, "fileName");
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(registry, "registry");

        List<String> patterns = new ArrayList<>();
        for (String p : registry.secretKeyPatterns()) {
            patterns.add(p.toLowerCase(Locale.ROOT));
        }
        List<String> exactKeys = new ArrayList<>();
        if (extraStripKeys != null) {
            for (String k : extraStripKeys) {
                exactKeys.add(k.toLowerCase(Locale.ROOT));
            }
        }

        String lowerName = fileName.toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".json")) {
            try {
                Object parsed = MiniJson.parse(content);
                List<String> stripped = new ArrayList<>();
                Object cleaned = scrubJsonNode(parsed, "", patterns, exactKeys, stripped);
                return new ScrubResult(MiniJson.stringify(cleaned), List.copyOf(stripped));
            } catch (RuntimeException ignored) {
                // Fall back to line-based scrubbing if JSON is non-standard.
            }
        }
        return scrubLineBased(content, patterns, exactKeys);
    }

    @SuppressWarnings("unchecked")
    private static Object scrubJsonNode(
            Object node,
            String path,
            List<String> patterns,
            List<String> exactKeys,
            List<String> stripped
    ) {
        if (node instanceof Map<?, ?> rawMap) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                String key = String.valueOf(entry.getKey());
                String nextPath = path.isEmpty() ? key : path + "." + key;
                if (isSecretKey(key, nextPath, patterns, exactKeys)) {
                    stripped.add(nextPath);
                    out.put(key, REDACTED);
                } else {
                    out.put(key, scrubJsonNode(entry.getValue(), nextPath, patterns, exactKeys, stripped));
                }
            }
            return out;
        }
        if (node instanceof List<?> rawList) {
            List<Object> out = new ArrayList<>(rawList.size());
            for (Object item : rawList) {
                out.add(scrubJsonNode(item, path, patterns, exactKeys, stripped));
            }
            return out;
        }
        return node;
    }

    private static ScrubResult scrubLineBased(String content, List<String> patterns, List<String> exactKeys) {
        String eol = content.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = content.split("\r?\n", -1);
        List<String> stripped = new ArrayList<>();
        StringBuilder out = new StringBuilder(content.length());

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (!trimmed.startsWith("#") && !trimmed.startsWith("//") && !trimmed.startsWith(";")) {
                Matcher m = LINE_KV_PATTERN.matcher(line);
                if (m.matches()) {
                    String key = m.group(2);
                    if (isSecretKey(key, key, patterns, exactKeys)) {
                        stripped.add(key);
                        String prefix = m.group(1);
                        String rhs = m.group(3);
                        boolean quoted = rhs.startsWith("\"") && rhs.contains("\"");
                        String comma = rhs.trim().endsWith(",") ? "," : "";
                        line = prefix + (quoted ? "\"" + REDACTED + "\"" + comma : REDACTED);
                    }
                }
            }
            if (i > 0) {
                out.append(eol);
            }
            out.append(line);
        }
        return new ScrubResult(out.toString(), List.copyOf(stripped));
    }

    private static boolean isSecretKey(
            String key,
            String fullPath,
            List<String> patterns,
            List<String> exactKeys
    ) {
        String lowerKey = key.toLowerCase(Locale.ROOT);
        String lowerPath = fullPath.toLowerCase(Locale.ROOT);
        if (exactKeys.contains(lowerKey) || exactKeys.contains(lowerPath)) {
            return true;
        }
        for (String pattern : patterns) {
            if (lowerKey.contains(pattern)) {
                return true;
            }
        }
        return false;
    }
}

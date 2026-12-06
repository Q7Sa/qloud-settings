package net.q7sa.qloudsettings.core.options;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Immutable, lossless representation of a Minecraft {@code options.txt} document.
 */
public final class OptionsDocument {
    private final List<OptionsLine> lines;
    private final String lineEnding;
    private final boolean trailingNewline;
    private final Map<String, String> valuesByKey;

    public OptionsDocument(List<OptionsLine> lines, String lineEnding, boolean trailingNewline) {
        this.lines = List.copyOf(lines);
        this.lineEnding = Objects.requireNonNull(lineEnding, "lineEnding");
        this.trailingNewline = trailingNewline;
        Map<String, String> map = new LinkedHashMap<>();
        for (OptionsLine line : this.lines) {
            if (line instanceof OptionsLine.KeyValueLine kv) {
                map.put(kv.key(), kv.value());
            }
        }
        this.valuesByKey = Collections.unmodifiableMap(map);
    }

    public static OptionsDocument empty() {
        return new OptionsDocument(List.of(), "\n", true);
    }

    public List<OptionsLine> lines() {
        return lines;
    }

    public String lineEnding() {
        return lineEnding;
    }

    public boolean hasTrailingNewline() {
        return trailingNewline;
    }

    public Map<String, String> toMap() {
        return valuesByKey;
    }

    public Optional<String> get(String key) {
        return Optional.ofNullable(valuesByKey.get(key));
    }

    public boolean containsKey(String key) {
        return valuesByKey.containsKey(key);
    }

    public OptionalInt dataVersion() {
        String raw = valuesByKey.get("version");
        if (raw == null) {
            return OptionalInt.empty();
        }
        try {
            return OptionalInt.of(Integer.parseInt(raw));
        } catch (NumberFormatException ignored) {
            return OptionalInt.empty();
        }
    }

    public OptionsDocument withSetting(String key, String value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        int lastMatchIndex = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i) instanceof OptionsLine.KeyValueLine kv && kv.key().equals(key)) {
                lastMatchIndex = i;
            }
        }
        List<OptionsLine> updated = new ArrayList<>(lines);
        OptionsLine.KeyValueLine replacement = new OptionsLine.KeyValueLine(key, value);
        if (lastMatchIndex >= 0) {
            updated.set(lastMatchIndex, replacement);
        } else {
            updated.add(replacement);
        }
        return new OptionsDocument(updated, lineEnding, trailingNewline);
    }

    public OptionsDocument withoutSetting(String key) {
        Objects.requireNonNull(key, "key");
        if (!valuesByKey.containsKey(key)) {
            return this;
        }
        List<OptionsLine> updated = new ArrayList<>(lines.size());
        for (OptionsLine line : lines) {
            if (line instanceof OptionsLine.KeyValueLine kv && kv.key().equals(key)) {
                continue;
            }
            updated.add(line);
        }
        return new OptionsDocument(updated, lineEnding, trailingNewline);
    }
}

package net.q7sa.qloudsettings.core.options;

/**
 * A single line in a Minecraft {@code options.txt} file, preserved verbatim until modified.
 */
public sealed interface OptionsLine permits OptionsLine.KeyValueLine, OptionsLine.RawLine {
    String rawLine();

    record KeyValueLine(String rawLine, String key, String value) implements OptionsLine {
        public KeyValueLine(String key, String value) {
            this(key + ":" + value, key, value);
        }
    }

    record RawLine(String rawLine) implements OptionsLine {
    }
}

package net.q7sa.qloudsettings.core.options;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Lossless parser for Minecraft {@code options.txt} files.
 * Splits {@code key:value} on the first colon only so colons inside values are preserved.
 */
public final class OptionsParser {
    private OptionsParser() {
    }

    public static OptionsDocument parse(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        return parse(Files.readAllBytes(path));
    }

    public static OptionsDocument parse(byte[] utf8Bytes) {
        Objects.requireNonNull(utf8Bytes, "utf8Bytes");
        return parse(new String(utf8Bytes, StandardCharsets.UTF_8));
    }

    public static OptionsDocument parse(String content) {
        Objects.requireNonNull(content, "content");
        if (content.isEmpty()) {
            return new OptionsDocument(List.of(), "\n", false);
        }

        String lineEnding = detectLineEnding(content);
        boolean trailingNewline = content.endsWith("\n");

        List<OptionsLine> lines = new ArrayList<>();
        int len = content.length();
        int lineStart = 0;
        for (int i = 0; i < len; i++) {
            char c = content.charAt(i);
            if (c == '\n') {
                int lineEnd = (i > lineStart && content.charAt(i - 1) == '\r') ? i - 1 : i;
                lines.add(parseLine(content.substring(lineStart, lineEnd)));
                lineStart = i + 1;
            }
        }
        if (lineStart < len) {
            lines.add(parseLine(content.substring(lineStart)));
        }

        return new OptionsDocument(lines, lineEnding, trailingNewline);
    }

    private static String detectLineEnding(String content) {
        int lfIndex = content.indexOf('\n');
        if (lfIndex > 0 && content.charAt(lfIndex - 1) == '\r') {
            return "\r\n";
        }
        return "\n";
    }

    private static OptionsLine parseLine(String rawLine) {
        if (rawLine.isEmpty()) {
            return new OptionsLine.RawLine(rawLine);
        }
        int colon = rawLine.indexOf(':');
        if (colon <= 0) {
            return new OptionsLine.RawLine(rawLine);
        }
        String key = rawLine.substring(0, colon);
        if (key.startsWith("#")) {
            return new OptionsLine.RawLine(rawLine);
        }
        String value = rawLine.substring(colon + 1);
        return new OptionsLine.KeyValueLine(rawLine, key, value);
    }
}

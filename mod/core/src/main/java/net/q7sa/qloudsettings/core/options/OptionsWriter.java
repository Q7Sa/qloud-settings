package net.q7sa.qloudsettings.core.options;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/**
 * Lossless serializer for {@link OptionsDocument}.
 */
public final class OptionsWriter {
    private OptionsWriter() {
    }

    public static String writeToString(OptionsDocument document) {
        Objects.requireNonNull(document, "document");
        List<OptionsLine> lines = document.lines();
        if (lines.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        String eol = document.lineEnding();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                sb.append(eol);
            }
            sb.append(lines.get(i).rawLine());
        }
        if (document.hasTrailingNewline()) {
            sb.append(eol);
        }
        return sb.toString();
    }

    public static byte[] writeToBytes(OptionsDocument document) {
        return writeToString(document).getBytes(StandardCharsets.UTF_8);
    }
}

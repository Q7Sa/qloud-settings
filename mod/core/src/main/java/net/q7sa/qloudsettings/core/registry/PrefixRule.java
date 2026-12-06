package net.q7sa.qloudsettings.core.registry;

import java.util.Objects;

/**
 * Prefix-matched rule for dynamic {@code options.txt} keys such as {@code key_*},
 * {@code soundCategory_*}, and {@code modelPart_*}.
 */
public record PrefixRule(String prefix, KeyDefinition definition) {
    public PrefixRule {
        Objects.requireNonNull(prefix, "prefix");
        Objects.requireNonNull(definition, "definition");
        if (prefix.isEmpty()) {
            throw new IllegalArgumentException("Prefix must not be empty");
        }
    }
}

package net.q7sa.qloudsettings.core.registry;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Metadata and validation constraints for a single {@code options.txt} key or prefix rule.
 */
public record KeyDefinition(
        SettingScope scope,
        ValueType type,
        Double min,
        Double max,
        Set<String> allowedValues,
        ApplyMode applyMode,
        List<String> aliases
) {
    public KeyDefinition {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(applyMode, "applyMode");
        allowedValues = allowedValues == null ? Set.of() : Set.copyOf(allowedValues);
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
    }
}

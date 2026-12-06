package net.q7sa.qloudsettings.core.registry;

import net.q7sa.qloudsettings.core.options.OptionsDocument;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;

/**
 * Compares {@code options.txt} documents against {@link KeyRegistry} and across Minecraft versions
 * to help auto-update CI detect added, removed, or out-of-range keys.
 */
public final class RegistryDiffer {
    private RegistryDiffer() {
    }

    public record ValidationIssue(String key, String value, String reason) {
    }

    public record RegistryReport(
            String label,
            OptionalInt dataVersion,
            int totalKeys,
            List<String> unknownKeys,
            List<ValidationIssue> validationErrors
    ) {
        public boolean isClean() {
            return unknownKeys.isEmpty() && validationErrors.isEmpty();
        }
    }

    public record VersionComparison(
            String oldLabel,
            String newLabel,
            List<String> addedKeys,
            List<String> removedKeys
    ) {
    }

    public static RegistryReport inspect(String label, OptionsDocument document, KeyRegistry registry) {
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(registry, "registry");

        List<String> unknownKeys = new ArrayList<>();
        List<ValidationIssue> errors = new ArrayList<>();

        for (Map.Entry<String, String> entry : document.toMap().entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (!registry.isKnownKey(key)) {
                unknownKeys.add(key);
                continue;
            }
            ValidationResult result = registry.validate(key, value);
            if (!result.valid()) {
                errors.add(new ValidationIssue(key, value, result.reason()));
            }
        }

        return new RegistryReport(
                label,
                document.dataVersion(),
                document.toMap().size(),
                List.copyOf(unknownKeys),
                List.copyOf(errors)
        );
    }

    public static VersionComparison compareVersions(
            String oldLabel,
            OptionsDocument oldDoc,
            String newLabel,
            OptionsDocument newDoc
    ) {
        Set<String> oldKeys = new TreeSet<>(oldDoc.toMap().keySet());
        Set<String> newKeys = new TreeSet<>(newDoc.toMap().keySet());

        List<String> added = new ArrayList<>();
        for (String key : newKeys) {
            if (!oldKeys.contains(key)) {
                added.add(key);
            }
        }

        List<String> removed = new ArrayList<>();
        for (String key : oldKeys) {
            if (!newKeys.contains(key)) {
                removed.add(key);
            }
        }

        return new VersionComparison(oldLabel, newLabel, List.copyOf(added), List.copyOf(removed));
    }
}

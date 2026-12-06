package net.q7sa.qloudsettings.core.diff;

import net.q7sa.qloudsettings.core.options.OptionsDocument;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Result of a scoped per-key 3-way merge.
 */
public record MergeResult(
        OptionsDocument mergedDocument,
        List<SettingChange> appliedChanges,
        List<MergeConflict> conflicts,
        Map<String, String> rejectedRemoteKeys
) {
    public MergeResult {
        Objects.requireNonNull(mergedDocument, "mergedDocument");
        appliedChanges = List.copyOf(appliedChanges);
        conflicts = List.copyOf(conflicts);
        rejectedRemoteKeys = Map.copyOf(rejectedRemoteKeys);
    }

    public boolean hasConflicts() {
        return !conflicts.isEmpty();
    }
}

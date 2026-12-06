package net.q7sa.qloudsettings.core.mods;

import java.util.List;
import java.util.Objects;

/**
 * Curated mod entry from {@code known-mods.json}.
 */
public record KnownModEntry(
        String modId,
        String name,
        SupportTier tier,
        String configPath,
        String format,
        List<String> stripKeys,
        String description,
        String reason,
        List<GoldenControl> controls
) {
    public KnownModEntry {
        Objects.requireNonNull(modId, "modId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(tier, "tier");
        stripKeys = stripKeys == null ? List.of() : List.copyOf(stripKeys);
        description = description == null ? "" : description;
        reason = reason == null ? "" : reason;
        controls = controls == null ? List.of() : List.copyOf(controls);
    }
}

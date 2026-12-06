package net.q7sa.qloudsettings.core.mods;

import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.storage.PathSafety;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Classifies installed mods into Golden, Silver, or Dirt compatibility tiers
 * and discovers safe text config files and keybinds.
 */
public final class ModCompatibilityScanner {
    public record InstalledModInfo(String modId, String name, String version) {
        public InstalledModInfo {
            Objects.requireNonNull(modId, "modId");
            name = name == null || name.isBlank() ? modId : name;
            version = version == null ? "0.0.0" : version;
        }
    }

    public record DetectedMod(
            String modId,
            String name,
            String version,
            SupportTier tier,
            String description,
            String reason,
            List<String> configFiles,
            List<String> keybinds,
            List<GoldenControl> goldenControls,
            List<String> stripKeys
    ) {
    }

    private ModCompatibilityScanner() {
    }

    public static List<DetectedMod> scan(
            Path gameDir,
            List<InstalledModInfo> installedMods,
            OptionsDocument optionsDoc,
            KnownModsRegistry registry
    ) throws IOException {
        Objects.requireNonNull(gameDir, "gameDir");
        Objects.requireNonNull(installedMods, "installedMods");
        Objects.requireNonNull(optionsDoc, "optionsDoc");
        Objects.requireNonNull(registry, "registry");

        Path configDir = gameDir.resolve("config");
        List<String> allSafeConfigs = listSafeConfigFiles(gameDir, configDir, registry);
        List<DetectedMod> results = new ArrayList<>();

        for (InstalledModInfo mod : installedMods) {
            if ("minecraft".equals(mod.modId()) || "java".equals(mod.modId()) || "fabricloader".equals(mod.modId())
                    || mod.modId().startsWith("fabric-") || "fabric-api".equals(mod.modId())
                    || "qloudsettings".equals(mod.modId())) {
                continue;
            }

            List<String> keybinds = findKeybinds(mod.modId(), optionsDoc);
            Optional<KnownModEntry> curated = registry.get(mod.modId());

            if (curated.isPresent()) {
                KnownModEntry entry = curated.get();
                if (entry.tier() == SupportTier.DIRT) {
                    results.add(new DetectedMod(
                            mod.modId(),
                            entry.name(),
                            mod.version(),
                            SupportTier.DIRT,
                            entry.description(),
                            entry.reason(),
                            List.of(),
                            keybinds,
                            List.of(),
                            List.of()
                    ));
                    continue;
                }
                if (entry.tier() == SupportTier.GOLDEN) {
                    Set<String> configs = new LinkedHashSet<>();
                    if (entry.configPath() != null) {
                        Path resolved = PathSafety.resolveSafeRelative(
                                gameDir, entry.configPath(), registry.blockedPaths(), registry.blockedExtensions()
                        );
                        if (Files.isRegularFile(resolved) || !entry.controls().isEmpty()) {
                            configs.add(entry.configPath());
                        }
                    }
                    configs.addAll(matchConfigsForMod(mod.modId(), allSafeConfigs));
                    results.add(new DetectedMod(
                            mod.modId(),
                            entry.name(),
                            mod.version(),
                            SupportTier.GOLDEN,
                            entry.description(),
                            "Owner-curated deep integration with tailored controls",
                            List.copyOf(configs),
                            keybinds,
                            entry.controls(),
                            entry.stripKeys()
                    ));
                    continue;
                }
            }

            List<String> matchedConfigs = matchConfigsForMod(mod.modId(), allSafeConfigs);
            if (!matchedConfigs.isEmpty() || !keybinds.isEmpty()) {
                results.add(new DetectedMod(
                        mod.modId(),
                        mod.name(),
                        mod.version(),
                        SupportTier.SILVER,
                        "Standard automatic support via options.txt keybinds and safe text configs.",
                        matchedConfigs.isEmpty() ? "Keybinds detected in options.txt" : "Text configs detected in config/",
                        matchedConfigs,
                        keybinds,
                        List.of(),
                        List.of()
                ));
            } else {
                results.add(new DetectedMod(
                        mod.modId(),
                        mod.name(),
                        mod.version(),
                        SupportTier.DIRT,
                        "No standard text config or options.txt keybinds detected.",
                        "Uses irregular or library-only configuration; cannot be safely auto-synced.",
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of()
                ));
            }
        }

        results.sort(Comparator
                .comparing((DetectedMod m) -> m.tier().ordinal())
                .thenComparing(m -> m.name().toLowerCase(Locale.ROOT)));
        return List.copyOf(results);
    }

    public static Optional<String> checkVersionWarning(
            String modId,
            String savedVersion,
            String currentVersion
    ) {
        if (savedVersion == null || savedVersion.isBlank() || savedVersion.equals(currentVersion)) {
            return Optional.empty();
        }
        return Optional.of("Config for '" + modId + "' was saved on version " + savedVersion
                + " (installed: " + currentVersion + ").");
    }

    private static List<String> listSafeConfigFiles(Path gameDir, Path configDir, KnownModsRegistry registry) throws IOException {
        if (!Files.isDirectory(configDir) || Files.isSymbolicLink(configDir)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        try (var stream = Files.walk(configDir, 2)) {
            for (Path p : stream.filter(Files::isRegularFile).toList()) {
                if (Files.isSymbolicLink(p)) {
                    continue;
                }
                String rel = gameDir.toAbsolutePath().normalize().relativize(p.toAbsolutePath().normalize())
                        .toString().replace('\\', '/');
                if ("config/qloudsettings".equals(rel) || rel.startsWith("config/qloudsettings/")) {
                    continue;
                }
                if (!PathSafety.isAllowedModConfigPath(rel)) {
                    continue;
                }
                try {
                    PathSafety.resolveSafeRelative(gameDir, rel, registry.blockedPaths(), registry.blockedExtensions());
                    if (Files.size(p) <= PathSafety.MAX_SYNCED_FILE_BYTES) {
                        out.add(rel);
                    }
                } catch (RuntimeException ignored) {
                    // Unsafe path skipped silently
                }
            }
        }
        out.sort(String::compareTo);
        return out;
    }

    private static List<String> matchConfigsForMod(String modId, List<String> allSafeConfigs) {
        String lower = modId.toLowerCase(Locale.ROOT);
        String normalized = lower.replace('_', '-');
        List<String> matches = new ArrayList<>();
        for (String rel : allSafeConfigs) {
            String afterConfig = rel.substring("config/".length()).toLowerCase(Locale.ROOT);
            if (afterConfig.startsWith(lower + ".")
                    || afterConfig.startsWith(lower + "-")
                    || afterConfig.startsWith(lower + "/")
                    || afterConfig.startsWith(normalized + ".")
                    || afterConfig.startsWith(normalized + "-")
                    || afterConfig.startsWith(normalized + "/")) {
                matches.add(rel);
            }
        }
        return matches;
    }

    private static List<String> findKeybinds(String modId, OptionsDocument doc) {
        String lower = modId.toLowerCase(Locale.ROOT);
        List<String> keys = new ArrayList<>();
        for (String key : doc.toMap().keySet()) {
            if (!key.startsWith("key_")) {
                continue;
            }
            String lowerKey = key.toLowerCase(Locale.ROOT);
            if (lowerKey.contains("." + lower + ".") || lowerKey.contains("_" + lower + "_") || lowerKey.startsWith("key_key." + lower)) {
                keys.add(key);
            }
        }
        return keys;
    }
}

package net.q7sa.qloudsettings.core.registry;

import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.options.OptionsParser;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * CLI entrypoint for validating {@code options.txt} files against {@link KeyRegistry}
 * and printing cross-version key diffs.
 */
public final class RegistryDiffCli {
    private RegistryDiffCli() {
    }

    public static void main(String[] args) throws IOException {
        Path registryPath = null;
        List<Path> checkFiles = new ArrayList<>();
        Path compareOld = null;
        Path compareNew = null;
        boolean strictUnknown = false;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--registry" -> {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException("--registry requires a file path");
                    }
                    registryPath = Path.of(args[++i]);
                }
                case "--check" -> {
                    while (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                        checkFiles.add(Path.of(args[++i]));
                    }
                }
                case "--compare" -> {
                    if (i + 2 >= args.length) {
                        throw new IllegalArgumentException("--compare requires <old> <new>");
                    }
                    compareOld = Path.of(args[++i]);
                    compareNew = Path.of(args[++i]);
                }
                case "--strict-unknown" -> strictUnknown = true;
                default -> throw new IllegalArgumentException("Unknown argument: " + args[i]);
            }
        }

        KeyRegistry registry = registryPath != null
                ? KeyRegistry.load(registryPath)
                : KeyRegistry.loadDefault();

        boolean failed = false;
        for (Path file : checkFiles) {
            OptionsDocument doc = OptionsParser.parse(file);
            RegistryDiffer.RegistryReport report = RegistryDiffer.inspect(file.getFileName().toString(), doc, registry);
            System.out.printf("Checked %-16s | keys=%d | dataVersion=%s | unknown=%d | errors=%d%n",
                    report.label(),
                    report.totalKeys(),
                    report.dataVersion().isPresent() ? report.dataVersion().getAsInt() : "n/a",
                    report.unknownKeys().size(),
                    report.validationErrors().size());
            if (!report.unknownKeys().isEmpty()) {
                System.out.println("  Unknown keys: " + report.unknownKeys());
                if (strictUnknown) {
                    failed = true;
                }
            }
            for (RegistryDiffer.ValidationIssue issue : report.validationErrors()) {
                System.err.println("  ERROR [" + issue.key() + "=" + issue.value() + "]: " + issue.reason());
                failed = true;
            }
        }

        if (compareOld != null && compareNew != null) {
            OptionsDocument oldDoc = OptionsParser.parse(compareOld);
            OptionsDocument newDoc = OptionsParser.parse(compareNew);
            RegistryDiffer.VersionComparison cmp = RegistryDiffer.compareVersions(
                    compareOld.getFileName().toString(),
                    oldDoc,
                    compareNew.getFileName().toString(),
                    newDoc
            );
            System.out.printf("Version diff %s -> %s: +%d added, -%d removed%n",
                    cmp.oldLabel(), cmp.newLabel(), cmp.addedKeys().size(), cmp.removedKeys().size());
            System.out.println("  Added:   " + cmp.addedKeys());
            System.out.println("  Removed: " + cmp.removedKeys());
        }

        if (failed) {
            System.exit(1);
        }
    }
}

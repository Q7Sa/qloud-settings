package net.q7sa.qloudsettings.core.registry;

import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.options.OptionsParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RegistryDifferTest {
    private static Path fixturesDir() {
        String prop = System.getProperty("qloud.fixtures.dir");
        return prop != null ? Path.of(prop) : Path.of("../../fixtures");
    }

    @Test
    void detectsVersionKeyAdditionsAndRemovalsAndEdgeCaseUnknownKeys() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();
        Path optionsDir = fixturesDir().resolve("options");

        OptionsDocument v1192 = OptionsParser.parse(optionsDir.resolve("1.19.2.txt"));
        OptionsDocument v263 = OptionsParser.parse(optionsDir.resolve("26.3.txt"));

        RegistryDiffer.VersionComparison cmp = RegistryDiffer.compareVersions("1.19.2", v1192, "26.3", v263);
        assertTrue(cmp.addedKeys().contains("cutoutLeaves"));
        assertTrue(cmp.addedKeys().contains("musicFrequency"));
        assertTrue(cmp.removedKeys().contains("chatPreview"));

        OptionsDocument edgeCases = OptionsParser.parse(optionsDir.resolve("edge-cases.txt"));
        RegistryDiffer.RegistryReport report = RegistryDiffer.inspect("edge-cases.txt", edgeCases, registry);
        assertTrue(report.unknownKeys().contains("moddedUnknownKey"));
        assertTrue(report.unknownKeys().contains("emptyValueKey"));
        assertTrue(report.validationErrors().isEmpty());
    }
}

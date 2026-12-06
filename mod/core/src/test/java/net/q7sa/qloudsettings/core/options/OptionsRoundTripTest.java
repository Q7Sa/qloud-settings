package net.q7sa.qloudsettings.core.options;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OptionsRoundTripTest {
    private static Path fixturesDir() {
        String prop = System.getProperty("qloud.fixtures.dir");
        return prop != null ? Path.of(prop) : Path.of("../../fixtures");
    }

    @Test
    void roundTripsAllOptionFixturesByteForByte() throws IOException {
        Path optionsDir = fixturesDir().resolve("options");
        List<Path> files;
        try (var stream = Files.list(optionsDir)) {
            files = stream.filter(Files::isRegularFile).sorted().toList();
        }
        assertFalse(files.isEmpty(), "Expected options fixtures in " + optionsDir);

        for (Path file : files) {
            byte[] originalBytes = Files.readAllBytes(file);
            OptionsDocument doc = OptionsParser.parse(originalBytes);
            byte[] writtenBytes = OptionsWriter.writeToBytes(doc);
            assertArrayEquals(
                    originalBytes,
                    writtenBytes,
                    "Byte-for-byte round-trip mismatch for " + file.getFileName()
            );
        }
    }

    @Test
    void preservesCrlfAndTrailingNewlineAbsence() {
        String noTrailing = "version:3465\r\nfov:0.0\r\nlastServer:mc.q7sa.net:25565";
        OptionsDocument doc = OptionsParser.parse(noTrailing);
        assertEquals("\r\n", doc.lineEnding());
        assertFalse(doc.hasTrailingNewline());
        assertEquals("mc.q7sa.net:25565", doc.get("lastServer").orElseThrow());
        assertEquals(noTrailing, OptionsWriter.writeToString(doc));
    }

    @Test
    void preservesColonsRawLinesAndUpdatesInPlace() {
        String input = "# comment\nlastServer:2001:db8::1:25565\nfov:0.0\n\n";
        OptionsDocument doc = OptionsParser.parse(input);
        assertEquals("2001:db8::1:25565", doc.get("lastServer").orElseThrow());

        OptionsDocument updated = doc
                .withSetting("fov", "0.5")
                .withSetting("toggleSprint", "true")
                .withoutSetting("lastServer");

        assertEquals("# comment\nfov:0.5\n\ntoggleSprint:true\n", OptionsWriter.writeToString(updated));
    }
}

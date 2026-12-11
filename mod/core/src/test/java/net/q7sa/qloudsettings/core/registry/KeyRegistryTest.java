package net.q7sa.qloudsettings.core.registry;

import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.options.OptionsParser;
import net.q7sa.qloudsettings.core.options.OptionsWriter;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class KeyRegistryTest {
    private static Path fixturesDir() {
        String prop = System.getProperty("qloud.fixtures.dir");
        return prop != null ? Path.of(prop) : Path.of("../../fixtures");
    }

    @Test
    void loadsBundledRegistryAndValidatesAllVersionFixturesCleanly() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();
        assertEquals(1, registry.schemaVersion());
        assertFalse(registry.keys().isEmpty());

        List<String> versionFixtures = List.of(
                "1.19.2.txt", "1.20.1.txt", "1.21.1.txt", "1.21.11.txt", "26.1.2.txt", "26.2.txt", "26.3.txt"
        );
        for (String name : versionFixtures) {
            Path file = fixturesDir().resolve("options").resolve(name);
            OptionsDocument doc = OptionsParser.parse(file);
            RegistryDiffer.RegistryReport report = RegistryDiffer.inspect(name, doc, registry);
            assertTrue(report.unknownKeys().isEmpty(), name + " had unknown keys: " + report.unknownKeys());
            assertTrue(report.validationErrors().isEmpty(), name + " had errors: " + report.validationErrors());
        }
    }

    @Test
    void resolvesPrefixRulesAndScopeOverrides() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();

        assertEquals(SettingScope.GLOBAL, registry.effectiveScope("key_key.example.custom", ScopeOverrides.empty()));
        assertEquals(SettingScope.GLOBAL, registry.effectiveScope("soundCategory_weather", ScopeOverrides.empty()));
        assertEquals(SettingScope.GLOBAL, registry.effectiveScope("modelPart_cape", ScopeOverrides.empty()));
        assertEquals(SettingScope.NEVER_SYNC, registry.effectiveScope("moddedUnknownKey", ScopeOverrides.empty()));

        assertEquals(SettingScope.PER_DEVICE, registry.effectiveScope("guiScale", ScopeOverrides.empty()));

        ScopeOverrides optInGuiScale = ScopeOverrides.of(Map.of(
                "guiScale", SettingScope.GLOBAL,
                "fov", SettingScope.PER_DEVICE
        ));
        assertEquals(SettingScope.GLOBAL, registry.effectiveScope("guiScale", optInGuiScale));
        assertEquals(SettingScope.PER_DEVICE, registry.effectiveScope("fov", optInGuiScale));
    }

    @Test
    void rejectsMaliciousOrOutOfRangeValues() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();

        assertFalse(registry.validate("renderDistance", "9999").valid());
        assertFalse(registry.validate("renderDistance", "1").valid());
        assertFalse(registry.validate("renderDistance", "12 ").valid());
        assertFalse(registry.validate("fov", "500").valid());
        assertFalse(registry.validate("fov", "NaN").valid());
        assertFalse(registry.validate("fov", "Infinity").valid());
        assertFalse(registry.validate("autoJump", "yes").valid());
        assertFalse(registry.validate("mainHand", "middle").valid());
        assertFalse(registry.validate("resourcePacks", "{\"not\":\"an_array\"}").valid());
        assertFalse(registry.validate("lang", "en_us\nevil:true").valid());
        assertFalse(registry.validate("lang", "x".repeat(KeyRegistry.MAX_VALUE_LENGTH + 1)).valid());
        assertFalse(registry.validate("unknownModKey", "anything").valid());

        assertTrue(registry.validate("renderDistance", "16").valid());
        assertTrue(registry.validate("fov", "0.25").valid());
        assertTrue(registry.validate("mainHand", "left").valid());
        assertTrue(registry.validate("resourcePacks", "[\"vanilla\",\"file/my:pack.zip\"]").valid());
        assertTrue(registry.validate("key_key.example.mod_action", "key.keyboard.v").valid());
    }

    @Test
    void validatesQuoted26xEnumValuesAndPreservesRawQuotesOnRoundTrip() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();

        assertTrue(registry.validate("inactivityFpsLimit", "\"afk\"").valid());
        assertTrue(registry.validate("renderClouds", "\"true\"").valid());
        assertTrue(registry.validate("mainHand", "\"right\"").valid());
        assertTrue(registry.validate("musicFrequency", "\"DEFAULT\"").valid());
        assertTrue(registry.validate("musicToast", "\"never\"").valid());
        assertTrue(registry.validate("graphicsPreset", "\"fancy\"").valid());

        // Malformed / unclosed quotes or disallowed quoted values still rejected
        assertFalse(registry.validate("inactivityFpsLimit", "\"afk").valid());
        assertFalse(registry.validate("mainHand", "right\"").valid());
        assertFalse(registry.validate("mainHand", "\"middle\"").valid());
        assertFalse(registry.validate("renderClouds", "\"\"").valid());

        // Alias resolution between real 26.2 invertXMouse and legacy invertMouseX
        assertEquals(SettingScope.GLOBAL, registry.effectiveScope("invertXMouse", ScopeOverrides.empty()));
        assertEquals(SettingScope.GLOBAL, registry.effectiveScope("invertMouseX", ScopeOverrides.empty()));
        assertEquals("invertXMouse", registry.canonicalKey("invertMouseX"));

        // Parser + writer preserve exact quoted representation byte-for-byte
        String raw = "inactivityFpsLimit:\"afk\"\nrenderClouds:\"true\"\nmainHand:\"right\"\n";
        OptionsDocument doc = OptionsParser.parse(raw);
        assertEquals("\"afk\"", doc.get("inactivityFpsLimit").orElseThrow());
        assertEquals(raw, OptionsWriter.writeToString(doc));
    }
}

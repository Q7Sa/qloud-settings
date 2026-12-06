package net.q7sa.qloudsettings.core.mods;

import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.options.OptionsParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ModCompatibilityAndScrubberTest {
    @TempDir
    Path gameDir;

    @Test
    void classifiesModsIntoGoldenSilverAndDirt() throws IOException {
        KnownModsRegistry registry = KnownModsRegistry.loadDefault();
        Files.createDirectories(gameDir.resolve("config"));
        Files.writeString(gameDir.resolve("config/sodium-options.json"), "{\"quality\":{\"enable_vignette\":false}}");
        Files.writeString(gameDir.resolve("config/mycustommod.toml"), "hudEnabled = true\napi_key = \"super-secret-123\"");
        Files.createDirectories(gameDir.resolve("kubejs"));
        Files.writeString(gameDir.resolve("kubejs/script.js"), "console.log('x');");

        OptionsDocument options = OptionsParser.parse("key_key.silvermod.open:key.keyboard.m\n");
        List<ModCompatibilityScanner.InstalledModInfo> installed = List.of(
                new ModCompatibilityScanner.InstalledModInfo("sodium", "Sodium", "0.6.0"),
                new ModCompatibilityScanner.InstalledModInfo("mycustommod", "My Custom Mod", "1.2.0"),
                new ModCompatibilityScanner.InstalledModInfo("silvermod", "Silver Keybind Mod", "1.0.0"),
                new ModCompatibilityScanner.InstalledModInfo("kubejs", "KubeJS", "2100.1"),
                new ModCompatibilityScanner.InstalledModInfo("irregularmod", "Irregular Mod", "1.0.0")
        );

        List<ModCompatibilityScanner.DetectedMod> detected = ModCompatibilityScanner.scan(
                gameDir, installed, options, registry
        );

        Map<String, ModCompatibilityScanner.DetectedMod> byId = new java.util.HashMap<>();
        for (var d : detected) {
            byId.put(d.modId(), d);
        }

        assertEquals(SupportTier.GOLDEN, byId.get("sodium").tier());
        assertFalse(byId.get("sodium").goldenControls().isEmpty());
        assertEquals(SupportTier.SILVER, byId.get("mycustommod").tier());
        assertEquals(List.of("config/mycustommod.toml"), byId.get("mycustommod").configFiles());
        assertEquals(SupportTier.SILVER, byId.get("silvermod").tier());
        assertEquals(SupportTier.DIRT, byId.get("kubejs").tier());
        assertEquals(SupportTier.DIRT, byId.get("irregularmod").tier());
    }

    @Test
    void scrubsSecretsFromJsonAndPropertiesConfigsBeforeEncryption() throws IOException {
        KnownModsRegistry registry = KnownModsRegistry.loadDefault();

        String jsonInput = "{\"hypixelApiKey\":\"abcd-999\",\"nested\":{\"discordToken\":\"tok-123\"},\"hudScale\":1.5}";
        SecretScrubber.ScrubResult jsonResult = SecretScrubber.scrub("config/test.json", jsonInput, registry, List.of());
        assertFalse(jsonResult.sanitizedContent().contains("abcd-999"));
        assertFalse(jsonResult.sanitizedContent().contains("tok-123"));
        assertTrue(jsonResult.sanitizedContent().contains("1.5"));
        assertEquals(2, jsonResult.strippedKeys().size());

        String propsInput = "voice_chat_volume=1.0\nsecret=my-group-secret-99\ngroup_password=hunter2\n";
        SecretScrubber.ScrubResult propsResult = SecretScrubber.scrub(
                "config/voicechat/voicechat-client.properties",
                propsInput,
                registry,
                List.of("secret", "group_password")
        );
        assertFalse(propsResult.sanitizedContent().contains("my-group-secret-99"));
        assertFalse(propsResult.sanitizedContent().contains("hunter2"));
        assertTrue(propsResult.sanitizedContent().contains("voice_chat_volume=1.0"));
    }

    @Test
    void goldenConfigAccessorReadsAndUpdatesNestedJsonValues() throws IOException {
        KnownModsRegistry registry = KnownModsRegistry.loadDefault();
        KnownModEntry sodium = registry.get("sodium").orElseThrow();
        GoldenConfigAccessor.writeValues(gameDir, sodium, Map.of(
                "quality.enable_vignette", "false",
                "performance.chunk_builder_threads", "6"
        ));

        Map<String, String> loaded = GoldenConfigAccessor.readValues(gameDir, sodium);
        assertEquals("false", loaded.get("quality.enable_vignette"));
        assertEquals("6", loaded.get("performance.chunk_builder_threads"));
    }
}

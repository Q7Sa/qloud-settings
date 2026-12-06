package net.q7sa.qloudsettings.core.diff;

import net.q7sa.qloudsettings.core.json.MiniJson;
import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.options.OptionsParser;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.registry.ScopeOverrides;
import net.q7sa.qloudsettings.core.registry.SettingScope;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class OptionsDiffAndMergeTest {
    private static Path fixturesDir() {
        String prop = System.getProperty("qloud.fixtures.dir");
        return prop != null ? Path.of(prop) : Path.of("../../fixtures");
    }

    @Test
    @SuppressWarnings("unchecked")
    void executesSharedDiffFixtureCases() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();
        String json = Files.readString(fixturesDir().resolve("diff-cases.json"), StandardCharsets.UTF_8);
        List<Map<String, Object>> cases = (List<Map<String, Object>>) MiniJson.parseObject(json).get("cases");
        assertFalse(cases.isEmpty());

        for (Map<String, Object> tc : cases) {
            String name = (String) tc.get("name");
            Set<SettingScope> scopes = parseScopes((List<String>) tc.get("scopes"));
            OptionsDocument before = OptionsParser.parse((String) tc.get("before"));
            OptionsDocument after = OptionsParser.parse((String) tc.get("after"));

            List<SettingChange> actual = OptionsDiff.diff(before, after, registry, scopes, ScopeOverrides.empty());
            List<Map<String, Object>> expected = (List<Map<String, Object>>) tc.get("expectedChanges");
            assertEquals(expected.size(), actual.size(), "Change count mismatch in " + name);

            for (int i = 0; i < expected.size(); i++) {
                Map<String, Object> exp = expected.get(i);
                SettingChange act = actual.get(i);
                assertEquals(exp.get("type"), act.type().wireName(), name);
                assertEquals(exp.get("key"), act.key(), name);
                assertEquals(exp.get("oldValue"), act.oldValue(), name);
                assertEquals(exp.get("newValue"), act.newValue(), name);
                assertEquals(exp.get("scope"), act.scope().wireName(), name);
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void executesSharedMergeFixtureCases() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();
        String json = Files.readString(fixturesDir().resolve("merge-cases.json"), StandardCharsets.UTF_8);
        List<Map<String, Object>> cases = (List<Map<String, Object>>) MiniJson.parseObject(json).get("cases");
        assertFalse(cases.isEmpty());

        for (Map<String, Object> tc : cases) {
            String name = (String) tc.get("name");
            Set<SettingScope> scopes = parseScopes((List<String>) tc.get("scopes"));
            OptionsDocument base = OptionsParser.parse((String) tc.get("base"));
            OptionsDocument local = OptionsParser.parse((String) tc.get("local"));
            OptionsDocument remote = OptionsParser.parse((String) tc.get("remote"));

            MergeResult result = ThreeWayMerge.merge(base, local, remote, registry, scopes, ScopeOverrides.empty());

            Map<String, Object> expectedValues = (Map<String, Object>) tc.get("expectedValues");
            for (Map.Entry<String, Object> entry : expectedValues.entrySet()) {
                assertEquals(
                        entry.getValue(),
                        result.mergedDocument().get(entry.getKey()).orElse(null),
                        name + " key " + entry.getKey()
                );
            }

            List<Map<String, Object>> expectedConflicts = (List<Map<String, Object>>) tc.get("expectedConflicts");
            assertEquals(expectedConflicts.size(), result.conflicts().size(), "Conflict count mismatch in " + name);
            for (int i = 0; i < expectedConflicts.size(); i++) {
                Map<String, Object> exp = expectedConflicts.get(i);
                MergeConflict act = result.conflicts().get(i);
                assertEquals(exp.get("key"), act.key(), name);
                assertEquals(exp.get("baseValue"), act.baseValue(), name);
                assertEquals(exp.get("localValue"), act.localValue(), name);
                assertEquals(exp.get("remoteValue"), act.remoteValue(), name);
                assertEquals(exp.get("scope"), act.scope().wireName(), name);
            }
        }
    }

    @Test
    void rejectsInvalidRemoteValueDuringMergeWithoutMutatingLocal() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();
        OptionsDocument base = OptionsParser.parse("fov:0.0\nautoJump:true\n");
        OptionsDocument local = OptionsParser.parse("fov:0.0\nautoJump:true\n");
        OptionsDocument remote = OptionsParser.parse("fov:999.0\nautoJump:false\n");

        MergeResult result = ThreeWayMerge.merge(
                base, local, remote, registry, EnumSet.of(SettingScope.GLOBAL), ScopeOverrides.empty()
        );

        assertFalse(result.hasConflicts());
        assertEquals("0.0", result.mergedDocument().get("fov").orElseThrow());
        assertEquals("false", result.mergedDocument().get("autoJump").orElseThrow());
        assertTrue(result.rejectedRemoteKeys().containsKey("fov"));
    }

    private static Set<SettingScope> parseScopes(List<String> raw) {
        EnumSet<SettingScope> set = EnumSet.noneOf(SettingScope.class);
        for (String item : raw) {
            set.add(SettingScope.fromWire(item));
        }
        return set;
    }
}

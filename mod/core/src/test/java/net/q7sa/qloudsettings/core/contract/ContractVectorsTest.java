package net.q7sa.qloudsettings.core.contract;

import net.q7sa.qloudsettings.core.crypto.VaultCrypto;
import net.q7sa.qloudsettings.core.json.MiniJson;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Same vectors as shared/test/vectors.test.ts, so Java and TypeScript can't drift apart. */
class ContractVectorsTest {
    @SuppressWarnings("unchecked")
    private static Map<String, Object> vectors() throws Exception {
        Path dir = Path.of(System.getProperty("qloud.fixtures.dir", "../../fixtures"));
        return MiniJson.parseObject(Files.readString(dir.resolve("crypto-vectors.json")));
    }

    @Test
    void recoveryVerifierMatchesTypeScript() throws Exception {
        Map<String, Object> v = vectors();
        byte[] key = HexFormat.of().parseHex((String) v.get("vaultKeyHex"));
        assertEquals(v.get("recoveryVerifierB64"), VaultCrypto.recoveryVerifier(key));
    }

    @Test
    @SuppressWarnings("unchecked")
    void snapshotAadMatchesTypeScript() throws Exception {
        for (Object o : (List<Object>) vectors().get("aad")) {
            Map<String, Object> c = (Map<String, Object>) o;
            String aad = VaultCrypto.snapshotAad(
                    (String) c.get("profileId"),
                    (String) c.get("snapshotId"),
                    (String) c.get("baseSnapshotId"),
                    ((Number) c.get("dataVersion")).intValue());
            assertEquals(c.get("expected"), aad);
        }
    }

    @Test
    void generatedSnapshotIdsMatchServerPattern() throws Exception {
        String pattern = (String) vectors().get("snapshotIdPattern");
        for (int i = 0; i < 50; i++) {
            assertTrue(VaultCrypto.newSnapshotId().matches(pattern));
        }
    }
}

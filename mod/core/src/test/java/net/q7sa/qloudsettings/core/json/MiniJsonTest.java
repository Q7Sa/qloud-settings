package net.q7sa.qloudsettings.core.json;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MiniJsonTest {
    @Test
    void parsesAndStringifiesObjectsAndArrays() {
        String input = """
                {
                  "str": "hello\\n\\"world\\"",
                  "unicode": "\\u0041",
                  "int": 42,
                  "neg": -7,
                  "dbl": 1.25,
                  "flag": true,
                  "nothing": null,
                  "arr": [1, "two", false, {"nested": []}]
                }
                """;
        Map<String, Object> obj = MiniJson.parseObject(input);
        assertEquals("hello\n\"world\"", obj.get("str"));
        assertEquals("A", obj.get("unicode"));
        assertEquals(42L, obj.get("int"));
        assertEquals(-7L, obj.get("neg"));
        assertEquals(1.25d, (Double) obj.get("dbl"), 1e-9);
        assertEquals(Boolean.TRUE, obj.get("flag"));
        assertNull(obj.get("nothing"));
        assertInstanceOf(List.class, obj.get("arr"));

        String roundTripped = MiniJson.stringify(obj);
        assertEquals(obj, MiniJson.parseObject(roundTripped));
    }

    @Test
    void rejectsTrailingGarbageAndMalformedNumbers() {
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("{\"a\":1} trailing"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("01"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("[1,]"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("{\"unterminated\": \"abc"));
    }
}

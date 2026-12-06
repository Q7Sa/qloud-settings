package net.q7sa.qloudsettings.core.registry;

/**
 * Expected value format for an {@code options.txt} setting.
 */
public enum ValueType {
    BOOLEAN("boolean"),
    INTEGER("integer"),
    DOUBLE("double"),
    STRING("string"),
    ENUM("enum"),
    JSON_ARRAY("json_array"),
    KEYBIND("keybind");

    private final String wireName;

    ValueType(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static ValueType fromWire(String value) {
        for (ValueType type : values()) {
            if (type.wireName.equals(value)) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown value type: " + value);
    }
}

package net.q7sa.qloudsettings.core.mods;

import java.util.List;
import java.util.Objects;

/**
 * Tailored UI control definition for a {@link SupportTier#GOLDEN} mod.
 */
public record GoldenControl(
        String section,
        String keyPath,
        String label,
        String description,
        ControlType type,
        List<String> options,
        Double min,
        Double max,
        Double step,
        String defaultValue
) {
    public enum ControlType {
        TOGGLE("toggle"),
        SLIDER("slider"),
        ENUM("enum"),
        NUMBER("number");

        private final String wireName;

        ControlType(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        public static ControlType fromWire(String value) {
            for (ControlType type : values()) {
                if (type.wireName.equals(value)) {
                    return type;
                }
            }
            throw new IllegalArgumentException("Unknown control type: " + value);
        }
    }

    public GoldenControl {
        Objects.requireNonNull(section, "section");
        Objects.requireNonNull(keyPath, "keyPath");
        Objects.requireNonNull(label, "label");
        description = description == null ? "" : description;
        Objects.requireNonNull(type, "type");
        options = options == null ? List.of() : List.copyOf(options);
        defaultValue = defaultValue == null ? "" : defaultValue;
    }
}

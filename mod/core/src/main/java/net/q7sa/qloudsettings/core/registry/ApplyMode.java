package net.q7sa.qloudsettings.core.registry;

/**
 * How a changed setting takes effect in Minecraft.
 */
public enum ApplyMode {
    LIVE("live"),
    RESOURCE_RELOAD("resource_reload"),
    RESTART_REQUIRED("restart_required"),
    NEVER_APPLY("never_apply");

    private final String wireName;

    ApplyMode(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static ApplyMode fromWire(String value) {
        for (ApplyMode mode : values()) {
            if (mode.wireName.equals(value)) {
                return mode;
            }
        }
        throw new IllegalArgumentException("Unknown apply mode: " + value);
    }
}

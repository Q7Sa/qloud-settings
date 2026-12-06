package net.q7sa.qloudsettings.core.registry;

/**
 * Synchronization scope for an {@code options.txt} setting key.
 */
public enum SettingScope {
    GLOBAL("global"),
    PER_DEVICE("per_device"),
    PER_VERSION("per_version"),
    NEVER_SYNC("never_sync");

    private final String wireName;

    SettingScope(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static SettingScope fromWire(String value) {
        for (SettingScope scope : values()) {
            if (scope.wireName.equals(value)) {
                return scope;
            }
        }
        throw new IllegalArgumentException("Unknown setting scope: " + value);
    }
}

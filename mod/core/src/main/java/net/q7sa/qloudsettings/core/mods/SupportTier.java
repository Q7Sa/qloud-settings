package net.q7sa.qloudsettings.core.mods;

/**
 * Three-tier mod compatibility classification:
 * <ul>
 *   <li>{@link #GOLDEN}: Owner-curated deep integration with tailored in-game/web UI controls.</li>
 *   <li>{@link #SILVER}: Standard automatic detection for {@code options.txt} keybinds and safe text configs.</li>
 *   <li>{@link #DIRT}: Incompatible or irregular storage that cannot be safely auto-synced.</li>
 * </ul>
 */
public enum SupportTier {
    GOLDEN("golden", "Golden"),
    SILVER("silver", "Silver"),
    DIRT("dirt", "Dirt");

    private final String wireName;
    private final String displayName;

    SupportTier(String wireName, String displayName) {
        this.wireName = wireName;
        this.displayName = displayName;
    }

    public String wireName() {
        return wireName;
    }

    public String displayName() {
        return displayName;
    }

    public static SupportTier fromWire(String value) {
        for (SupportTier tier : values()) {
            if (tier.wireName.equals(value)) {
                return tier;
            }
        }
        throw new IllegalArgumentException("Unknown support tier: " + value);
    }
}

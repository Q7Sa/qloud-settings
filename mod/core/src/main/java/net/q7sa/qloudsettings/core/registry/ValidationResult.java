package net.q7sa.qloudsettings.core.registry;

import java.util.Objects;

/**
 * Outcome of validating an {@code options.txt} key/value pair against {@link KeyRegistry}.
 */
public record ValidationResult(boolean valid, String reason) {
    private static final ValidationResult OK = new ValidationResult(true, null);

    public static ValidationResult ok() {
        return OK;
    }

    public static ValidationResult error(String reason) {
        return new ValidationResult(false, Objects.requireNonNull(reason, "reason"));
    }
}

package dev.agentsmaster.adapter_api.driver;

/**
 * The answer to "please stop this turn".
 *
 * <p>{@code requested} is not {@code stopped}: a protocol that only accepts a cancel notification has
 * asked, and the process group's own ending is still the only proof that it stopped (T1.3). An
 * unsupported interrupt is reported as such rather than silently ignored, so the caller can escalate to
 * stopping the unit.
 */
public record InterruptResult(boolean requested, String nativeReference, String reason) {

    public static InterruptResult requested(String nativeReference) {
        return new InterruptResult(true, nativeReference, null);
    }

    public static InterruptResult unsupported(String reason) {
        return new InterruptResult(false, null, reason == null ? "interrupt is not supported by this protocol" : reason);
    }
}

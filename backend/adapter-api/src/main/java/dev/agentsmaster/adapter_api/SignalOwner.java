package dev.agentsmaster.adapter_api;

/**
 * Which layer asserted a signal. The owner never changes what a type means; it records how much the
 * evidence is worth, so the executor can tell a native terminal apart from one it concluded itself.
 *
 * <ul>
 *   <li>{@link #DRIVER} — normalized from a native protocol frame (the strongest evidence).</li>
 *   <li>{@link #SUPERVISOR} — derived from process end facts (exit code, signal, EOF); used when the
 *       protocol ended silently, so the run still settles instead of occupying the project forever.</li>
 *   <li>{@link #WORKBENCH} — produced by the workbench itself (queue, cancellation deadline, decision
 *       expiry), never by the agent.</li>
 * </ul>
 */
public enum SignalOwner {
    DRIVER,
    SUPERVISOR,
    WORKBENCH
}

package dev.agentsmaster.runtime.process;

/**
 * Thrown by a supervisor that proved it handed nothing to the OS.
 *
 * <p>The distinction this type carries is the whole point: {@link ProcessSupervisor#launch} can fail
 * after the process was created (a pipe, a working directory, a handle race), and such a failure leaves
 * a process that only a confirmed stop may declare gone. A refusal is different -- it happened before
 * {@code ProcessBuilder.start()}, so the run provably never spawned and its caller may settle it and
 * release the claimed slot without a supervisor handle. Callers must not widen this type: reporting
 * "never launched" for a failure that may have spawned would free capacity for a live process.
 */
public final class LaunchRefusedException extends RuntimeException {

    /** Why the launch was refused. Only reasons that prove the absence of a child process belong here. */
    public enum Reason {
        /** Resolution found no candidate file for the requested program. */
        EXECUTABLE_MISSING,
        /** Current container registration/admission does not permit an OS submission. */
        ADMISSION_BLOCKED,
        /** Unsupported platform or malformed trusted launch configuration detected before submission. */
        INVALID_LAUNCH_CONFIGURATION
    }

    private final Reason reason;

    public LaunchRefusedException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    /** Keeps the configuration failure readable in logs without changing the refusal verdict. */
    public LaunchRefusedException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}

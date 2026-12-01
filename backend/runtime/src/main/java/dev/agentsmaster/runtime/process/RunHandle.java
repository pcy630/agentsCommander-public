package dev.agentsmaster.runtime.process;

import java.time.Instant;

/**
 * A submitted run, as far as the supervisor knows it.
 *
 * @param runId     caller's identity for the run
 * @param unitName  {@link ProcessSupervisor#unitName} of the run: the unit name and the DB-visible key
 * @param startedAt when the launch was submitted; not when the workload became healthy
 * @param pid       diagnostic only, never a handle to kill with: a pid is recycled as soon as the process
 *                  exits, so stops go through the supervisor. Null when the supervisor does not own the
 *                  OS process at all — with systemd the unit owns it, not this JVM.
 */
public record RunHandle(String runId, String unitName, Instant startedAt, Long pid) {
    public RunHandle {
        if (runId == null || runId.isBlank()) throw new IllegalArgumentException("runId is required");
        if (unitName == null || unitName.isBlank()) throw new IllegalArgumentException("unitName is required");
        if (startedAt == null) throw new NullPointerException("startedAt");
    }
}

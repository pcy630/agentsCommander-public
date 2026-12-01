package dev.agentsmaster.runner.decision;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which driver owns which live run, so an answer can reach the process that asked.
 *
 * <p>The alternative — looking up "the run's process" at answer time — is what the old chain did with a
 * runtime handle and an epoch, and it is how an answer ends up in the wrong generation. Here the binding is
 * made once, when the driver is created for the run, and removed when the run ends. A question whose run is
 * no longer bound cannot be delivered, and the delivery says so instead of guessing.
 *
 * <p>Two callers fill and read this map: the dispatcher (T1.10) binds a driver after the pipeline and the
 * process are up and releases it when the run is over, and the stop path asks {@link #find} whether there is
 * still something to interrupt. A run with no binding has no live process, which is the honest answer, not
 * a lookup failure.
 */
public final class LiveDrivers {

    private final Map<UUID, AgentDriver> drivers = new ConcurrentHashMap<>();
    private final Map<UUID,dev.agentsmaster.persistence.workflow.ManagedExecutionRepository.ClaimHandle> managedExecutions=new ConcurrentHashMap<>();
    public void bindManagedExecution(UUID run,dev.agentsmaster.persistence.workflow.ManagedExecutionRepository.ClaimHandle handle){if(!run.equals(handle.runId())||!drivers.containsKey(run)||managedExecutions.putIfAbsent(run,handle)!=null)throw new IllegalStateException("MANAGED_DRIVER_HANDLE_MISMATCH");}
    public Optional<dev.agentsmaster.persistence.workflow.ManagedExecutionRepository.ClaimHandle> managedExecution(UUID run){return Optional.ofNullable(managedExecutions.get(run));}

    private final Map<UUID,dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository.ClaimHandle> currentExecutions=new ConcurrentHashMap<>();
    public void bindCurrentExecution(UUID run,dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository.ClaimHandle handle){
        if(!run.equals(handle.runId())||!drivers.containsKey(run)||currentExecutions.putIfAbsent(run,handle)!=null)throw new IllegalStateException("UQ_DRIVER_HANDLE_MISMATCH");
    }
    public Optional<dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository.ClaimHandle> currentExecution(UUID run){return Optional.ofNullable(currentExecutions.get(run));}
    public void bind(UUID runId, AgentDriver driver) {
        if (runId == null || driver == null) throw new IllegalArgumentException("A binding needs a run and a driver");
        AgentDriver previous = drivers.put(runId, driver);
        if (previous != null && previous != driver)
            throw new IllegalStateException("A run is bound to exactly one driver: " + runId);
    }

    public void release(UUID runId) { if (runId != null) {drivers.remove(runId);currentExecutions.remove(runId);managedExecutions.remove(runId);} }

    public boolean bound(UUID runId) { return runId != null && drivers.containsKey(runId); }

    /**
     * The driver currently bound to this run, or empty when no process is live for it.
     *
     * <p>Used by the stop path to ask the protocol for an interruption. Empty is not an error: a run may
     * already have ended, or may never have reached the point where a driver existed.
     */
    public Optional<AgentDriver> find(UUID runId) {
        return runId == null ? Optional.empty() : Optional.ofNullable(drivers.get(runId));
    }

    /** The delivery port {@link DecisionService} writes through. */
    public DecisionService.Delivery delivery() {
        return (runId, nativeRef, answer) -> {
            AgentDriver driver = drivers.get(runId);
            if (driver == null)
                return java.util.concurrent.CompletableFuture.completedFuture(
                    DeliveryEvidence.unknown("no live driver is bound to this run"));
            return driver.answer(nativeRef, answer);
        };
    }
}

package dev.agentsmaster.adapter_api.driver;

/**
 * Where a driver publishes what it understood.
 *
 * <p>The sink must be cheap and must never block on a database or a socket: it is called from the thread
 * that reads the CLI's stdout, and a backpressured sink would stall the child's own writes. Bounded
 * queueing and persistence belong to the executor behind this seam, not to the driver.
 */
@FunctionalInterface
public interface AgentSignalSink {
    void accept(DriverSignal signal);
}

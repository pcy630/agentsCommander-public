package dev.agentsmaster.runner.workflow;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** One service-owned wall-budget wake registry. Cancellation is never native-stop evidence. */
public final class WorkflowRunDeadlines implements AutoCloseable {
    // Each repair contract carries the remaining allowance of the shared authorization ledger.
    static final String RUN_BUDGET="""
         from task_run r join wf_managed_submit_intent i using(run_id)
         join wf_workflow w on w.workflow_id=i.workflow_id join wf_budget_scope b using(budget_scope_id)
         join wf_task_contract_snapshot tc on tc.task_id=i.task_id
        """;
    static final String REMAINING_MS="""
        (least(b.max_wall_seconds::numeric*1000,(tc.contract_json#>>'{repair,remainingWallMillis}')::numeric)
         - extract(epoch from(clock_timestamp()-r.started_at))*1000)
        """;
    private static final class Entry { ScheduledFuture<?> future; }
    private final ScheduledThreadPoolExecutor scheduler;
    private final Consumer<UUID> callback;
    private final Map<UUID,Entry> entries=new HashMap<>();
    private boolean closed;
    public WorkflowRunDeadlines(Consumer<UUID> callback){
        this.callback=Objects.requireNonNull(callback);
        scheduler=new ScheduledThreadPoolExecutor(1,r->{var t=new Thread(r,"workflow-wall-budget");t.setDaemon(true);return t;});
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        scheduler.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
    }
    public synchronized void schedule(UUID run,Duration delay){
        if(closed)throw new IllegalStateException("WORKFLOW_DEADLINES_CLOSED");
        if(delay.isNegative())throw new IllegalArgumentException("NEGATIVE_DEADLINE");
        if(entries.containsKey(run))throw new IllegalStateException("WORKFLOW_DEADLINE_ALREADY_OWNED");
        var entry=new Entry();entries.put(run,entry);
        entry.future=scheduler.schedule(()->fire(run,entry),delay.toMillis(),TimeUnit.MILLISECONDS);
    }
    private void fire(UUID run,Entry entry){
        synchronized(this){if(closed||entries.get(run)!=entry)return;}
        try{callback.accept(run);}
        catch(RuntimeException|Error failure){System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR,"Workflow deadline callback failed for "+run,failure);throw failure;}
        finally{synchronized(this){entries.remove(run,entry);}}
    }
    public synchronized void cancel(UUID run){
        var entry=entries.remove(run);if(entry!=null)entry.future.cancel(false);
    }
    public synchronized int pending(){return entries.size();}
    @Override public void close(){
        synchronized(this){
            if(!closed){closed=true;for(var entry:entries.values())entry.future.cancel(false);entries.clear();scheduler.shutdown();}
        }
        // A running callback may still own DB/native-cleanup work. Do not close DB resources beneath it.
        boolean interrupted=false;
        for(;;){try{if(scheduler.awaitTermination(1,TimeUnit.SECONDS))break;}catch(InterruptedException signal){interrupted=true;}}
        if(interrupted)Thread.currentThread().interrupt();
    }
}

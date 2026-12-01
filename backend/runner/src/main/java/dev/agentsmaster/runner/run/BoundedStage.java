package dev.agentsmaster.runner.run;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Runs one protocol stage — the call <em>and</em> the future it returns — under a hard wall-clock budget.
 *
 * <p>Bounding only the returned future is not enough: a driver's {@code notify()} writes to the child's
 * stdin synchronously, so the method itself can block on a full or broken pipe before any future exists.
 * The invocation therefore runs on a small writer pool, and the caller bounds <em>that</em> step too.
 *
 * <p>The two halves are deliberately separated. The writer thread only invokes the supplier and hands back
 * the stage; it never waits on that stage. A stage that never completes therefore costs the caller its own
 * budget (it returns empty) but cannot occupy a writer slot, so a later healthy connection still runs. Only
 * a call that never returns can hold a slot, and that is the one case where the process stop — not this
 * class — is the resolution: {@code cancel(true)} is requested and is <b>not</b> taken as proof that the OS
 * write was released or that the process stopped.
 *
 * <p>The pool has two daemon threads with a synchronised hand-off (no queue): a third concurrent stuck call
 * is refused instead of queuing work that would run, late, against a process everyone has already stopped.
 * A late completion after a budget expired is simply discarded — it never changes the caller's outcome,
 * and it never cancels a native result another caller is still sharing.
 */
public final class BoundedStage {

    /** Two stuck calls are already pathological; more threads would only hide the problem. */
    private static final ExecutorService INVOKERS = new ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS,
        new java.util.concurrent.SynchronousQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, "bounded-stage-invoker");
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());

    private BoundedStage() {}

    /**
     * Invokes one stage and waits for its future, bounded by {@code budgetMs} in total.
     *
     * @param call     the whole invocation (synchronous call plus the stage it returns)
     * @param budgetMs wall-clock ceiling for the call and the stage together
     * @param what     a short label for the timeout record
     * @return the stage's result when it completed in time, else empty (including a failed call)
     */
    public static <T> Optional<T> await(Supplier<? extends CompletionStage<T>> call, long budgetMs, String what) {
        long deadline = System.nanoTime() + Math.max(1, budgetMs) * 1_000_000L;
        CompletableFuture<CompletionStage<T>> invoked = new CompletableFuture<>();
        // A cancellable handle on the *invocation*: a supplier that respects interruption can leave when
        // this caller's budget expires. It is still not proof that an uninterruptible OS write was released.
        java.util.concurrent.Future<?> handle;
        try {
            handle = INVOKERS.submit(() -> {
                try {
                    invoked.complete(call.get());
                } catch (RuntimeException failed) {
                    invoked.completeExceptionally(failed);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException noCapacity) {
            System.getLogger(BoundedStage.class.getName()).log(System.Logger.Level.WARNING,
                what + " was not admitted: all BoundedStage invokers are still blocked in a call");
            return Optional.empty();
        }

        CompletionStage<T> stage;
        try {
            stage = invoked.get(remaining(deadline), TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            handle.cancel(true);
            invoked.cancel(true);
            logBudget(what, budgetMs, "the call did not return; the supervisor stop still owns the ending");
            return Optional.empty();
        } catch (InterruptedException interrupted) {
            handle.cancel(true);
            invoked.cancel(true);
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (java.util.concurrent.ExecutionException failed) {
            logFailure(what, cause(failed));
            return Optional.empty();
        } catch (java.util.concurrent.CancellationException cancelled) {
            logFailure(what, cancelled);
            return Optional.empty();
        }

        try {
            // Waiting happens on the caller's thread, never on a writer slot: a never-completing stage
            // costs this caller its budget and nothing else.
            return Optional.ofNullable(stage.toCompletableFuture().get(remaining(deadline), TimeUnit.MILLISECONDS));
        } catch (TimeoutException expired) {
            logBudget(what, budgetMs, "the stage did not complete in time");
            return Optional.empty();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (java.util.concurrent.ExecutionException failed) {
            logFailure(what, cause(failed));
            return Optional.empty();
        } catch (java.util.concurrent.CancellationException cancelled) {
            // The stage itself was cancelled: report it like a failure so the supervisor stop still runs.
            logFailure(what, cancelled);
            return Optional.empty();
        } catch (RuntimeException unrunnableStage) {
            // A stage that cannot even be awaited (unsupported, already disposed) is a failure of this step,
            // never an exception thrown into the stop path.
            logFailure(what, unrunnableStage);
            return Optional.empty();
        }
    }

    private static long remaining(long deadline) {
        return Math.max(1, (deadline - System.nanoTime()) / 1_000_000L);
    }

    private static Throwable cause(java.util.concurrent.ExecutionException failed) {
        return failed.getCause() == null ? failed : failed.getCause();
    }

    private static void logBudget(String what, long budgetMs, String detail) {
        System.getLogger(BoundedStage.class.getName()).log(System.Logger.Level.WARNING,
            what + " exceeded its " + budgetMs + "ms budget: " + detail);
    }

    private static void logFailure(String what, Throwable cause) {
        // Only a fixed category is logged: the message of an unknown failure can quote the frame it failed on,
        // and the throwable's own graph would hand that text to every installed log handler.
        String category = cause instanceof java.util.concurrent.CancellationException
            ? "stage_cancelled" : "stage_failed";
        System.getLogger(BoundedStage.class.getName()).log(System.Logger.Level.WARNING,
            what + " failed: " + category);
    }
}

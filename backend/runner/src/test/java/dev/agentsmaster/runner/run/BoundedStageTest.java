package dev.agentsmaster.runner.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/**
 * The budget must cost a caller its waiting time, not the pool that later healthy work needs.
 *
 * <p>A stage that never completes is common (a CLI that accepted a frame and never answered). Before the
 * split between "invoke" and "wait", two such stages held both writer threads forever and every later call
 * was refused; these tests pin the separated behaviour.
 */
class BoundedStageTest {

    /**
     * A supplier that *can* be interrupted must actually leave when its budget expires, so the invoker slot is
     * free for the next connection. This mirrors the tester's latch barrier: without the cancellable handle,
     * {@code interrupt_catches} stayed 0 and {@code active} stayed 2 while a healthy call was refused.
     */
    @Test void aCancelledInvocationReleasesItsSlotForTheNextCaller() throws Exception {
        var release = new java.util.concurrent.CountDownLatch(1);
        var caught = new java.util.concurrent.atomic.AtomicInteger();
        var active = new java.util.concurrent.atomic.AtomicInteger();
        java.util.function.Supplier<CompletableFuture<String>> blocked = () -> {
            active.incrementAndGet();
            try {
                release.await();
            } catch (InterruptedException interrupted) {
                caught.incrementAndGet();
                Thread.currentThread().interrupt();
            } finally {
                active.decrementAndGet();
            }
            return CompletableFuture.completedFuture("late");
        };

        assertTrue(BoundedStage.await(blocked, 100, "blocked-1").isEmpty());
        assertTrue(BoundedStage.await(blocked, 100, "blocked-2").isEmpty());
        for (int attempt = 0; attempt < 200 && active.get() > 0; attempt++) Thread.sleep(10);
        assertEquals(0, active.get(), "a cancelled invocation must release its invoker slot");
        assertTrue(caught.get() >= 1, "the interruptible supplier is actually interrupted, not just abandoned");
        release.countDown();

        assertEquals(Optional.of("ok"),
            BoundedStage.await(() -> CompletableFuture.completedFuture("ok"), 500, "healthy"),
            "after the stuck calls leave, a healthy call is admitted");
    }

    /** A cancelled returned-stage must be an empty outcome, never an exception out of the stop path. */
    @Test void aCancelledStageIsAnEmptyOutcome() {
        var stage = new CompletableFuture<String>();
        stage.cancel(true);
        assertTrue(BoundedStage.await(() -> stage, 200, "cancelled stage").isEmpty());
    }

    @Test void twoNeverCompletingStagesLeaveTheInvokersAvailable() {
        Optional<String> first = BoundedStage.await(CompletableFuture::new, 100, "first");
        Optional<String> second = BoundedStage.await(CompletableFuture::new, 100, "second");

        assertTrue(first.isEmpty(), "a stage that never completes exhausts its own budget");
        assertTrue(second.isEmpty());
        assertEquals(Optional.of("ok"),
            BoundedStage.await(() -> CompletableFuture.completedFuture("ok"), 500, "healthy"),
            "a healthy call must still be admitted after two stuck stages");
    }

    @Test void aCallThatNeverReturnsStillHasABoundedOutcome() {
        Optional<String> stuck = BoundedStage.await(() -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return CompletableFuture.completedFuture("late");
        }, 100, "blocked call");

        assertTrue(stuck.isEmpty(), "the caller is not held past its budget");
    }

    @Test void aFailedStageIsEmptyAndALateResultNeverEscapes() {
        assertTrue(BoundedStage.await(() -> {
            CompletableFuture<String> failed = new CompletableFuture<>();
            failed.completeExceptionally(new IllegalStateException("native close failed"));
            return failed;
        }, 500, "failing").isEmpty());

        CompletableFuture<String> late = new CompletableFuture<>();
        Optional<String> expired = BoundedStage.await(() -> late, 50, "late");
        late.complete("too late");
        assertTrue(expired.isEmpty(), "a late completion does not change the caller's outcome");
    }
}

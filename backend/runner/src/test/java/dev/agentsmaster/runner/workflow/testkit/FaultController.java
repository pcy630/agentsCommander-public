package dev.agentsmaster.runner.workflow.testkit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Test-only, deterministic pause/throw/drop controls at named fault points.
 *
 * <p>It does not know a workflow state, a database or a driver. A production seam calls
 * {@link #hit(FaultPoint)} at the boundary it owns; the test decides whether that call passes, blocks
 * until released, throws, or returns a DROP instruction. Every decision is recorded in order so a test
 * can assert both the final fact and the route taken to it.
 *
 * <p>This is a candidate prototype. It is not wired into product code: BE-003 must place the calls in
 * test-only wrappers or in the transaction/driver/supervisor seams that the BE core owner approves.
 */
public final class FaultController {

    /** What the seam should do after {@link #hit(FaultPoint)}. */
    public enum Action { PASS, PAUSE, THROW, DROP }

    /** One armed behaviour. {@code skip} consumes this many hits before the action applies. */
    public record Rule(Action action, int skip, String detail) {
        public Rule {
            Objects.requireNonNull(action, "action");
            if (skip < 0) throw new IllegalArgumentException("skip must be non-negative");
            detail = detail == null || detail.isBlank() ? null : detail;
        }
    }

    /** A returned decision, except for THROW which is raised as {@link InjectedFault}. */
    public record Decision(FaultPoint point, Action action, int hit, String detail) { }

    /** One ordered observation. PAUSE produces a PAUSED and then a RELEASED event. */
    public record Event(long sequence, FaultPoint point, String phase, int hit, String detail,
                        String thread, Instant at) { }

    /** A deliberate test failure at a boundary; never a production error type. */
    public static final class InjectedFault extends RuntimeException {
        private final FaultPoint point;

        public InjectedFault(FaultPoint point, String detail) {
            super(point + (detail == null ? "" : ": " + detail));
            this.point = point;
        }

        public FaultPoint point() { return point; }
    }

    private static final class Pause {
        final FaultPoint point;
        final int hit;
        final CountDownLatch released = new CountDownLatch(1);
        volatile boolean wasReleased;

        Pause(FaultPoint point, int hit) {
            this.point = point;
            this.hit = hit;
        }
    }

    private final Object lock = new Object();
    private final Map<FaultPoint, Deque<Rule>> rules = new EnumMap<>(FaultPoint.class);
    private final Map<FaultPoint, Integer> hitCounts = new EnumMap<>(FaultPoint.class);
    private final Map<FaultPoint, Integer> pausedCounts = new EnumMap<>(FaultPoint.class);
    private final List<Pause> pauses = new ArrayList<>();
    private final List<Event> events = new ArrayList<>();
    private final Clock clock;
    private final Duration pauseTimeout;
    private long sequence;

    public FaultController(Clock clock) {
        this(clock, Duration.ofSeconds(10));
    }

    public FaultController(Clock clock, Duration pauseTimeout) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.pauseTimeout = Objects.requireNonNull(pauseTimeout, "pauseTimeout");
        if (pauseTimeout.isZero() || pauseTimeout.isNegative())
            throw new IllegalArgumentException("pauseTimeout must be positive");
    }

    /** Arms one action, with no skipped hits. */
    public FaultController arm(FaultPoint point, Action action) {
        return arm(point, action, 0, null);
    }

    /** Arms one action after {@code skip} earlier hits at the same point. */
    public FaultController arm(FaultPoint point, Action action, int skip, String detail) {
        Objects.requireNonNull(point, "point");
        Objects.requireNonNull(action, "action");
        if (action == Action.DROP && !point.supportsDrop())
            throw new IllegalArgumentException(
                "DROP is not supported at " + point + "; supported points: DRIVER_TERMINAL_BEFORE_PUBLISH");
        synchronized (lock) {
            rules.computeIfAbsent(point, ignored -> new ArrayDeque<>())
                .addLast(new Rule(action, skip, detail));
        }
        return this;
    }

    /** Removes all armed rules; events already observed remain. */
    public void clearRules() {
        synchronized (lock) { rules.clear(); }
    }

    /**
     * Reaches one boundary.
     *
     * <p>PASS/DROP return immediately. PAUSE blocks the calling thread until {@link #release(FaultPoint)},
     * {@link #releaseAll()} or the controller's timeout. THROW raises {@link InjectedFault}.
     */
    public Decision hit(FaultPoint point) {
        Objects.requireNonNull(point, "point");
        Rule rule;
        int hit;
        synchronized (lock) {
            hit = hitCounts.merge(point, 1, Integer::sum);
            rule = nextRule(point);
        }
        if (rule.action == Action.THROW) {
            record(point, "THROW", hit, rule.detail);
            throw new InjectedFault(point, rule.detail);
        }
        if (rule.action == Action.PAUSE) {
            Pause pause = new Pause(point, hit);
            synchronized (lock) {
                pauses.add(pause);
                pausedCounts.merge(point, 1, Integer::sum);
                lock.notifyAll();
            }
            record(point, "PAUSED", hit, rule.detail);
            boolean released;
            try {
                released = pause.released.await(pauseTimeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while paused at " + point, interrupted);
            } finally {
                synchronized (lock) {
                    pauses.remove(pause);
                    pausedCounts.merge(point, -1, Integer::sum);
                    lock.notifyAll();
                }
            }
            if (!released) throw new IllegalStateException("fault pause timed out at " + point);
            record(point, "RELEASED", hit, rule.detail);
            return new Decision(point, Action.PAUSE, hit, rule.detail);
        }
        record(point, rule.action.name(), hit, rule.detail);
        return new Decision(point, rule.action, hit, rule.detail);
    }

    /** Waits until at least {@code count} hits are currently paused at {@code point}. */
    public boolean awaitHit(FaultPoint point, int count, Duration timeout) {
        Objects.requireNonNull(point, "point");
        Objects.requireNonNull(timeout, "timeout");
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (lock) {
            while (pausedCounts.getOrDefault(point, 0) < count) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return false;
                try {
                    lock.wait(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    /** Releases the oldest currently paused hit at {@code point}; false when there is none. */
    public boolean release(FaultPoint point) {
        synchronized (lock) {
            for (Pause pause : pauses) {
                if (pause.point == point && !pause.wasReleased) {
                    pause.wasReleased = true;
                    pause.released.countDown();
                    return true;
                }
            }
            return false;
        }
    }

    /** Releases every paused hit. */
    public void releaseAll() {
        synchronized (lock) {
            for (Pause pause : pauses) {
                if (!pause.wasReleased) {
                    pause.wasReleased = true;
                    pause.released.countDown();
                }
            }
        }
    }

    /** True when a pause is still waiting; a test should fail rather than leak a thread. */
    public boolean hasPendingPause() {
        synchronized (lock) {
            for (Pause pause : pauses) if (!pause.wasReleased) return true;
            return false;
        }
    }

    /** Snapshot of all observations, in sequence order. */
    public List<Event> events() {
        synchronized (lock) { return List.copyOf(events); }
    }

    /** Events for one point, in sequence order. */
    public List<Event> events(FaultPoint point) {
        synchronized (lock) {
            return events.stream().filter(event -> event.point() == point).toList();
        }
    }

    public int hits(FaultPoint point) {
        synchronized (lock) { return hitCounts.getOrDefault(point, 0); }
    }

    private Rule nextRule(FaultPoint point) {
        Deque<Rule> queue = rules.get(point);
        if (queue == null || queue.isEmpty()) return new Rule(Action.PASS, 0, null);
        Rule head = queue.peekFirst();
        if (head.skip() > 0) {
            queue.pollFirst();
            queue.addFirst(new Rule(head.action(), head.skip() - 1, head.detail()));
            return new Rule(Action.PASS, 0, null);
        }
        queue.pollFirst();
        return head;
    }

    private void record(FaultPoint point, String phase, int hit, String detail) {
        synchronized (lock) {
            events.add(new Event(++sequence, point, phase, hit, detail,
                Thread.currentThread().getName(), clock.instant()));
        }
    }
}

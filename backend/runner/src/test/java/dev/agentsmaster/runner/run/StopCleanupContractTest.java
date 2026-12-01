package dev.agentsmaster.runner.run;

import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runner.exec.SettlementIntent;
import dev.agentsmaster.runtime.process.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** Real stop, repository and cleanup methods; controlled JDBC/store/supervisor, no database or process. */
@Timeout(20)
class StopCleanupContractTest {
    static final UUID RUN=UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final UUID PROJECT=UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
    private static final UUID CONVERSATION=UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc");
    static final SettlementIntent INTENT=new SettlementIntent(RunEndReason.CANCELLED,"stop_confirmed",null);
    private static void await(CountDownLatch latch) { try { if(!latch.await(15,TimeUnit.SECONDS))throw new AssertionError("barrier timeout"); } catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);} }
    static void join(Thread thread)throws InterruptedException {thread.join(4000);assertFalse(thread.isAlive(),"test-owned thread did not finish");}
    static final class Fixture {
        final List<String> events=new CopyOnWriteArrayList<>();
        final CountDownLatch firstRead=new CountDownLatch(1), releaseRead=new CountDownLatch(1), callbackPlan=new CountDownLatch(1), releasePlan=new CountDownLatch(1);
        final AtomicInteger stopCount=new AtomicInteger(),releaseCount=new AtomicInteger(),findCount=new AtomicInteger();
        volatile boolean stopRequested,stopped,terminal,holdCallbackPlan,failSettlement,supervisorSawGate;
        TaskRunRepository.TaskRun row() { return new TaskRunRepository.TaskRun(RUN,PROJECT,CONVERSATION,1,"id","synthetic",null,terminal?TaskRunRepository.ENDED:stopRequested?TaskRunRepository.STOPPING:TaskRunRepository.RUNNING,terminal?RunEndReason.CANCELLED:null,null,"synthetic",0,TaskRunRepository.OutputIntegrity.CLEAN,Instant.EPOCH,stopRequested?Instant.now():null,stopped?Instant.now():null,terminal?Instant.now():null); }
        final JdbcTemplate jdbc=new JdbcTemplate(){
            @Override @SuppressWarnings("unchecked") public <T> List<T> query(String sql,RowMapper<T> mapper,Object... args) {
                if(sql.contains("update task_run set state='STOPPING'")){stopRequested=true;events.add("requestStop");return List.of((T)row());}
                if(sql.startsWith("select * from task_run where run_id=")){
                    TaskRunRepository.TaskRun snapshot=row();int n=findCount.incrementAndGet();events.add("stop.read."+n+":"+snapshot.state()+":"+snapshot.stopped());
                    if(n==1){firstRead.countDown();await(releaseRead);}
                    return List.of((T)snapshot);
                }
                throw new AssertionError("unexpected SQL from TaskRunRepository: "+sql);
            }
        };
        final TaskRunRepository runs=new TaskRunRepository(jdbc);
        final RunControlGate gate=new RunControlGate();
        final RunCleanupService.Store store=new RunCleanupService.Store(){
            public Optional<TaskRunRepository.TaskRun> find(UUID id){
                if(Thread.currentThread().getName().equals("test-executor-report") && holdCallbackPlan){events.add("report.attempt.plan.entered");callbackPlan.countDown();await(releasePlan);events.add("report.attempt.plan.released");}
                var snapshot=row();events.add("cleanup.read:"+snapshot.state()+":"+snapshot.stopped());return Optional.of(snapshot);
            }
            public boolean recordStopped(UUID id){events.add("recordStopped");stopped=true;return true;}
            public OptionalLong settle(UUID id,SettlementIntent intent){events.add("settle:"+intent.reason());if(failSettlement)throw new IllegalStateException("synthetic settle failure");terminal=true;return OptionalLong.of(1);}
        };
        final ProcessSupervisor supervisor=new ProcessSupervisor(){
            public RunHandle launch(String id,LaunchSpec spec){throw new UnsupportedOperationException();}
            public StopOutcome stop(String id){events.add("supervisor.stop");supervisorSawGate=gate.heldByCurrentThread(RUN);stopCount.incrementAndGet();return StopOutcome.stopped(StopOutcome.Method.ALREADY_EXITED);}
            public EndFacts endFacts(String id){return EndFacts.unknown();}
            public void release(String id){assertTrue(row().terminal()&&row().stopped());events.add("supervisor.release");releaseCount.incrementAndGet();}
        };
        // Match failing PG fixture: three-argument cleanup and an empty, separate LiveDrivers.
        final RunCleanupService cleanup;
        final RunStopService stopService;
        Fixture() { this(null); }
        Fixture(java.util.function.Function<UUID, Optional<dev.agentsmaster.adapter_api.driver.AgentDriver>> drivers) {
            cleanup = drivers == null ? new RunCleanupService(store,supervisor,gate)
                : new RunCleanupService(store,supervisor,gate,()->{},id->true,drivers);
            stopService = new RunStopService(runs,new LiveDrivers(),gate,cleanup);
        }
        void free(){releaseRead.countDown();releasePlan.countDown();}
    }
    static final class Outcome {final AtomicReference<RunStopService.Outcome> stop=new AtomicReference<>();final AtomicReference<Throwable> failure=new AtomicReference<>();}
    static Thread thread(String name,Runnable job,AtomicReference<Throwable> fail){return Thread.ofPlatform().name(name).start(()->{try{job.run();}catch(Throwable e){fail.compareAndSet(null,e);}});}

    static boolean waitingAt(Thread t,String method,long maxMillis) {
        var bean=java.lang.management.ManagementFactory.getThreadMXBean();long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(maxMillis);
        while(System.nanoTime()<deadline){var info=bean.getThreadInfo(t.threadId(),100);if(info==null)return false;
            if(info.getThreadState()!=Thread.State.WAITING && info.getThreadState()!=Thread.State.TIMED_WAITING){Thread.yield();continue;}
            for(var frame:info.getStackTrace())if(frame.getClassName().equals(RunCleanupService.class.getName())&&frame.getMethodName().equals(method))return true;
            Thread.yield();}
        return false;
    }
    static boolean waitingForStopFuture(Thread t,long maxMillis) {
        var bean=java.lang.management.ManagementFactory.getThreadMXBean();long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(maxMillis);
        while(System.nanoTime()<deadline){var info=bean.getThreadInfo(t.threadId(),100);if(info==null)return false;
            if(info.getThreadState()!=Thread.State.WAITING && info.getThreadState()!=Thread.State.TIMED_WAITING){Thread.yield();continue;}
            boolean stop=false,future=false;for(var frame:info.getStackTrace()){
                if(frame.getClassName().equals(RunStopService.class.getName())&&frame.getMethodName().equals("stop"))stop=true;
                if(frame.getClassName().equals("java.util.concurrent.CompletableFuture"))future=true;}
            if(stop&&future)return true;Thread.yield();}
        return false;
    }
    @Test void stopAwaitsOwnedAttemptThenReadsBothFacts() throws Exception {
        Fixture f=new Fixture();Outcome o=new Outcome();f.cleanup.executorStarted(RUN);f.holdCallbackPlan=true;
        Thread stopper=thread("test-stop",()->o.stop.set(f.stopService.stop(RUN)),o.failure);Thread callback=null;
        try {
            assertTrue(f.firstRead.await(3,TimeUnit.SECONDS));assertTrue(f.stopped);assertFalse(f.terminal);assertEquals(1,f.stopCount.get());
            callback=thread("test-executor-report",()->f.cleanup.executorCompletedIfLive(RUN,INTENT),o.failure);
            assertTrue(f.callbackPlan.await(3,TimeUnit.SECONDS));assertTrue(f.cleanup.waitForExecutor(RUN,Duration.ofMillis(50)));
            f.releaseRead.countDown();boolean waiting=waitingForStopFuture(stopper,2500);
            System.out.println("CONTRACT pre-release waiting="+waiting+" alive="+stopper.isAlive()+" outcome="+o.stop.get()+" stopped="+f.stopped+" terminal="+f.terminal+" events="+f.events);
            assertTrue(waiting,"stop must observe the existing cleanup pass, not return before its readback");
            assertTrue(stopper.isAlive());assertFalse(f.terminal);assertEquals(0,f.releaseCount.get());
            f.releasePlan.countDown();join(callback);join(stopper);assertNull(o.failure.get());assertEquals(RunStopService.Outcome.STOPPED,o.stop.get());
            assertTrue(f.terminal);assertTrue(f.stopped);assertFalse(f.cleanup.isPending(RUN));assertEquals(1,f.stopCount.get());assertEquals(1,f.releaseCount.get());
            System.out.println("CONTRACT after-release outcome="+o.stop.get()+" events="+f.events);
        } finally {f.free();join(stopper);if(callback!=null)join(callback);}
    }
    @Test void finishedAttemptBeforeReadbackReturnsStopped() throws Exception {
        Fixture f=new Fixture();Outcome o=new Outcome();f.cleanup.executorStarted(RUN);
        Thread stopper=thread("test-stop",()->o.stop.set(f.stopService.stop(RUN)),o.failure);Thread callback=null;
        try {
            assertTrue(f.firstRead.await(3,TimeUnit.SECONDS));assertTrue(f.stopped);assertFalse(f.terminal);
            callback=thread("test-executor-report",()->f.cleanup.executorCompletedIfLive(RUN,INTENT),o.failure);join(callback);
            assertTrue(f.terminal);assertTrue(f.stopped);assertEquals(1,f.releaseCount.get());
            f.releaseRead.countDown();join(stopper);assertNull(o.failure.get());assertEquals(RunStopService.Outcome.STOPPED,o.stop.get());assertEquals(1,f.stopCount.get());
            System.out.println("COUNTERFACTUAL return="+o.stop.get()+"; events="+f.events);
        } finally {f.free();join(stopper);if(callback!=null)join(callback);}
    }
    @Test
    void stopperMayLegitimatelyOwnThePassBeforeTheReportThreadAttemptsIt() throws Exception {
        var f = new StopCleanupContractTest.Fixture();
        f.cleanup.executorStarted(RUN);
        f.holdCallbackPlan = true;
        var reports = RunCleanupService.class.getDeclaredField("executorReports");
        reports.setAccessible(true);
        CompletableFuture<?> report = (CompletableFuture<?>) ((Map<?, ?>) reports.get(f.cleanup)).get(RUN);
        assertNotNull(report);
        var afterReportCompleted = new CountDownLatch(1);
        var allowReportThreadToAttempt = new CountDownLatch(1);
        var continuationOwner = new AtomicReference<Thread>();
        // Hold the stopper in its first real repository read until the reporter has entered
        // the continuation. No future waiter can then steal the continuation from reporter.
        report.thenRun(() -> {
            continuationOwner.set(Thread.currentThread());
            afterReportCompleted.countDown();
            await(allowReportThreadToAttempt);
        });
        var failure = new AtomicReference<Throwable>();
        var outcome = new AtomicReference<RunStopService.Outcome>();
        Thread stopper = thread("test-stop", () -> outcome.set(f.stopService.stop(RUN)), failure);
        Thread callback = null;
        try {
            assertTrue(f.firstRead.await(3, TimeUnit.SECONDS));
            assertTrue(f.stopped);
            assertFalse(f.terminal);
            assertEquals(1, f.stopCount.get());
            callback = thread("test-executor-report", () -> f.cleanup.executorCompletedIfLive(RUN, INTENT), failure);
            assertTrue(afterReportCompleted.await(3, TimeUnit.SECONDS));
            assertTrue(report.isDone());
            assertSame(callback, continuationOwner.get());
            var bean = java.lang.management.ManagementFactory.getThreadMXBean();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            boolean reporterWaiting = false;
            while (System.nanoTime() < deadline) {
                var info = bean.getThreadInfo(callback.threadId(), 100);
                if (info == null) break;
                if (info.getThreadState() == Thread.State.WAITING || info.getThreadState() == Thread.State.TIMED_WAITING) {
                    for (var frame : info.getStackTrace()) {
                        if (frame.getClassName().equals(CountDownLatch.class.getName()) && frame.getMethodName().equals("await")) reporterWaiting = true;
                    }
                }
                if (reporterWaiting) break;
                Thread.yield();
            }
            assertTrue(reporterWaiting, "reporter must be inside its own continuation barrier");
            assertEquals(1, f.callbackPlan.getCount());
            System.out.println("CONTINUATION owner=" + continuationOwner.get().getName() + " reportDone=" + report.isDone() + " reporterWaiting=" + reporterWaiting + " stopped=" + f.stopped + " terminal=" + f.terminal + " stopCount=" + f.stopCount.get());
            f.releaseRead.countDown();
            join(stopper);
            assertNull(failure.get());
            assertEquals(RunStopService.Outcome.STOPPED, outcome.get());
            assertTrue(f.terminal && f.stopped);
            assertEquals(1, f.stopCount.get());
            assertEquals(1, f.releaseCount.get());
            assertEquals(1, f.callbackPlan.getCount(), "the reporter-specific test barrier is not inevitable");
            assertTrue(callback.isAlive(), "the report caller is held before its own attempt");
            System.out.println("ALTERNATE_OWNER actual_outcome=STOPPED reporter_plan_not_entered=true events=" + f.events);
        } finally {
            allowReportThreadToAttempt.countDown();
            f.free();
            join(stopper);
            if (callback != null) join(callback);
        }
    }

}

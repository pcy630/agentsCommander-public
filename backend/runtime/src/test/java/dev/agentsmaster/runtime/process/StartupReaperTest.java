package dev.agentsmaster.runtime.process;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The startup sweep's decision matrix (T1.9, R03). Each case is one row of the card's table, and the two
 * that matter most are the ones that must do nothing: an unprovable process group and an unconfirmed stop
 * are never turned into a verdict.
 *
 * <p>Since R03 the sweep is two calls: one inventory read, then one bounded pass over exactly that list.
 * The split is what lets the lifecycle register every leftover run before it starts cleaning any of them
 * — a single failure then stays a pending item instead of disappearing with the pass.
 */
class StartupReaperTest {
    private static final UUID A=UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final UUID B=UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
    private static final UUID C=UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc");

    private static final class FakeFacts implements StartupReaper.RunFacts {
        private final List<StartupReaper.StartedRun> rows=new ArrayList<>();
        private final List<UUID> interrupted=new ArrayList<>();
        private final List<UUID> stopped=new ArrayList<>();
        private int reads;
        FakeFacts row(StartupReaper.StartedRun run){rows.add(run);return this;}
        @Override public List<StartupReaper.StartedRun> started(){reads++;return rows;}
        @Override public boolean recordStopped(UUID runId){stopped.add(runId);return true;}
        @Override public boolean interruptAtStartup(UUID runId){interrupted.add(runId);return true;}
    }

    private static final class FakeSupervisor implements ProcessSupervisor {
        private final Map<UUID,Optional<Boolean>> presence=new HashMap<>();
        private final Map<UUID,StopOutcome> stops=new HashMap<>();
        private final List<String> calls=new ArrayList<>();
        private Function<UUID,RuntimeException> failure=runId->null;
        private Function<UUID,RuntimeException> stopFailure=runId->null;
        FakeSupervisor present(UUID runId,Optional<Boolean> value){presence.put(runId,value);return this;}
        FakeSupervisor stop(UUID runId,StopOutcome outcome){stops.put(runId,outcome);return this;}
        @Override public RunHandle launch(String runId,LaunchSpec spec){throw new UnsupportedOperationException();}
        @Override public StopOutcome stop(String runId){
            var run=UUID.fromString(runId);
            var thrown=stopFailure.apply(run);
            if(thrown!=null)throw thrown;
            calls.add("stop:"+runId);
            return stops.getOrDefault(run,StopOutcome.unconfirmed("not configured"));
        }
        @Override public EndFacts endFacts(String runId){return EndFacts.unknown();}
        @Override public Optional<Boolean> present(String runId){
            var run=UUID.fromString(runId);
            var thrown=failure.apply(run);
            if(thrown!=null)throw thrown;
            calls.add("present:"+runId);
            return presence.getOrDefault(run,Optional.empty());
        }
    }

    private static StartupReaper reaper(FakeFacts facts,FakeSupervisor supervisor){
        return new StartupReaper(facts,supervisor);
    }

    /** One pass over one inventory, the way the lifecycle drives it. */
    private static StartupReaper.Report reap(FakeFacts facts,FakeSupervisor supervisor){
        var reaper=reaper(facts,supervisor);
        return reaper.reap(reaper.inventory());
    }

    @Test void aTerminalRowWithAnAbsentProcessIsReleasedWithoutReDecidingIt(){
        var facts=new FakeFacts().row(new StartupReaper.StartedRun(A,true,false));
        var supervisor=new FakeSupervisor().present(A,Optional.of(false));
        var report=reap(facts,supervisor);
        assertEquals(List.of(A),facts.stopped,"only the stop fact is filled in");
        assertTrue(facts.interrupted.isEmpty(),"a settled ending is never rewritten (A1)");
        assertEquals(new StartupReaper.Report(List.of(),1,0,0),report);
        assertTrue(supervisor.calls.stream().noneMatch(call->call.startsWith("stop:")),"nothing to stop");
    }

    @Test void aTerminalRowWithALiveProcessIsStoppedBeforeItIsReleased(){
        var facts=new FakeFacts().row(new StartupReaper.StartedRun(A,true,false));
        var supervisor=new FakeSupervisor().present(A,Optional.of(true)).stop(A,StopOutcome.stopped(StopOutcome.Method.TERMINATE));
        var report=reap(facts,supervisor);
        assertEquals(List.of(A),facts.stopped);
        assertTrue(facts.interrupted.isEmpty());
        assertEquals(new StartupReaper.Report(List.of(),1,0,0),report);
    }

    @Test void anUnsettledRunWhoseProcessIsGoneBecomesInterruptedAtStartup(){
        var facts=new FakeFacts().row(new StartupReaper.StartedRun(A,false,false));
        var supervisor=new FakeSupervisor().present(A,Optional.of(false));
        var report=reap(facts,supervisor);
        assertEquals(List.of(A),facts.interrupted,"an unsettled row is never left occupying its slot (A3)");
        assertEquals(List.of(A),facts.stopped);
        assertEquals(new StartupReaper.Report(List.of(),1,1,0),report);
    }

    @Test void anUnsettledRunWithALiveProcessIsStoppedBeforeItIsInterrupted(){
        var facts=new FakeFacts().row(new StartupReaper.StartedRun(A,false,false));
        var supervisor=new FakeSupervisor().present(A,Optional.of(true)).stop(A,StopOutcome.stopped(StopOutcome.Method.FORCE_KILL));
        var report=reap(facts,supervisor);
        assertEquals(List.of("present:"+A,"stop:"+A),supervisor.calls,"a live group is stopped first");
        assertEquals(List.of(A),facts.interrupted);
        assertEquals(new StartupReaper.Report(List.of(),1,1,0),report);
    }

    @Test void anUnconfirmedStopNeitherInterruptsNorReleases(){
        var facts=new FakeFacts().row(new StartupReaper.StartedRun(A,false,false));
        var supervisor=new FakeSupervisor().present(A,Optional.of(true)).stop(A,StopOutcome.unconfirmed("tree still alive"));
        var report=reap(facts,supervisor);
        assertTrue(facts.interrupted.isEmpty(),"an unconfirmed stop must not become a verdict (I2)");
        assertTrue(facts.stopped.isEmpty());
        assertEquals(new StartupReaper.Report(List.of(new StartupReaper.StartedRun(A,false,false)),0,0,1),report);
    }

    @Test void anUnprovablePresenceIsLeftForTheNextSweep(){
        var facts=new FakeFacts().row(new StartupReaper.StartedRun(A,false,false));
        var supervisor=new FakeSupervisor().present(A,Optional.empty());
        var report=reap(facts,supervisor);
        assertTrue(facts.interrupted.isEmpty());
        assertTrue(facts.stopped.isEmpty());
        assertEquals(new StartupReaper.Report(List.of(new StartupReaper.StartedRun(A,false,false)),0,0,1),report);
        assertEquals(List.of("present:"+A),supervisor.calls,"no stop is attempted without a presence fact");
    }

    @Test void aRowThatIsAlreadyTerminalAndStoppedIsNotEvenProbed(){
        var facts=new FakeFacts().row(new StartupReaper.StartedRun(A,true,true));
        var supervisor=new FakeSupervisor();
        var report=reap(facts,supervisor);
        assertTrue(supervisor.calls.isEmpty(),"nothing to release and nothing to decide");
        assertEquals(new StartupReaper.Report(List.of(),0,0,0),report);
    }

    @Test void aFailedProbeDoesNotStopTheOtherRows(){
        var facts=new FakeFacts()
            .row(new StartupReaper.StartedRun(A,false,false))
            .row(new StartupReaper.StartedRun(B,false,false))
            .row(new StartupReaper.StartedRun(C,true,false));
        var supervisor=new FakeSupervisor()
            .present(B,Optional.of(false))
            .present(C,Optional.of(false));
        supervisor.failure=runId->runId.equals(A)?new IllegalStateException("systemctl timed out"):null;
        var report=reap(facts,supervisor);
        assertEquals(List.of(B),facts.interrupted,"A's failed probe leaves it for the next pass");
        assertEquals(List.of(B,C),facts.stopped);
        assertEquals(new StartupReaper.Report(List.of(new StartupReaper.StartedRun(A,false,false)),2,1,1),report);
    }

    @Test void aStopThatThrowsIsTreatedAsUnconfirmed(){
        var facts=new FakeFacts().row(new StartupReaper.StartedRun(A,false,false));
        var supervisor=new FakeSupervisor().present(A,Optional.of(true));
        supervisor.stopFailure=runId->runId.equals(A)?new IllegalStateException("systemctl exited 1"):null;
        var report=reap(facts,supervisor);
        assertTrue(facts.interrupted.isEmpty());
        assertEquals(List.of("present:"+A),supervisor.calls,"the live group was probed, then the stop threw");
        assertEquals(new StartupReaper.Report(List.of(new StartupReaper.StartedRun(A,false,false)),0,0,1),report);
    }

    @Test void anAlreadyStoppedUnsettledRunIsInterruptedWithoutARedundantStopRecord(){
        var facts=new FakeFacts().row(new StartupReaper.StartedRun(A,false,true));
        var supervisor=new FakeSupervisor().present(A,Optional.of(false));
        var report=reap(facts,supervisor);
        assertEquals(List.of(A),facts.interrupted);
        assertTrue(facts.stopped.isEmpty(),"the stop fact already exists");
        assertEquals(new StartupReaper.Report(List.of(),0,1,0),report);
    }

    @Test void theInventoryIsOneReadAndThePassOnlyTouchesThatList(){
        var facts=new FakeFacts()
            .row(new StartupReaper.StartedRun(A,false,false))
            .row(new StartupReaper.StartedRun(B,false,false));
        var supervisor=new FakeSupervisor()
            .present(A,Optional.of(false))
            .present(B,Optional.empty());
        var reaper=reaper(facts,supervisor);

        var inventory=reaper.inventory();
        assertEquals(2,inventory.size());
        // A started run appears in this JVM while the pass is running: it must not be swept.
        facts.row(new StartupReaper.StartedRun(C,false,false));
        var report=reaper.reap(inventory);

        assertEquals(1,facts.reads,"the inventory is one read, so the pass cannot widen under a restart");
        assertEquals(List.of(A),facts.stopped);
        assertEquals(List.of(new StartupReaper.StartedRun(B,false,false)),report.pending(),
            "the unproven run is reported, so the caller can keep it registered");
    }
}

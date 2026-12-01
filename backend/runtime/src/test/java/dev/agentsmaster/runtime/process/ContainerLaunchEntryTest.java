package dev.agentsmaster.runtime.process;
import dev.agentsmaster.persistence.container.ContainerExecutionGate;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.*;
import dev.agentsmaster.persistence.container.ContainerProofCodec;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Actual Container supervisor and authenticated helper v2; in-memory gate, owned OS children. */
@Timeout(value=20,unit=TimeUnit.SECONDS)
class ContainerLaunchEntryTest {
 @TempDir Path temporary;
 private static final LocalBinding LOCAL=new LocalBinding("installation","deployment","storage","restore","incarnation");
 private static final String PY="/usr/bin/python3";
 private static final String CODE="import os,sys; print(str(os.getpid())+'|'+os.getcwd()+'|'+os.environ.get('AM_SYNTH','')+'|'+sys.argv[1],flush=True); sys.stdin.buffer.read(1)";
 final List<OwnedRun> owned=new ArrayList<>();final List<Path> sockets=new ArrayList<>();
 static final class OwnedRun {final String id;final ContainerProcessSupervisor supervisor;ProcessHandle helper,workload;Instant helperStart,workStart;boolean released;OwnedRun(String i,ContainerProcessSupervisor s){id=i;supervisor=s;}}
 ContainerProcessSupervisor portable(MemoryGate gate){return new ContainerProcessSupervisor(gate,LOCAL,temporary.resolve("no-python"),temporary.resolve("no-helper"),temporary.resolve("state"),temporary.resolve("socket"));}
 ContainerProcessSupervisor linux(MemoryGate gate)throws Exception {
  Path helper=Path.of(System.getProperty("agentsmaster.container.helper","../../ops/docker/runtime/run_helper.py")).toAbsolutePath().normalize();
  assertTrue(Files.isRegularFile(helper),"real helper is required");assertTrue(Files.isExecutable(Path.of(PY)),"Linux python3 required");
  Path state=Files.createTempDirectory(temporary,"state-",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))).toAbsolutePath();
  Path socket=Files.createTempDirectory(Path.of("/tmp"),"amce-",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))).toAbsolutePath();sockets.add(socket);
  return new ContainerProcessSupervisor(gate,LOCAL,Path.of(PY),helper,state,socket);
 }
 LaunchSpec spec(String executable){return new LaunchSpec(executable,List.of("-u","-c",CODE,"synthetic argument"),temporary.toAbsolutePath(),Map.of("AM_SYNTH","synthetic-value"),Duration.ofSeconds(2));}
 String hash(LaunchSpec s){return ContainerProofCodec.commandHash(new ContainerProofCodec.LaunchInput(s.executable(),s.arguments(),s.workingDirectory().normalize().toString(),s.environment()));}
 void requireIdentity(Path p)throws Exception {var a=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);var b=Files.readAttributes(p.toRealPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);assumeTrue(a.fileKey()!=null&&b.fileKey()!=null,"fileKey required for positive entry");assertTrue(LaunchEntry.capture(p.toString()).isPresent());}
 static Instant started(ProcessHandle p){return p.info().startInstant().orElseThrow(()->new AssertionError("missing process start identity for "+p.pid()));}
 static Set<Long> childIds(){var ids=new HashSet<Long>();ProcessHandle.current().children().forEach(x->ids.add(x.pid()));return ids;}
 static ProcessHandle newHelper(Set<Long> before){var matches=ProcessHandle.current().children().filter(x->!before.contains(x.pid())).toList();assertEquals(1,matches.size(),"only this fixture's new helper");return matches.getFirst();}
 OwnedRun begin(ContainerProcessSupervisor s,String id,LaunchSpec spec)throws Exception {
  var ownedRun=new OwnedRun(id,s);owned.add(ownedRun);Set<Long> before=childIds();RunHandle handle;
  try {handle=s.launch(id,spec);ownedRun.helper=ProcessHandle.of(handle.pid()).orElseThrow();}
  catch(RuntimeException e){var helpers=ProcessHandle.current().children().filter(x->!before.contains(x.pid())).toList();if(helpers.size()==1){ownedRun.helper=helpers.getFirst();ownedRun.helperStart=started(ownedRun.helper);}throw e;}
  ownedRun.helperStart=started(ownedRun.helper);return ownedRun;
 }
 void readWorkload(OwnedRun r)throws Exception {
  var reader=new BufferedReader(new InputStreamReader(r.supervisor.io(r.id).stdout(),StandardCharsets.UTF_8));
  String line=CompletableFuture.supplyAsync(()->{try{return reader.readLine();}catch(IOException e){throw new UncheckedIOException(e);}}).get(4,TimeUnit.SECONDS);
  assertNotNull(line,"workload identity handshake");String[] fields=line.split("\\|",-1);assertEquals(4,fields.length);long pid=Long.parseLong(fields[0]);
  assertEquals(temporary.toRealPath().toString(),Path.of(fields[1]).toRealPath().toString());assertEquals("synthetic-value",fields[2]);assertEquals("synthetic argument",fields[3]);
  r.workload=ProcessHandle.of(pid).orElseThrow();r.workStart=started(r.workload);assertNotEquals(r.helper.pid(),pid,"helper identity must differ from workload");
  System.out.printf("OWNED run=%s helper=%d helperStart=%s workload=%d workloadStart=%s%n",r.id,r.helper.pid(),r.helperStart,pid,r.workStart);
 }
 void stopAndRelease(OwnedRun r)throws Exception {
  if(r.released)return;StopOutcome outcome=r.supervisor.stop(r.id);System.out.println("OWNED stop run="+r.id+" outcome="+outcome.getClass().getSimpleName());
  assertInstanceOf(StopOutcome.Stopped.class,outcome,"owned helper stop must be confirmed");r.supervisor.release(r.id);r.released=true;
  if(r.workload!=null)r.workload.onExit().get(5,TimeUnit.SECONDS);
  if(r.helper!=null)r.helper.onExit().get(5,TimeUnit.SECONDS);
  if(r.workload!=null)assertFalse(r.workload.isAlive(),"owned workload must exit");
  if(r.helper!=null)assertFalse(r.helper.isAlive(),"owned helper must exit");
 }
 @AfterEach void cleanup()throws Exception {
  Throwable problem=null;
  for(OwnedRun r:owned)try{if(r.helper!=null&&!r.released)stopAndRelease(r);}catch(Throwable e){if(problem==null)problem=e;else problem.addSuppressed(e);}
  if(problem==null)for(Path root:sockets){assertTrue(root.toAbsolutePath().startsWith(Path.of("/tmp"))&&root.getFileName().toString().startsWith("amce-"));try(var paths=Files.walk(root)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
  if(problem!=null)throw new AssertionError("owned cleanup failed",problem);
 }
 @Test void unknownAndInvalidConfigurationNeverInventEntry(){
  var gate=new MemoryGate();var s=portable(gate);String id="catalog-"+UUID.randomUUID();assertTrue(s.startedEntry(id).isEmpty());
  var err=assertThrows(LaunchRefusedException.class,()->s.launch(id,spec("python3")));assertEquals(LaunchRefusedException.Reason.INVALID_LAUNCH_CONFIGURATION,err.reason());assertEquals(0,gate.prepares);assertTrue(s.startedEntry(id).isEmpty());
 }
 @Test @EnabledOnOs(OS.LINUX) void acceptedAbsoluteEntryIsBoundToItsRunAndOriginalHash()throws Exception {
  Path p=Path.of(PY);requireIdentity(p);var before=LaunchEntry.capture(PY).orElseThrow();var gate=new MemoryGate();var s=linux(gate);String id="catalog-"+UUID.randomUUID();var input=spec(PY);var r=begin(s,id,input);readWorkload(r);
  assertEquals(hash(input),gate.lastHash);assertEquals(1,gate.prepares);assertEquals(1,gate.running);assertEquals(PY,input.executable());
  var entry=s.startedEntry(id);assertTrue(entry.isPresent(),"accepted absolute workload entry must be published");assertEquals(p,entry.orElseThrow().path());assertEquals(p.toRealPath(),entry.orElseThrow().realPath());assertTrue(before.matches(entry.orElseThrow()));
  assertEquals(1,gate.prepares);assertTrue(s.startedEntry("catalog-"+UUID.randomUUID()).isEmpty());
 }
 @Test @EnabledOnOs(OS.LINUX) void naturalExitRetainsEntryUntilConfirmedStopAndRelease()throws Exception {
  requireIdentity(Path.of(PY));var gate=new MemoryGate();var s=linux(gate);String id="catalog-"+UUID.randomUUID();var r=begin(s,id,spec(PY));readWorkload(r);
  s.io(id).stdin().write(1);s.io(id).stdin().flush();r.workload.onExit().get(5,TimeUnit.SECONDS);assertFalse(r.workload.isAlive());System.out.println("OWNED natural exit run="+id);
  assertTrue(s.startedEntry(id).isPresent(),"accepted entry survives natural exit");assertEquals(0,gate.stopped);assertInstanceOf(StopOutcome.Stopped.class,s.stop(id));assertEquals(0,s.endFacts(id).exitCode());stopAndRelease(r);assertTrue(s.startedEntry(id).isEmpty());
 }
 @Test @EnabledOnOs(OS.LINUX) void bareAndRelativeExecutablesRemainUnknownEvenWhenWorkloadRuns()throws Exception {
  var gate=new MemoryGate();var s=linux(gate);Path link=temporary.resolve("relative-python");Files.createSymbolicLink(link,Path.of(PY));
  for(String executable:List.of("python3","./relative-python")){String id="catalog-"+UUID.randomUUID();var input=spec(executable);var r=begin(s,id,input);readWorkload(r);assertEquals(hash(input),gate.lastHash);assertTrue(s.startedEntry(id).isEmpty());stopAndRelease(r);}
  assertEquals(2,gate.prepares);assertEquals(2,gate.running);
 }
 @Test @EnabledOnOs(OS.LINUX) void changedSymlinkRevokesTheSameRunEntry()throws Exception {
  Path link=temporary.resolve("named-python");Files.createSymbolicLink(link,Path.of(PY));requireIdentity(link);var before=LaunchEntry.capture(link.toString()).orElseThrow();var gate=new MemoryGate();var s=linux(gate);String id="catalog-"+UUID.randomUUID();var r=begin(s,id,spec(link.toString()));readWorkload(r);
  var initial=s.startedEntry(id);Files.delete(link);Files.createSymbolicLink(link,Path.of("/bin/sh"));var after=s.startedEntry(id);
  assertAll(()->assertTrue(initial.isPresent(),"accepted link entry must exist"),()->assertTrue(initial.filter(before::matches).isPresent()),()->assertTrue(after.isEmpty(),"replaced link must revoke entry"));
 }
 @Test @EnabledOnOs(OS.LINUX) void denialUnspawnedAndAmbiguousPrepareNeverInventEntry()throws Exception {
  var gate=new MemoryGate();var s=linux(gate);String deniedId="catalog-"+UUID.randomUUID();gate.allowed=false;var denial=assertThrows(LaunchRefusedException.class,()->s.launch(deniedId,spec(PY)));assertEquals(LaunchRefusedException.Reason.ADMISSION_BLOCKED,denial.reason());assertEquals(0,gate.prepares);assertTrue(s.startedEntry(deniedId).isEmpty());
  gate.allowed=true;String ambiguous="catalog-"+UUID.randomUUID();gate.failPrepareAfterCommit=true;assertThrows(IllegalStateException.class,()->s.launch(ambiguous,spec(PY)));assertEquals(Phase.UNCERTAIN,gate.executions.get(ambiguous).phase());assertTrue(s.startedEntry(ambiguous).isEmpty());assertInstanceOf(StopOutcome.Unconfirmed.class,s.stop(ambiguous));gate.failPrepareAfterCommit=false;
  Path noexec=temporary.resolve("non-executable");Files.writeString(noexec,"synthetic");Files.setPosixFilePermissions(noexec,PosixFilePermissions.fromString("rw-------"));String failed="catalog-"+UUID.randomUUID();var r=new OwnedRun(failed,s);owned.add(r);Set<Long> previous=childIds();
  try{assertThrows(UncheckedIOException.class,()->s.launch(failed,spec(noexec.toString())));}finally{var helpers=ProcessHandle.current().children().filter(x->!previous.contains(x.pid())).toList();if(helpers.size()==1){r.helper=helpers.getFirst();r.helperStart=started(r.helper);}}assertNotNull(r.helper,"owned helper must be tracked");System.out.printf("OWNED unspawned run=%s helper=%d helperStart=%s%n",failed,r.helper.pid(),r.helperStart);assertTrue(s.startedEntry(failed).isEmpty());stopAndRelease(r);
 }
 @Test @EnabledOnOs(OS.LINUX) void independentRunsNeverBorrowOrRelaunchOnRead()throws Exception {
  requireIdentity(Path.of(PY));var gate=new MemoryGate();var s=linux(gate);String a="catalog-"+UUID.randomUUID(),b="catalog-"+UUID.randomUUID();var x=begin(s,a,spec(PY));readWorkload(x);var y=begin(s,b,spec("python3"));readWorkload(y);
  int prepares=gate.prepares,running=gate.running;var ea=s.startedEntry(a);var eb=s.startedEntry(b);s.startedEntry(a);assertAll(()->assertTrue(ea.isPresent(),"absolute run must publish"),()->assertTrue(eb.isEmpty(),"bare run must not borrow"),()->assertEquals(2,prepares),()->assertEquals(2,running),()->assertEquals(prepares,gate.prepares),()->assertEquals(running,gate.running));
 }
 @Test @EnabledOnOs(OS.LINUX) void recordRunningFailureKeepsStoppableHandleWithoutPublishedEntry()throws Exception {
  var gate=new MemoryGate();gate.failRunning=true;var s=linux(gate);String id="catalog-"+UUID.randomUUID();var r=new OwnedRun(id,s);owned.add(r);Set<Long> previous=childIds();
  try{assertThrows(IllegalStateException.class,()->s.launch(id,spec(PY)));}finally{var helpers=ProcessHandle.current().children().filter(x->!previous.contains(x.pid())).toList();if(helpers.size()==1){r.helper=helpers.getFirst();r.helperStart=started(r.helper);}}assertNotNull(r.helper,"owned helper must be tracked");readWorkload(r);assertTrue(s.startedEntry(id).isEmpty());assertEquals(Optional.of(true),s.present(id));stopAndRelease(r);
 }
    static final class MemoryGate implements ContainerExecutionGate {
        final Map<String, Execution> executions = new HashMap<>();
        boolean failFind, failStop, failRunning, failPrepareAfterCommit;
        boolean allowed = true; int prepares, running, stopped; String lastHash;
        @Override public Admission admission(LocalBinding binding) { return new Admission(allowed, "accepted", 1, 1); }
        @Override public Intent prepareLaunch(LocalBinding binding, String id, Kind kind, String hash) {
            prepares++; lastHash=hash; if (executions.containsKey(id)) throw new IllegalStateException("duplicate intent");
            Intent intent = new Intent(UUID.randomUUID().toString(), id, kind, "a".repeat(64), 1, binding.incarnation(), hash);
            executions.put(id, new Execution(id, Phase.UNCERTAIN, intent, null));
            if (failPrepareAfterCommit) throw new IllegalStateException("commit acknowledgement lost");
            return intent;
        }
        @Override public boolean recordNeverSubmitted(LocalBinding binding, String id) { return false; }
        @Override public void recordRunning(Intent intent) {
            running++; if (failRunning) throw new IllegalStateException("recordRunning acknowledgement lost");
            executions.put(intent.executionId(), new Execution(intent.executionId(), Phase.RUNNING, intent, null));
        }
        @Override public void recordStopped(Intent intent, StopFact fact) {
            stopped++; if (failStop) throw new IllegalStateException("database unavailable or maintenance frozen");
            assertEquals(StopBasis.HELPER_ECHILD, fact.basis());
            assertNotNull(fact.evidence());
            executions.put(intent.executionId(), new Execution(intent.executionId(), Phase.STOP_CONFIRMED, intent, fact));
        }
        @Override public Optional<Execution> find(String id) {
            if (failFind) throw new IllegalStateException("database unavailable");
            return Optional.ofNullable(executions.get(id));
        }
        @Override public List<Execution> unresolved() { return executions.values().stream().filter(e -> e.stop() == null).toList(); }
    }
}

package dev.agentsmaster.runner.catalog;

import dev.agentsmaster.adapter_api.driver.*;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.*;
import dev.agentsmaster.runtime.provider.*;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Actual probe/discovery consumers, controlled provider/driver/supervisor/store; no OS CLI or PG. */
@Timeout(12)
class ProcessCatalogMetadataTest {
 private static final JsonMapper JSON=JsonMapper.builder().build();
 private static final String ID="synthetic", SECRET="SYNTHETIC_METADATA_EXCEPTION_MARKER";
 private static final UUID PROJECT=UUID.fromString("11111111-1111-4111-8111-111111111111");
 private static final Duration BUDGET=Duration.ofSeconds(3);
 @TempDir Path temp;
 enum Mode { OK, PREP_NULL, PREP_THROW, LOOKUP_EMPTY, LOOKUP_THROW, VERIFY_EMPTY, VERIFY_THROW, PREP_DELAY, VERIFY_DELAY }
 private Path entry(String name)throws Exception {
  Path p=temp.resolve(name);Files.writeString(p,"synthetic entry\n");
  var named=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
  var real=Files.readAttributes(p.toRealPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
  assumeTrue(named.fileKey()!=null && real.fileKey()!=null,"positive binding requires fileKey");
  assertTrue(LaunchEntry.capture(p.toString()).isPresent(),"available file identity must capture");return p;
 }
 private static DriverSession.Catalog original() {
  var body=JSON.createObjectNode();body.putArray("models").addObject().put("id","m");body.putArray("thoughtLevels");
  return new DriverSession.Catalog(DriverSession.Catalog.SOURCE_SESSION,"old-provider-version",body);
 }
 private static final class Control {
  final List<String> events=new CopyOnWriteArrayList<>();final List<String> ids=new CopyOnWriteArrayList<>();
  final AtomicInteger prepared=new AtomicInteger(),verified=new AtomicInteger(),lookedUp=new AtomicInteger(),launched=new AtomicInteger(),submits=new AtomicInteger();
  final Map<String,LaunchSpec> specs=new ConcurrentHashMap<>(); final Map<String,LaunchEntry> entries=new ConcurrentHashMap<>();
  volatile Mode mode=Mode.OK; volatile boolean session,handshakeFailure,unconfirmed,noEntry; volatile String lookupId; volatile CountDownLatch initSeen=new CountDownLatch(1);
  volatile CompletableFuture<DriverHandshake> initHold; volatile long delayNanos; volatile LaunchSpec preparedSpec,launchedSpec;
 }
 private static final class FakeDriver implements AgentDriver {
  final Control c;FakeDriver(Control c){this.c=c;}
  public CompletionStage<DriverHandshake> initialize(){ c.events.add("initialize");c.initSeen.countDown();if(c.handshakeFailure)return CompletableFuture.failedFuture(new IllegalStateException("handshake_failed"));var held=c.initHold;return held==null?CompletableFuture.completedFuture(new DriverHandshake("fake","1","bridge-0.0.1",List.of(),null)):held; }
  public CompletionStage<DriverSession.Catalog> catalog(){c.events.add("catalog");return CompletableFuture.completedFuture(c.session?null:original());}
  public CompletionStage<DriverSession> openSession(SessionRequest r){c.events.add("session");return CompletableFuture.completedFuture(new DriverSession("session",DriverSession.Applied.UNOBSERVED,original()));}
  public CompletionStage<DeliveryEvidence> submit(TurnIntent t){c.submits.incrementAndGet();throw new AssertionError("probe must not submit");}
  public CompletionStage<DeliveryEvidence> answer(JsonNode n,JsonNode a){throw new UnsupportedOperationException();}
  public CompletionStage<Void> reject(JsonNode n,String code,String message){throw new UnsupportedOperationException();}
  public CompletionStage<InterruptResult> interrupt(){throw new UnsupportedOperationException();}
  public CompletionStage<Void> prepareClose(){c.events.add("prepareClose");return CompletableFuture.completedFuture(null);}
  public void close(){c.events.add("driverClose");}
 }
 private static class Legacy implements Provider {
  final Control c;final Path a,b;Legacy(Control c,Path a,Path b){this.c=c;this.a=a;this.b=b;}
  public ProviderDescriptor descriptor(){return new ProviderDescriptor(ID,ID,"fake","fake",List.of());}
  public LaunchSpec launchSpec(LaunchRequest r){c.events.add("spec");return new LaunchSpec(("second".equals(r.model())?b:a).toString(),List.of(),r.workingDirectory(),Map.of(),Duration.ofMillis(300));}
  public AgentDriver createDriver(RuntimeIo io,AgentSignalSink sink){return new FakeDriver(c);}
 }
 private static final class MetadataProvider extends Legacy {
  MetadataProvider(Control c,Path a,Path b){super(c,a,b);}
  public PreparedCatalogMetadata prepareCatalogMetadata(LaunchSpec spec){
   c.events.add("prepare");c.prepared.incrementAndGet();c.preparedSpec=spec;
   if(c.mode==Mode.PREP_DELAY) delay(c);
   if(c.mode==Mode.PREP_THROW)throw new IllegalStateException(SECRET);
   if(c.mode==Mode.PREP_NULL)return null;
   var before=LaunchEntry.capture(spec.executable()).orElseThrow();
   return accepted->{c.events.add("verify");c.verified.incrementAndGet();
    if(c.mode==Mode.VERIFY_DELAY)delay(c);
    if(c.mode==Mode.VERIFY_THROW)throw new IllegalStateException(SECRET);
    if(c.mode==Mode.VERIFY_EMPTY || accepted==null || !before.matches(accepted))return Optional.empty();
    return Optional.of(new CatalogMetadata("9.8.7",accepted.realPath()));};
  }
 }
 /** No file identity is fabricated: this provider tests only unknown-entry caller behaviour. */
 private static final class NoEntryProvider extends Legacy {
  NoEntryProvider(Control c,Path path){super(c,path,path);}
  public PreparedCatalogMetadata prepareCatalogMetadata(LaunchSpec spec){
   c.events.add("prepare");c.prepared.incrementAndGet();c.preparedSpec=spec;
   if(c.mode==Mode.PREP_DELAY)delay(c);
   if(c.mode==Mode.PREP_THROW)throw new IllegalStateException(SECRET);
   if(c.mode==Mode.PREP_NULL)return null;
   return ignored->{c.verified.incrementAndGet();throw new AssertionError("verify must not run without entry");};
  }
 }
 private static void delay(Control c){long start=System.nanoTime();try{new CountDownLatch(1).await(200,TimeUnit.MILLISECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}finally{c.delayNanos=System.nanoTime()-start;}}
 private static final class Supervisor implements ProcessSupervisor {
  final Control c;Supervisor(Control c){this.c=c;}
  public RunHandle launch(String id,LaunchSpec spec){c.events.add("launch");c.launched.incrementAndGet();c.ids.add(id);c.specs.put(id,spec);c.launchedSpec=spec;if(!c.noEntry)c.entries.put(id,LaunchEntry.capture(spec.executable()).orElseThrow());return new RunHandle(id,"unit-"+id,Instant.now(),null);}
  public Optional<LaunchEntry> startedEntry(String id){c.events.add("lookup");c.lookedUp.incrementAndGet();c.lookupId=id;assertTrue(c.specs.containsKey(id),"lookup must use actually launched UUID");if(c.mode==Mode.LOOKUP_THROW)throw new IllegalStateException(SECRET);return c.noEntry || c.mode==Mode.LOOKUP_EMPTY?Optional.empty():Optional.of(c.entries.get(id));}
  public StopOutcome stop(String id){c.events.add("stop");return c.unconfirmed?StopOutcome.unconfirmed("fixture"):StopOutcome.stopped(StopOutcome.Method.TERMINATE);}
  public EndFacts endFacts(String id){return EndFacts.unknown();}
  public RuntimeIo io(String id){return new RuntimeIo(){public OutputStream stdin(){return new ByteArrayOutputStream();}public InputStream stdout(){return InputStream.nullInputStream();}public InputStream stderr(){return InputStream.nullInputStream();}};}
  public void release(String id){c.events.add("release");}
 }
 private static final class Store implements ProviderCatalogDiscoveryService.CatalogStore {
  final Map<String,ProviderCatalogRepository.Catalog> rows=new ConcurrentHashMap<>();volatile boolean fail;
  public Optional<ProviderCatalogRepository.Catalog> catalog(String id,String context){return Optional.ofNullable(rows.get(id+context));}
  public void record(String id,String context,DriverSession.Catalog c){if(fail)throw new IllegalStateException(SECRET);rows.put(id+context,new ProviderCatalogRepository.Catalog(id,c.cliVersion(),c.source(),c.body(),Instant.now()));}
  public Optional<Path> projectDirectory(UUID id){return Optional.of(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath());}
  public boolean projectBusy(UUID id){return false;}
 }
 private ProcessCatalogProbe probe(Provider p,Control c){return new ProcessCatalogProbe(new ProviderRegistry(List.of(p)),new Supervisor(c));}
 private static ProviderCatalogDiscoveryService.Reading await(ProviderCatalogDiscoveryService s,UUID project,ProviderCatalogDiscoveryService.State target)throws Exception {
  long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);ProviderCatalogDiscoveryService.Reading r;
  do{r=s.read(ID,project,null);if(r.state()==target)return r;Thread.sleep(10);}while(System.nanoTime()<end);
  fail("deadline waiting for "+target+", actual="+r.state());return null;
 }
 private static boolean stackHas(String type,String method){return Thread.getAllStackTraces().values().stream().flatMap(Arrays::stream).anyMatch(x->x.getClassName().equals(type)&&x.getMethodName().equals(method));}
 private static void awaitWorkerDone()throws Exception {long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(stackHas("dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService","discover")){if(System.nanoTime()>end)fail("discovery worker did not settle");Thread.yield();}}
 private static void awaitPermitWaiter()throws Exception {long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(!stackHas("java.util.concurrent.Semaphore","tryAcquire")){if(System.nanoTime()>end)fail("second discovery never reached permit wait");Thread.yield();}}
 private static void sameOriginal(DriverSession.Catalog actual){var old=original();assertEquals(old.cliVersion(),actual.cliVersion());assertEquals(old.source(),actual.source());assertEquals(old.body(),actual.body());}
 private static void metadataOrder(Control c,DriverSession.Catalog result){
  assertEquals(1,c.prepared.get(),"prepare must actually execute");assertSame(c.preparedSpec,c.launchedSpec,"exact same frozen spec");
  assertEquals(1,c.lookedUp.get());assertEquals(1,c.verified.get());assertEquals("9.8.7",result.cliVersion());
  assertEquals(original().source(),result.source());assertEquals(original().body(),result.body());
  assertEquals(1,c.events.stream().filter("spec"::equals).count(),"one catalog spec");
  assertTrue(c.events.indexOf("prepare")<c.events.indexOf("launch"));assertTrue(c.events.indexOf("launch")<c.events.indexOf("lookup"));
  assertTrue(c.events.contains("initialize"),"initialize actually occurred");assertTrue(c.events.contains(c.session?"session":"catalog"),"catalog result actually observed");
  assertTrue(c.events.indexOf("initialize")<c.events.indexOf("lookup"));
  assertTrue(c.events.indexOf(c.session?"session":"catalog")<c.events.indexOf("lookup"),"catalog result must precede lookup");
  assertTrue(c.events.indexOf("lookup")<c.events.indexOf("verify"));assertTrue(c.events.indexOf("verify")<c.events.indexOf("release"));
  assertTrue(c.events.indexOf("prepareClose")<c.events.indexOf("stop"));assertTrue(c.events.indexOf("stop")<c.events.indexOf("driverClose"));assertTrue(c.events.indexOf("driverClose")<c.events.indexOf("release"));
  assertTrue(c.ids.getFirst().startsWith("catalog-"));assertEquals(0,c.submits.get());
 }
 @Test void portableLegacyProviderReadyAndGetAreSideEffectFree()throws Exception {
  var c=new Control();c.noEntry=true;var store=new Store();var path=temp.resolve("synthetic-cli");
  try(var service=new ProviderCatalogDiscoveryService(store,probe(new Legacy(c,path,path),c),Clock.systemUTC())){
   assertEquals(ProviderCatalogDiscoveryService.State.NOT_OBSERVED,service.read(ID,PROJECT,null).state());assertEquals(0,c.launched.get());
   service.refresh(ID,PROJECT,null);var r=await(service,PROJECT,ProviderCatalogDiscoveryService.State.READY);
   assertEquals("old-provider-version",r.catalog().cliVersion());assertEquals(original().source(),r.catalog().source());assertEquals(original().body(),r.catalog().body());
   int launches=c.launched.get();service.read(ID,PROJECT,null);assertEquals(launches,c.launched.get());
  }
 }
 @Test void portableNullAndThrowingPreparationReallyRunAndLeaveCatalogSafe()throws Exception {
  Path path=temp.resolve("synthetic-cli");
  assertAll("both prepare failures must really run",List.of(Mode.PREP_NULL,Mode.PREP_THROW).stream().map(mode->(org.junit.jupiter.api.function.Executable)()->{
   var c=new Control();c.noEntry=true;c.mode=mode;var result=probe(new NoEntryProvider(c,path),c).probe(ID,temp,null,BUDGET);
   assertAll(mode.toString(),()->assertEquals(1,c.prepared.get(),"prepare reached"),()->sameOriginal(result),()->assertEquals(1,c.launched.get()),()->assertEquals(0,c.verified.get()),()->assertFalse(result.toString().contains(SECRET)));
  }));
 }
 @Test void portableEmptyStartedEntryUsesThisProbeIdAndNeverVerifies()throws Exception {
  var c=new Control();c.noEntry=true;var result=probe(new NoEntryProvider(c,temp.resolve("synthetic-cli")),c).probe(ID,temp,null,BUDGET);
  assertAll(()->assertEquals(1,c.prepared.get(),"prepare reached"),()->assertEquals(1,c.lookedUp.get(),"lookup reached"),
   ()->assertEquals(c.ids.getFirst(),c.lookupId,"exact launched catalog id"),()->assertEquals(0,c.verified.get()),()->sameOriginal(result),()->assertEquals(1,c.launched.get()));
 }
 @Test void portablePreparationConsumesBudgetBeforeAnyLaunch()throws Exception {
  var c=new Control();c.noEntry=true;c.mode=Mode.PREP_DELAY;RuntimeException failure=null;
  try{probe(new NoEntryProvider(c,temp.resolve("synthetic-cli")),c).probe(ID,temp,null,Duration.ofMillis(80));}catch(RuntimeException observed){failure=observed;}
  var ending=failure;
  assertAll(()->assertNotNull(ending,"expired preparation must fail"),()->assertEquals(1,c.prepared.get(),"prepare really ran"),
   ()->assertTrue(c.delayNanos>=TimeUnit.MILLISECONDS.toNanos(150),"actual delay reached"),()->assertEquals(0,c.launched.get(),"must not launch after budget"));
 }
 @Test void legacyDefaultAndGetRemainSideEffectFree()throws Exception {
  var c=new Control();var p=new Legacy(c,entry("a"),entry("b"));var store=new Store();
  try(var service=new ProviderCatalogDiscoveryService(store,probe(p,c),Clock.systemUTC())){
   assertEquals(ProviderCatalogDiscoveryService.State.NOT_OBSERVED,service.read(ID,PROJECT,null).state());assertEquals(0,c.launched.get());
   service.refresh(ID,PROJECT,null);var r=await(service,PROJECT,ProviderCatalogDiscoveryService.State.READY);
   assertEquals("old-provider-version",r.catalog().cliVersion());assertEquals(original().source(),r.catalog().source());assertEquals(original().body(),r.catalog().body());
   int n=c.launched.get();service.read(ID,PROJECT,null);assertEquals(n,c.launched.get());
  }
 }
 @Test void listedPathPreparesThenBindsExactLaunchedSpecAndId()throws Exception {var c=new Control();var p=new MetadataProvider(c,entry("a"),entry("b"));var r=probe(p,c).probe(ID,temp,null,BUDGET);metadataOrder(c,r);assertFalse(c.events.contains("session"));}
 @Test void sessionPathPreparesThenBindsExactLaunchedSpecAndId()throws Exception {var c=new Control();c.session=true;var p=new MetadataProvider(c,entry("a"),entry("b"));var r=probe(p,c).probe(ID,temp,null,BUDGET);metadataOrder(c,r);assertTrue(c.events.contains("session"));}
 @Test void absentAndBrokenPreparationsLeaveProtocolCatalogUntouched()throws Exception {
  Path a=entry("a"),b=entry("b");for(var mode:List.of(Mode.PREP_NULL,Mode.PREP_THROW)){var c=new Control();c.mode=mode;var r=probe(new MetadataProvider(c,a,b),c).probe(ID,temp,null,BUDGET);assertEquals(1,c.prepared.get(),"prepare must actually be reached: "+mode);sameOriginal(r);assertEquals(0,c.verified.get());assertEquals(1,c.launched.get());}
 }
 @Test void missingOrFailingEntryAndVerificationDoNotCorruptCatalog()throws Exception {
  Path a=entry("a"),b=entry("b");for(var mode:List.of(Mode.LOOKUP_EMPTY,Mode.LOOKUP_THROW,Mode.VERIFY_EMPTY,Mode.VERIFY_THROW)){var c=new Control();c.mode=mode;var r=probe(new MetadataProvider(c,a,b),c).probe(ID,temp,null,BUDGET);assertEquals(1,c.prepared.get(),"prepare reached "+mode);assertEquals(1,c.lookedUp.get(),"lookup reached "+mode);assertEquals(mode==Mode.LOOKUP_EMPTY||mode==Mode.LOOKUP_THROW?0:1,c.verified.get());sameOriginal(r);assertFalse(r.toString().contains(SECRET));}
 }
 @Test void separateProbesUseDistinctSpecsAndIds()throws Exception {
  var c=new Control();var p=new MetadataProvider(c,entry("a"),entry("b"));var probe=probe(p,c);
  var first=probe.probe(ID,temp,"first",BUDGET);var second=probe.probe(ID,temp,"second",BUDGET);
  assertEquals(2,c.prepared.get());assertEquals(2,c.lookedUp.get());assertEquals(2,c.verified.get());assertNotEquals(c.ids.get(0),c.ids.get(1));
  assertNotEquals(c.specs.get(c.ids.get(0)).executable(),c.specs.get(c.ids.get(1)).executable());assertEquals("9.8.7",first.cliVersion());assertEquals("9.8.7",second.cliVersion());
 }
 @Test void readyProjectsVerifiedMetadataWithoutInventingOtherFacts()throws Exception {
  var c=new Control();Path a=entry("a"),b=entry("b");var store=new Store();try(var s=new ProviderCatalogDiscoveryService(store,probe(new MetadataProvider(c,a,b),c),Clock.systemUTC())){
   assertNull(s.read(ID,PROJECT,null).catalog());assertEquals(0,c.launched.get());s.refresh(ID,PROJECT,null);var r=await(s,PROJECT,ProviderCatalogDiscoveryService.State.READY);
   assertEquals("9.8.7",r.catalog().cliVersion());assertEquals("package-metadata",r.diagnostics().cliVersionSource());assertEquals(a.toRealPath().toString(),r.diagnostics().executablePath());
   assertNull(r.diagnostics().errorCode());assertNull(r.diagnostics().runtimeUser());assertNull(r.diagnostics().configHome());assertNull(r.diagnostics().profile());assertNull(r.diagnostics().persistenceRoot());
   int n=c.launched.get();s.read(ID,PROJECT,null);assertEquals(n,c.launched.get());
  }
 }
 @Test void storeFailureKeepsOldCatalogAndDoesNotPublishNewAttemptFacts()throws Exception {
  var c=new Control();Path a=entry("a"),b=entry("b");var store=new Store();try(var s=new ProviderCatalogDiscoveryService(store,probe(new MetadataProvider(c,a,b),c),Clock.systemUTC())){
   s.refresh(ID,PROJECT,null);var ready=await(s,PROJECT,ProviderCatalogDiscoveryService.State.READY);var old=ready.catalog();awaitWorkerDone();store.fail=true;
   s.refresh(ID,PROJECT,null);var failed=await(s,PROJECT,ProviderCatalogDiscoveryService.State.FAILED);
   assertAll(()->assertEquals("9.8.7",old.cliVersion(),"first success bound metadata"),()->assertEquals(old,failed.catalog()),
    ()->assertNull(failed.diagnostics().cliVersionSource()),()->assertNull(failed.diagnostics().executablePath()),()->assertFalse(failed.error().contains(SECRET)),()->assertEquals(2,c.launched.get()));
  }
 }
 @Test void loadingRetainsLastCompletedDiagnosticsUntilNextAttemptCompletes()throws Exception {
  var c=new Control();Path a=entry("a"),b=entry("b");var gate=new CompletableFuture<DriverHandshake>();try(var s=new ProviderCatalogDiscoveryService(new Store(),probe(new MetadataProvider(c,a,b),c),Clock.systemUTC())){
   s.refresh(ID,PROJECT,null);var ready=await(s,PROJECT,ProviderCatalogDiscoveryService.State.READY);awaitWorkerDone();c.initSeen=new CountDownLatch(1);c.initHold=gate;
   try{s.refresh(ID,PROJECT,null);assertTrue(c.initSeen.await(3,TimeUnit.SECONDS));var loading=s.read(ID,PROJECT,null);assertEquals(ProviderCatalogDiscoveryService.State.LOADING,loading.state());assertEquals(ready.diagnostics(),loading.diagnostics());assertEquals("package-metadata",loading.diagnostics().cliVersionSource());}
   finally{gate.complete(new DriverHandshake("fake","1","bridge-0.0.1",List.of(),null));}
   await(s,PROJECT,ProviderCatalogDiscoveryService.State.READY);
  }
 }
 @Test void unconfirmedStopRetainsPermitAndOldCatalogUntilReconciled()throws Exception {
  var c=new Control();Path a=entry("a"),b=entry("b");var store=new Store();UUID other=UUID.fromString("22222222-2222-4222-8222-222222222222");
  try(var s=new ProviderCatalogDiscoveryService(store,probe(new MetadataProvider(c,a,b),c),Clock.systemUTC())){
   try {s.refresh(ID,PROJECT,null);var ready=await(s,PROJECT,ProviderCatalogDiscoveryService.State.READY);var old=ready.catalog();awaitWorkerDone();
    c.unconfirmed=true;s.refresh(ID,PROJECT,null);var failed=await(s,PROJECT,ProviderCatalogDiscoveryService.State.FAILED);awaitWorkerDone();
    assertEquals(old,failed.catalog());assertNull(failed.diagnostics().cliVersionSource());assertNull(failed.diagnostics().executablePath());assertEquals(2,c.launched.get());
    assertEquals(1,c.events.stream().filter("release"::equals).count(),"unconfirmed attempt must not release");
    s.refresh(ID,other,null);awaitPermitWaiter();assertEquals(2,c.launched.get(),"pending stop retains global permit");
    c.unconfirmed=false;await(s,other,ProviderCatalogDiscoveryService.State.READY);assertEquals(3,c.launched.get());
    assertEquals("9.8.7",old.cliVersion(),"previous READY must already bind metadata");
   }finally{c.unconfirmed=false;}
  }
 }
 @Test void failedHandshakeStaysFailedAndStillStops()throws Exception {
  var c=new Control();c.handshakeFailure=true;var p=new MetadataProvider(c,entry("a"),entry("b"));assertThrows(IllegalStateException.class,()->probe(p,c).probe(ID,temp,null,BUDGET));
  assertTrue(c.events.contains("stop"));assertTrue(c.events.contains("release"));assertEquals(0,c.verified.get());
 }
 @Test void exhaustedPreparationBudgetDoesNotStartAProcess()throws Exception {
  var c=new Control();c.mode=Mode.PREP_DELAY;var p=new MetadataProvider(c,entry("a"),entry("b"));
  assertThrows(IllegalStateException.class,()->probe(p,c).probe(ID,temp,null,Duration.ofMillis(80)));
  assertEquals(1,c.prepared.get());assertTrue(c.delayNanos>=TimeUnit.MILLISECONDS.toNanos(150));assertEquals(0,c.launched.get());
 }
 @Test void exhaustedVerificationBudgetCannotReturnLateSuccess()throws Exception {
  var c=new Control();c.mode=Mode.VERIFY_DELAY;var p=new MetadataProvider(c,entry("a"),entry("b"));
  assertThrows(IllegalStateException.class,()->probe(p,c).probe(ID,temp,null,Duration.ofMillis(80)));
  assertEquals(1,c.verified.get());assertTrue(c.delayNanos>=TimeUnit.MILLISECONDS.toNanos(150));assertTrue(c.events.contains("stop"));assertTrue(c.events.contains("release"));
 }
}

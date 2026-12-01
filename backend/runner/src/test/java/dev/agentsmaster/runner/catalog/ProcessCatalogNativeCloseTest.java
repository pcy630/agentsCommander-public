package dev.agentsmaster.runner.catalog;

import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.adapter_api.driver.*;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.*;
import dev.agentsmaster.runtime.provider.*;
import java.io.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ProcessCatalogNativeCloseTest {
 static final class D implements AgentDriver {
  final List<String> events; final CompletableFuture<Void> closeStage=new CompletableFuture<>(); final CountDownLatch entered=new CountDownLatch(1); volatile boolean fail;
  D(List<String> e){events=e;}
  public CompletionStage<DriverHandshake> initialize(){events.add("initialize");return fail?CompletableFuture.failedFuture(new IllegalStateException("synthetic")):CompletableFuture.completedFuture(new DriverHandshake("fake","1","1",List.of(),null));}
  public CompletionStage<DriverSession.Catalog> catalog(){return CompletableFuture.completedFuture(new DriverSession.Catalog(DriverSession.Catalog.SOURCE_MODEL_LIST,"1",JsonMapper.builder().build().createObjectNode()));}
  public CompletionStage<Void> prepareClose(){events.add("prepareClose");entered.countDown();return closeStage;}
  public CompletionStage<DriverSession> openSession(SessionRequest r){throw new AssertionError("unexpected session");}
  public CompletionStage<DeliveryEvidence> submit(TurnIntent r){events.add("submit");throw new AssertionError("probe must not submit");}
  public CompletionStage<DeliveryEvidence> answer(JsonNode a,JsonNode b){throw new UnsupportedOperationException();}
  public CompletionStage<Void> reject(JsonNode a,String b,String c){throw new UnsupportedOperationException();}
  public CompletionStage<InterruptResult> interrupt(){throw new UnsupportedOperationException();}
  public void close(){events.add("driver.close");}
 }
 static final class S implements ProcessSupervisor {
  final List<String> events; volatile boolean unconfirmed; S(List<String> e){events=e;}
  public RunHandle launch(String id,LaunchSpec spec){events.add("launch");return new RunHandle(id,"fake",Instant.now(),null);}
  public RuntimeIo io(String id){return new RuntimeIo(){public OutputStream stdin(){return OutputStream.nullOutputStream();}public InputStream stdout(){return InputStream.nullInputStream();}public InputStream stderr(){return InputStream.nullInputStream();}};}
  public StopOutcome stop(String id){events.add("stop");return unconfirmed?StopOutcome.unconfirmed("synthetic"):StopOutcome.stopped(StopOutcome.Method.TERMINATE);}
  public EndFacts endFacts(String id){return EndFacts.unknown();} public void release(String id){events.add("release");}
 }
 static final class P implements Provider {final D d;P(D d){this.d=d;}public ProviderDescriptor descriptor(){return new ProviderDescriptor("fake","fake","fake","fake",List.of());}public LaunchSpec launchSpec(LaunchRequest r){return new LaunchSpec("fake",List.of(),r.workingDirectory(),Map.of(),Duration.ofSeconds(1));}public AgentDriver createDriver(RuntimeIo io,AgentSignalSink sink){return d;}}
 static void runCase(boolean fail,boolean unconfirmed)throws Exception {
  var events=new CopyOnWriteArrayList<String>();var d=new D(events);d.fail=fail;var s=new S(events);s.unconfirmed=unconfirmed;var probe=new ProcessCatalogProbe(new ProviderRegistry(List.of(new P(d))),s);AtomicReference<Throwable> error=new AtomicReference<>();AtomicReference<DriverSession.Catalog> result=new AtomicReference<>();
  Thread t=Thread.ofPlatform().start(()->{try{result.set(probe.probe("fake",Path.of(".").toAbsolutePath(),null,Duration.ofSeconds(3)));}catch(Throwable e){error.set(e);}});
  try{assertTrue(d.entered.await(2,TimeUnit.SECONDS));assertFalse(events.contains("stop"));assertFalse(events.contains("driver.close"));assertFalse(events.contains("release"));assertFalse(events.contains("submit"));d.closeStage.complete(null);t.join(3000);assertFalse(t.isAlive());assertTrue(events.indexOf("prepareClose")<events.indexOf("stop"));assertTrue(events.indexOf("stop")<events.indexOf("driver.close"));
   if(unconfirmed){var pending=assertInstanceOf(PendingProbeCleanup.class,error.get());assertFalse(events.contains("release"));assertFalse(pending.reconcile());s.unconfirmed=false;assertTrue(pending.reconcile());assertTrue(events.indexOf("driver.close")<events.indexOf("release"));}
   else {assertTrue(events.indexOf("driver.close")<events.indexOf("release"));if(fail)assertInstanceOf(IllegalStateException.class,error.get());else{assertNull(error.get());assertNotNull(result.get());}}
   System.out.println("CASE handshakeFail="+fail+" unconfirmed="+unconfirmed+" events="+events);
  } finally{d.closeStage.complete(null);t.join(3000);assertFalse(t.isAlive());}
 }
 @Test void successfulProbeWaitsForNativeClose()throws Exception{runCase(false,false);}
 @Test void failedHandshakeStillWaitsForNativeClose()throws Exception{runCase(true,false);}
 @Test void unconfirmedStopRetainsUntilReconcile()throws Exception{runCase(false,true);}
}

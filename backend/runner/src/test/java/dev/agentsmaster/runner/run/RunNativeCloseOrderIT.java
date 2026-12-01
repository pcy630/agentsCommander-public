package dev.agentsmaster.runner.run;
import dev.agentsmaster.persistence.testkit.OrdinaryRunFixture;
import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.adapter_api.*;
import dev.agentsmaster.adapter_api.driver.*;
import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.*;
import dev.agentsmaster.runner.decision.LiveDrivers;
import dev.agentsmaster.runner.queue.*;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.*;
import dev.agentsmaster.runtime.provider.*;
import java.io.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RunNativeCloseOrderIT {
 static final JsonMapper JSON=JsonMapper.builder().build();static JdbcTemplate admin,jdbc;static DriverManagerDataSource ds;static String schema;
 @TempDir Path dir; RunJournal journal;TaskRunRepository runs;ProjectRepository projects;DecisionRepository decisions;JdbcRunQueue queue;RunControlGate gate;LiveDrivers drivers;UUID project,conversation;
 @BeforeAll static void database(){String url=required("AGENTSMASTER_TEST_JDBC_URL"),user=required("AGENTSMASTER_TEST_JDBC_USER"),pass=required("AGENTSMASTER_TEST_JDBC_PASSWORD");admin=new JdbcTemplate(new DriverManagerDataSource(url,user,pass));schema="nativeclose_"+UUID.randomUUID().toString().replace("-","");admin.execute("create schema "+schema);ds=new DriverManagerDataSource(url+(url.contains("?")?"&":"?")+"currentSchema="+schema,user,pass);jdbc=new JdbcTemplate(ds);Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).load().migrate();}
 @AfterAll static void drop(){if(schema!=null)admin.execute("drop schema "+schema+" cascade");}
 static String required(String n){String s=System.getenv(n);if(s==null||s.isBlank())throw new IllegalStateException(n+" missing");return s;}
 @BeforeEach void init(){journal=new RunJournal(jdbc,new TransactionTemplate(new DataSourceTransactionManager(ds)));runs=new TaskRunRepository(jdbc);projects=new ProjectRepository(jdbc);decisions=new DecisionRepository(jdbc);queue=new JdbcRunQueue(jdbc,runs,new TransactionTemplate(new DataSourceTransactionManager(ds)));gate=new RunControlGate();drivers=new LiveDrivers();project=UUID.randomUUID();conversation=UUID.randomUUID();projects.insert(project,"synthetic",dir.toAbsolutePath().toString(),null,"fixture",null);new OrdinaryRunFixture(jdbc).conversation(conversation,project,"fixture","synthetic",null);jdbc.update("update conversation set execution_state='LEGACY' where conversation_id=?",conversation);}
 UUID reserve(){return new OrdinaryRunFixture(jdbc).reserve(journal, project,conversation,"synthetic",JSON.createObjectNode().put("providerId","fixture").put("model","m-1").put("approvalPolicy","on-request"),"key-"+UUID.randomUUID(),"run-"+UUID.randomUUID()).runId();}
 static final class D implements AgentDriver {final List<String> events;final CompletableFuture<Void> closeStage=new CompletableFuture<>();final CountDownLatch entered=new CountDownLatch(1);volatile AgentSignalSink sink;volatile boolean fail;final AtomicBoolean early=new AtomicBoolean();
 D(List<String> e){events=e;}public CompletionStage<DriverHandshake> initialize(){events.add("initialize");return fail?CompletableFuture.failedFuture(new IllegalStateException("synthetic")):CompletableFuture.completedFuture(new DriverHandshake("fixture","1","1",List.of("m-1"),"m-1"));}
 public CompletionStage<DriverSession> openSession(SessionRequest r){return CompletableFuture.completedFuture(new DriverSession("session",DriverSession.Applied.UNOBSERVED));}
 public CompletionStage<DeliveryEvidence> submit(TurnIntent i){events.add("submit");Thread.ofVirtual().start(()->{sink.accept(DriverSignal.of(new AgentSignal(AgentSignalType.TURN_COMPLETED,SignalOwner.DRIVER,Instant.now(),JSON.createObjectNode().put("nativeTurnId","turn-1").put("detail","ok"))));sink.accept(DriverSignal.closed(EofState.CLEAN));});return CompletableFuture.completedFuture(DeliveryEvidence.nativeAck("turn-1"));}
 public CompletionStage<Void> prepareClose(){events.add("prepareClose");entered.countDown();return closeStage;}public CompletionStage<InterruptResult> interrupt(){events.add("interrupt");return CompletableFuture.completedFuture(InterruptResult.requested("synthetic"));}public void close(){if(!closeStage.isDone())early.set(true);events.add("driver.close");}
 public CompletionStage<DeliveryEvidence> answer(JsonNode a,JsonNode b){throw new UnsupportedOperationException();}public CompletionStage<Void> reject(JsonNode a,String b,String c){throw new UnsupportedOperationException();}}
 static final class S implements ProcessSupervisor{final List<String> events;volatile boolean unconfirmed;volatile TaskRunRepository runs;volatile D driver;S(List<String> e){events=e;}public RunHandle launch(String id,LaunchSpec s){events.add("launch");return new RunHandle(id,"fake",Instant.now(),null);}public RuntimeIo io(String id){return new RuntimeIo(){public OutputStream stdin(){return OutputStream.nullOutputStream();}public InputStream stdout(){return InputStream.nullInputStream();}public InputStream stderr(){return InputStream.nullInputStream();}};}public StopOutcome stop(String id){if(driver!=null&&!driver.closeStage.isDone())driver.early.set(true);events.add("stop");return unconfirmed?StopOutcome.unconfirmed("synthetic"):StopOutcome.stopped(StopOutcome.Method.TERMINATE);}public EndFacts endFacts(String id){return EndFacts.unknown();}public void release(String id){var r=runs.find(UUID.fromString(id)).orElseThrow();if(!r.terminal()||!r.stopped())throw new AssertionError("release without durable facts");events.add("release");}}
 static final class P implements Provider{final D d;P(D d){this.d=d;}public ProviderDescriptor descriptor(){return new ProviderDescriptor("fixture","Fixture","fixture","fixture",List.of());}public LaunchSpec launchSpec(LaunchRequest r){return new LaunchSpec("fixture",List.of(),r.workingDirectory(),Map.of(),Duration.ofSeconds(1));}public AgentDriver createDriver(RuntimeIo io,AgentSignalSink sink){d.sink=sink;return d;}}
 RunCleanupService cleanup(S s){return new RunCleanupService(RunCleanupService.Store.of(runs,journal),s,gate,()->{},id->true,drivers::find);}
 void dispatch(boolean handshakeFail)throws Exception{UUID id=reserve();var events=new CopyOnWriteArrayList<String>();var d=new D(events);d.fail=handshakeFail;var s=new S(events);s.runs=runs;s.driver=d;var c=cleanup(s);var dispatcher=new RunDispatcher(runs,projects,new ConversationRepository(jdbc),journal,decisions,new ProviderRegistry(List.of(new P(d))),s,drivers,Clock.systemUTC(),gate,c,new AttachmentRepository(jdbc),dir);var entry=queue.claimNext(project,1).orElseThrow();var err=new AtomicReference<Throwable>();Thread t=Thread.ofPlatform().start(()->{try{dispatcher.run(entry);}catch(Throwable x){err.set(x);}});
 try{assertTrue(d.entered.await(4,TimeUnit.SECONDS),"did not reach native prepareClose");assertFalse(events.contains("driver.close"),events.toString());assertFalse(events.contains("stop"),events.toString());d.closeStage.complete(null);t.join(9000);assertFalse(t.isAlive());assertNull(err.get());var row=runs.find(id).orElseThrow();assertTrue(row.terminal());assertTrue(row.stopped());assertEquals(handshakeFail?RunEndReason.FAILED:RunEndReason.COMPLETED,row.endReason());assertTrue(events.indexOf("prepareClose")<events.indexOf("driver.close"));assertTrue(events.indexOf("prepareClose")<events.indexOf("stop"));assertTrue(events.contains("release"));assertFalse(d.early.get(),"a concurrent consumer crossed the still-pending native close");System.out.println("CASE events="+events);}finally{d.closeStage.complete(null);t.join(9000);assertFalse(t.isAlive());}}
 @Test void dispatcherNormalTerminalWaitsForNativeClose()throws Exception{dispatch(false);}
 @Test void dispatcherHandshakeFailureWaitsForNativeClose()throws Exception{dispatch(true);}
 @Test void userStopWaitsForNativeCloseAndUnconfirmedRetries()throws Exception{UUID id=reserve();assertTrue(runs.markStarted(id));var events=new CopyOnWriteArrayList<String>();var d=new D(events);drivers.bind(id,d);var s=new S(events);s.runs=runs;s.driver=d;s.unconfirmed=true;var c=cleanup(s);var stopper=new RunStopService(runs,drivers,gate,c);var outcome=new AtomicReference<RunStopService.Outcome>();var err=new AtomicReference<Throwable>();Thread t=Thread.ofPlatform().start(()->{try{outcome.set(stopper.stop(id));}catch(Throwable x){err.set(x);}});
 try{assertTrue(d.entered.await(4,TimeUnit.SECONDS));assertEquals(List.of("interrupt","prepareClose"),events);var pending=runs.find(id).orElseThrow();assertEquals(TaskRunRepository.STOPPING,pending.state());assertNull(pending.stoppedAt());assertFalse(events.contains("release"));d.closeStage.complete(null);t.join(9000);assertFalse(t.isAlive());assertNull(err.get());assertEquals(RunStopService.Outcome.UNCONFIRMED,outcome.get());assertTrue(c.isPending(id));assertNull(runs.find(id).orElseThrow().stoppedAt());assertFalse(events.contains("release"));s.unconfirmed=false;c.retryNow(id);var row=runs.find(id).orElseThrow();assertTrue(row.terminal());assertTrue(row.stopped());assertEquals(RunEndReason.CANCELLED,row.endReason());assertFalse(c.isPending(id));assertTrue(events.indexOf("interrupt")<events.indexOf("prepareClose"));assertTrue(events.indexOf("prepareClose")<events.indexOf("stop"));assertTrue(events.contains("release"));assertFalse(d.early.get(),"a concurrent consumer crossed the still-pending native close");System.out.println("CASE events="+events);}finally{d.closeStage.complete(null);t.join(9000);assertFalse(t.isAlive());}}
}

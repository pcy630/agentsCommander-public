package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.runner.catalog.ProcessCatalogProbe;
import dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.EndFacts;
import dev.agentsmaster.runtime.process.LaunchRefusedException;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.process.RunHandle;
import dev.agentsmaster.runtime.process.StopOutcome;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.api.ApiView;
import dev.agentsmaster.web.api.ProviderController;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;


import dev.agentsmaster.runtime.process.LaunchEntry;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Real DSH Java consumer chain with synthetic ACP wire and controlled runtime/store. */
@Timeout(value=12,unit=TimeUnit.SECONDS,threadMode=Timeout.ThreadMode.SEPARATE_THREAD)
public class DshCatalogMetadataConsumerTest {
 private static final JsonMapper JSON=JsonMapper.builder().build();
 private static final UUID PROJECT=UUID.fromString("11111111-2222-3333-4444-555555555555");
 private static final UUID OTHER_PROJECT=UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
 private static final String PRIVATE_MARKER="SYNTHETIC_PRIVATE_METADATA_MARKER";
 private static final String MODEL_A="[\"synthetic\",\"model-a\"]",MODEL_B="[\"synthetic\",\"model-b\"]";
 @TempDir Path temporaryDirectory;
    private enum Mode { OK, LAUNCH, INITIALIZE, CATALOG, EMPTY }

    private static final class MutableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-10-31T04:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }

    private static final class QuietInput extends InputStream {
        private final CountDownLatch ended = new CountDownLatch(1);
        @Override
        public int read() {
            try { ended.await(); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            return -1;
        }
        @Override public void close() { ended.countDown(); }
    }

    /** Server responses are synthetic; request serialization and all consumer projection are real. */
    private static final class Wire extends OutputStream {
        private final Mode mode;
        private final QuietInput input = new QuietInput();
        private final List<String> methods = new CopyOnWriteArrayList<>();
        private volatile DshDriver driver;

        Wire(Mode mode) { this.mode = mode; }

        @Override
        public void write(int value) throws IOException { write(new byte[] {(byte) value}); }

        @Override
        public void write(byte[] bytes, int offset, int count) {
            JsonNode request = JSON.readTree(new String(bytes, offset, count, StandardCharsets.UTF_8));
            String method = request.path("method").asString("");
            methods.add(method);
            var reply = JSON.createObjectNode().put("jsonrpc", "2.0").set("id", request.path("id"));
            if ((mode == Mode.INITIALIZE && method.equals("initialize"))
                || (mode == Mode.CATALOG && method.equals("session/new"))) {
                reply.putObject("error").put("code", -32603).put("message", PRIVATE_MARKER)
                    .put("data", PRIVATE_MARKER);
            } else if (method.equals("initialize")) {
                var result = reply.putObject("result").put("protocolVersion", 1);
                result.putObject("agentInfo").put("name", "synthetic-bridge").put("version", "0.0.1");
            } else if (method.equals("session/new") || method.equals("session/set_config_option")) {
                reply.set("result", receipt(mode == Mode.EMPTY));
            } else if (method.equals("session/close")) {
                reply.putObject("result");
            } else {
                return;
            }
            driver.receive(reply.toString());
        }
    }

    private static JsonNode receipt(boolean empty) {
        var root = JSON.createObjectNode().put("sessionId", "synthetic-b4-session");
        var options = root.putArray("configOptions");
        var model = options.addObject().put("id", "model").put("category", "model")
            .put("type", "select").put("currentValue", MODEL_A);
        var groups = model.putArray("options");
        if (!empty) {
            var leaves = groups.addObject().put("group", "synthetic").putArray("options");
            leaves.addObject().put("value", MODEL_A).put("name", "model-a");
            leaves.addObject().put("value", MODEL_B).put("name", "model-b");
        }
        var effort = options.addObject().put("id", "reasoning_effort").put("category", "thought_level")
            .put("type", "select").put("currentValue", "");
        var levels = effort.putArray("options");
        if (!empty) {
            levels.addObject().put("value", "").put("name", "Default");
            levels.addObject().put("value", "high").put("name", "High");
        }
        return root;
    }


 private static final class Supervisor implements ProcessSupervisor {
  volatile Mode mode=Mode.OK;volatile boolean omitEntry,blockLaunch;
  volatile CountDownLatch entered=new CountDownLatch(1),continueLaunch=new CountDownLatch(1);
  final List<Wire> wires=new CopyOnWriteArrayList<>();final Map<String,LaunchEntry> entries=new ConcurrentHashMap<>();
  final AtomicInteger launches=new AtomicInteger(),releases=new AtomicInteger(),lookups=new AtomicInteger();
  volatile Wire current;volatile String launchedId,lookupId;volatile LaunchSpec launchSpec;
  public RunHandle launch(String id,LaunchSpec spec){
   launches.incrementAndGet();launchedId=id;launchSpec=spec;entered.countDown();
   try{if(blockLaunch&&!continueLaunch.await(3,TimeUnit.SECONDS))throw new IllegalStateException("fixture_launch_barrier_timeout");}
   catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
   if(!omitEntry)entries.put(id,LaunchEntry.capture(spec.executable()).orElseThrow());
   current=new Wire(mode);wires.add(current);return new RunHandle(id,"synthetic-unit",Instant.now(),null);
  }
  public Optional<LaunchEntry> startedEntry(String id){lookups.incrementAndGet();lookupId=id;assertEquals(launchedId,id);return omitEntry?Optional.empty():Optional.ofNullable(entries.get(id));}
  public RuntimeIo io(String id){Wire wire=current;return new RuntimeIo(){public InputStream stdout(){return wire.input;}public InputStream stderr(){return InputStream.nullInputStream();}public OutputStream stdin(){return wire;}};}
  public StopOutcome stop(String id){return StopOutcome.stopped(StopOutcome.Method.TERMINATE);}
  public EndFacts endFacts(String id){return EndFacts.unknown();}
  public void release(String id){releases.incrementAndGet();}
 }
 private static final class Store implements ProviderCatalogDiscoveryService.CatalogStore {
  final Map<String,ProviderCatalogRepository.Catalog> rows=new ConcurrentHashMap<>();final Path cwd;final MutableClock clock;
  Store(Path cwd,MutableClock clock){this.cwd=cwd;this.clock=clock;}
  public Optional<ProviderCatalogRepository.Catalog> catalog(String id,String context){return Optional.ofNullable(rows.get(id+"\0"+context));}
  public void record(String id,String context,DriverSession.Catalog c){rows.put(id+"\0"+context,new ProviderCatalogRepository.Catalog(id,c.cliVersion(),c.source(),c.body().deepCopy(),clock.instant()));}
  public Optional<Path> projectDirectory(UUID id){return PROJECT.equals(id)||OTHER_PROJECT.equals(id)?Optional.of(cwd):Optional.empty();}
  public boolean projectBusy(UUID id){return false;}
 }
 private static final class Harness implements AutoCloseable {
  final Path root,cwd,entry,manifest;final String previousProperty;final MutableClock clock=new MutableClock();
  final Supervisor supervisor=new Supervisor();final AtomicInteger prepares=new AtomicInteger();final Store store;
  final ProviderCatalogDiscoveryService service;final ProviderController controller;
  Harness(Path owned)throws Exception {
   root=Files.createTempDirectory(owned,"synthetic-package-");cwd=Files.createDirectory(root.resolve("project"));
   Path pkg=Files.createDirectory(root.resolve("package"));Path lib=Files.createDirectory(pkg.resolve("lib"));entry=lib.resolve("bin.js");Files.writeString(entry,"// synthetic package declaration entry\n");manifest=pkg.resolve("package.json");
   Files.writeString(manifest,"{\"name\":\"@deepseek-ai/dsh\",\"version\":\"1.2.3\",\"bin\":{\"dsh\":\"lib/bin.js\"}}");
   previousProperty=System.getProperty(DshProfile.EXECUTABLE_KEY);System.setProperty(DshProfile.EXECUTABLE_KEY,entry.toAbsolutePath().toString());
   store=new Store(cwd,clock);DshProvider real=new DshProvider(new DshProfile(clock));
   Provider wrapped=new Provider(){
    public ProviderDescriptor descriptor(){return real.descriptor();}
    public LaunchSpec launchSpec(LaunchRequest request){return real.launchSpec(request);}
    public LaunchSpec catalogLaunchSpec(Path path,String model){return real.catalogLaunchSpec(path,model);}
    public PreparedCatalogMetadata prepareCatalogMetadata(LaunchSpec spec){prepares.incrementAndGet();return real.prepareCatalogMetadata(spec);}
    public AgentDriver createDriver(RuntimeIo io,AgentSignalSink sink){DshDriver d=(DshDriver)real.createDriver(io,sink);supervisor.current.driver=d;return d;}
   };
   var registry=new ProviderRegistry(List.of(wrapped));service=new ProviderCatalogDiscoveryService(store,new ProcessCatalogProbe(registry,supervisor),clock,Duration.ofMinutes(10),Duration.ofSeconds(3));
   JdbcTemplate lookup=new JdbcTemplate(){@Override @SuppressWarnings("unchecked") public <T> List<T> query(String sql,RowMapper<T> mapper,Object... args){
    if(sql.startsWith("select * from project")&&(PROJECT.equals(args[0])||OTHER_PROJECT.equals(args[0])))return List.of((T)new ProjectRepository.Project((UUID)args[0],"synthetic",cwd.toString(),null,null,null,null));throw new AssertionError("unexpected project query");}};
   controller=new ProviderController(registry,new ProjectRepository(lookup),service);
  }
  void positivePrerequisite()throws Exception {var a=Files.readAttributes(entry,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);var b=Files.readAttributes(entry.toRealPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);assumeTrue(a.fileKey()!=null&&b.fileKey()!=null,"positive metadata requires independent fileKey");assertTrue(LaunchEntry.capture(entry.toString()).isPresent());}
  ApiView.ProviderCatalogView read(UUID project){return controller.catalog("dsh",project,null);}
  void refresh(UUID project){assertEquals(202,controller.refresh("dsh","synthetic-csrf",new ProviderController.CatalogRefresh(project,null)).getStatusCode().value());}
  ApiView.ProviderCatalogView await(UUID project,String state)throws Exception {
   long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);ApiView.ProviderCatalogView v;
   do{v=read(project);if(v.state().equals(state)){while(workerActive()){if(System.nanoTime()>deadline)throw new AssertionError("discovery did not settle");Thread.yield();}return v;}Thread.sleep(4);}while(System.nanoTime()<deadline);throw new AssertionError("expected "+state+" got "+v.state());
  }
  boolean workerActive(){return Thread.getAllStackTraces().values().stream().flatMap(java.util.Arrays::stream).anyMatch(x->x.getClassName().equals("dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService")&&x.getMethodName().equals("discover"));}
  public void close(){
   supervisor.continueLaunch.countDown();try{service.close();for(Wire w:supervisor.wires){try{if(w.driver!=null)w.driver.close();}finally{w.input.close();}}}
   finally{if(previousProperty==null)System.clearProperty(DshProfile.EXECUTABLE_KEY);else System.setProperty(DshProfile.EXECUTABLE_KEY,previousProperty);}
  }
 }
 private static JsonNode json(ApiView.ProviderCatalogView view){JsonNode j=JSON.readTree(JSON.writeValueAsString(view));assertFalse(j.toString().contains(PRIVATE_MARKER));return j;}
 private static void unknown(JsonNode j){assertFalse(j.hasNonNull("cliVersion"));JsonNode d=j.path("diagnostics");assertFalse(d.hasNonNull("cliVersionSource"));assertFalse(d.hasNonNull("executablePath"));}
 private static void sequence(Harness h,int n){assertEquals(n,h.supervisor.wires.size());for(Wire w:h.supervisor.wires)assertEquals(List.of("initialize","session/new","session/close"),w.methods);}
 private static void readyFacts(Harness h,ApiView.ProviderCatalogView v)throws Exception {
  JsonNode j=json(v);assertEquals("READY",j.path("state").asString());assertEquals("1.2.3",j.path("cliVersion").asString());assertEquals("session",j.path("source").asString());
  JsonNode d=j.path("diagnostics");assertEquals("package-metadata",d.path("cliVersionSource").asString());assertEquals(h.entry.toRealPath().toString(),d.path("executablePath").asString());
  for(String s:List.of("runtimeUser","configHome","profile","persistenceRoot"))assertFalse(d.hasNonNull(s),s);
  assertEquals(2,v.models().size());assertTrue(v.models().stream().anyMatch(e->e.id().equals(MODEL_A)));assertTrue(v.models().stream().anyMatch(e->e.id().equals(MODEL_B)));assertTrue(v.thoughtLevels().stream().anyMatch(e->e.id().equals("")));
  assertEquals(h.supervisor.launchedId,h.supervisor.lookupId);assertTrue(h.supervisor.launchedId.startsWith("catalog-"));assertEquals(h.entry.toString(),h.supervisor.launchSpec.executable());
 }
 @Test void getAndUnknownEntryArePortableWithoutFileIdentity()throws Exception {
  try(Harness h=new Harness(temporaryDirectory)){h.supervisor.omitEntry=true;JsonNode initial=json(h.read(PROJECT));assertEquals("NOT_OBSERVED",initial.path("state").asString());assertFalse(initial.hasNonNull("cliVersion"));assertFalse(initial.hasNonNull("diagnostics"));assertEquals(0,h.supervisor.launches.get());
   h.refresh(PROJECT);var v=h.await(PROJECT,"READY");unknown(json(v));assertEquals("session",v.source());assertEquals(1,h.prepares.get());assertEquals(1,h.supervisor.lookups.get());assertEquals(h.supervisor.launchedId,h.supervisor.lookupId);sequence(h,1);
   int launched=h.supervisor.launches.get();json(h.read(PROJECT));assertEquals(launched,h.supervisor.launches.get());assertEquals("NOT_OBSERVED",h.read(OTHER_PROJECT).state());}
 }
 @Test void validPackageProjectsThroughRealDriverAndPublicJson()throws Exception {
  try(Harness h=new Harness(temporaryDirectory)){h.positivePrerequisite();h.refresh(PROJECT);var v=h.await(PROJECT,"READY");readyFacts(h,v);assertEquals(1,h.prepares.get());assertEquals(1,h.supervisor.releases.get());sequence(h,1);}
 }
 @Test void mutationAfterPreparationMakesRealReaderRejectMetadata()throws Exception {
  try(Harness h=new Harness(temporaryDirectory)){h.positivePrerequisite();h.supervisor.blockLaunch=true;
   try{h.refresh(PROJECT);assertTrue(h.supervisor.entered.await(3,TimeUnit.SECONDS));assertEquals(1,h.prepares.get());Files.writeString(h.manifest,"{\"name\":\"@deepseek-ai/dsh\",\"version\":\"4.5.6\",\"bin\":{\"dsh\":\"lib/bin.js\"},\"description\":\""+PRIVATE_MARKER+"\"}");}
   finally{h.supervisor.continueLaunch.countDown();}
   var v=h.await(PROJECT,"READY");unknown(json(v));assertEquals("session",v.source());assertEquals(2,v.models().size());assertEquals(1,h.supervisor.lookups.get());assertEquals(h.supervisor.launchedId,h.supervisor.lookupId);sequence(h,1);}
 }
 private void failureAfterSuccess(Mode mode,String errorCode)throws Exception {
  try(Harness h=new Harness(temporaryDirectory)){h.positivePrerequisite();h.refresh(PROJECT);var old=h.await(PROJECT,"READY");readyFacts(h,old);JsonNode first=json(old);Instant observed=old.observedAt();
   h.clock.now=h.clock.now.plus(Duration.ofMinutes(11));h.supervisor.mode=mode;h.refresh(PROJECT);var failed=h.await(PROJECT,"FAILED");JsonNode j=json(failed);
   assertEquals("1.2.3",j.path("cliVersion").asString());assertEquals(observed,failed.observedAt());assertEquals(first.path("models"),j.path("models"));assertEquals(first.path("thoughtLevels"),j.path("thoughtLevels"));assertEquals("session",j.path("source").asString());
   assertTrue(failed.stale());JsonNode d=j.path("diagnostics");assertEquals(errorCode,d.path("errorCode").asString());assertEquals(h.clock.instant(),Instant.parse(d.path("checkedAt").asString()));assertTrue(Instant.parse(d.path("checkedAt").asString()).isAfter(Instant.parse(first.path("diagnostics").path("checkedAt").asString())));assertFalse(d.hasNonNull("cliVersionSource"));assertFalse(d.hasNonNull("executablePath"));assertEquals(2,h.supervisor.launches.get());assertEquals(2,h.supervisor.releases.get());
   var methods=h.supervisor.wires.get(1).methods;assertTrue(methods.contains("initialize"));assertEquals(mode==Mode.CATALOG,methods.contains("session/new"));
  }
 }
 @Test void handshakeFailurePreservesOldVersionButClearsAttemptSource()throws Exception {failureAfterSuccess(Mode.INITIALIZE,"provider_handshake_failed");}
 @Test void catalogFailurePreservesOldVersionButClearsAttemptSource()throws Exception {failureAfterSuccess(Mode.CATALOG,"catalog_discovery_failed");}
 @Test void laterUnknownEntryDoesNotBorrowPriorVersionOrOtherScope()throws Exception {
  try(Harness h=new Harness(temporaryDirectory)){h.positivePrerequisite();h.refresh(PROJECT);var first=h.await(PROJECT,"READY");readyFacts(h,first);h.clock.now=h.clock.now.plus(Duration.ofMinutes(1));h.supervisor.omitEntry=true;h.refresh(PROJECT);var second=h.await(PROJECT,"READY");unknown(json(second));assertEquals("session",second.source());assertEquals(2,second.models().size());assertEquals(h.clock.instant(),second.observedAt());
   var other=json(h.read(OTHER_PROJECT));assertEquals("NOT_OBSERVED",other.path("state").asString());assertFalse(other.hasNonNull("diagnostics"));int n=h.supervisor.launches.get();json(h.read(PROJECT));assertEquals(n,h.supervisor.launches.get());assertEquals(2,n);sequence(h,2);}
 }
}

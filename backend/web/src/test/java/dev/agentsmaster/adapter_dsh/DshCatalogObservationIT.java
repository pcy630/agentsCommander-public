package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.persistence.TaskRunRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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

@Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class DshCatalogObservationIT {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PRIVATE_MARKER = "SYNTHETIC_PRIVATE_ONLY";
    private static final String MODEL_A = "[\"synthetic\",\"model-a\"]";
    private static final String MODEL_B = "[\"synthetic\",\"model-b\"]";
    private static JdbcTemplate admin, jdbc;
    private static String schema;
    @TempDir Path temporaryDirectory;
    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL"), user = required("AGENTSMASTER_TEST_JDBC_USER"), password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        String own = "dsh_empty_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + own); schema = own;
        var ds = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + own, user, password);
        jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).schemas(own).defaultSchema(own).load().migrate();
        System.out.println("TEST_SCHEMA created=true migrations=applied");
    }
    @AfterAll static void cleanupSchema() {
        if (admin != null && schema != null) { assertTrue(schema.matches("dsh_empty_[0-9a-f]{32}")); admin.execute("drop schema " + schema + " cascade"); System.out.println("TEST_SCHEMA dropped=true"); }
    }
    private static String required(String name) {
        String value=System.getenv(name); assertNotNull(value, name+" must be configured"); assertFalse(value.isBlank(), name+" must be configured"); return value;
    }
    private static JsonNode publicJson(ApiView.ProviderCatalogView view) {
        JsonNode value=JSON.readTree(JSON.writeValueAsString(view)); assertFalse(value.toString().contains(PRIVATE_MARKER)); return value;
    }
    @Test void explicitEmptyObservationPersistsAndReadsWithoutBorrowing() throws Exception {
        try (var h=new Harness(temporaryDirectory)) {
            var before=h.read(h.project); assertEquals("NOT_OBSERVED",before.state()); assertNull(before.observedAt());
            assertEquals(0,h.supervisor.launches.get()); assertEquals(0,h.rowCount(h.project));
            assertEquals("NOT_OBSERVED",h.read(h.other).state()); assertEquals(0,h.supervisor.launches.get());
            h.supervisor.mode=Mode.EMPTY; h.refresh(h.project); var view=h.awaitSettled(h.project); h.assertProbeCounts(1);
            var row=h.catalogs.find("dsh",h.project.toString()); JsonNode json=publicJson(view);
            System.out.println("EMPTY_FRESH state="+view.state()+" row_present="+row.isPresent()+" launches="+h.supervisor.launches+" stops="+h.supervisor.stops+" releases="+h.supervisor.releases);
            assertEquals(0,h.rowCount(h.other)); assertEquals("NOT_OBSERVED",h.read(h.other).state()); assertEquals(1,h.supervisor.launches.get());
            System.out.println("EMPTY_OTHER scope_unobserved=true rows=0 extra_launches=0");
            assertTrue(row.isPresent(),"explicit empty model/effort arrays must be persisted as an observation");
            assertEquals("READY",view.state()); assertNotNull(view.observedAt()); assertEquals(1,h.rowCount(h.project));
            assertTrue(row.get().body().path("models").isArray()); assertTrue(row.get().body().path("models").isEmpty());
            assertTrue(row.get().body().path("thoughtLevels").isArray()); assertTrue(row.get().body().path("thoughtLevels").isEmpty());
            assertTrue(view.models().isEmpty()); assertTrue(view.thoughtLevels().isEmpty()); assertEquals(row.get().observedAt(),view.observedAt());
            assertEquals("READY",json.path("state").asString()); assertTrue(json.path("models").isArray()); assertTrue(json.path("models").isEmpty());
            assertTrue(json.path("thoughtLevels").isArray()); assertTrue(json.path("thoughtLevels").isEmpty()); assertEquals("session",json.path("source").asString());
            assertEquals(JSON.readTree(JSON.writeValueAsString(row.get().observedAt())),json.path("observedAt"));
            assertNull(view.cliVersion()); assertEquals("session",view.source()); assertEquals(0,h.rowCount(h.other));
            assertEquals("NOT_OBSERVED",h.read(h.other).state()); assertEquals(1,h.supervisor.launches.get());
        }
    }
    @Test void explicitEmptyReplacesEarlierObservedModels() throws Exception {
        try (var h=new Harness(temporaryDirectory)) {
            h.refresh(h.project); var old=h.awaitSettled(h.project); h.assertProbeCounts(1); assertEquals("READY",old.state()); assertEquals(2,old.models().size());
            var before=h.catalogs.find("dsh",h.project.toString()).orElseThrow(); assertEquals(2,before.body().path("models").size()); assertEquals("session",before.source()); assertNull(before.cliVersion());
            h.supervisor.mode=Mode.EMPTY; h.refresh(h.project); var replaced=h.awaitSettled(h.project); h.assertProbeCounts(2);
            var row=h.catalogs.find("dsh",h.project.toString()).orElseThrow(); var json=publicJson(replaced);
            System.out.println("EMPTY_REPLACE state="+replaced.state()+" model_count="+row.body().path("models").size()+" launches="+h.supervisor.launches+" stops="+h.supervisor.stops+" releases="+h.supervisor.releases);
            assertTrue(row.body().path("models").isArray()); assertEquals(0,row.body().path("models").size(),"explicit empty must replace previous nonempty models");
            assertTrue(row.body().path("thoughtLevels").isArray()); assertEquals(0,row.body().path("thoughtLevels").size());
            assertEquals("READY",replaced.state()); assertTrue(replaced.models().isEmpty()); assertTrue(replaced.thoughtLevels().isEmpty());
            assertEquals(0,json.path("models").size()); assertEquals("session",json.path("source").asString());
            assertEquals(JSON.readTree(JSON.writeValueAsString(row.observedAt())),json.path("observedAt"));
            assertEquals("session",row.source()); assertNull(row.cliVersion()); assertEquals(row.observedAt(),replaced.observedAt());
        }
    }
    @Test void missingModelOptionIsUnobservedOnFreshScope() throws Exception {
        try (var h=new Harness(temporaryDirectory)) {
            h.supervisor.mode=Mode.MISSING; h.refresh(h.project); var view=h.awaitSettled(h.project); h.assertProbeCounts(1);
            System.out.println("MISSING_FRESH state="+view.state()+" error="+view.error()+" rows="+h.rowCount(h.project));
            assertEquals("FAILED",view.state()); assertEquals("catalog_not_reported",view.error()); assertNull(view.observedAt());
            assertEquals(0,h.rowCount(h.project)); assertTrue(h.catalogs.find("dsh",h.project.toString()).isEmpty());
            assertEquals("NOT_OBSERVED",h.read(h.other).state()); assertEquals(1,h.supervisor.launches.get()); publicJson(view);
        }
    }
    @Test void missingModelOptionPreservesEarlierObservationAndPublishesNewCheck() throws Exception {
        try (var h=new Harness(temporaryDirectory)) {
            h.refresh(h.project); var before=h.awaitSettled(h.project); h.assertProbeCounts(1); assertEquals("READY",before.state());
            var row=h.catalogs.find("dsh",h.project.toString()).orElseThrow(); var body=row.body().deepCopy(); var observed=row.observedAt();
            assertNotNull(before.diagnostics()); var checked=before.diagnostics().checkedAt(); h.clock.now=h.clock.now.plus(Duration.ofMinutes(11));
            h.supervisor.mode=Mode.MISSING; h.refresh(h.project); var failed=h.awaitSettled(h.project); h.assertProbeCounts(2);
            var after=h.catalogs.find("dsh",h.project.toString()).orElseThrow(); var json=publicJson(failed);
            System.out.println("MISSING_RETAIN state="+failed.state()+" error="+failed.error()+" old_models="+after.body().path("models").size()+" retained="+observed.equals(after.observedAt()));
            assertEquals("FAILED",failed.state()); assertEquals("catalog_not_reported",failed.error()); assertEquals(body,after.body()); assertEquals(observed,after.observedAt());
            assertEquals(observed,failed.observedAt()); assertEquals(before.models(),failed.models()); assertNotNull(failed.diagnostics());
            assertTrue(failed.diagnostics().checkedAt().isAfter(checked)); assertEquals("FAILED",json.path("state").asString());
            assertNotNull(json.path("diagnostics").path("checkedAt").asString(null)); assertEquals("session",failed.source()); assertNull(failed.cliVersion());
            assertEquals(JSON.readTree(JSON.writeValueAsString(after.observedAt())),json.path("observedAt"));
            assertEquals(after.body().path("models").size(),json.path("models").size()); assertEquals("session",json.path("source").asString());
        }
    }
    private enum Mode { OK, LAUNCH, INITIALIZE, CATALOG, EMPTY, MISSING }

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
                reply.set("result", receipt(mode));
            } else if (method.equals("session/close")) {
                reply.putObject("result");
            } else {
                return;
            }
            driver.receive(reply.toString());
        }
    }

    private static JsonNode receipt(Mode mode) {
        boolean empty = mode == Mode.EMPTY;
        var root = JSON.createObjectNode().put("sessionId", "synthetic-b4-session");
        if (mode == Mode.MISSING) return root;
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
        private volatile Mode mode = Mode.OK;
        private volatile boolean confirmed = true;
        private volatile Wire current;
        private final List<Wire> wires = new CopyOnWriteArrayList<>();
        private final AtomicInteger launches = new AtomicInteger();
        private final AtomicInteger stops = new AtomicInteger();
        private final AtomicInteger releases = new AtomicInteger();

        @Override
        public RunHandle launch(String id, LaunchSpec spec) {
            launches.incrementAndGet();
            if (mode == Mode.LAUNCH) {
                throw new LaunchRefusedException(
                    LaunchRefusedException.Reason.INVALID_LAUNCH_CONFIGURATION, PRIVATE_MARKER);
            }
            current = new Wire(mode);
            wires.add(current);
            return new RunHandle(id, "synthetic-unit", Instant.now(), null);
        }

        @Override
        public RuntimeIo io(String id) {
            Wire wire = current;
            return new RuntimeIo() {
                @Override public InputStream stdout() { return wire.input; }
                @Override public InputStream stderr() { return InputStream.nullInputStream(); }
                @Override public OutputStream stdin() { return wire; }
            };
        }

        @Override
        public StopOutcome stop(String id) {
            stops.incrementAndGet();
            return confirmed ? StopOutcome.stopped(StopOutcome.Method.TERMINATE)
                : StopOutcome.unconfirmed("synthetic stop unconfirmed");
        }

        @Override public EndFacts endFacts(String id) { return EndFacts.unknown(); }
        @Override public void release(String id) { releases.incrementAndGet(); }
    }

    private static final class Harness implements AutoCloseable {
        final Path owned,cwd; final UUID project=UUID.randomUUID(),other=UUID.randomUUID();
        final MutableClock clock=new MutableClock(); final Supervisor supervisor=new Supervisor();
        final ProviderCatalogRepository catalogs=new ProviderCatalogRepository(jdbc);
        final ProjectRepository projects=new ProjectRepository(jdbc);
        final TaskRunRepository runs=new TaskRunRepository(jdbc);
        final ProviderCatalogDiscoveryService service; final ProviderController controller;
        Harness(Path owned) throws IOException {
            this.owned=owned.toAbsolutePath().normalize(); cwd=Files.createTempDirectory(this.owned,"project-").toAbsolutePath();
            Path first=Files.createDirectories(cwd.resolve("first")),second=Files.createDirectories(cwd.resolve("second"));
            projects.insert(project,"synthetic-"+project,first.toString(),null,"dsh",null);
            projects.insert(other,"synthetic-"+other,second.toString(),null,"dsh",null);
            DshProvider real=new DshProvider(new DshProfile(clock));
            Provider wrapped=new Provider() {
                public ProviderDescriptor descriptor(){return real.descriptor();}
                public LaunchSpec launchSpec(LaunchRequest request){return real.launchSpec(request);}
                public AgentDriver createDriver(RuntimeIo io,AgentSignalSink sink){DshDriver driver=(DshDriver)real.createDriver(io,sink);supervisor.current.driver=driver;return driver;}
            };
            var registry=new ProviderRegistry(List.of(wrapped));
            var store=ProviderCatalogDiscoveryService.CatalogStore.jdbc(catalogs,projects,runs);
            service=new ProviderCatalogDiscoveryService(store,new ProcessCatalogProbe(registry,supervisor),clock,Duration.ofMinutes(10),Duration.ofSeconds(3));
            controller=new ProviderController(registry,projects,service);
        }
        ApiView.ProviderCatalogView read(UUID id){return controller.catalog("dsh",id,null);}
        void refresh(UUID id){assertEquals(202,controller.refresh("dsh","synthetic-csrf",new ProviderController.CatalogRefresh(id,null)).getStatusCode().value());}
        int rowCount(UUID id){return jdbc.queryForObject("select count(*) from provider_model_catalog where provider_id=? and context_key=?",Integer.class,"dsh",id.toString());}
        ApiView.ProviderCatalogView awaitSettled(UUID id) throws Exception {
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(6);
            do {
                var entries=ProviderCatalogDiscoveryService.class.getDeclaredField("entries");entries.setAccessible(true);
                Object entry=((Map<?,?>)entries.get(service)).get("dsh\0"+id);
                if(entry!=null){var probing=entry.getClass().getDeclaredField("probing");probing.setAccessible(true);synchronized(entry){if(!probing.getBoolean(entry))return read(id);}}
                Thread.sleep(4);
            } while(System.nanoTime()<deadline);
            throw new AssertionError("actual refresh did not settle");
        }
        void assertProbeCounts(int count){
            assertEquals(count,supervisor.launches.get());assertEquals(count,supervisor.stops.get());assertEquals(count,supervisor.releases.get());
            for(Wire wire:supervisor.wires){assertTrue(wire.methods.contains("initialize"));assertTrue(wire.methods.contains("session/new"));assertTrue(wire.methods.contains("session/close"));assertFalse(wire.methods.contains("session/prompt"));}
        }
        public void close() throws IOException {
            try {service.close();} finally {
                for(Wire wire:supervisor.wires){try{if(wire.driver!=null)wire.driver.close();}finally{wire.input.close();}}
                Path actual=cwd.toRealPath(),root=owned.toRealPath();assertTrue(actual.startsWith(root)&&!actual.equals(root));
                try(var paths=Files.walk(actual)){for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(path);}
            }
        }
    }
}

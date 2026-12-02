package dev.agentsmaster.web;

import dev.agentsmaster.domain.workflow.WorkflowFoundation.*;
import dev.agentsmaster.domain.workflow.WorkflowStateService;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.workflow.WorkflowFormatGateRepository;
import dev.agentsmaster.persistence.workflow.WorkflowJcs;
import dev.agentsmaster.persistence.workflow.WorkflowInboxCapacity;
import dev.agentsmaster.persistence.workflow.WorkflowInboxCapacity.Limits;
import dev.agentsmaster.persistence.workflow.WorkflowMailboxStore;
import dev.agentsmaster.persistence.workflow.WorkflowProjectRepository;
import dev.agentsmaster.persistence.workflow.WorkflowReadRepository;
import dev.agentsmaster.persistence.workflow.WorkflowRepository;
import dev.agentsmaster.persistence.workflow.WorkflowWriterContext;
import dev.agentsmaster.web.workflow.WorkflowCommandConfiguration;
import dev.agentsmaster.web.workflow.WorkflowCommandController;
import dev.agentsmaster.web.workflow.WorkflowProjectController;
import dev.agentsmaster.web.workflow.WorkflowReadController;
import dev.agentsmaster.web.workflow.WorkflowReadService;
import dev.agentsmaster.persistence.workflow.authority.JdbcSessionHostSessionAuthority;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.session.web.http.CookieHttpSessionIdResolver;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.util.ContentCachingResponseWrapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static dev.agentsmaster.domain.workflow.WorkflowModel.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real loopback HTTP, production session/CSRF boundary and guarded dedicated PostgreSQL. */
class WorkflowCommandHttpIT {
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    static final AtomicBoolean registrationEnabled=new AtomicBoolean(true);
    static final AtomicBoolean qualified=new AtomicBoolean(true), loseWake=new AtomicBoolean(false);
    static final AtomicInteger wakes=new AtomicInteger();
    static volatile java.util.concurrent.CountDownLatch responseReady,clientDisconnected;
    static final String CSRF="fixture-csrf-token";
    static JdbcTemplate admin,jdbc;
    static DriverManagerDataSource data;
    static TransactionTemplate tx;
    static JdbcIndexedSessionRepository sessions;
    static WorkflowMailboxStore store;
    static String schema,origin,applicationName;
    static Path work,key;
    static Tomcat tomcat;
    static int port;
    static UUID legacyProject, legacyDraft;
    static final String LEGACY_DRAFT_TITLE = "Draft saved before the project list migration";
    UUID project,goal,grant,budget,workflow,host,profile,binding,actor,task,attempt;
    int baseEvent,baseOutbox;
    long baseSeq;
    String cookie;

    @Configuration(proxyBeanMethods=false) @EnableWebMvc
    public static class TestMvc {
        @Bean WorkflowCommandConfiguration.Policy workflowPolicy(org.springframework.beans.factory.ListableBeanFactory beans) {
            return new WorkflowCommandConfiguration.Policy() {
                @Override public WorkflowMailboxStore.HostPolicy current() {
                    return new WorkflowMailboxStore.HostPolicy(qualified.get(), qualified.get());
                }
                @Override public WorkflowMailboxStore.RegistrationPolicy registration() {
                    // An enabled DRAFT route reads the real registration policy independently of execution Q.
                    return new dev.agentsmaster.web.workflow.WorkflowQualificationPolicy(
                        registrationEnabled.get(), null, null, beans, jdbc).registration();
                }
            };
        }
        @Bean WorkflowCommandController commands(WorkflowCommandConfiguration.Policy policy) {
            return new WorkflowCommandController(store, policy);
        }
        @Bean WorkflowProjectController projectWorkflows() {
            return new WorkflowProjectController(new WorkflowProjectRepository(jdbc, tx,
                new JdbcSessionHostSessionAuthority(jdbc), new WorkflowFormatGateRepository(jdbc),
                WorkflowWriterContext.bootstrap(jdbc)));
        }
        @Bean WorkflowReadController workflowReads(WorkflowCommandConfiguration.Policy policy) {
            var repository = new WorkflowReadRepository(jdbc, tx.getTransactionManager());
            return new WorkflowReadController(new WorkflowReadService(repository, policy, Clock.systemUTC(),
                WorkflowWriterContext.bootstrap(jdbc).hostId().toString(), 300));
        }
    }

    @BeforeAll static void setupDatabaseAndServer() throws Exception {
        var env=System.getenv(); String url=env.get("AGENTSMASTER_TEST_JDBC_URL"), user=env.get("AGENTSMASTER_TEST_JDBC_USER"), password=env.get("AGENTSMASTER_TEST_JDBC_PASSWORD");
        var target = dev.agentsmaster.runner.workflow.testkit.DedicatedDatabaseGuard.preflight(System.getenv());
        org.junit.jupiter.api.Assertions.assertTrue(target.allowed(), target.reason());
        assertEquals("am_integration",user); assertNotNull(password);
        var adminData=new DriverManagerDataSource(url,user,password);
        try(Connection c=adminData.getConnection(); var st=c.createStatement(); var rs=st.executeQuery("select current_database(),current_user,rolsuper,current_setting('server_version') from pg_roles where rolname=current_user")) {
            assertTrue(rs.next()); assertEquals("am_integration",rs.getString(1)); assertEquals("am_integration",rs.getString(2));
            assertFalse(rs.getBoolean(3)); assertTrue(rs.getString(4).startsWith("18.6"));
        }
        admin=new JdbcTemplate(adminData); schema="be102_"+UUID.randomUUID().toString().replace("-","");
        assertTrue(schema.matches("be102_[0-9a-f]{32}")); admin.execute("create schema "+schema);
        applicationName="be102_"+UUID.randomUUID().toString().replace("-","");
        data=new DriverManagerDataSource(url+"?currentSchema="+schema+"&ApplicationName="+applicationName,user,password); jdbc=new JdbcTemplate(data);
        var migrations = Flyway.configure().dataSource(data).schemas(schema).defaultSchema(schema);
        migrations.target("58").load().migrate();
        seedLegacyDraft();
        migrations.target("latest").load().migrate();
        tx=new TransactionTemplate(new DataSourceTransactionManager(data)); sessions=new JdbcIndexedSessionRepository(jdbc,tx);
        work=Files.createDirectories(Path.of("target","workflow-http",schema).toAbsolutePath());
        key=Files.createTempFile("be102-fixture-key-",".bin"); Files.write(key,TotpService.random(32));
        if(Files.getFileStore(key).supportsFileAttributeView("posix"))
            Files.setPosixFilePermissions(key,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        try(ServerSocket socket=new ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))) { port=socket.getLocalPort(); }
        origin="http://127.0.0.1:"+port;
        startServer();
    }

    private static void seedLegacyDraft() {
        legacyProject = id();
        legacyDraft = id();
        UUID goal = id(), grant = id(), budget = id();
        new ProjectRepository(jdbc).insert(legacyProject, "legacy fixture", "/fixture/" + legacyProject,
            null, "codex", null);
        jdbc.update("insert into wf_goal_lineage(goal_id,project_id,title,acceptance_reference) values (?,?,?,?)",
            goal, legacyProject, "Original goal title", "fixture:acceptance");
        jdbc.update("""
            insert into wf_authorization_grant(grant_id,project_id,goal_id,approved_by,approved_scope)
            values (?,?,?,'fixture','fixture')
            """, grant, legacyProject, goal);
        jdbc.update("""
            insert into wf_budget_scope(budget_scope_id,project_id,goal_id,grant_id,max_calls,max_attempts,
                max_tasks,max_wall_seconds,max_artifact_bytes) values (?,?,?,?,10,5,5,3600,1000)
            """, budget, legacyProject, goal, grant);
        jdbc.update("""
            insert into wf_workflow(workflow_id,project_id,host_id,goal_id,grant_id,budget_scope_id,title,lifecycle,phase,recovery)
            select ?,?,host_id,?,?,?,?,'DRAFT','PREPARATION','NONE' from wf_host_installation where singleton
            """, legacyDraft, legacyProject, goal, grant, budget, LEGACY_DRAFT_TITLE);
    }

    static void startServer() throws Exception {
        startServer(new WorkflowInboxCapacity(Limits.defaults(),java.util.List.of(work)));
    }
    static void startServer(WorkflowInboxCapacity capacity) throws Exception {
        dev.agentsmaster.persistence.workflow.WorkflowFormatMaintenance.requireUnmaintained(jdbc);
        store=new WorkflowMailboxStore(jdbc,tx,() -> { wakes.incrementAndGet(); if (loseWake.get()) throw new IllegalStateException("fixture lost wake"); },
            new dev.agentsmaster.persistence.workflow.WorkflowFormatGateRepository(jdbc),
            dev.agentsmaster.persistence.workflow.WorkflowWriterContext.bootstrap(jdbc), new JdbcSessionHostSessionAuthority(jdbc),capacity);
        var accounts=new AuthenticationStore(jdbc,tx,new TotpService(key,Clock.systemUTC()));
        var policy=new ConsoleNetworkPolicy(origin,"local","127.0.0.1",false);
        var resolver=new CookieHttpSessionIdResolver(); resolver.setCookieSerializer(new SecurityConfiguration().cookieSerializer());
        var sessionFilter=new SessionRepositoryFilter<>(sessions); sessionFilter.setHttpSessionIdResolver(resolver);
        tomcat=new Tomcat(); tomcat.setBaseDir(work.resolve("tomcat").toString()); tomcat.setPort(port);
        tomcat.getConnector().setProperty("address","127.0.0.1");
        Context context=tomcat.addContext("",work.toString());
        var mvc=new AnnotationConfigWebApplicationContext(); mvc.register(TestMvc.class);
        Tomcat.addServlet(context,"mvc",new DispatcherServlet(mvc)).setLoadOnStartup(1);
        context.addServletMappingDecoded("/","mvc");
        var storageErrors=new SecurityConfiguration().commandStorageErrorsRegistration();
        assertTrue(storageErrors.getOrder()<SessionRepositoryFilter.DEFAULT_ORDER);
        addFilter(context,"commandStorageErrors",storageErrors.getFilter());
        addFilter(context,"session",sessionFilter);
        addFilter(context,"boundary",new SecurityConfiguration.Boundary(sessions,accounts,policy));
        // Test-only filter can lose an HTTP response after the controller's transaction committed.
        addFilter(context,"drop-response",(request,response,chain) -> {
            var cached=new ContentCachingResponseWrapper((HttpServletResponse)response);
            chain.doFilter(request,cached);
            if ("reset".equals(((HttpServletRequest)request).getHeader("X-Test-Drop-Response"))) {
                responseReady.countDown();
                try { if (!clientDisconnected.await(10,TimeUnit.SECONDS)) throw new ServletException("fixture disconnect timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new ServletException(e); }
            } else if ("1".equals(((HttpServletRequest)request).getHeader("X-Test-Drop-Response"))) {
                response.resetBuffer(); ((HttpServletResponse)response).setStatus(204);
            } else cached.copyBodyToResponse();
        });
        tomcat.start();
    }

    static void addFilter(Context context,String name,Filter filter) {
        var def=new FilterDef(); def.setFilterName(name); def.setFilterClass(filter.getClass().getName()); def.setFilter(filter);
        context.addFilterDef(def); var mapping=new FilterMap(); mapping.setFilterName(name); mapping.addURLPattern("/*"); context.addFilterMap(mapping);
    }
    static void stopServer() throws Exception { if(tomcat!=null) { tomcat.stop(); tomcat.destroy(); tomcat=null; } }
    @AfterAll static void cleanup() throws Exception {
        try { stopServer(); } finally {
            if(admin!=null && schema!=null && schema.matches("be102_[0-9a-f]{32}")) admin.execute("drop schema "+schema+" cascade");
            if(key!=null) Files.deleteIfExists(key);
        }
    }

    @BeforeEach void fixture() {
        registrationEnabled.set(true); qualified.set(true); loseWake.set(false); actor=UUID.randomUUID();
        jdbc.update("insert into console_administrator(singleton,actor_id,password_hash,totp_ciphertext) values(true,?,'fixture','fixture') "
            +"on conflict(singleton) do update set actor_id=excluded.actor_id,enabled=true,credential_generation=0",actor);
        project=id();goal=id();grant=id();budget=id();workflow=id();profile=id();binding=id();task=id();attempt=id();
        host=jdbc.queryForObject("select host_id from wf_host_installation where singleton",UUID.class);
        new ProjectRepository(jdbc).insert(project,"fixture","/fixture/"+project,null,"codex",null);
        var repo=new WorkflowRepository(jdbc,tx);
        repo.createFoundation(new Goal(goal,project,"goal","acceptance"),new Grant(grant,project,goal,"owner","scope"),
            new Budget(budget,project,goal,grant,20,20,20,100,1000,null,null,null),
            new Workflow(workflow,project,host,goal,grant,budget,null,WorkflowLife.DRAFT,null,Phase.PREPARATION,Recovery.NONE,false,0),
            new Profile(profile,workflow,"fixture","1","fixture",AcceptanceMode.TOOL_ACK,
                "{\"facts\":[{\"field\":\"model\",\"requested\":\"fixture\",\"observed\":\"fixture\",\"applied\":\"fixture\",\"unknown\":false,\"evidenceRefs\":[\"evidence:fixture\"]}],\"capabilityEvidenceRefs\":[\"evidence:fixture\"]}"),
            new Binding(binding,workflow,actor,profile,Role.DEVELOPER,1,true));
        var yes=new WorkflowStateService.Facts(true,true,true);
        repo.transitionWorkflow(workflow,0,WorkflowLife.READY,null,yes); repo.transitionWorkflow(workflow,1,WorkflowLife.ACTIVE,null,yes);
        repo.createTask(new Task(task,workflow,null,Role.DEVELOPER,TaskLife.DRAFT,null,0,0,null));
        repo.transitionTask(workflow,task,0,TaskLife.READY,null,yes);
        repo.createAttempt(new Attempt(attempt,task,workflow,binding,1,AttemptLife.CREATED,null,0,false),1);
        cookie=sessionCookie(actor);
        captureBaseline();
    }
    void captureBaseline() {
        baseEvent=count("wf_event"); baseOutbox=count("wf_outbox");
        baseSeq=jdbc.queryForObject("select workflow_seq from wf_workflow where workflow_id=?",Long.class,workflow);
    }
    static UUID id() { return UUID.randomUUID(); }
    @SuppressWarnings({"unchecked","rawtypes"})
    static String sessionCookie(UUID actor) {
        org.springframework.session.SessionRepository<org.springframework.session.Session> repository=(org.springframework.session.SessionRepository)sessions;
        org.springframework.session.Session session=repository.createSession(); session.setAttribute(SecurityConfiguration.ACTOR,actor);
        session.setAttribute(SecurityConfiguration.EXPIRES,System.currentTimeMillis()+TimeUnit.MINUTES.toMillis(20));
        session.setAttribute(SecurityConfiguration.CSRF,CSRF); session.setAttribute(SecurityConfiguration.GENERATION,0L);
        repository.save(session);
        return "AM_SESSION="+Base64.getEncoder().encodeToString(session.getId().getBytes(StandardCharsets.UTF_8));
    }
    String commandUrl() { return "/api/projects/"+project+"/workflows/"+workflow+"/commands"; }
    String body(UUID command,String text) {
        ObjectNode root=JSON.createObjectNode(); root.put("schemaVersion",1);root.put("commandId",command.toString());
        root.put("expectedEntityRevision","2");root.put("type","POST_MESSAGE");
        ObjectNode payload=root.putObject("payload");payload.put("taskId",task.toString());payload.put("attemptId",attempt.toString());
        payload.put("text",text);payload.put("expectedContractRevision","0");payload.put("expectedBindingGeneration","1");
        payload.put("requestedMode","NEXT_SAFE_BOUNDARY");return JSON.writeValueAsString(root);
    }
    ObjectNode createBody(UUID command) throws Exception {
        ObjectNode root=(ObjectNode)JSON.readTree(Files.readString(Path.of("../persistence/src/test/resources/workflow/create.json")));
        root.put("commandId",command.toString());
        ObjectNode payload=(ObjectNode)root.get("payload"); payload.put("projectId",project.toString());
        ObjectNode auth=(ObjectNode)payload.get("authorization");
        auth.put("goalLineageId",id().toString()); auth.put("authorizationGrantId",id().toString()); auth.put("budgetScopeId",id().toString());
        return root;
    }
    ObjectNode controlBody(UUID command,String type) {
        ObjectNode root=JSON.createObjectNode(); root.put("schemaVersion",1); root.put("commandId",command.toString());
        root.put("expectedEntityRevision","2"); root.put("type",type); root.putObject("payload").put("reason","request safe control");
        return root;
    }
    HttpResponse<String> post(String body,String csrf,String originValue,String cookieValue,boolean drop) throws Exception {
        return postRaw(body.getBytes(StandardCharsets.UTF_8),csrf,originValue,cookieValue,drop);
    }
    HttpResponse<String> postRaw(byte[] body,String csrf,String originValue,String cookieValue,boolean drop) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create(origin+commandUrl())).timeout(Duration.ofSeconds(15)).header("Content-Type","application/json");
        if(csrf!=null) builder.header("X-CSRF-Token",csrf); if(originValue!=null) builder.header("Origin",originValue);
        if(cookieValue!=null) builder.header("Cookie",cookieValue); if(drop) builder.header("X-Test-Drop-Response","1");
        return HTTP.send(builder.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    HttpResponse<String> get(String path,String cookieValue) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create(origin+path)).timeout(Duration.ofSeconds(15));
        if(cookieValue!=null) builder.header("Cookie",cookieValue);
        return HTTP.send(builder.GET().build(),HttpResponse.BodyHandlers.ofString());
    }
    int count(String table) { return jdbc.queryForObject("select count(*) from "+table+" where workflow_id=?",Integer.class,workflow); }
    void assertOneEffect() {
        assertEquals(1,count("wf_command_inbox")); assertEquals(1,count("wf_logical_message"));
        assertEquals(1,count("wf_queue_slot")); assertEquals(baseEvent+1,count("wf_event")); assertEquals(baseOutbox+1,count("wf_outbox"));
        assertEquals(1,jdbc.queryForObject("select count(*) from wf_message_version m join wf_logical_message l using(logical_message_id) where l.workflow_id=?",Integer.class,workflow));
        assertEquals(baseSeq+1,jdbc.queryForObject("select workflow_seq from wf_workflow where workflow_id=?",Long.class,workflow));
        assertEquals(2,jdbc.queryForObject("select entity_revision from wf_workflow where workflow_id=?",Integer.class,workflow));
    }

    @Test void createDraftPersistsHostDerivedRootsAndReplaysOriginalReceipt() throws Exception {
        qualified.set(false); // The registered DRAFT conveys no Profile execution qualification.
        workflow=id(); UUID command=id(); ObjectNode request=createBody(command);
        Files.writeString(work.resolve("be102-create-command.json"),JSON.writeValueAsString(request));
        var response=post(JSON.writeValueAsString(request),CSRF,origin,cookie,false);
        assertEquals(202,response.statusCode(),response.body()); JsonNode receipt=JSON.readTree(response.body());
        assertEquals("CREATE_WORKFLOW",receipt.path("commandType").asString()); assertEquals("PERSISTED",receipt.path("status").asString());
        assertEquals(workflow.toString(),receipt.path("workflowId").asString()); assertEquals("0",receipt.path("entityRevision").asString());
        assertEquals("1",receipt.path("workflowSeq").asString()); assertTrue(receipt.path("messageId").isNull());
        assertEquals(jdbc.queryForObject("select host_id::text from wf_host_installation where singleton",String.class),receipt.path("hostId").asString());
        assertEquals(actor.toString(),jdbc.queryForObject("select approved_by from wf_authorization_grant where grant_id=?",String.class,
            UUID.fromString(request.path("payload").path("authorization").path("authorizationGrantId").asString())));
        assertEquals("DRAFT",jdbc.queryForObject("select lifecycle from wf_workflow where workflow_id=?",String.class,workflow));
        assertEquals(0,count("wf_binding")); assertEquals(1,count("wf_command_inbox")); assertEquals(1,count("wf_event")); assertEquals(1,count("wf_outbox"));
        assertEquals(receipt,JSON.readTree(get(commandUrl()+"/"+command,cookie).body()));
        assertEquals(receipt,JSON.readTree(post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).body()));
        ((ObjectNode)request.get("payload")).put("title","different");
        var conflict=post(JSON.writeValueAsString(request),CSRF,origin,cookie,false);
        assertEquals(409,conflict.statusCode()); assertEquals("COMMAND_KEY_CONFLICT",JSON.readTree(conflict.body()).path("reasonCode").asString());
        assertEquals(1,count("wf_command_inbox")); assertEquals(1,count("wf_event"));
        assertEquals("GOAL_ACCEPTANCE_UNRESOLVED",JSON.readTree(jdbc.queryForObject("select event_json::text from wf_event where workflow_id=?",String.class,workflow))
            .path("entity").path("value").path("blockers").get(0).path("kind").asString());
        JsonNode actions=JSON.readTree(jdbc.queryForObject("select event_json::text from wf_event where workflow_id=?",String.class,workflow)).path("entity").path("value").path("allowedActions");
        boolean cancelAvailable=false;
        for (JsonNode action:actions) if ("CANCEL_WORKFLOW".equals(action.path("action").asString())) cancelAvailable=action.path("enabled").asBoolean();
        assertTrue(cancelAvailable,"owner can persist a cancellation intent even before execution is available");
        Files.writeString(work.resolve("be102-create-receipt.json"),response.body());
        Files.writeString(work.resolve("be102-create-event.json"),jdbc.queryForObject("select event_json::text from wf_event where workflow_id=?",String.class,workflow));
    }

    @Test void createRejectsDisabledRegistrationUnknownFieldsAndForgedScope() throws Exception {
        workflow=id(); ObjectNode request=createBody(id()); String body=JSON.writeValueAsString(request);
        registrationEnabled.set(false);
        try { var denied=post(body,CSRF,origin,cookie,false); assertEquals(409,denied.statusCode(),denied.body());
            assertEquals("CAPABILITY_UNVERIFIED",JSON.readTree(denied.body()).path("reasonCode").asString());
        } finally { registrationEnabled.set(true); }
        assertEquals(0,count("wf_workflow"));
        ((ObjectNode)request.path("payload").path("authorization")).put("owner",actor.toString());
        assertEquals(400,post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).statusCode());
        ((ObjectNode)request.path("payload").path("authorization")).remove("owner");
        ((ObjectNode)request.get("payload")).put("projectId",id().toString());
        assertEquals(404,post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).statusCode());
        assertEquals(403,post(body,null,origin,cookie,false).statusCode());
        assertEquals(0,count("wf_workflow"));
    }

    @Test void createFailureBeforeCommitLeavesNoRootsOrReceipt() throws Exception {
        workflow=id(); ObjectNode request=createBody(id());
        UUID goalId=UUID.fromString(request.path("payload").path("authorization").path("goalLineageId").asString());
        jdbc.execute("create function be102_create_fail() returns trigger language plpgsql as $$ begin raise exception 'fixture create rollback' using errcode='23514'; end $$");
        jdbc.execute("create trigger be102_create_fail before insert on wf_outbox for each row execute function be102_create_fail()");
        try { assertEquals(503,post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).statusCode()); }
        finally { jdbc.execute("drop trigger be102_create_fail on wf_outbox"); jdbc.execute("drop function be102_create_fail()"); }
        assertEquals(0,count("wf_workflow")); assertEquals(0,count("wf_event")); assertEquals(0,count("wf_command_inbox"));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_goal_lineage where goal_id=?",Integer.class,goalId));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_authorization_grant where goal_id=?",Integer.class,goalId));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_budget_scope where goal_id=?",Integer.class,goalId));
    }

    @Test void createSameRootReusesBudgetAndPendingAcceptanceCannotBecomeReady() throws Exception {
        workflow=id(); ObjectNode request=createBody(id());
        assertEquals(202,post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).statusCode());
        UUID first=workflow; UUID budgetId=UUID.fromString(request.path("payload").path("authorization").path("budgetScopeId").asString());
        jdbc.update("update wf_budget_scope set used_calls=2 where budget_scope_id=?",budgetId);
        workflow=id(); request.put("commandId",id().toString()); ((ObjectNode)request.get("payload")).put("title","successor");
        var second=post(JSON.writeValueAsString(request),CSRF,origin,cookie,false); assertEquals(202,second.statusCode(),second.body());
        assertEquals(first,jdbc.queryForObject("select predecessor_id from wf_workflow where workflow_id=?",UUID.class,workflow));
        assertEquals(2,jdbc.queryForObject("select used_calls from wf_budget_scope where budget_scope_id=?",Integer.class,budgetId));
        assertEquals(2,jdbc.queryForObject("select count(*) from wf_workflow where budget_scope_id=?",Integer.class,budgetId));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->jdbc.update("update wf_workflow set lifecycle='READY' where workflow_id=?",first));
        assertEquals("DRAFT",jdbc.queryForObject("select lifecycle from wf_workflow where workflow_id=?",String.class,first));
        workflow=id(); request.put("commandId",id().toString()); ((ObjectNode)request.path("payload").path("authorization")).put("maxCalls",999);
        assertEquals(409,post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).statusCode());
        assertEquals(2,jdbc.queryForObject("select used_calls from wf_budget_scope where budget_scope_id=?",Integer.class,budgetId));
    }

    @Test void createSameCommandRacesToOneDurableAggregate() throws Exception {
        workflow=id(); ObjectNode request=createBody(id()); String body=JSON.writeValueAsString(request);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var a=pool.submit(()->post(body,CSRF,origin,cookie,false)); var b=pool.submit(()->post(body,CSRF,origin,cookie,false));
            var x=a.get(20,TimeUnit.SECONDS); var y=b.get(20,TimeUnit.SECONDS);
            assertEquals(202,x.statusCode(),x.body()); assertEquals(202,y.statusCode(),y.body());
            assertEquals(JSON.readTree(x.body()),JSON.readTree(y.body()));
            assertEquals(1,count("wf_workflow")); assertEquals(1,count("wf_command_inbox")); assertEquals(1,count("wf_event")); assertEquals(1,count("wf_outbox"));
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void createDifferentKeysSameTargetFirstWins() throws Exception { createTargetRace(false,false); }
    @Test void createDifferentKeysSameTargetSecondWins() throws Exception { createTargetRace(true,false); }
    @Test void createGlobalWorkflowTargetSerializesAcrossProjectsWithoutLeaking() throws Exception { createTargetRace(false,true); }

    /** First HTTP transaction is held at INSERT while a different command must wait at the target lock. */
    void createTargetRace(boolean reverse, boolean otherProject) throws Exception {
        workflow=id(); UUID firstProject=project,secondProject=project;
        if (otherProject) {
            secondProject=id();
            new ProjectRepository(jdbc).insert(secondProject,"other fixture","/fixture/"+secondProject,null,"codex",null);
        }
        ObjectNode left=createBody(id()),right=createBody(id());
        ObjectNode winner=reverse?right:left,loser=reverse?left:right;
        ((ObjectNode)winner.get("payload")).put("projectId",firstProject.toString());
        ((ObjectNode)loser.get("payload")).put("projectId",secondProject.toString());
        String winnerBody=JSON.writeValueAsString(winner),loserBody=JSON.writeValueAsString(loser);
        UUID winnerGoal=UUID.fromString(winner.path("payload").path("authorization").path("goalLineageId").asString());
        UUID loserGoal=UUID.fromString(loser.path("payload").path("authorization").path("goalLineageId").asString());
        UUID winnerGrant=UUID.fromString(winner.path("payload").path("authorization").path("authorizationGrantId").asString());
        UUID loserGrant=UUID.fromString(loser.path("payload").path("authorization").path("authorizationGrantId").asString());
        UUID winnerBudget=UUID.fromString(winner.path("payload").path("authorization").path("budgetScopeId").asString());
        UUID loserBudget=UUID.fromString(loser.path("payload").path("authorization").path("budgetScopeId").asString());
        UUID winnerCommand=UUID.fromString(winner.path("commandId").asString());
        String gate="be102-c2-gate:"+schema+":"+workflow;
        jdbc.execute("create function be102_c2_gate() returns trigger language plpgsql as $$ begin perform pg_advisory_xact_lock(hashtextextended('"+gate+"',0)); return new; end $$");
        jdbc.execute("create trigger be102_c2_gate before insert on wf_workflow for each row execute function be102_c2_gate()");
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try(Connection gateConnection=data.getConnection()) {
            gateConnection.setAutoCommit(false);
            try(var lock=gateConnection.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?,0))")) {
                lock.setString(1,gate); lock.execute();
            }
            UUID winningProject=firstProject,losingProject=secondProject;
            var winning=pool.submit(()->postCreateAt(winningProject,workflow,winnerBody));
            awaitLock("%insert into wf_workflow%","first request never reached its database INSERT gate");
            var losing=pool.submit(()->postCreateAt(losingProject,workflow,loserBody));
            awaitLock("%select pg_advisory_xact_lock(%","second request never waited for the create target lock");
            assertFalse(winning.isDone()); assertFalse(losing.isDone());
            gateConnection.commit();
            var accepted=winning.get(15,TimeUnit.SECONDS); var rejected=losing.get(15,TimeUnit.SECONDS);
            assertEquals(202,accepted.statusCode(),accepted.body()); assertEquals(409,rejected.statusCode(),rejected.body());
            JsonNode error=JSON.readTree(rejected.body()); assertEquals("STATE_CONFLICT",error.path("reasonCode").asString());
            assertFalse(rejected.body().contains(winnerGoal.toString())); assertFalse(rejected.body().contains(winnerGrant.toString()));
            assertFalse(rejected.body().contains(winnerBudget.toString())); assertFalse(rejected.body().contains(winnerCommand.toString()));
            if(otherProject) assertFalse(rejected.body().contains(winningProject.toString()));
            assertEquals(winnerCommand.toString(),JSON.readTree(accepted.body()).path("commandId").asString());
            assertEquals(1,count("wf_workflow")); assertEquals(1,count("wf_command_inbox"));
            assertEquals(1,count("wf_event")); assertEquals(1,count("wf_outbox"));
            assertEquals(1,jdbc.queryForObject("select count(*) from wf_goal_lineage where goal_id=?",Integer.class,winnerGoal));
            assertEquals(1,jdbc.queryForObject("select count(*) from wf_authorization_grant where grant_id=?",Integer.class,winnerGrant));
            assertEquals(1,jdbc.queryForObject("select count(*) from wf_budget_scope where budget_scope_id=?",Integer.class,winnerBudget));
            assertEquals(0,jdbc.queryForObject("select count(*) from wf_goal_lineage where goal_id=?",Integer.class,loserGoal));
            assertEquals(0,jdbc.queryForObject("select count(*) from wf_authorization_grant where grant_id=?",Integer.class,loserGrant));
            assertEquals(0,jdbc.queryForObject("select count(*) from wf_budget_scope where budget_scope_id=?",Integer.class,loserBudget));
            assertEquals(winnerCommand,jdbc.queryForObject("select causation_id from wf_event where workflow_id=?",UUID.class,workflow));
            assertEquals(1,jdbc.queryForObject("select count(*) from wf_outbox o join wf_event e on e.event_id=o.event_id and e.workflow_id=o.workflow_id where e.workflow_id=?",Integer.class,workflow));
            String winnerReceipt="/api/projects/"+winningProject+"/workflows/"+workflow+"/commands/"+winnerCommand;
            assertEquals(JSON.readTree(accepted.body()),JSON.readTree(get(winnerReceipt,cookie).body()));
        } finally {
            pool.shutdownNow(); assertTrue(pool.awaitTermination(20,TimeUnit.SECONDS));
            jdbc.execute("drop trigger be102_c2_gate on wf_workflow"); jdbc.execute("drop function be102_c2_gate()");
        }
    }

    void awaitLock(String pattern,String message) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while(System.nanoTime()<deadline) {
            Integer n=admin.queryForObject("select count(*) from pg_stat_activity where application_name=? and wait_event_type='Lock' and query ilike ?",Integer.class,applicationName,pattern);
            if(n!=null && n>0) return;
            Thread.sleep(25);
        }
        fail(message);
    }

    HttpResponse<String> postCreateAt(UUID targetProject,UUID targetWorkflow,String body) throws Exception {
        String path="/api/projects/"+targetProject+"/workflows/"+targetWorkflow+"/commands";
        var request=HttpRequest.newBuilder(URI.create(origin+path)).timeout(Duration.ofSeconds(20))
            .header("Content-Type","application/json").header("X-CSRF-Token",CSRF).header("Origin",origin).header("Cookie",cookie)
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HTTP.send(request,HttpResponse.BodyHandlers.ofString());
    }

    @Test void createRechecksCredentialGenerationAfterBlockedRevocationCommits() throws Exception {
        workflow=id(); String body=JSON.writeValueAsString(createBody(id()));
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        try(Connection lock=data.getConnection()) {
            lock.setAutoCommit(false);
            try(var update=lock.prepareStatement("update console_administrator set credential_generation=credential_generation+1 where singleton=true")) { assertEquals(1,update.executeUpdate()); }
            var response=pool.submit(()->post(body,CSRF,origin,cookie,false));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8); boolean waiting=false;
            while(System.nanoTime()<deadline) {
                Integer n=admin.queryForObject("select count(*) from pg_stat_activity where application_name=? and wait_event_type='Lock'",Integer.class,applicationName);
                if(n!=null && n>0) { waiting=true; break; }
                Thread.sleep(25);
            }
            assertTrue(waiting,"request never waited for the admin row lock"); lock.commit();
            var denied=response.get(15,TimeUnit.SECONDS); assertEquals(401,denied.statusCode(),denied.body());
            assertEquals(0,count("wf_workflow")); assertEquals(0,count("wf_command_inbox"));
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void createRechecksSessionAfterConcurrentLogoutCommits() throws Exception {
        workflow=id(); String body=JSON.writeValueAsString(createBody(id()));
        String sessionId=new String(Base64.getDecoder().decode(cookie.substring("AM_SESSION=".length())),StandardCharsets.UTF_8);
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        try(Connection lock=data.getConnection()) {
            lock.setAutoCommit(false);
            try(var delete=lock.prepareStatement("delete from spring_session where session_id=?")) { delete.setString(1,sessionId); assertEquals(1,delete.executeUpdate()); }
            var response=pool.submit(()->post(body,CSRF,origin,cookie,false));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8); boolean waiting=false;
            while(System.nanoTime()<deadline) {
                Integer n=admin.queryForObject("select count(*) from pg_stat_activity where application_name=? and wait_event_type='Lock'",Integer.class,applicationName);
                if(n!=null && n>0) { waiting=true; break; }
                Thread.sleep(25);
            }
            assertTrue(waiting,"request never waited for the session row lock"); lock.commit();
            var denied=response.get(15,TimeUnit.SECONDS); assertEquals(401,denied.statusCode(),denied.body());
            assertEquals(0,count("wf_workflow")); assertEquals(0,count("wf_command_inbox"));
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void disabledFeatureStillPersistsPauseAndCancelAsPendingWithoutClaimingEffects() throws Exception {
        qualified.set(false); UUID pause=id(); ObjectNode request=controlBody(pause,"PAUSE_DISPATCH");
        try {
            var response=post(JSON.writeValueAsString(request),CSRF,origin,cookie,false); assertEquals(202,response.statusCode(),response.body());
            JsonNode receipt=JSON.readTree(response.body()); assertEquals("PERSISTED",receipt.path("status").asString());
            assertEquals(Long.toString(baseSeq),receipt.path("workflowSeq").asString()); assertEquals("2",receipt.path("entityRevision").asString());
            assertEquals(receipt,JSON.readTree(get(commandUrl()+"/"+pause,cookie).body()));
            assertEquals(receipt,JSON.readTree(post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).body()));
            assertFalse(jdbc.queryForObject("select dispatch_paused from wf_workflow where workflow_id=?",Boolean.class,workflow));
            assertEquals("ACTIVE",jdbc.queryForObject("select lifecycle from wf_workflow where workflow_id=?",String.class,workflow));
            assertEquals(baseEvent,count("wf_event")); assertEquals(1,count("wf_control_event")); assertEquals(1,count("wf_control_outbox"));
            assertEquals("PAUSE_DISPATCH",store.pendingControls(project,workflow,50).getFirst().type());
            UUID pendingEffect=store.pendingControls(project,workflow,50).getFirst().effectId();
            assertTrue(store.pendingControls(500).stream().anyMatch(p->p.projectId().equals(project) && p.effectId().equals(pendingEffect)));
            ((ObjectNode)request.get("payload")).put("reason","different");
            assertEquals("COMMAND_KEY_CONFLICT",JSON.readTree(post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).body()).path("reasonCode").asString());
            UUID cancel=id(); var stopped=post(JSON.writeValueAsString(controlBody(cancel,"CANCEL_WORKFLOW")),CSRF,origin,cookie,false);
            assertEquals(202,stopped.statusCode(),stopped.body()); assertEquals(2,store.pendingControls(project,workflow,50).size());
            var recreated=new WorkflowMailboxStore(jdbc,tx,()->{}); assertEquals(2,recreated.pendingControls(project,workflow,50).size());
            Files.writeString(work.resolve("be102-control-command.json"),JSON.writeValueAsString(controlBody(pause,"PAUSE_DISPATCH")));
            Files.writeString(work.resolve("be102-control-receipt.json"),response.body());
        } finally { qualified.set(true); }
    }

    @Test void resumeRequiresCurrentGrantQualificationAndPausedState() throws Exception {
        ObjectNode request=controlBody(id(),"RESUME_DISPATCH");
        assertEquals(409,post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).statusCode());
        jdbc.update("update wf_workflow set dispatch_paused=true where workflow_id=?",workflow);
        qualified.set(false);
        try { assertEquals("CAPABILITY_UNVERIFIED",JSON.readTree(post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).body()).path("reasonCode").asString()); }
        finally { qualified.set(true); }
        jdbc.update("update wf_authorization_grant set state='REVOKED' where grant_id=?",grant);
        assertEquals("STATE_CONFLICT",JSON.readTree(post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).body()).path("reasonCode").asString());
        assertTrue(jdbc.queryForObject("select dispatch_paused from wf_workflow where workflow_id=?",Boolean.class,workflow));
        assertEquals(0,count("wf_control_event"));
        var cancel=post(JSON.writeValueAsString(controlBody(id(),"CANCEL_WORKFLOW")),CSRF,origin,cookie,false);
        assertEquals(202,cancel.statusCode(),cancel.body());
    }

    @Test void controlRollbackAndStrictHttpValidationHaveNoPartialIntent() throws Exception {
        ObjectNode request=controlBody(id(),"PAUSE_DISPATCH"); String body=JSON.writeValueAsString(request);
        assertEquals(403,post(body,null,origin,cookie,false).statusCode());
        ((ObjectNode)request.get("payload")).put("owner",actor.toString());
        assertEquals(400,post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).statusCode());
        ((ObjectNode)request.get("payload")).remove("owner"); request.put("expectedEntityRevision","3");
        assertEquals("VERSION_CONFLICT",JSON.readTree(post(JSON.writeValueAsString(request),CSRF,origin,cookie,false).body()).path("reasonCode").asString());
        jdbc.execute("create function be102_control_fail() returns trigger language plpgsql as $$ begin raise exception 'fixture control rollback' using errcode='23514'; end $$");
        jdbc.execute("create trigger be102_control_fail before insert on wf_control_outbox for each row execute function be102_control_fail()");
        try { assertEquals(503,post(body,CSRF,origin,cookie,false).statusCode()); }
        finally { jdbc.execute("drop trigger be102_control_fail on wf_control_outbox"); jdbc.execute("drop function be102_control_fail()"); }
        assertEquals(0,count("wf_command_inbox")); assertEquals(0,count("wf_control_event")); assertEquals(0,count("wf_control_outbox"));
    }

    @Test void controlSameKeyConcurrentReplayPersistsOneIntent() throws Exception {
        ObjectNode request=controlBody(id(),"CANCEL_WORKFLOW"); String body=JSON.writeValueAsString(request);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try { var a=pool.submit(()->post(body,CSRF,origin,cookie,false)); var b=pool.submit(()->post(body,CSRF,origin,cookie,false));
            var x=a.get(20,TimeUnit.SECONDS); var y=b.get(20,TimeUnit.SECONDS);
            assertEquals(202,x.statusCode(),x.body()); assertEquals(202,y.statusCode(),y.body());
            assertEquals(JSON.readTree(x.body()),JSON.readTree(y.body()));
            assertEquals(1,count("wf_command_inbox")); assertEquals(1,count("wf_control_event")); assertEquals(1,count("wf_control_outbox"));
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void controlDbOnlyHandoffIsAtomicAndNeverMarksNativeStop() throws Exception {
        var response=post(JSON.writeValueAsString(controlBody(id(),"CANCEL_WORKFLOW")),CSRF,origin,cookie,false);
        assertEquals(202,response.statusCode(),response.body()); UUID effect=store.pendingControls(project,workflow,50).getFirst().effectId();
        jdbc.execute("create table if not exists be102_handoff_fixture(effect_id uuid primary key)");
        assertThrows(IllegalStateException.class,()->store.handoffControl(project,workflow,effect,"fixture",p->{
            jdbc.update("insert into be102_handoff_fixture(effect_id) values (?)",p.effectId()); throw new IllegalStateException("fixture rollback");
        }));
        assertEquals(1,store.pendingControls(project,workflow,50).size());
        assertEquals(0,jdbc.queryForObject("select count(*) from be102_handoff_fixture where effect_id=?",Integer.class,effect));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_control_consumer_inbox where effect_id=?",Integer.class,effect));
        assertTrue(store.handoffControl(project,workflow,effect,"fixture",p->jdbc.update("insert into be102_handoff_fixture(effect_id) values (?)",p.effectId())));
        assertFalse(store.handoffControl(project,workflow,effect,"fixture",p->fail("duplicate handoff")));
        assertEquals(1,jdbc.queryForObject("select count(*) from be102_handoff_fixture where effect_id=?",Integer.class,effect));
        assertTrue(store.pendingControls(project,workflow,50).isEmpty());
        assertEquals("ACTIVE",jdbc.queryForObject("select lifecycle from wf_workflow where workflow_id=?",String.class,workflow));
        assertFalse(jdbc.queryForObject("select dispatch_paused from wf_workflow where workflow_id=?",Boolean.class,workflow));
    }

    @Test void controlOutboxRejectsOtherWorkflowEventAndAcceptsMatchingScope() throws Exception {
        var f=crossWorkflowFacts(); UUID command=id(),event=id(),wrongEffect=id(),rightEffect=id();
        // Seed a control event with no outbox row, so event uniqueness cannot hide a scope bug.
        jdbc.update("""
            insert into wf_command_inbox(actor_id,project_id,workflow_id,command_id,command_type,canonical_command,
                payload_digest,receipt,persisted_at) values (?,?,?,?,'CANCEL_WORKFLOW','{}',?,cast('{}' as jsonb),now())
            """,actor,project,f.firstWorkflow(),command,"sha256:"+"0".repeat(64));
        jdbc.update("""
            insert into wf_control_event(event_id,workflow_id,project_id,actor_id,command_id,command_type,control_seq,reason,created_at)
            values (?,?,?,?,?,'CANCEL_WORKFLOW',1,'SQL fixture',now())
            """,event,f.firstWorkflow(),project,actor,command);
        assertScopeForeignKey("wf_control_outbox_event_id_workflow_id_fkey",()->jdbc.update(
            "insert into wf_control_outbox(effect_id,event_id,workflow_id,created_at) values (?,?,?,now())",
            wrongEffect,event,f.secondWorkflow()));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_control_outbox where effect_id=?",Integer.class,wrongEffect));
        assertEquals(1,jdbc.update("insert into wf_control_outbox(effect_id,event_id,workflow_id,created_at) values (?,?,?,now())",
            rightEffect,event,f.firstWorkflow()));
    }

    @Test void consoleSessionPreservesQaExclusivityAndUnavailableCommandsNeverPersist() throws Exception {
        var cases=JSON.createArrayNode();
        for(String name:java.util.List.of("answer-question","accept-task","report-result","report-review")) {
            ObjectNode request=(ObjectNode)JSON.readTree(Files.readString(Path.of("../persistence/src/test/resources/workflow/"+name+".json")));
            var response=post(JSON.writeValueAsString(request),CSRF,origin,cookie,false);
            boolean requiresQa=name.equals("accept-task")||name.equals("report-review");
            assertEquals(requiresQa?403:409,response.statusCode(),response.body());
            assertEquals(requiresQa?"FORBIDDEN":"CAPABILITY_UNVERIFIED",JSON.readTree(response.body()).path("reasonCode").asString());
            ObjectNode item=cases.addObject();item.put("case",name);item.put("valid",true);item.put("status",response.statusCode());item.set("request",request);
        }
        assertEquals(0,count("wf_command_inbox"));assertEquals(baseEvent,count("wf_event"));assertEquals(baseOutbox,count("wf_outbox"));
        Files.writeString(work.resolve("be102-unavailable-valid.json"),JSON.writeValueAsString(cases));
    }

    @Test void unavailableTypedCommandsRejectForgedReviewAndMalformedSchemas() throws Exception {
        var cases=JSON.createArrayNode();
        for(String kind:java.util.List.of("answer-extra","accept-missing-report","result-input-digest","review-final","review-waived","review-extra-payload")) {
            String file=kind.startsWith("answer")?"answer-question":kind.startsWith("accept")?"accept-task":kind.startsWith("result")?"report-result":"report-review";
            ObjectNode request=(ObjectNode)JSON.readTree(Files.readString(Path.of("../persistence/src/test/resources/workflow/"+file+".json")));
            ObjectNode payload=(ObjectNode)request.get("payload");
            switch(kind) {
                case "answer-extra" -> payload.put("owner","forged");
                case "accept-missing-report" -> payload.remove("reportId");
                case "result-input-digest" -> ((ObjectNode)payload.get("acceptedAssignment")).put("inputDigest","sha256:bad");
                case "review-final" -> ((ObjectNode)payload.get("review")).put("status","ACCEPTED");
                case "review-waived" -> ((ObjectNode)payload.path("review").path("checks").get(0)).put("status","WAIVED");
                case "review-extra-payload" -> payload.put("owner","forged");
                default -> throw new AssertionError(kind);
            }
            var response=post(JSON.writeValueAsString(request),CSRF,origin,cookie,false);
            assertEquals(400,response.statusCode(),kind+": "+response.body()); assertEquals("INVALID_REQUEST",JSON.readTree(response.body()).path("reasonCode").asString());
            ObjectNode item=cases.addObject();item.put("case",kind);item.put("valid",false);item.put("status",response.statusCode());item.set("request",request);
        }
        assertEquals(0,count("wf_command_inbox"));assertEquals(baseEvent,count("wf_event"));assertEquals(baseOutbox,count("wf_outbox"));
        Files.writeString(work.resolve("be102-unavailable-invalid.json"),JSON.writeValueAsString(cases));
    }

    @Test void persistQueryReplayAndConflictingSameKeyLeaveOneBusinessEffect() throws Exception {
        UUID id=id(); String request=body(id,"hello world"); int beforeWake=wakes.get();
        var first=post(request,CSRF,origin,cookie,false); assertEquals(202,first.statusCode(),first.body());
        JsonNode receipt=JSON.readTree(first.body()); assertEquals("PERSISTED",receipt.path("status").asString());
        assertEquals(id.toString(),receipt.path("commandId").asString()); assertEquals(project.toString(),receipt.path("projectId").asString());
        assertEquals(workflow.toString(),receipt.path("workflowId").asString()); assertEquals(host.toString(),receipt.path("hostId").asString());
        assertEquals("POST_MESSAGE",receipt.path("commandType").asString()); assertEquals(1,receipt.path("schemaVersion").asInt());
        assertEquals(WorkflowJcs.digestText(WorkflowJcs.canonical(WorkflowJcs.parse(request.getBytes(StandardCharsets.UTF_8)))),receipt.path("payloadDigest").asString());
        var queried=get(commandUrl()+"/"+id,cookie); assertEquals(200,queried.statusCode(),queried.body()); assertEquals(receipt,JSON.readTree(queried.body()));
        var replay=post(request,CSRF,origin,cookie,false); assertEquals(202,replay.statusCode(),replay.body()); assertEquals(receipt,JSON.readTree(replay.body()));
        JsonNode original=JSON.readTree(request); ObjectNode reordered=JSON.createObjectNode();
        reordered.set("payload",original.get("payload")); reordered.set("type",original.get("type"));
        reordered.set("expectedEntityRevision",original.get("expectedEntityRevision")); reordered.set("commandId",original.get("commandId"));
        reordered.set("schemaVersion",original.get("schemaVersion"));
        var reorderedReplay=post(JSON.writeValueAsString(reordered),CSRF,origin,cookie,false);
        assertEquals(202,reorderedReplay.statusCode(),reorderedReplay.body()); assertEquals(receipt,JSON.readTree(reorderedReplay.body()));
        var numericReplay=post(request.replace("\"schemaVersion\":1,","\"schemaVersion\":1.0,"),CSRF,origin,cookie,false);
        assertEquals(202,numericReplay.statusCode(),numericReplay.body()); assertEquals(receipt,JSON.readTree(numericReplay.body()));
        var conflict=post(body(id,"different"),CSRF,origin,cookie,false); assertEquals(409,conflict.statusCode(),conflict.body());
        assertEquals("COMMAND_KEY_CONFLICT",JSON.readTree(conflict.body()).path("reasonCode").asString());
        assertEquals(receipt,JSON.readTree(get(commandUrl()+"/"+id,cookie).body())); assertEquals(beforeWake+1,wakes.get()); assertOneEffect();
        Files.writeString(work.resolve("be102-actual-command.json"),request);
        Files.writeString(work.resolve("be102-actual-receipt.json"),first.body());
        Files.writeString(work.resolve("be102-actual-error.json"),conflict.body());
        Files.writeString(work.resolve("be102-actual-event.json"),jdbc.queryForObject("select event_json::text from wf_event where workflow_id=? order by workflow_seq desc limit 1",String.class,workflow));
    }

    @Test void readOnlyPostgresReturnsRetryableCancelErrorAndOriginalKeyCanRecover() throws Exception {
        UUID command=id();
        byte[] bytes=JSON.writeValueAsBytes(controlBody(command,"CANCEL_WORKFLOW"));
        String url=data.getUrl();
        HttpResponse<String> refused;
        try {
            // Only this test server's fresh connections have read-only transactions.
            data.setUrl(url+"&options=-c%20default_transaction_read_only%3Don");
            assertEquals("on",jdbc.queryForObject("show transaction_read_only",String.class));
            var pg=assertThrows(org.springframework.dao.DataAccessException.class,
                ()->jdbc.update("update wf_command_inbox set persisted_at=persisted_at where false"));
            assertEquals("25006",((java.sql.SQLException)pg.getMostSpecificCause()).getSQLState());
            var csrfDenied=postRaw(bytes,"invalid",origin,cookie,false);
            assertEquals(403,csrfDenied.statusCode(),csrfDenied.body());
            assertEquals("FORBIDDEN",JSON.readTree(csrfDenied.body()).path("code").asString());
            refused=postRaw(bytes,CSRF,origin,cookie,false);
        } finally { data.setUrl(url); }
        Files.writeString(work.resolve("f19-readonly.response"),refused.body());
        assertEquals(503,refused.statusCode(),refused.body());
        assertEquals(java.util.List.of("5"),refused.headers().allValues("Retry-After"));
        JsonNode error=JSON.readTree(refused.body());
        assertEquals("RUNTIME_UNAVAILABLE",error.path("code").asString());
        assertEquals("STORAGE_UNAVAILABLE",error.path("reasonCode").asString());
        assertTrue(error.path("retryable").isBoolean() && error.path("retryable").booleanValue());
        assertTrue(error.path("receiptUrl").isNull());
        assertEquals(404,get(commandUrl()+"/"+command,cookie).statusCode());
        for(String table:java.util.List.of("wf_command_inbox","wf_control_event","wf_control_outbox"))assertEquals(0,count(table),table);
        var admitted=postRaw(bytes,CSRF,origin,cookie,false);
        assertEquals(202,admitted.statusCode(),admitted.body());
        var replay=postRaw(bytes,CSRF,origin,cookie,false);
        var retrieved=get(commandUrl()+"/"+command,cookie);
        assertEquals(202,replay.statusCode());assertEquals(admitted.body(),replay.body());
        assertEquals(200,retrieved.statusCode());assertEquals(admitted.body(),retrieved.body());
        for(String table:java.util.List.of("wf_command_inbox","wf_control_event","wf_control_outbox"))assertEquals(1,count(table),table);
    }

    @Test void unavailableSessionStorePreservesCommandIdentityAndAuthentication() throws Exception {
        UUID key=id();
        String request=body(key,"database unavailable");
        var first=post(request,CSRF,origin,cookie,false);
        assertEquals(202,first.statusCode(),first.body());
        String originalUrl=data.getUrl();
        // Point this test's connections at a reserved loopback port without a PostgreSQL listener.
        try(var unavailable=new java.net.Socket()){
            unavailable.bind(new java.net.InetSocketAddress("127.0.0.1",0));
            data.setUrl("jdbc:postgresql://127.0.0.1:"+unavailable.getLocalPort()+"/am_integration?connectTimeout=1&socketTimeout=1");
            for(var response:java.util.List.of(get(commandUrl()+"/"+key,cookie),post(request,CSRF,origin,cookie,false))){
                assertEquals(503,response.statusCode(),response.body());
                assertTrue(Integer.parseInt(response.headers().firstValue("Retry-After").orElseThrow())>0);
                var error=JSON.readTree(response.body());
                assertEquals("RUNTIME_UNAVAILABLE",error.path("code").asString());
                assertEquals("STORAGE_UNAVAILABLE",error.path("reasonCode").asString());
                assertTrue(error.path("retryable").isBoolean() && error.path("retryable").booleanValue());
            }
        }finally{data.setUrl(originalUrl);}
        var restored=get(commandUrl()+"/"+key,cookie);
        var replay=post(request,CSRF,origin,cookie,false);
        assertEquals(200,restored.statusCode());assertEquals(first.body(),restored.body());
        assertEquals(202,replay.statusCode());assertEquals(first.body(),replay.body());
        assertEquals(403,post(request,"invalid",origin,cookie,false).statusCode());
        assertOneEffect();
    }

    private void restartWith(Limits limits) throws Exception {
        stopServer();
        startServer(new WorkflowInboxCapacity(limits,java.util.List.of(work)));
    }

    private HttpResponse<String> send(String command) throws Exception {return post(command,CSRF,origin,cookie,false);}

    private HttpResponse<String> changeProjectWorkflow(String method, String path, String body, boolean csrf)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(15))
            .header("Origin", origin).header("Cookie", cookie);
        if (csrf) request.header("X-CSRF-Token", CSRF);
        if (body != null) request.header("Content-Type", "application/json");
        var payload = body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body);
        return HTTP.send(request.method(method, payload).build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode projectWorkflows(String path) throws Exception {
        var response = get(path, cookie);
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body()).path("items");
    }

    @Test void legacyDraftListsAndRestoresWithItsOriginalIdentityAndPin() throws Exception {
        project = legacyProject;
        workflow = legacyDraft;
        String list = "/api/projects/" + project + "/workflows";
        String item = list + "/" + workflow;
        String pin = "{\"pinned\":true}";

        var original = projectWorkflows(list).get(0);
        assertEquals(workflow.toString(), original.path("workflowId").asString());
        assertEquals(LEGACY_DRAFT_TITLE, original.path("title").asString());
        assertEquals("DRAFT", original.path("lifecycle").asString());
        assertFalse(original.path("pinned").asBoolean());
        assertEquals(200, get(item + "/snapshot", cookie).statusCode());
        assertEquals(403, changeProjectWorkflow("DELETE", item, null, false).statusCode());

        var firstPin = changeProjectWorkflow("PUT", item + "/pin", pin, true);
        var repeatedPin = changeProjectWorkflow("PUT", item + "/pin", pin, true);
        assertEquals(200, firstPin.statusCode(), firstPin.body());
        assertEquals(200, repeatedPin.statusCode(), repeatedPin.body());
        var pinned = JSON.readTree(firstPin.body());
        assertEquals(pinned, JSON.readTree(repeatedPin.body()));
        assertTrue(pinned.path("pinned").asBoolean());
        assertEquals(pinned, projectWorkflows(list).get(0));

        assertEquals(204, changeProjectWorkflow("DELETE", item, null, true).statusCode());
        assertTrue(projectWorkflows(list).isEmpty());
        assertEquals(workflow.toString(), projectWorkflows(list + "?view=trash").get(0).path("workflowId").asString());
        assertEquals(404, get(item + "/snapshot", cookie).statusCode());
        var cancel = controlBody(id(), "CANCEL_WORKFLOW").put("expectedEntityRevision", "0");
        var rejected = send(JSON.writeValueAsString(cancel));
        assertEquals(404, rejected.statusCode(), rejected.body());
        assertEquals(0, count("wf_control_outbox"));

        var restored = changeProjectWorkflow("POST", item + "/restore", null, true);
        assertEquals(200, restored.statusCode(), restored.body());
        assertEquals(pinned, JSON.readTree(restored.body()));
        assertEquals(pinned, projectWorkflows(list).get(0));
        assertTrue(projectWorkflows(list + "?view=trash").isEmpty());
        assertEquals(200, get(item + "/snapshot", cookie).statusCode());
    }

    @Test void pendingWorkflowRemainsListedWhenTrashConflicts() throws Exception {
        String list = "/api/projects/" + project + "/workflows";
        String item = list + "/" + workflow;
        var queueItem = queue(send(body(id(), "pending work must stay visible")));
        var before = projectWorkflows(list);
        assertEquals(workflow.toString(), before.get(0).path("workflowId").asString());

        var rejected = changeProjectWorkflow("DELETE", item, null, true);
        assertEquals(409, rejected.statusCode(), rejected.body());
        assertEquals("WORKFLOW_BUSY", JSON.readTree(rejected.body()).path("reasonCode").asString());
        assertEquals(before, projectWorkflows(list));
        assertTrue(projectWorkflows(list + "?view=trash").isEmpty());
        assertEquals("QUEUED", jdbc.queryForObject("select queue_state from wf_queue_slot where queue_item_id=?",
            String.class, queueItem));
    }

    private UUID queue(HttpResponse<String> accepted) {
        assertEquals(202,accepted.statusCode(),accepted.body());
        return UUID.fromString(JSON.readTree(accepted.body()).path("queueItemId").stringValue());
    }
    private void assertFull(HttpResponse<String> response) {
        assertEquals(429,response.statusCode(),response.body());
        var error=JSON.readTree(response.body());
        assertEquals("RATE_LIMITED",error.path("code").stringValue());
        assertEquals("QUEUE_FULL",error.path("reasonCode").stringValue());
        assertTrue(error.path("retryable").booleanValue());
        assertTrue(Integer.parseInt(response.headers().firstValue("Retry-After").orElseThrow())>0);
    }

    @Test void capacitySerializesBothRecipientAndWorkflowBoundaries() throws Exception {
        restartWith(new Limits(4,1000,2,1000,3600,1,2));
        try {
            UUID firstId=id();
            String first=body(firstId,"first");
            var receipt=send(first);
            UUID firstSlot=queue(receipt);
            queue(send(body(id(),"second")));
            assertFull(send(body(id(),"recipient over")));
            assertEquals(receipt.body(),get(commandUrl()+"/"+firstId,cookie).body());
            assertEquals(receipt.body(),send(first).body());

            // A distinct, legally scoped recipient in the same workflow.
            task=id();attempt=id();binding=id();
            jdbc.update("insert into wf_binding(binding_id,workflow_id,actor_id,profile_id,role,generation,active) values (?,?,?,?,'DEVELOPER',1,true)",binding,workflow,id(),profile);
            var repo=new WorkflowRepository(jdbc,tx);
            repo.createTask(new Task(task,workflow,null,Role.DEVELOPER,TaskLife.DRAFT,null,0,0,null));
            repo.transitionTask(workflow,task,0,TaskLife.READY,null,new WorkflowStateService.Facts(true,true,true));
            repo.createAttempt(new Attempt(attempt,task,workflow,binding,1,AttemptLife.CREATED,null,0,false),1);
            UUID otherSlot=queue(send(body(id(),"third")));
            long seq=jdbc.queryForObject("select workflow_seq from wf_workflow where workflow_id=?",Long.class,workflow);
            try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
                var start=new java.util.concurrent.CountDownLatch(1);
                var a=pool.submit(()->{start.await();return send(body(id(),"fourth A"));});
                var b=pool.submit(()->{start.await();return send(body(id(),"fourth B"));});
                start.countDown();
                var x=a.get(15,TimeUnit.SECONDS);var y=b.get(15,TimeUnit.SECONDS);
                queue(x.statusCode()==202?x:y);assertFull(x.statusCode()==202?y:x);
            }
            assertEquals(4,count("wf_logical_message"));assertEquals(4,count("wf_command_inbox"));assertEquals(4,count("wf_queue_slot"));
            assertEquals(seq+1,jdbc.queryForObject("select workflow_seq from wf_workflow where workflow_id=?",Long.class,workflow));
            assertEquals(4,jdbc.queryForObject("select count(*) from wf_message_version join wf_logical_message using(logical_message_id) where workflow_id=?",Integer.class,workflow));
            assertEquals(6,jdbc.queryForObject("select sum(next_seq) from wf_mailbox where workflow_id=?",Integer.class,workflow));
            store.withdraw(project,workflow,otherSlot,actor,true,0);
            assertFull(send(body(id(),"workflow above low")));
            store.withdraw(project,workflow,firstSlot,actor,true,0);
            queue(send(body(id(),"workflow recovered")));
        }finally{stopServer();startServer();}
    }

    @Test void utf8CapacitySurvivesRestartAndRecoversAtLowWater() throws Exception {
        // One CJK character plus a supplementary-plane emoji uses seven UTF-8 bytes.
        var limits=new Limits(20,8,20,1000,3600,1,2);
        restartWith(limits);
        try{
            var seven=queue(send(body(id(),"\u4e2d\ud83d\ude80")));
            var one=queue(send(body(id(),"x")));
            String blocked=body(id(),"y");
            assertFull(send(blocked));
            store.withdraw(project,workflow,one,actor,true,0);
            restartWith(limits);
            assertFull(send(blocked));
            store.withdraw(project,workflow,seven,actor,true,0);
            queue(send(blocked));
            assertEquals(3,count("wf_command_inbox"));
        }finally{stopServer();startServer();}
    }

    @Test void oversizedProposalLeavesLowRecipientOpenAndDatabaseFailuresHaveNoPartialWrites() throws Exception {
        restartWith(new Limits(100,1024,100,8,3600,1,2));
        try {
            assertFull(send(body(id(),"123456789")));
            assertEquals(0,count("wf_inbox_pressure"));
            String text=body(id(),"\u4e2d\ud83d\ude80x");
            jdbc.execute("create function f19_no_space() returns trigger language plpgsql as $$ begin raise exception 'capacity test' using errcode='53100'; end $$");
            jdbc.execute("create trigger f19_no_space before insert on wf_inbox_pressure for each row execute function f19_no_space()");
            try{
                var failed=send(text);
                assertEquals(503,failed.statusCode(),failed.body());
                assertEquals("STORAGE_UNAVAILABLE",JSON.readTree(failed.body()).path("reasonCode").stringValue());
                assertEquals(0,count("wf_mailbox"));assertEquals(0,count("wf_inbox_pressure"));assertEquals(0,count("wf_command_inbox"));
            }finally{
                jdbc.execute("drop trigger f19_no_space on wf_inbox_pressure");
                jdbc.execute("drop function f19_no_space()");
            }
            UUID slot=queue(send(text));
            assertEquals(2,jdbc.queryForObject("select flags from wf_inbox_pressure where scope_kind='RECIPIENT' and scope_id=?",Integer.class,binding));
            assertFull(send(body(id(),"one byte over")));
            store.withdraw(project,workflow,slot,actor,true,0);
            queue(send(body(id(),"fits")));
        }finally{stopServer();startServer();}
    }

    @Test void oldestPendingClosesIntakeWhileCancellationAndReplayStillPersist() throws Exception {
        restartWith(new Limits(100,1000,100,1000,2,1,2));
        try{
            UUID first=queue(send(body(id(),"aging")));
            Thread.sleep(2100);
            String blocked=body(id(),"waiting for drain");
            assertFull(send(blocked));
            String cancel=JSON.writeValueAsString(controlBody(id(),"CANCEL_WORKFLOW"));
            var accepted=send(cancel);
            assertEquals(202,accepted.statusCode(),accepted.body());assertEquals(accepted.body(),send(cancel).body());
            assertEquals(1,count("wf_control_event"));assertEquals(1,count("wf_control_outbox"));
            store.withdraw(project,workflow,first,actor,true,0);
            queue(send(blocked));
        }finally{stopServer();startServer();}
    }

    @Test void measuredVolumePreservesReserveAndClearsDurablePressureAfterRecovery() throws Exception {
        assertTrue(Files.getFileStore(work).getUsableSpace()<Long.MAX_VALUE-1);
        restartWith(new Limits(100,1000,100,1000,3600,Long.MAX_VALUE-1,Long.MAX_VALUE));
        try{
            String message=body(id(),"available after recovery");
            assertFull(send(message));
            assertEquals(0,count("wf_mailbox"));assertEquals(0,count("wf_command_inbox"));
            assertEquals(1,jdbc.queryForObject("select flags from wf_inbox_pressure where scope_kind='STORAGE' and scope_id=?",Integer.class,host));
            assertEquals(403,post(message,"bad-csrf",origin,cookie,false).statusCode());
            restartWith(new Limits(100,1000,100,1000,3600,1,2));
            queue(send(message));
            assertEquals(0,jdbc.queryForObject("select count(*) from wf_inbox_pressure where scope_kind='STORAGE' and scope_id=?",Integer.class,host));
        }finally{stopServer();startServer();}
    }

    @Test void simultaneousSameKeyCommitsExactlyOnce() throws Exception {
        UUID id=id(); String body=body(id,"concurrent");
        java.util.concurrent.Callable<HttpResponse<String>> call=() -> post(body,CSRF,origin,cookie,false);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try { var a=pool.submit(call); var b=pool.submit(call); var x=a.get(20,TimeUnit.SECONDS); var y=b.get(20,TimeUnit.SECONDS);
            assertEquals(202,x.statusCode(),x.body()); assertEquals(202,y.statusCode(),y.body()); assertEquals(JSON.readTree(x.body()),JSON.readTree(y.body())); assertOneEffect();
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void failureBeforeCommitLeavesNoCommandReceiptOrPartialBusinessRows() throws Exception {
        UUID id=id();
        jdbc.execute("create function be102_fail_outbox() returns trigger language plpgsql as $$ begin raise exception 'fixture before commit' using errcode='23514'; end $$");
        jdbc.execute("create trigger be102_fail_outbox before insert on wf_outbox for each row execute function be102_fail_outbox()");
        try { var response=post(body(id,"rollback"),CSRF,origin,cookie,false); assertEquals(503,response.statusCode(),response.body()); }
        finally { jdbc.execute("drop trigger be102_fail_outbox on wf_outbox"); jdbc.execute("drop function be102_fail_outbox()"); }
        assertEquals(404,get(commandUrl()+"/"+id,cookie).statusCode());
        for(String table:java.util.List.of("wf_command_inbox","wf_logical_message","wf_queue_slot","wf_event","wf_outbox","wf_mailbox"))
            assertEquals(java.util.List.of("wf_event","wf_outbox").contains(table)?(table.equals("wf_event")?baseEvent:baseOutbox):0,count(table),table);
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_message_version m join wf_logical_message l using(logical_message_id) where l.workflow_id=?",Integer.class,workflow));
        assertEquals(baseSeq,jdbc.queryForObject("select workflow_seq from wf_workflow where workflow_id=?",Long.class,workflow));
    }

    @Test void lostResponseAndLostWakeRecoverAfterServiceRecreation() throws Exception {
        UUID id=id(); loseWake.set(true); var lost=post(body(id,"recover"),CSRF,origin,cookie,true);
        assertEquals(204,lost.statusCode()); assertTrue(lost.body().isEmpty()); loseWake.set(false);
        assertOneEffect(); var before=store.pending(500).stream().filter(e -> e.workflowId().equals(workflow)).toList(); assertEquals(1,before.size());
        stopServer(); startServer();
        var receipt=get(commandUrl()+"/"+id,cookie); assertEquals(200,receipt.statusCode(),receipt.body());
        assertEquals(id.toString(),JSON.readTree(receipt.body()).path("commandId").asString());
        var after=store.pending(500).stream().filter(e -> e.workflowId().equals(workflow)).toList();
        assertEquals(before,after); assertOneEffect();
    }

    @Test void clientResetsTcpAfterCommitBeforeReceiptBytesAndCanRecoverByOriginalKey() throws Exception {
        UUID id=id(); byte[] content=body(id,"socket reset").getBytes(StandardCharsets.UTF_8);
        responseReady=new java.util.concurrent.CountDownLatch(1); clientDisconnected=new java.util.concurrent.CountDownLatch(1);
        try(var socket=new java.net.Socket("127.0.0.1",port)) {
            String headers="POST "+commandUrl()+" HTTP/1.1\r\nHost: 127.0.0.1:"+port+"\r\nOrigin: "+origin
                +"\r\nCookie: "+cookie+"\r\nX-CSRF-Token: "+CSRF+"\r\nX-Test-Drop-Response: reset"
                +"\r\nContent-Type: application/json\r\nContent-Length: "+content.length+"\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII)); socket.getOutputStream().write(content); socket.getOutputStream().flush();
            assertTrue(responseReady.await(10,TimeUnit.SECONDS),"controller did not commit before fixture timeout");
            socket.setSoTimeout(200);
            assertThrows(java.net.SocketTimeoutException.class,() -> socket.getInputStream().read(),"receipt bytes must still be buffered");
            socket.setSoLinger(true,0); socket.close(); clientDisconnected.countDown();
        } finally { clientDisconnected.countDown(); }
        var recovered=get(commandUrl()+"/"+id,cookie); assertEquals(200,recovered.statusCode(),recovered.body());
        assertEquals(id.toString(),JSON.readTree(recovered.body()).path("commandId").asString()); assertOneEffect();
    }

    @Test void actorScopeCsrfAndStrictPayloadAreEnforced() throws Exception {
        UUID id=id(); String body=body(id,"security"); assertEquals(202,post(body,CSRF,origin,cookie,false).statusCode());
        assertEquals(401,get(commandUrl()+"/"+id,null).statusCode());
        var csrfFailure=post(body,null,origin,cookie,false); assertEquals(403,csrfFailure.statusCode());
        Files.writeString(work.resolve("be102-actual-security-error.json"),csrfFailure.body());
        assertEquals(403,post(body,CSRF,"http://evil.example",cookie,false).statusCode());
        assertEquals(404,get("/api/projects/"+id()+"/workflows/"+workflow+"/commands/"+id,cookie).statusCode());
        ObjectNode invalid=(ObjectNode)JSON.readTree(body(id(),"bad")); invalid.put("nativeRef","forged");
        assertEquals(400,post(JSON.writeValueAsString(invalid),CSRF,origin,cookie,false).statusCode());
        assertEquals(400,post("{bad",CSRF,origin,cookie,false).statusCode());
        assertEquals(400,post(body(id(),"trailing")+" true",CSRF,origin,cookie,false).statusCode());
        assertEquals(400,post(body(id(),"precision").replace("\"schemaVersion\":1,","\"schemaVersion\":1.0000000000000000000001,"),CSRF,origin,cookie,false).statusCode());
        UUID other=id(); jdbc.update("update console_administrator set actor_id=? where singleton=true",other);
        try { assertEquals(404,get(commandUrl()+"/"+id,sessionCookie(other)).statusCode()); }
        finally { jdbc.update("update console_administrator set actor_id=? where singleton=true",actor); }
        qualified.set(false); assertEquals(200,get(commandUrl()+"/"+id,cookie).statusCode());
        assertEquals(409,post(body(id(),"unqualified"),CSRF,origin,cookie,false).statusCode()); assertOneEffect();
    }

    @Test void queuedWithdrawalLeavesDurableTombstoneAndNeverInvalidatesReceipt() throws Exception {
        UUID id=id(); var response=post(body(id,"withdraw"),CSRF,origin,cookie,false);
        assertEquals(202,response.statusCode(),response.body()); JsonNode receipt=JSON.readTree(response.body());
        UUID queue=UUID.fromString(receipt.path("queueItemId").asString());
        assertEquals("NOT_FOUND",assertThrows(WorkflowMailboxStore.Conflict.class,() -> store.withdraw(project,workflow,queue,id(),true,0)).reason());
        var tombstone=store.withdraw(project,workflow,queue,actor,true,0);
        assertEquals("1",tombstone.queueRevision()); assertEquals(tombstone,store.withdraw(project,workflow,queue,actor,true,0));
        assertEquals("WITHDRAWN",jdbc.queryForObject("select queue_state from wf_queue_slot where queue_item_id=?",String.class,queue));
        assertEquals(1,jdbc.queryForObject("select count(*) from wf_queue_withdrawal where queue_item_id=?",Integer.class,queue));
        assertEquals(0,store.pending(500).stream().filter(e -> e.workflowId().equals(workflow)).count());
        assertEquals(baseEvent+2,count("wf_event")); assertEquals(receipt,JSON.readTree(get(commandUrl()+"/"+id,cookie).body()));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,() -> jdbc.update(
            "update wf_queue_slot set queue_state='QUEUED',queue_revision=2 where queue_item_id=?",queue));
        Files.writeString(work.resolve("be102-withdrawn-event.json"),jdbc.queryForObject("select event_json::text from wf_event where event_id=?",String.class,tombstone.eventId()));
        UUID otherId=id(); var second=post(body(otherId,"claimed fixture"),CSRF,origin,cookie,false); assertEquals(202,second.statusCode(),second.body());
        UUID claimed=UUID.fromString(JSON.readTree(second.body()).path("queueItemId").asString());
        // Synthetic state only: this test does not invoke or certify native claim/send.
        jdbc.update("update wf_queue_slot set queue_state='CLAIMED',queue_revision=1 where queue_item_id=?",claimed);
        assertEquals("STATE_CONFLICT",assertThrows(WorkflowMailboxStore.Conflict.class,() -> store.withdraw(project,workflow,claimed,actor,true,1)).reason());
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_queue_withdrawal where queue_item_id=?",Integer.class,claimed));
    }

    @Test void consumerInboxAndDurableEffectCommitTogetherAndRetryWithoutDuplication() throws Exception {
        UUID id=id(); assertEquals(202,post(body(id,"consume"),CSRF,origin,cookie,false).statusCode());
        UUID effect=store.pending(500).stream().filter(e -> e.workflowId().equals(workflow)).findFirst().orElseThrow().effectId();
        jdbc.execute("create table be102_consumer_fixture(effect_id uuid primary key)");
        try {
            assertThrows(IllegalStateException.class,() -> store.consumeEffect(project,workflow,effect,"TEST_CONSUMER",e -> {
                jdbc.update("insert into be102_consumer_fixture values (?)",e.effectId()); throw new IllegalStateException("fixture rollback");
            }));
            assertEquals(0,jdbc.queryForObject("select count(*) from be102_consumer_fixture",Integer.class));
            assertEquals(0,jdbc.queryForObject("select count(*) from wf_consumer_inbox where effect_id=?",Integer.class,effect));
            assertEquals("PENDING",jdbc.queryForObject("select state from wf_outbox where effect_id=?",String.class,effect));
            assertTrue(store.consumeEffect(project,workflow,effect,"TEST_CONSUMER",e -> jdbc.update("insert into be102_consumer_fixture values (?)",e.effectId())));
            assertFalse(store.consumeEffect(project,workflow,effect,"TEST_CONSUMER",e -> fail("duplicate consumer effect")));
            assertEquals(1,jdbc.queryForObject("select count(*) from be102_consumer_fixture",Integer.class));
            assertEquals(1,jdbc.queryForObject("select count(*) from wf_consumer_inbox where effect_id=?",Integer.class,effect));
            assertThrows(org.springframework.dao.DataIntegrityViolationException.class,() -> jdbc.update("update wf_outbox set state='PENDING' where effect_id=?",effect));
        } finally { jdbc.execute("drop table be102_consumer_fixture"); }
    }

    @Test void inFlightBindingRevocationFencesHttpCommandUntilItsCommit() throws Exception {
        UUID id=id(); var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        try(Connection blocker=data.getConnection()) {
            blocker.setAutoCommit(false);
            try(var statement=blocker.prepareStatement("update wf_binding set active=false,generation=2 where binding_id=?")) {
                statement.setObject(1,binding); assertEquals(1,statement.executeUpdate());
            }
            var request=pool.submit(() -> post(body(id,"revocation race"),CSRF,origin,cookie,false));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10); boolean blocked=false;
            do {
                blocked=jdbc.queryForObject("select exists(select 1 from pg_stat_activity where application_name=? and wait_event_type='Lock' and query like '%from wf_binding%')",Boolean.class,applicationName);
                if(!blocked) Thread.sleep(25);
            } while(!blocked && System.nanoTime()<deadline);
            assertTrue(blocked,"HTTP mutation did not wait for binding lock"); blocker.commit();
            var result=request.get(15,TimeUnit.SECONDS); assertEquals(409,result.statusCode(),result.body());
            assertEquals("STALE_BINDING",JSON.readTree(result.body()).path("reasonCode").asString());
            assertEquals(404,get(commandUrl()+"/"+id,cookie).statusCode());
            for(String table:java.util.List.of("wf_command_inbox","wf_logical_message","wf_queue_slot","wf_event","wf_outbox"))
                assertEquals(java.util.List.of("wf_event","wf_outbox").contains(table)?(table.equals("wf_event")?baseEvent:baseOutbox):0,count(table),table);
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void grantRevisionAndBindingFactsAreRecheckedBeforePersistence() throws Exception {
        UUID command=id(); ObjectNode stale=(ObjectNode)JSON.readTree(body(command,"stale")); stale.put("expectedEntityRevision","1");
        var revision=post(JSON.writeValueAsString(stale),CSRF,origin,cookie,false); assertEquals(409,revision.statusCode(),revision.body());
        assertEquals("VERSION_CONFLICT",JSON.readTree(revision.body()).path("reasonCode").asString());
        jdbc.update("update wf_binding set generation=2 where binding_id=?",binding);
        var bindingError=post(body(command,"stale"),CSRF,origin,cookie,false); assertEquals(409,bindingError.statusCode(),bindingError.body());
        assertEquals("STALE_BINDING",JSON.readTree(bindingError.body()).path("reasonCode").asString());
        jdbc.update("update wf_authorization_grant set state='REVOKED' where grant_id=?",grant);
        var revoked=post(body(command,"stale"),CSRF,origin,cookie,false); assertEquals(409,revoked.statusCode(),revoked.body());
        assertEquals("STATE_CONFLICT",JSON.readTree(revoked.body()).path("reasonCode").asString());
        for(String table:java.util.List.of("wf_command_inbox","wf_logical_message","wf_queue_slot","wf_event","wf_outbox"))
            assertEquals(java.util.List.of("wf_event","wf_outbox").contains(table)?(table.equals("wf_event")?baseEvent:baseOutbox):0,count(table),table);
    }

    @Test void actualHttpInputRejectsAllFiveRawFailureClassesWithoutWrites() throws Exception {
        String original=body(id(),"BADTOKEN");
        byte[] good=original.getBytes(StandardCharsets.UTF_8); int offset=original.indexOf("BADTOKEN");
        byte[] invalidUtf8=good.clone(); invalidUtf8[offset]=(byte)0xff;
        var bad=java.util.List.of(
            invalidUtf8,
            original.replace("\"schemaVersion\":1,","\"schemaVersion\":NaN,").getBytes(StandardCharsets.UTF_8),
            original.replace("\"schemaVersion\":1,","\"schemaVersion\":Infinity,").getBytes(StandardCharsets.UTF_8),
            original.replace("\"schemaVersion\":1,","\"schemaVersion\":1,\"schemaVersion\":1,").getBytes(StandardCharsets.UTF_8),
            original.replace("BADTOKEN","\\uZZZZ").getBytes(StandardCharsets.UTF_8));
        for(byte[] raw:bad) {
            var response=postRaw(raw,CSRF,origin,cookie,false); assertEquals(400,response.statusCode(),response.body());
            assertEquals("INVALID_REQUEST",JSON.readTree(response.body()).path("reasonCode").asString());
        }
        for(String table:java.util.List.of("wf_command_inbox","wf_logical_message","wf_queue_slot","wf_event","wf_outbox")) assertEquals(java.util.List.of("wf_event","wf_outbox").contains(table)?(table.equals("wf_event")?baseEvent:baseOutbox):0,count(table));
    }

    record CrossWorkflowFacts(UUID firstWorkflow,UUID secondWorkflow,UUID firstQueue,UUID secondQueue,UUID firstEvent,UUID secondEvent) { }

    /** Two independently created real aggregates in one project; synthetic extra events are SQL fixtures only. */
    CrossWorkflowFacts crossWorkflowFacts() throws Exception {
        UUID firstWorkflow=workflow;
        var first=post(body(id(),"first scope"),CSRF,origin,cookie,false); assertEquals(202,first.statusCode(),first.body());
        UUID firstQueue=UUID.fromString(JSON.readTree(first.body()).path("queueItemId").asString());
        goal=id();grant=id();budget=id();workflow=id();profile=id();binding=id();task=id();attempt=id();
        host=jdbc.queryForObject("select host_id from wf_host_installation where singleton",UUID.class);
        var repo=new WorkflowRepository(jdbc,tx);
        repo.createFoundation(new Goal(goal,project,"second goal","acceptance"),new Grant(grant,project,goal,"owner","scope"),
            new Budget(budget,project,goal,grant,20,20,20,100,1000,null,null,null),
            new Workflow(workflow,project,host,goal,grant,budget,null,WorkflowLife.DRAFT,null,Phase.PREPARATION,Recovery.NONE,false,0),
            new Profile(profile,workflow,"fixture","1","fixture",AcceptanceMode.TOOL_ACK,
                "{\"facts\":[{\"field\":\"model\",\"requested\":\"fixture\",\"observed\":\"fixture\",\"applied\":\"fixture\",\"unknown\":false,\"evidenceRefs\":[\"evidence:fixture\"]}],\"capabilityEvidenceRefs\":[\"evidence:fixture\"]}"),
            new Binding(binding,workflow,actor,profile,Role.DEVELOPER,1,true));
        var yes=new WorkflowStateService.Facts(true,true,true);
        repo.transitionWorkflow(workflow,0,WorkflowLife.READY,null,yes);repo.transitionWorkflow(workflow,1,WorkflowLife.ACTIVE,null,yes);
        repo.createTask(new Task(task,workflow,null,Role.DEVELOPER,TaskLife.DRAFT,null,0,0,null));
        repo.transitionTask(workflow,task,0,TaskLife.READY,null,yes);
        repo.createAttempt(new Attempt(attempt,task,workflow,binding,1,AttemptLife.CREATED,null,0,false),1);
        var second=post(body(id(),"second scope"),CSRF,origin,cookie,false); assertEquals(202,second.statusCode(),second.body());
        UUID secondQueue=UUID.fromString(JSON.readTree(second.body()).path("queueItemId").asString());
        UUID firstEvent=id(),secondEvent=id();
        jdbc.update("insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at) values (?,100,?,?,cast('{}' as jsonb),now())",
            firstWorkflow,firstEvent,id());
        jdbc.update("insert into wf_event(workflow_id,workflow_seq,event_id,causation_id,event_json,created_at) values (?,100,?,?,cast('{}' as jsonb),now())",
            workflow,secondEvent,id());
        return new CrossWorkflowFacts(firstWorkflow,workflow,firstQueue,secondQueue,firstEvent,secondEvent);
    }

    static void assertScopeForeignKey(String constraint,Runnable insert) {
        var e=assertThrows(org.springframework.dao.DataIntegrityViolationException.class,insert::run);
        Throwable cause=e.getMostSpecificCause(); assertInstanceOf(java.sql.SQLException.class,cause);
        assertEquals("23503",((java.sql.SQLException)cause).getSQLState()); assertTrue(cause.getMessage().contains(constraint),cause.getMessage());
    }

    @Test void b1OutboxRejectsEventFromOtherWorkflow() throws Exception {
        var f=crossWorkflowFacts(); UUID effect=id();
        assertScopeForeignKey("wf_outbox_event_id_workflow_id_fkey",()->jdbc.update(
            "insert into wf_outbox(effect_id,workflow_id,event_id,effect_kind,created_at) values (?,?,?,'WORKFLOW_INITIALIZED',now())",
            effect,f.secondWorkflow(),f.firstEvent()));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_outbox where effect_id=?",Integer.class,effect));
    }

    @Test void b1WithdrawalRejectsQueueFromOtherWorkflow() throws Exception {
        var f=crossWorkflowFacts();
        assertScopeForeignKey("wf_queue_withdrawal_queue_item_id_workflow_id_fkey",()->jdbc.update(
            "insert into wf_queue_withdrawal(queue_item_id,workflow_id,actor_id,event_id,queue_revision,withdrawn_at) values (?,?,?,?,1,now())",
            f.firstQueue(),f.secondWorkflow(),actor,f.secondEvent()));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_queue_withdrawal where queue_item_id=?",Integer.class,f.firstQueue()));
    }

    @Test void b1WithdrawalRejectsEventFromOtherWorkflow() throws Exception {
        var f=crossWorkflowFacts();
        assertScopeForeignKey("wf_queue_withdrawal_event_id_workflow_id_fkey",()->jdbc.update(
            "insert into wf_queue_withdrawal(queue_item_id,workflow_id,actor_id,event_id,queue_revision,withdrawn_at) values (?,?,?,?,1,now())",
            f.secondQueue(),f.secondWorkflow(),actor,f.firstEvent()));
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_queue_withdrawal where queue_item_id=?",Integer.class,f.secondQueue()));
    }

    @Test void b1WithdrawalRejectsForeignQueueAndForeignEventTogether() throws Exception {
        var f=crossWorkflowFacts();
        var e=assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->jdbc.update(
            "insert into wf_queue_withdrawal(queue_item_id,workflow_id,actor_id,event_id,queue_revision,withdrawn_at) values (?,?,?,?,1,now())",
            f.firstQueue(),f.secondWorkflow(),actor,f.firstEvent()));
        assertInstanceOf(java.sql.SQLException.class,e.getMostSpecificCause());
        assertEquals("23503",((java.sql.SQLException)e.getMostSpecificCause()).getSQLState());
        assertEquals(0,jdbc.queryForObject("select count(*) from wf_queue_withdrawal where queue_item_id=?",Integer.class,f.firstQueue()));
    }
}

package dev.agentsmaster.web;

import dev.agentsmaster.persistence.*;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.api.ConversationController;
import dev.agentsmaster.web.api.ConversationLifecycleService;
import dev.agentsmaster.web.api.HistoryController;
import dev.agentsmaster.web.api.MessageController;
import dev.agentsmaster.web.api.ProjectController;
import dev.agentsmaster.web.api.ProjectDeletionService;
import dev.agentsmaster.web.api.ProjectDirectoryService;
import dev.agentsmaster.web.api.ProviderController;
import dev.agentsmaster.web.legacy.LegacyApiController;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import jakarta.servlet.http.Cookie;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.session.web.http.*;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Real PostgreSQL auth at the HTTP boundary (card T2.1).
 *
 * <p>Since the API convergence the boundary is exercised through the routes that survived: the session
 * cookie, CSRF token and origin check still gate writes, and a route the refactor removed answers 410 only
 * after the same gate — an anonymous call gets 401, never a hint that the route merely moved.
 */
class AuthenticationBoundaryIT {
    JdbcTemplate admin,jdbc;String schema;javax.sql.DataSource source;Path key;
    UUID actor;MockMvc mvc;JdbcIndexedSessionRepository cookies;AuthenticationStore accounts;
    Cookie anonymous,authenticated;String csrf,authCsrf;Path directory;
    static final String ORIGIN="https://console.example",PASSWORD="test-only-long-password";
    String recovery;
    private void database()throws Exception{
        String url=required("AGENTSMASTER_TEST_JDBC_URL"),user=required("AGENTSMASTER_TEST_JDBC_USER"),password=required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin=new JdbcTemplate(new DriverManagerDataSource(url,user,password));schema="task8_"+UUID.randomUUID().toString().replace("-","");admin.execute("create schema "+schema);
        source=new DriverManagerDataSource(url+(url.contains("?")?"&":"?")+"currentSchema="+schema,user,password);jdbc=new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
        key=Files.createTempFile("console-auth-key-",".bin");Files.write(key,TotpService.random(32));
        if(Files.getFileStore(key).supportsFileAttributeView("posix"))Files.setPosixFilePermissions(key,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
    }
    @AfterEach void clean()throws Exception{if(schema!=null)admin.execute("drop schema "+schema+" cascade");if(key!=null)Files.deleteIfExists(key);}
    @AfterEach void removeDirectory()throws Exception{if(directory!=null){try(var paths=Files.walk(directory)){paths.sorted(Comparator.reverseOrder()).forEach(path->{try{Files.deleteIfExists(path);}catch(java.io.IOException ignored){}});}}}
    static String required(String key){String value=System.getenv(key);if(value==null||value.isBlank())throw new IllegalStateException("Required integration configuration missing: "+key);return value;}
    /** Only the descriptor is read by the routes under test; no provider is launched here. */
    private record StubProvider(String providerId) implements dev.agentsmaster.runtime.provider.Provider{
        @Override public dev.agentsmaster.runtime.provider.ProviderDescriptor descriptor(){
            return new dev.agentsmaster.runtime.provider.ProviderDescriptor(providerId,providerId,"test","true",List.of("on-request"), dev.agentsmaster.adapter_api.ExecutionPolicyMappings.CODEX_TEMPLATE, java.util.Map.of(), null);
        }
        @Override public dev.agentsmaster.runtime.process.LaunchSpec launchSpec(dev.agentsmaster.runtime.provider.LaunchRequest request){
            throw new UnsupportedOperationException("no provider is launched in this IT");
        }
        @Override public dev.agentsmaster.adapter_api.driver.AgentDriver createDriver(dev.agentsmaster.runtime.RuntimeIo io,dev.agentsmaster.adapter_api.driver.AgentSignalSink sink){
            throw new UnsupportedOperationException("no provider is launched in this IT");
        }
    }
    @BeforeEach void fixture()throws Exception{
        database();
        jdbc.update("delete from console_recovery_codes");jdbc.update("delete from console_administrator");jdbc.update("delete from console_login_limits");jdbc.update("delete from spring_session");
        actor=UUID.randomUUID();var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        directory=Path.of("target","auth-it",UUID.randomUUID().toString()).toAbsolutePath().normalize();
        Files.createDirectories(directory);
        var totp=new TotpService(key,Clock.fixed(Instant.ofEpochSecond(59),ZoneOffset.UTC));accounts=new AuthenticationStore(jdbc,tx,totp);
        recovery=new AdministratorBootstrap(source,totp).create(actor,PASSWORD.toCharArray(),"GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ").recoveryCodes().getFirst();
        cookies=new JdbcIndexedSessionRepository(jdbc,tx);var sessionFilter=new SessionRepositoryFilter<>(cookies);var resolver=new CookieHttpSessionIdResolver();resolver.setCookieSerializer(new SecurityConfiguration().cookieSerializer());sessionFilter.setHttpSessionIdResolver(resolver);
        var json=JsonMapper.builder();new PersistenceConfiguration().taskStateJson().customize(json);
        var projects=new ProjectRepository(jdbc);var conversations=new ConversationRepository(jdbc);
        var registry=new ProviderRegistry(List.of(new StubProvider("codex")));
        var imports=new dev.agentsmaster.web.imports.ProjectImportService(jdbc,source,
            new ImportOperationRepository(jdbc),projects,conversations,registry,null,"git",
            new dev.agentsmaster.persistence.workflow.authority.JdbcSessionHostSessionAuthority(jdbc));
        var setup=new ConsoleSetupService(source,totp,new ConsoleSecretCipher(key),Clock.systemUTC());
        mvc=MockMvcBuilders.standaloneSetup(new LoginController(accounts),new ConsoleSetupController(setup),new ProjectController(projects,imports,registry,ProjectDirectoryService.withoutRoot(),
                new ProjectDeletionService(jdbc,tx,new dev.agentsmaster.web.attachments.AttachmentStorage(""))),
                new ConversationController(projects,conversations,registry,new ProviderCatalogRepository(jdbc),
                    new ConversationLifecycleService(jdbc,tx,conversations)),
                new MessageController(conversations,projects,new RunJournal(jdbc,tx)),
                new HistoryController(conversations,new MessageRepository(jdbc),
                    new dev.agentsmaster.persistence.AttachmentRepository(jdbc),
                    new dev.agentsmaster.persistence.AttachmentUploadRepository(jdbc),
                    new dev.agentsmaster.persistence.RunEventRepository(jdbc)),
                new ProviderController(registry,projects,new dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService(
                    dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService.CatalogStore.jdbc(
                        new ProviderCatalogRepository(jdbc),projects,new TaskRunRepository(jdbc)),
                    (providerId,cwd,modelId,timeout)->{throw new UnsupportedOperationException("no probe in this IT");},
                    java.time.Clock.systemUTC())),new LegacyApiController())
            .defaultRequest(get("/").header("Host","console.example"))
            .setControllerAdvice(new ContractErrorAdvice()).setMessageConverters(new org.springframework.http.converter.json.JacksonJsonHttpMessageConverter(json.build()))
            .addFilters(sessionFilter,new SecurityConfiguration.Boundary(cookies,accounts,ORIGIN)).build();
        var bootstrap=mvc.perform(get("/api/auth/session").secure(true)).andExpect(status().isOk()).andReturn();anonymous=bootstrap.getResponse().getCookie("AM_SESSION");csrf=JsonMapper.builder().build().readTree(bootstrap.getResponse().getContentAsString()).path("csrfToken").asString();
    }
    void freshAnonymous()throws Exception{var boot=mvc.perform(get("/api/auth/session").secure(true)).andReturn();anonymous=boot.getResponse().getCookie("AM_SESSION");csrf=JsonMapper.builder().build().readTree(boot.getResponse().getContentAsString()).path("csrfToken").asString();}
    MvcResult login(String totp,String recovery)throws Exception{return mvc.perform(post("/api/auth/login").secure(true).cookie(anonymous).header("Origin",ORIGIN).header("X-CSRF-Token",csrf).contentType("application/json").content(JsonMapper.builder().build().writeValueAsString(new LoginController.LoginRequest(PASSWORD,totp,recovery)))).andReturn();}
    void authenticate()throws Exception{var login=login("287082",null);assertEquals(200,login.getResponse().getStatus());authenticated=login.getResponse().getCookie("AM_SESSION");authCsrf=JsonMapper.builder().build().readTree(login.getResponse().getContentAsString()).path("csrfToken").asString();}
    String register()throws Exception{
        var created=mvc.perform(post("/api/projects/register").secure(true).cookie(authenticated)
                .header("Origin",ORIGIN).header("X-CSRF-Token",authCsrf).contentType("application/json")
                .content(JsonMapper.builder().build().writeValueAsString(
                    Map.of("directory",directory.toString(),"providerId","codex"))))
            .andExpect(status().isCreated()).andReturn();
        return JsonMapper.builder().build().readTree(created.getResponse().getContentAsString()).path("projectId").asString();
    }
    @Test void anonymousSessionCanFetchLoginCsrfWithoutCreatingAnAdministrator()throws Exception{
        jdbc.update("delete from console_recovery_codes");jdbc.update("delete from console_administrator");
        mvc.perform(get("/api/auth/session").secure(true)).andExpect(status().isOk()).andExpect(jsonPath("$.authenticated").value(false)).andExpect(jsonPath("$.csrfToken").isNotEmpty());
        assertEquals(0,jdbc.queryForObject("select count(*) from console_administrator",Integer.class));assertTrue(anonymous.getSecure());assertTrue(anonymous.isHttpOnly());
        assertEquals("Strict",anonymous.getAttribute("SameSite"));
    }
    @Test void setupStatusIsAnonymousAndRevealsOnlyInitialized()throws Exception{
        mvc.perform(get("/api/setup/status").secure(true)).andExpect(status().isOk())
            .andExpect(content().json("{\"initialized\":true}"))
            .andExpect(jsonPath("$.*",org.hamcrest.Matchers.hasSize(1)));
    }
    @Test void hostMismatchIsDeniedBeforeAnonymousSessionEvenWithForgedForwardingHeaders()throws Exception{
        mvc.perform(get("/api/auth/session").header("Host","evil.example")
                .header("Forwarded","host=console.example;proto=https")
                .header("X-Forwarded-Host","console.example").header("X-Forwarded-Proto","https"))
            .andExpect(status().isForbidden()).andExpect(cookie().doesNotExist("AM_SESSION"));
        mvc.perform(get("/api/auth/session").header("Host","console.example:443")
                .header("Forwarded","host=evil.example;proto=http"))
            .andExpect(status().isOk());
    }
    @Test void keyInitializationReadsAdministratorExistenceAndNeverRekeysAnExistingAccount()throws Exception{
        Path parent=Files.createTempDirectory("auth-init-");
        try {
            if(Files.getFileStore(parent).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(parent,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            else Files.getFileAttributeView(parent,java.nio.file.attribute.AclFileAttributeView.class)
                .setAcl(AuthenticationKeyFileTest.privateAcl(parent));
            Path missing=parent.resolve("auth.key");var configuration=new SecurityConfiguration();
            assertThrows(IllegalStateException.class,()->configuration.authenticationKeyFile(jdbc,new dev.agentsmaster.persistence.release.SchemaReady(31),missing.toString()));
            assertFalse(Files.exists(missing));
            jdbc.update("delete from console_recovery_codes");jdbc.update("delete from console_administrator");
            assertEquals(missing,configuration.authenticationKeyFile(jdbc,new dev.agentsmaster.persistence.release.SchemaReady(31),missing.toString()));
            assertEquals(32,Files.size(missing));
        } finally {Files.deleteIfExists(parent.resolve("auth.key"));Files.deleteIfExists(parent);}
    }
    @Test void csrfIsValidatedRatherThanAcceptingAnyNonemptyHeader()throws Exception{
        authenticate();int before=jdbc.queryForObject("select count(*) from project",Integer.class);
        String body=JsonMapper.builder().build().writeValueAsString(Map.of("directory",directory.toString()));
        mvc.perform(post("/api/projects/register").secure(true).cookie(authenticated).header("X-CSRF-Token","invented").header("Origin","https://evil.example").contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/projects/register").secure(true).cookie(authenticated).header("Origin",ORIGIN).contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout").secure(true).cookie(authenticated).header("Origin","https://evil.example").header("X-CSRF-Token",authCsrf)).andExpect(status().isForbidden());
        assertEquals(before,jdbc.queryForObject("select count(*) from project",Integer.class));
    }
    @Test void matrixPathCannotBypassLoginCsrfAndOrigin()throws Exception{
        mvc.perform(post("/api;/auth/login").contentType("application/json").content("{\"password\":\"wrong\",\"totp\":\"000000\"}"))
            .andExpect(status().isForbidden());
    }
    @Test void passwordAndTotpLoginRotatesSessionAndPersistsReplayCounter()throws Exception{
        authenticate();assertNotEquals(anonymous.getValue(),authenticated.getValue());assertNotEquals(csrf,authCsrf);
        mvc.perform(get("/api/projects").secure(true).cookie(authenticated)).andExpect(status().isOk());
        assertEquals(1L,jdbc.queryForObject("select last_totp_counter from console_administrator",Long.class));freshAnonymous();assertEquals(401,login("287082",null).getResponse().getStatus());
        assertNotEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",jdbc.queryForObject("select totp_ciphertext from console_administrator",String.class));
    }
    /** The converged core: a registered directory becomes a project the browser can list and open. */
    @Test void theProjectSurfaceIsAvailableToAnAuthenticatedBrowser()throws Exception{
        authenticate();
        String projectId=register();
        mvc.perform(get("/api/projects").secure(true).cookie(authenticated)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].projectId").value(projectId))
            .andExpect(jsonPath("$[0].canonicalDirectory").value(directory.toString()));
        mvc.perform(get("/api/projects/"+projectId+"/conversations").secure(true).cookie(authenticated))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/providers").secure(true).cookie(authenticated)).andExpect(status().isOk());
    }
    /**
     * A removed route answers 410 with the replacement, but only to an authenticated caller: the boundary
     * runs first, so an anonymous client cannot use the migration hint as a route inventory.
     */
    @Test void legacyRoutesAnswerGoneAfterTheSameAuthenticationGate()throws Exception{
        String gone="/api/sessions";
        mvc.perform(get(gone)).andExpect(status().isUnauthorized());
        authenticate();
        mvc.perform(get(gone).secure(true).cookie(authenticated)).andExpect(status().isGone())
            .andExpect(jsonPath("$.code").value("GONE"))
            .andExpect(jsonPath("$.retryable").value(false))
            .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("/api/projects/{projectId}/conversations")));
        mvc.perform(post("/api/sessions").secure(true).cookie(authenticated).header("Origin",ORIGIN)
                .header("X-CSRF-Token",authCsrf).contentType("application/json").content("{\"not\":\"json\"}"))
            .andExpect(status().isGone());
    }
    @Test void recoveryCodeIsHashedAndAcceptedOnlyOnce()throws Exception{
        assertEquals(200,login(null,recovery).getResponse().getStatus());freshAnonymous();assertEquals(401,login(null,recovery).getResponse().getStatus());
        assertEquals(1,jdbc.queryForObject("select count(*) from console_recovery_codes where used_at is not null",Integer.class));
        assertEquals(10,jdbc.queryForObject("select count(*) from console_recovery_codes where length(code_hash)=64",Integer.class));
    }
    @Test void unauthenticatedAndForeignResourcesAreDenied()throws Exception{
        mvc.perform(get("/api/projects").header("X-Actor-Id",actor)).andExpect(status().isUnauthorized());authenticate();
        mvc.perform(get("/api/conversations/"+UUID.randomUUID()).secure(true).cookie(authenticated)).andExpect(status().isNotFound());
    }
    @Test void logoutAndDatabaseExpiryRevokePersistentSession()throws Exception{
        authenticate();mvc.perform(post("/api/auth/logout").secure(true).cookie(authenticated).header("Origin",ORIGIN).header("X-CSRF-Token",authCsrf)).andExpect(status().isOk());
        mvc.perform(get("/api/projects").secure(true).cookie(authenticated)).andExpect(status().isUnauthorized());assertEquals(0,jdbc.queryForObject("select count(*) from spring_session",Integer.class));
    }
    @Test void rateLimitSurvivesRepeatedHttpRequestsAndDoesNotResetOnFailure()throws Exception{
        for(int i=0;i<5;i++)assertEquals(401,login("000000",null).getResponse().getStatus());assertEquals(429,login("000000",null).getResponse().getStatus());
    }
    @Test void independentAuthenticationStoresRaceToConsumeTotpAndRecoveryOnlyOnce()throws Exception{
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));var second=new AuthenticationStore(new JdbcTemplate(source),tx,new TotpService(key,Clock.fixed(Instant.ofEpochSecond(59),ZoneOffset.UTC)));
        for(boolean useRecovery:List.of(false,true)){
            var ready=new java.util.concurrent.CountDownLatch(2);var start=new java.util.concurrent.CountDownLatch(1);
            try(var workers=java.util.concurrent.Executors.newFixedThreadPool(2)){
                java.util.function.Function<AuthenticationStore,java.util.concurrent.Callable<UUID>> attempt=store->()->{ready.countDown();assertTrue(start.await(10,java.util.concurrent.TimeUnit.SECONDS));return store.authenticate(PASSWORD,useRecovery?null:"287082",useRecovery?recovery:null,"race-client");};
                var first=workers.submit(attempt.apply(accounts));var peer=workers.submit(attempt.apply(second));assertTrue(ready.await(10,java.util.concurrent.TimeUnit.SECONDS));start.countDown();
                assertEquals(1,java.util.stream.Stream.of(first.get(30,java.util.concurrent.TimeUnit.SECONDS),peer.get(30,java.util.concurrent.TimeUnit.SECONDS)).filter(Objects::nonNull).count());
            }
        }
        assertEquals(1L,jdbc.queryForObject("select last_totp_counter from console_administrator",Long.class));assertEquals(1,jdbc.queryForObject("select count(*) from console_recovery_codes where used_at is not null",Integer.class));
    }
}

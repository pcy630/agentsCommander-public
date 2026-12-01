package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import jakarta.servlet.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.session.web.http.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

/** Real database/session boundary: incomplete setup never becomes a business principal. */
class SetupFlowIT {
    static final String PASSWORD="setup-test-long-password", ORIGIN="https://console.example";
    static JdbcTemplate admin,jdbc; static DriverManagerDataSource source; static String schema; static Path key;
    static final JsonMapper JSON=JsonMapper.builder().build();
    MutableClock clock; TotpService totp; ConsoleSetupService setup; AuthenticationStore accounts;
    MockMvc mvc; JdbcIndexedSessionRepository sessions; Probe probe;
    static class MutableClock extends Clock {
        Instant time=Instant.parse("2026-10-25T06:00:00Z");
        public ZoneId getZone(){return ZoneOffset.UTC;} public Clock withZone(ZoneId zone){return this;}
        public Instant instant(){return time;}
    }
    @RestController static class Probe {
        TrustedActor.StreamSession stream;
        @GetMapping("/api/business") Map<String,Boolean> business(HttpServletRequest request){
            stream=TrustedActor.streamSession(request);return Map.of("ok",true);
        }
        @PostMapping("/api/business") Map<String,Boolean> write(){return Map.of("ok",true);}
    }
    @BeforeAll static void database()throws Exception {
        String url=required("AGENTSMASTER_TEST_JDBC_URL"), user=required("AGENTSMASTER_TEST_JDBC_USER"), password=required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin=new JdbcTemplate(new DriverManagerDataSource(url,user,password));schema="setup_"+UUID.randomUUID().toString().replace("-","");admin.execute("create schema "+schema);
        source=new DriverManagerDataSource(url+(url.contains("?")?"&":"?")+"currentSchema="+schema,user,password);jdbc=new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
        key=Files.createTempFile("setup-auth-",".key");Files.write(key,TotpService.random(32));
        if(Files.getFileStore(key).supportsFileAttributeView("posix"))Files.setPosixFilePermissions(key,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
    }
    static String required(String name){String value=System.getenv(name);if(value==null||value.isBlank())throw new IllegalStateException("Missing integration configuration: "+name);return value;}
    @AfterAll static void clean()throws Exception {if(schema!=null)admin.execute("drop schema "+schema+" cascade");if(key!=null)Files.deleteIfExists(key);}
    @BeforeEach void fixture(){
        jdbc.execute("truncate console_setup_enrollment,console_setup_limits,console_recovery_codes,console_administrator,console_login_limits,spring_session cascade");
        jdbc.update("update console_setup_state set generation=0,code_hash=null,code_expires_at=null,code_consumed_at=null");
        clock=new MutableClock();totp=new TotpService(key,clock);var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        setup=new ConsoleSetupService(source,totp,new ConsoleSecretCipher(key),clock);accounts=new AuthenticationStore(jdbc,tx,totp);
        sessions=new JdbcIndexedSessionRepository(jdbc,tx);var filter=new SessionRepositoryFilter<>(sessions);
        var resolver=new CookieHttpSessionIdResolver();resolver.setCookieSerializer(new SecurityConfiguration().cookieSerializer());filter.setHttpSessionIdResolver(resolver);
        probe=new Probe();mvc=MockMvcBuilders.standaloneSetup(new LoginController(accounts),new ConsoleSetupController(setup),probe)
            .defaultRequest(get("/").secure(true).header("Host","console.example"))
            .setControllerAdvice(new ContractErrorAdvice()).addFilters(filter,new SecurityConfiguration.Boundary(sessions,accounts,new ConsoleNetworkPolicy(ORIGIN,"remote","",false),setup)).build();
    }
    String binding(){return Base64.getUrlEncoder().withoutPadding().encodeToString(TotpService.random(32));}
    ConsoleSetupService.Authorization authorize(String binding){return setup.authorize(setup.issueCode(),binding,"test-client");}
    String code(String secret)throws Exception {
        var bytes=new java.io.ByteArrayOutputStream();int buffer=0,bits=0;
        for(char c:secret.toCharArray()){buffer=(buffer<<5)|"ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c);bits+=5;if(bits>=8){bits-=8;bytes.write((buffer>>bits)&255);}}
        return TotpService.value(bytes.toByteArray(),clock.instant().getEpochSecond()/30);
    }
    ConsoleSetupService.Result complete(ConsoleSetupService.Authorization auth,String binding)throws Exception {
        return setup.complete(auth.id(),binding,PASSWORD,PASSWORD,code(setup.enrollment(auth.id(),binding).secret()),"test-client");
    }
    void failure(ErrorCode expected,org.junit.jupiter.api.function.Executable action){assertEquals(expected,assertThrows(RepositoryException.class,action).code());}
    @Test void codeIsHashOnlyExpiresAndIsConsumedExactlyOnce(){
        String code=setup.issueCode();assertTrue(code.matches("[A-Za-z0-9_-]{43}"));assertNotEquals(code,jdbc.queryForObject("select code_hash from console_setup_state",String.class));
        failure(ErrorCode.UNAUTHENTICATED,()->setup.authorize("wrong",binding(),"bad"));
        clock.time=clock.time.plusSeconds(901);failure(ErrorCode.UNAUTHENTICATED,()->setup.authorize(code,binding(),"expired"));
        String fresh=setup.issueCode();String binding=binding();setup.authorize(fresh,binding,"one");failure(ErrorCode.UNAUTHENTICATED,()->setup.authorize(fresh,binding(),"two"));
    }
    @Test void reissueRevokesCodesAndAlreadyAuthorizedSessions(){
        String binding=binding(),oldCode=setup.issueCode();var auth=setup.authorize(oldCode,binding,"first");String fresh=setup.issueCode();
        failure(ErrorCode.UNAUTHENTICATED,()->setup.enrollment(auth.id(),binding));failure(ErrorCode.UNAUTHENTICATED,()->setup.authorize(oldCode,binding(),"old"));
        assertNotNull(setup.authorize(fresh,binding(),"new"));
    }
    @Test void enrollmentIsStableEncryptedAndBoundToSession(){
        String binding=binding();var auth=authorize(binding);var enrollment=setup.enrollment(auth.id(),binding);
        assertEquals(enrollment,setup.enrollment(auth.id(),binding));assertTrue(enrollment.otpauthUri().startsWith("otpauth://totp/"));
        assertFalse(jdbc.queryForObject("select seed_ciphertext from console_setup_enrollment",String.class).contains(enrollment.secret()));
        failure(ErrorCode.UNAUTHENTICATED,()->setup.enrollment(auth.id(),binding()));
    }
    @Test void validTotpCompletesOnceAndRetryReturnsSameEncryptedRecoveryResult()throws Exception {
        String binding=binding();var auth=authorize(binding);var enrollment=setup.enrollment(auth.id(),binding);
        failure(ErrorCode.INVALID_REQUEST,()->setup.complete(auth.id(),binding,PASSWORD,"mismatch",code(enrollment.secret()),"test-client"));
        failure(ErrorCode.UNAUTHENTICATED,()->setup.complete(auth.id(),binding,PASSWORD,PASSWORD,"invalid","test-client"));
        assertFalse(setup.initialized());var result=complete(auth,binding);
        assertTrue(setup.initialized());assertEquals(10,new HashSet<>(result.recoveryCodes()).size());assertEquals(result,setup.result(auth.id(),binding));
        assertEquals(result,setup.complete(auth.id(),binding,PASSWORD,PASSWORD,code(enrollment.secret()),"test-client"));assertEquals(1,jdbc.queryForObject("select count(*) from console_administrator",Integer.class));
        String ciphertext=jdbc.queryForObject("select result_ciphertext from console_setup_enrollment",String.class);
        for(String recovery:result.recoveryCodes())assertFalse(ciphertext.contains(recovery));
        assertNull(accounts.authenticate(PASSWORD,code(enrollment.secret()),null,"counter-replay"));
        failure(ErrorCode.UNAUTHENTICATED,()->setup.result(auth.id(),binding()));
        setup.acknowledge(auth.id(),binding,true,"ack");assertNull(jdbc.queryForObject("select result_ciphertext from console_setup_enrollment",String.class));
        assertNull(jdbc.queryForObject("select seed_ciphertext from console_setup_enrollment",String.class));failure(ErrorCode.UNAUTHENTICATED,()->setup.result(auth.id(),binding));
        failure(ErrorCode.STATE_CONFLICT,()->setup.issueCode());
    }
    @Test void expiredResultIsRemovedAndCannotBeRetrieved()throws Exception {
        String binding=binding();var auth=authorize(binding);complete(auth,binding);clock.time=clock.time.plusSeconds(901);
        failure(ErrorCode.UNAUTHENTICATED,()->setup.result(auth.id(),binding));setup.cleanupExpired();
        assertEquals(0,jdbc.queryForObject("select count(*) from console_setup_enrollment where result_ciphertext is not null or seed_ciphertext is not null",Integer.class));
    }
    @Test void failedRecoveryInsertRollsBackAccountAndKeepsAuthorizationUsable()throws Exception {
        String binding=binding();var auth=authorize(binding);
        jdbc.execute("create function fail_setup_recovery() returns trigger language plpgsql as $f$ begin raise exception 'forced failure'; end $f$");
        jdbc.execute("create trigger fail_setup_recovery before insert on console_recovery_codes for each row execute function fail_setup_recovery()");
        try{assertThrows(org.springframework.dao.DataAccessException.class,()->complete(auth,binding));assertFalse(setup.initialized());}
        finally{jdbc.execute("drop trigger fail_setup_recovery on console_recovery_codes");jdbc.execute("drop function fail_setup_recovery()");}
        assertNotNull(complete(auth,binding));
    }
    @Test void concurrentAuthorizationConsumesOneCode()throws Exception {
        String code=setup.issueCode();var start=new CountDownLatch(1);
        try(var workers=Executors.newFixedThreadPool(2)){
            Callable<Boolean> attempt=()->{start.await();try{setup.authorize(code,binding(),"race");return true;}catch(RepositoryException e){assertEquals(ErrorCode.UNAUTHENTICATED,e.code());return false;}};
            var a=workers.submit(attempt);var b=workers.submit(attempt);start.countDown();assertNotEquals(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS));
        }
    }
    @Test void concurrentLegacyBootstrapAndWebSetupCreateExactlyOneAdministrator()throws Exception {
        String binding=binding();var auth=authorize(binding);String code=code(setup.enrollment(auth.id(),binding).secret());var start=new CountDownLatch(1);
        try(var workers=Executors.newFixedThreadPool(2)){
            var a=workers.submit(()->{start.await();try{setup.complete(auth.id(),binding,PASSWORD,PASSWORD,code,"race-web");return true;}catch(RepositoryException conflict){return false;}});
            var b=workers.submit(()->{start.await();try{new AdministratorBootstrap(source,totp).create(UUID.randomUUID(),PASSWORD.toCharArray(),"GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");return true;}catch(IllegalStateException conflict){return false;}});
            start.countDown();assertNotEquals(a.get(30,TimeUnit.SECONDS),b.get(30,TimeUnit.SECONDS));
        }
        assertEquals(1,jdbc.queryForObject("select count(*) from console_administrator",Integer.class));assertEquals(10,jdbc.queryForObject("select count(*) from console_recovery_codes",Integer.class));
    }
    @Test void setupAttemptsHaveIndependentPersistentLimits(){
        setup.issueCode();for(int i=0;i<5;i++)failure(ErrorCode.UNAUTHENTICATED,()->setup.authorize("incorrect",binding(),"same-client"));
        failure(ErrorCode.RATE_LIMITED,()->setup.authorize("incorrect",binding(),"same-client"));assertEquals(0,jdbc.queryForObject("select count(*) from console_login_limits",Integer.class));
    }
    @Test void disabledExistingAdministratorStillBlocksReinitialization(){
        new AdministratorBootstrap(source,totp).create(UUID.randomUUID(),PASSWORD.toCharArray(),"GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        jdbc.update("update console_administrator set enabled=false");assertTrue(setup.initialized());
        failure(ErrorCode.STATE_CONFLICT,()->setup.issueCode());
        failure(ErrorCode.STATE_CONFLICT,()->setup.authorize(binding(),binding(),"disabled-account"));
    }
    @Test void recoveryWithoutAdministratorDoesNotInitializeAnAccount(){
        failure(ErrorCode.STATE_CONFLICT,()->setup.recover(PASSWORD.toCharArray(),"GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ","000000"));
        assertFalse(setup.initialized());assertEquals(0,jdbc.queryForObject("select count(*) from console_recovery_codes",Integer.class));
    }
    @Test void recoveryPreservesActorFencesOldAuthenticationAndReplacesEveryCredential()throws Exception {
        UUID actor=UUID.randomUUID();var initial=new AdministratorBootstrap(source,totp).create(actor,PASSWORD.toCharArray(),"GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        var old=accounts.authenticateWithGeneration(PASSWORD,null,initial.recoveryCodes().getFirst(),"before");assertEquals(0,old.generation());
        String seed="JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP";var changed=setup.recover("new-password-for-recovery".toCharArray(),seed,code(seed));
        assertEquals(actor,changed.actorId());assertFalse(accounts.enabled(actor,old.generation()));assertEquals(1,jdbc.queryForObject("select credential_generation from console_administrator",Long.class));
        assertNull(accounts.authenticate(PASSWORD,null,initial.recoveryCodes().get(1),"old-password"));
        assertNull(accounts.authenticate("new-password-for-recovery",null,initial.recoveryCodes().get(1),"old-recovery"));
        assertEquals(actor,accounts.authenticate("new-password-for-recovery",null,changed.recoveryCodes().getFirst(),"new"));
        assertNull(accounts.authenticate("new-password-for-recovery",code(seed),null,"binding-replay"));
        clock.time=clock.time.plusSeconds(30);
        assertNull(accounts.authenticate("new-password-for-recovery",code("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"),null,"old-authenticator"));
        assertEquals(actor,accounts.authenticate("new-password-for-recovery",code(seed),null,"new-authenticator"));
    }
    @Test void recoveryWithDifferentValidKeyLeavesCredentialsSetupAndSessionsUntouched()throws Exception {
        String binding=binding();var authorization=authorize(binding);var created=complete(authorization,binding);
        Browser anonymous=anonymous();var login=write("/api/auth/login",anonymous,Map.of("password",PASSWORD,"recoveryCode",created.recoveryCodes().getFirst()));
        assertEquals(200,login.getResponse().getStatus());Cookie logged=login.getResponse().getCookie("AM_SESSION");
        mvc.perform(get("/api/business").cookie(logged)).andExpect(status().isOk());assertTrue(probe.stream.isValid());
        var accountBefore=jdbc.queryForMap("select * from console_administrator");
        var recoveryBefore=jdbc.queryForList("select * from console_recovery_codes order by code_hash");
        var stateBefore=jdbc.queryForMap("select * from console_setup_state");
        var enrollmentBefore=jdbc.queryForList("select * from console_setup_enrollment order by id");
        var sessionsBefore=jdbc.queryForList("select * from spring_session order by primary_id");
        var attributesBefore=jdbc.queryForList("select session_primary_id,attribute_name,encode(attribute_bytes,'hex') as bytes from spring_session_attributes order by session_primary_id,attribute_name");
        Path otherKey=Files.createTempFile("setup-wrong-auth-",".key");
        try {
            byte[] different=Files.readAllBytes(key);different[0]^=1;Files.write(otherKey,different);Arrays.fill(different,(byte)0);
            if(Files.getFileStore(otherKey).supportsFileAttributeView("posix"))Files.setPosixFilePermissions(otherKey,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            var wrongKeySetup=new ConsoleSetupService(source,new TotpService(otherKey,clock),new ConsoleSecretCipher(otherKey),clock);
            String seed="JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP";
            assertThrows(IllegalStateException.class,()->wrongKeySetup.recover("replacement-console-password".toCharArray(),seed,code(seed)));
            assertEquals(accountBefore,jdbc.queryForMap("select * from console_administrator"));
            assertEquals(recoveryBefore,jdbc.queryForList("select * from console_recovery_codes order by code_hash"));
            assertEquals(stateBefore,jdbc.queryForMap("select * from console_setup_state"));
            assertEquals(enrollmentBefore,jdbc.queryForList("select * from console_setup_enrollment order by id"));
            assertEquals(sessionsBefore,jdbc.queryForList("select * from spring_session order by primary_id"));
            assertEquals(attributesBefore,jdbc.queryForList("select session_primary_id,attribute_name,encode(attribute_bytes,'hex') as bytes from spring_session_attributes order by session_primary_id,attribute_name"));
            assertEquals(created,setup.result(authorization.id(),binding));assertTrue(probe.stream.isValid());
            mvc.perform(get("/api/business").cookie(logged)).andExpect(status().isOk());
            assertEquals(created.actorId(),accounts.authenticate(PASSWORD,null,created.recoveryCodes().get(1),"original-key-retained"));
            var recovered=setup.recover("replacement-console-password".toCharArray(),seed,code(seed));
            assertEquals(created.actorId(),recovered.actorId());
            String encrypted=jdbc.queryForObject("select totp_ciphertext from console_administrator",String.class);
            assertTrue(totp.acceptedCounter(created.actorId(),encrypted,code(seed),-1)>=0);
            assertEquals(-1,totp.acceptedCounter(UUID.randomUUID(),encrypted,code(seed),-1));
        } finally {Files.deleteIfExists(otherKey);}
    }
    record Browser(Cookie cookie,String csrf){}
    Browser anonymous()throws Exception {var response=mvc.perform(get("/api/auth/session")).andExpect(status().isOk()).andReturn().getResponse();return new Browser(response.getCookie("AM_SESSION"),JSON.readTree(response.getContentAsString()).path("csrfToken").asString());}
    MvcResult write(String path,Browser browser,Object body)throws Exception {return mvc.perform(post(path).cookie(browser.cookie()).header("Origin",ORIGIN).header("X-CSRF-Token",browser.csrf()).contentType("application/json").content(JSON.writeValueAsString(body))).andReturn();}
    @Test void restrictedHttpSessionCannotAccessBusinessAndAllWritesRequireExactCsrfAndOrigin()throws Exception {
        Browser anonymous=anonymous();String code=setup.issueCode();
        mvc.perform(get("/api/setup/status")).andExpect(status().isOk()).andExpect(content().json("{\"initialized\":false}"));
        mvc.perform(get("/api/setup/enrollment").cookie(anonymous.cookie())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/setup/authorize").cookie(anonymous.cookie()).contentType("application/json").content(JSON.writeValueAsString(Map.of("code",code)))).andExpect(status().isForbidden());
        mvc.perform(post("/api/setup/authorize").cookie(anonymous.cookie()).header("Origin","https://evil.example").header("X-CSRF-Token",anonymous.csrf()).contentType("application/json").content(JSON.writeValueAsString(Map.of("code",code)))).andExpect(status().isForbidden());
        var authorized=write("/api/setup/authorize",anonymous,Map.of("code",code));assertEquals(200,authorized.getResponse().getStatus());
        Browser restricted=new Browser(authorized.getResponse().getCookie("AM_SESSION"),JSON.readTree(authorized.getResponse().getContentAsString()).path("csrfToken").asString());
        assertNotEquals(anonymous.cookie().getValue(),restricted.cookie().getValue());assertNotEquals(anonymous.csrf(),restricted.csrf());
        mvc.perform(get("/api/business").cookie(restricted.cookie())).andExpect(status().isUnauthorized());assertEquals(401,write("/api/business",restricted,Map.of()).getResponse().getStatus());
        mvc.perform(get("/api/setup/status/extra").cookie(restricted.cookie())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/setup/status").cookie(restricted.cookie()).header("Origin",ORIGIN).header("X-CSRF-Token",restricted.csrf())).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/setup/enrollment;ignored").cookie(restricted.cookie())).andExpect(status().isForbidden());
        var enrollment=mvc.perform(get("/api/setup/enrollment").cookie(restricted.cookie())).andExpect(status().isOk()).andReturn();String secret=JSON.readTree(enrollment.getResponse().getContentAsString()).path("secret").asString();
        assertEquals(Set.of(SecurityConfiguration.CSRF,ConsoleSetupController.SETUP_ID,ConsoleSetupController.SETUP_BINDING),new HashSet<>(jdbc.queryForList("select attribute_name from spring_session_attributes",String.class)));
        for(byte[] bytes:jdbc.queryForList("select attribute_bytes from spring_session_attributes",byte[].class))assertFalse(new String(bytes,java.nio.charset.StandardCharsets.ISO_8859_1).contains(secret));
        var finished=write("/api/setup/complete",restricted,Map.of("password",PASSWORD,"passwordConfirmation",PASSWORD,"totp",code(secret)));assertEquals(200,finished.getResponse().getStatus());
        mvc.perform(get("/api/setup/result").cookie(restricted.cookie())).andExpect(status().isOk()).andExpect(content().json(finished.getResponse().getContentAsString()));
        assertEquals(204,write("/api/setup/acknowledge",restricted,Map.of("saved",true)).getResponse().getStatus());mvc.perform(get("/api/setup/result").cookie(restricted.cookie())).andExpect(status().isUnauthorized());
    }
    @Test void acknowledgementRequiresLiteralTrueAndInvalidValuesPreserveResultAndSession()throws Exception {
        Browser anonymous=anonymous();String setupCode=setup.issueCode();
        var authorized=write("/api/setup/authorize",anonymous,Map.of("code",setupCode));assertEquals(200,authorized.getResponse().getStatus());
        Browser restricted=new Browser(authorized.getResponse().getCookie("AM_SESSION"),JSON.readTree(authorized.getResponse().getContentAsString()).path("csrfToken").asString());
        var enrollment=mvc.perform(get("/api/setup/enrollment").cookie(restricted.cookie())).andExpect(status().isOk()).andReturn();
        String secret=JSON.readTree(enrollment.getResponse().getContentAsString()).path("secret").asString();
        var finished=write("/api/setup/complete",restricted,Map.of("password",PASSWORD,"passwordConfirmation",PASSWORD,"totp",code(secret)));assertEquals(200,finished.getResponse().getStatus());
        String ciphertext=jdbc.queryForObject("select result_ciphertext from console_setup_enrollment",String.class);
        for(Object invalid:List.of(Map.of("saved","true"),Map.of("saved",1),Map.of(),Collections.singletonMap("saved",null),Map.of("saved",false),Map.of("saved","false"),Map.of("saved",0))){
            assertEquals(400,write("/api/setup/acknowledge",restricted,invalid).getResponse().getStatus());
            assertEquals(ciphertext,jdbc.queryForObject("select result_ciphertext from console_setup_enrollment",String.class));
            assertNull(jdbc.queryForObject("select acknowledged_at from console_setup_enrollment",java.sql.Timestamp.class));
            mvc.perform(get("/api/setup/result").cookie(restricted.cookie())).andExpect(status().isOk()).andExpect(content().json(finished.getResponse().getContentAsString()));
        }
        assertEquals(204,write("/api/setup/acknowledge",restricted,Map.of("saved",true)).getResponse().getStatus());
        assertNull(jdbc.queryForObject("select result_ciphertext from console_setup_enrollment",String.class));
        mvc.perform(get("/api/setup/result").cookie(restricted.cookie())).andExpect(status().isUnauthorized());
    }
    @Test void recoveryRevokesPersistentSessionsAndBoundaryStreamCallbacksAndFencesLateOldLogins()throws Exception {
        UUID actor=UUID.randomUUID();var initial=new AdministratorBootstrap(source,totp).create(actor,PASSWORD.toCharArray(),"GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        Browser anonymous=anonymous();var response=write("/api/auth/login",anonymous,Map.of("password",PASSWORD,"recoveryCode",initial.recoveryCodes().getFirst()));assertEquals(200,response.getResponse().getStatus());
        Cookie logged=response.getResponse().getCookie("AM_SESSION");mvc.perform(get("/api/business").cookie(logged)).andExpect(status().isOk());assertTrue(probe.stream.isValid());
        var old=accounts.authenticateWithGeneration(PASSWORD,null,initial.recoveryCodes().get(1),"in-flight");
        String seed="JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP";setup.recover("changed-password-for-recovery".toCharArray(),seed,code(seed));
        assertFalse(probe.stream.isValid());mvc.perform(get("/api/business").cookie(logged)).andExpect(status().isUnauthorized());
        @SuppressWarnings({"unchecked","rawtypes"})
        org.springframework.session.SessionRepository<org.springframework.session.Session> repository=(org.springframework.session.SessionRepository)sessions;
        var late=repository.createSession();late.setAttribute(SecurityConfiguration.ACTOR,old.actorId());late.setAttribute(SecurityConfiguration.GENERATION,old.generation());late.setAttribute(SecurityConfiguration.EXPIRES,System.currentTimeMillis()+60000);repository.save(late);
        Cookie stale=new Cookie("AM_SESSION",Base64.getEncoder().encodeToString(late.getId().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        mvc.perform(get("/api/business").cookie(stale)).andExpect(status().isUnauthorized());mvc.perform(get("/api/auth/session").cookie(stale)).andExpect(status().isOk()).andExpect(jsonPath("$.authenticated").value(false));
    }
}

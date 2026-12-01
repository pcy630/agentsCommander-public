package dev.agentsmaster.persistence.container;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.security.*;
import java.sql.Connection;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.*;
import dev.agentsmaster.persistence.container.ContainerGateControl.*;

class ContainerExecutionGateIT {
    static JdbcTemplate admin,jdbc;
    static DriverManagerDataSource source;
    static String schema;
    @TempDir Path directory;
    JdbcContainerExecutionGate gate;
    Installation installation;
    LocalBinding local;
    KeyPair key;
    Path publicKey,evidence;
    Map<String,Object> registration;
    String registrationDigest;
    static final String H="a".repeat(64);
    @BeforeAll static void database() {
        String url=required("AGENTSMASTER_TEST_JDBC_URL"),user=required("AGENTSMASTER_TEST_JDBC_USER"),password=required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin=new JdbcTemplate(new DriverManagerDataSource(url,user,password));
        assertEquals("180006",admin.queryForObject("show server_version_num",String.class));
        assertFalse(admin.queryForObject("select rolsuper from pg_roles where rolname=current_user",Boolean.class));
        schema="container_gate_"+UUID.randomUUID().toString().replace("-",""); admin.execute("create schema "+schema);
        source=new DriverManagerDataSource(url+(url.contains("?")?"&":"?")+"currentSchema="+schema,user,password); jdbc=new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }
    @AfterAll static void cleanup(){if(schema!=null) admin.execute("drop schema "+schema+" cascade");}
    static String required(String name){String value=System.getenv(name);if(value==null||value.isBlank())throw new IllegalStateException(name+" required");return value;}
    @BeforeEach void fresh() throws Exception {
        jdbc.execute("truncate container_proof_consumption,container_maintenance,container_execution,container_registration,container_deployment cascade");
        installation=new Installation("installation","deployment","storage",H,"b".repeat(64));
        local=binding(); publicKey=directory.resolve("host.pem"); evidence=Files.createDirectory(directory.resolve("evidence"));
        gate=new JdbcContainerExecutionGate(source,installation,publicKey,evidence);
        key=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }
    LocalBinding binding(){return new LocalBinding(installation.installationId(),installation.deploymentId(),installation.storageId(),installation.restoreEpoch(),UUID.randomUUID().toString());}
    void start(){assertDoesNotThrow(()->gate.initialize(installation));gate.beginStartup(local);}
    void publishKey() throws Exception { Files.writeString(publicKey,"-----BEGIN PUBLIC KEY-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(key.getPublic().getEncoded())+"\n-----END PUBLIC KEY-----\n"); }
    String publish(Map<String,Object> p) throws Exception {String digest=ContainerProofCodec.digest(p);Files.write(evidence.resolve(digest+".json"),ContainerProofCodecTest.signed(p,key));return digest;}
    Map<String,Object> proposal(LocalBinding binding) {
        Challenge c=gate.readChallenge(binding);Map<String,Object> p=ContainerProofCodecTest.registration(key);
        p.put("deployment_epoch",c.deploymentEpoch());p.put("startup_challenge",c.startupChallenge());p.put("app_incarnation",binding.incarnation());return p;
    }
    void register() throws Exception {
        publishKey();registration=proposal(local);registrationDigest=publish(registration);gate.acceptEvidence(local,registrationDigest);
        Map<String,Object> commit=new LinkedHashMap<>(registration);commit.put("type","registration-commit");commit.put("registration_digest",registrationDigest);gate.acceptEvidence(local,publish(commit));
    }
    String reserve() throws Exception {
        String id=UUID.randomUUID().toString();try(Connection c=source.getConnection()){c.setAutoCommit(false);var g=gate.claimGuard(local);assertTrue(g.lockAndCheckClaim(c));g.reserveClaim(c,id);c.commit();}return id;
    }
    @Test void unboundStartupAndTwoPhaseRegistration() throws Exception {
        start();assertEquals("TRUST_NOT_BOUND",gate.admission(local).reason());
        gate.initialize(installation);assertEquals(1,gate.readChallenge(local).deploymentEpoch());
        publishKey();registration=proposal(local);registrationDigest=publish(registration);gate.acceptEvidence(local,registrationDigest);
        assertFalse(gate.admission(local).allowed());assertEquals("PINNED",gate.status(0,10).binding().trustState());
        Map<String,Object> commit=new LinkedHashMap<>(registration);commit.put("type","registration-commit");commit.put("registration_digest",registrationDigest);String d=publish(commit);
        gate.acceptEvidence(local,d);assertTrue(gate.admission(local).allowed());gate.acceptEvidence(local,d);assertTrue(gate.admission(local).allowed());
        Files.delete(publicKey);assertFalse(gate.admission(local).allowed());
    }
    @Test void reserveAndClaimShareCallerTransactionAndMissingIsUnknown() throws Exception {
        start();register();String id=UUID.randomUUID().toString();
        try(Connection c=source.getConnection()){assertThrows(RuntimeException.class,()->gate.claimGuard(local).lockAndCheckClaim(c));c.setAutoCommit(false);var guard=gate.claimGuard(local);assertTrue(guard.lockAndCheckClaim(c));guard.reserveClaim(c,id);c.rollback();}
        assertTrue(gate.find(id).isEmpty());assertFalse(gate.recordNeverSubmitted(local,id));
        String reserved=reserve();assertTrue(gate.recordNeverSubmitted(local,reserved));assertTrue(gate.recordNeverSubmitted(local,reserved));assertEquals(Phase.NEVER_SUBMITTED,gate.find(reserved).orElseThrow().phase());
    }
    @Test void simultaneousCurrentIntentsAndOldLocalFencing() throws Exception {
        start();register();String a=reserve(),b=reserve(),waiting=reserve();
        Intent first=gate.prepareLaunch(local,a,Kind.BUSINESS,H);gate.prepareLaunch(local,b,Kind.BUSINESS,H);
        gate.prepareLaunch(local,"catalog-"+UUID.randomUUID(),Kind.CATALOG,H);assertEquals(4,gate.unresolved().size());
        assertThrows(RuntimeException.class,()->gate.prepareLaunch(local,a,Kind.BUSINESS,H));assertFalse(gate.recordNeverSubmitted(local,a));
        LocalBinding previous=local;local=binding();gate.beginStartup(local);
        assertEquals(Phase.NEVER_SUBMITTED,gate.find(waiting).orElseThrow().phase());assertFalse(gate.admission(previous).allowed());
        assertThrows(RuntimeException.class,()->gate.recordRunning(first));assertThrows(RuntimeException.class,this::register);assertFalse(gate.admission(local).allowed());
    }
    @Test void ordinaryMutatorsRejectAmbientTransactions() throws Exception {
        start();register();new TransactionTemplate(new DataSourceTransactionManager(source)).execute(s->{assertThrows(IllegalStateException.class,()->gate.prepareLaunch(local,"catalog-"+UUID.randomUUID(),Kind.CATALOG,H));return null;});
    }
    @Test void activeHoldFreezesCompleteMembershipAndPreventsUnsignedRelease() throws Exception {
        start();register();String reserved=reserve();Intent running=gate.prepareLaunch(local,"catalog-"+UUID.randomUUID(),Kind.CATALOG,H);
        MaintenanceSnapshot snapshot=gate.beginMaintenance("c".repeat(64),registrationDigest);assertEquals(2,snapshot.intents().size());assertEquals("NONEMPTY",snapshot.coverage());
        assertFalse(gate.recordNeverSubmitted(local,reserved));assertThrows(RuntimeException.class,()->gate.recordRunning(running));
        assertFalse(gate.admission(local).allowed());LocalBinding next=binding();gate.beginStartup(next);assertEquals(Phase.RESERVED,gate.find(reserved).orElseThrow().phase());
        assertEquals(snapshot.intents(),gate.snapshotMaintenance(snapshot.operationId(),registrationDigest).intents());
        Map<String,Object> invalid=proposal(next);assertThrows(RuntimeException.class,()->gate.acceptEvidence(next,publish(invalid)));
    }
    Map<String,Object> certificate(MaintenanceSnapshot snapshot) {
        Map<String,Object> c=new LinkedHashMap<>();
        for(String field:List.of("version","key_id","installation_id","deployment_id","storage_id","restore_epoch","host_ledger_id","engine_id"))c.put(field,registration.get(field));
        c.put("type","stop-certificate");c.put("action","certify-exact-environment-stopped");c.put("certificate_id","d".repeat(64));
        c.put("evidence_kind","exact-incarnation-stop");c.put("validation_policy","linux-jvm-pg-v1");
        c.put("old_container_id",registration.get("container_id"));c.put("old_started_at",registration.get("started_at"));c.put("old_deployment_epoch",registration.get("deployment_epoch"));c.put("old_app_incarnation",registration.get("app_incarnation"));
        c.put("old_registration_digest",registrationDigest);c.put("operation_id",snapshot.operationId());c.put("maintenance_revision",snapshot.revision());c.put("coverage",snapshot.coverage());
        List<Map<String,Object>> intents=new ArrayList<>();for(FrozenIntent i:snapshot.intents()){Map<String,Object> item=new LinkedHashMap<>();item.put("intent_id",i.intentId());item.put("run_id",i.executionId());item.put("phase",i.phase().name());item.put("command_hash",i.commandHash());intents.add(item);}
        c.put("old_intents",intents);c.put("old_intent_set_hash",snapshot.intentSetHash());c.put("evidence_hash",H);return c;
    }
    Map<String,Object> proof(Map<String,Object> certificate,String certificateDigest) {
        Map<String,Object> p=new LinkedHashMap<>(certificate);for(String field:List.of("certificate_id","evidence_kind","validation_policy"))p.remove(field);
        Challenge target=gate.readChallenge(local);p.put("type","recovery-proof");p.put("action","interrupt-exact-intents");p.put("proof_id","e".repeat(64));p.put("certificate_digest",certificateDigest);
        p.put("target_deployment_epoch",target.deploymentEpoch());p.put("target_startup_challenge",target.startupChallenge());p.put("target_app_incarnation",target.appIncarnation());p.put("target_revision",target.revision());
        p.put("generation",target.generation()+1);p.put("proof_revision",1L);return p;
    }
    @Test void consumesExactMixedSetAndOnlyMatchingSignedRegistrationCompletesHold() throws Exception {
        start();register();String reserved=reserve();String catalog="catalog-"+UUID.randomUUID();gate.prepareLaunch(local,catalog,Kind.CATALOG,H);
        MaintenanceSnapshot snapshot=gate.beginMaintenance("c".repeat(64),registrationDigest);Map<String,Object> cert=certificate(snapshot);String cd=publish(cert);
        local=binding();gate.beginStartup(local);Map<String,Object> p=proof(cert,cd);String pd=publish(p);
        Acceptance accepted=gate.acceptEvidence(local,pd);assertEquals(1,accepted.receipt().generation());assertEquals(Phase.NEVER_SUBMITTED,gate.find(reserved).orElseThrow().phase());
        assertEquals(StopBasis.HOST_CERTIFICATE,gate.find(catalog).orElseThrow().stop().basis());assertFalse(gate.admission(local).allowed());
        assertEquals("PROOF_CONSUMED_AWAITING_REGISTRATION",gate.status(0,10).maintenanceState());
        long epoch=gate.readChallenge(local).deploymentEpoch();gate.acceptEvidence(local,pd);assertEquals(epoch,gate.readChallenge(local).deploymentEpoch());assertEquals(1,gate.status(0,10).receipts().size());
        Map<String,Object> fresh=proposal(local);assertThrows(RuntimeException.class,()->gate.acceptEvidence(local,publish(fresh)));
        fresh.put("maintenance_mode","RECOVERY");fresh.put("operation_id",snapshot.operationId());fresh.put("consumed_proof_digest",pd);fresh.put("consumed_generation",1L);
        String rd=publish(fresh);gate.acceptEvidence(local,rd);assertFalse(gate.admission(local).allowed());fresh.put("type","registration-commit");fresh.put("registration_digest",rd);gate.acceptEvidence(local,publish(fresh));assertTrue(gate.admission(local).allowed());
    }
    @Test void signedEmptyCoverageIsExactAndDoesNotMeanWildcard() throws Exception {
        start();register();MaintenanceSnapshot snapshot=gate.beginMaintenance("c".repeat(64),registrationDigest);assertEquals("EMPTY",snapshot.coverage());assertTrue(snapshot.intents().isEmpty());
        Map<String,Object> cert=certificate(snapshot);String cd=publish(cert);local=binding();gate.beginStartup(local);Map<String,Object> p=proof(cert,cd);p.put("coverage","NONEMPTY");assertThrows(RuntimeException.class,()->gate.acceptEvidence(local,publish(p)));
        p.put("coverage","EMPTY");gate.acceptEvidence(local,publish(p));assertEquals(1,gate.status(0,10).binding().generation());assertFalse(gate.admission(local).allowed());assertTrue(gate.unresolved().isEmpty());
    }
    @Test void consumedProofReplaysFromItsOriginalStoredCertificateWhenExportIsAbsent() throws Exception {
        start();register();MaintenanceSnapshot snapshot=gate.beginMaintenance("c".repeat(64),registrationDigest);
        Map<String,Object> cert=certificate(snapshot);String cd=publish(cert);local=binding();gate.beginStartup(local);
        Map<String,Object> p=proof(cert,cd);String pd=publish(p);Acceptance consumed=gate.acceptEvidence(local,pd);
        long epoch=gate.readChallenge(local).deploymentEpoch();Files.delete(evidence.resolve(cd+".json"));
        // Absent export: the exact proof still replays from the stored receipt, and an unrelated live identity is refused.
        Acceptance retry=assertDoesNotThrow(()->gate.acceptEvidence(local,pd));
        assertEquals("ALREADY_CONSUMED",retry.result());assertEquals(consumed.receipt(),retry.receipt());
        assertEquals(epoch,gate.readChallenge(local).deploymentEpoch());assertEquals(1,gate.status(0,10).binding().generation());
        LocalBinding unrelated=binding();assertThrows(RuntimeException.class,()->gate.acceptEvidence(unrelated,pd));
        // Missing export plus a different proof is refused by the missing file; it is never served from the receipt.
        p.put("proof_id","f".repeat(64));assertThrows(RuntimeException.class,()->gate.acceptEvidence(local,publish(p)));
        // With the export restored the refusal must come from the stored receipt binding, not from a lost file.
        p.put("proof_id","e".repeat(64));p.put("proof_revision",2L);publish(cert);
        assertThrows(RuntimeException.class,()->gate.acceptEvidence(local,publish(p)));
        // A new proof for a different target cannot borrow the stored certificate either.
        p.put("proof_revision",1L);p.put("target_app_incarnation",unrelated.incarnation());
        assertThrows(RuntimeException.class,()->gate.acceptEvidence(local,publish(p)));
        assertEquals(1,gate.status(0,10).receipts().size());
    }

    @Test void emptyCommittedEnvironmentCannotBeBypassedByFreshRegistration() throws Exception {
        start();register();local=binding();gate.beginStartup(local);
        assertThrows(RuntimeException.class,this::register);assertFalse(gate.admission(local).allowed());
    }
    @Test void staleProofCannotConsumeAfterRestartButSignedRebindCan() throws Exception {
        start();register();gate.prepareLaunch(local,"catalog-"+UUID.randomUUID(),Kind.CATALOG,H);
        MaintenanceSnapshot snapshot=gate.beginMaintenance("c".repeat(64),registrationDigest);Map<String,Object> cert=certificate(snapshot);String cd=publish(cert);
        local=binding();gate.beginStartup(local);Map<String,Object> stale=proof(cert,cd);String staleDigest=publish(stale);
        local=binding();gate.beginStartup(local);assertThrows(RuntimeException.class,()->gate.acceptEvidence(local,staleDigest));
        assertEquals(0,gate.status(0,10).binding().generation());Map<String,Object> rebound=proof(cert,cd);rebound.put("proof_revision",2L);rebound.put("proof_id","f".repeat(64));gate.acceptEvidence(local,publish(rebound));
        assertEquals(1,gate.status(0,10).binding().generation());assertThrows(RuntimeException.class,()->gate.acceptEvidence(local,staleDigest));
    }
    @Test void missingMetadataNeverReinitializesOverHistoryOrChangedSeed() throws Exception {
        start();register();jdbc.update("delete from container_deployment");assertThrows(RuntimeException.class,()->gate.initialize(installation));
        jdbc.execute("truncate container_registration cascade");jdbc.update("update console_setup_state set generation=1");
        try{assertThrows(RuntimeException.class,()->gate.initialize(installation));}finally{jdbc.update("update console_setup_state set generation=0");}
    }
    @Test void guardCannotBeBorrowedAcrossConnectionsOrTransactions() throws Exception {
        start();register();var guard=gate.claimGuard(local);
        try(Connection first=source.getConnection();Connection second=source.getConnection()){
            first.setAutoCommit(false);second.setAutoCommit(false);assertTrue(guard.lockAndCheckClaim(first));
            assertThrows(RuntimeException.class,()->guard.reserveClaim(second,UUID.randomUUID().toString()));first.rollback();second.rollback();
            assertTrue(guard.lockAndCheckClaim(first));first.commit();assertThrows(RuntimeException.class,()->guard.reserveClaim(first,UUID.randomUUID().toString()));first.rollback();
        }
    }
    @Test void concurrentClaimsAndProofRetriesAreSerializedWithoutSingleIntentLimit() throws Exception {
        start();register();
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var a=pool.submit(()->gate.prepareLaunch(local,"catalog-"+UUID.randomUUID(),Kind.CATALOG,H));
            var b=pool.submit(()->gate.prepareLaunch(local,"catalog-"+UUID.randomUUID(),Kind.CATALOG,H));
            assertNotEquals(a.get(10,java.util.concurrent.TimeUnit.SECONDS).intentId(),b.get(10,java.util.concurrent.TimeUnit.SECONDS).intentId());
            MaintenanceSnapshot snapshot=gate.beginMaintenance("c".repeat(64),registrationDigest);Map<String,Object> cert=certificate(snapshot);String cd=publish(cert);
            local=binding();gate.beginStartup(local);String pd=publish(proof(cert,cd));
            var first=pool.submit(()->gate.acceptEvidence(local,pd));var second=pool.submit(()->gate.acceptEvidence(local,pd));
            assertEquals(first.get(10,java.util.concurrent.TimeUnit.SECONDS).receipt(),second.get(10,java.util.concurrent.TimeUnit.SECONDS).receipt());
            assertEquals(1,gate.status(0,10).binding().generation());assertTrue(gate.unresolved().isEmpty());
        }
    }
    @Test void helperStopRequiresExactBoundFactAndIsFrozenDuringMaintenance() throws Exception {
        start();register();Intent first=gate.prepareLaunch(local,"catalog-"+UUID.randomUUID(),Kind.CATALOG,H);
        Map<String,Object> binding=new LinkedHashMap<>();binding.put("installation_id",local.installationId());binding.put("deployment_id",local.deploymentId());binding.put("storage_id",local.storageId());binding.put("restore_epoch",local.restoreEpoch());binding.put("incarnation",local.incarnation());binding.put("intent_id",first.intentId());binding.put("execution_id",first.executionId());binding.put("registration_digest",first.registrationDigest());binding.put("epoch",first.epoch());binding.put("command_hash",first.commandHash());
        Map<String,Object> payload=new LinkedHashMap<>();payload.put("protocol",2);payload.put("binding",binding);payload.put("sequence",1);payload.put("nonce",H);payload.put("state","CONFIRMED");payload.put("no_children",true);payload.put("proof","waitpid-ECHILD");payload.put("root_pid",123);payload.put("root_exit_code",-9);payload.put("root_started_at_ms",1);payload.put("root_ended_at_ms",2);payload.put("reaped_count",1);payload.put("method","FORCE_KILL");payload.put("reason",null);
        byte[] raw=tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(Map.of("payload",payload,"mac",H));
        StopFact fact=new StopFact(StopBasis.HELPER_ECHILD,ContainerProofCodec.sha256(raw),raw,java.time.Instant.now(),-9);
        assertThrows(RuntimeException.class,()->gate.recordStopped(first,new StopFact(StopBasis.HOST_CERTIFICATE,fact.evidenceDigest(),raw,fact.observedAt(),-9)));
        gate.recordRunning(first);gate.recordStopped(first,fact);gate.recordStopped(first,fact);assertEquals(-9,gate.find(first.executionId()).orElseThrow().stop().rootExitCode());
        Intent second=gate.prepareLaunch(local,"catalog-"+UUID.randomUUID(),Kind.CATALOG,H);assertThrows(RuntimeException.class,()->gate.recordStopped(second,fact));
        gate.beginMaintenance("c".repeat(64),registrationDigest);assertThrows(RuntimeException.class,()->gate.recordRunning(second));assertEquals(Phase.UNCERTAIN,gate.find(second.executionId()).orElseThrow().phase());
    }
}

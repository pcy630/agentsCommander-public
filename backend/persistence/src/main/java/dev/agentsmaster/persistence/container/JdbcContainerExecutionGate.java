package dev.agentsmaster.persistence.container;

import java.nio.file.Path;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static dev.agentsmaster.persistence.container.ContainerProofCodec.*;

/** Short independent transactions; gate lock precedes execution and caller task locks. */
public final class JdbcContainerExecutionGate implements ContainerExecutionGate, ContainerGateControl {
    private static final String OPEN="('RESERVED','UNCERTAIN','RUNNING')";
    private static final SecureRandom RANDOM=new SecureRandom();
    private final DataSource source;
    private final Installation installation;
    private final Path publicKey,evidenceRoot;
    public JdbcContainerExecutionGate(DataSource source,Installation installation,Path publicKey,Path evidenceRoot) {
        this.source=Objects.requireNonNull(source);this.installation=Objects.requireNonNull(installation);
        this.publicKey=Objects.requireNonNull(publicKey);this.evidenceRoot=Objects.requireNonNull(evidenceRoot);
        identity(installation.installationId());identity(installation.deploymentId());identity(installation.storageId());
        require(hex(installation.restoreEpoch()) && hex(installation.operationId()),"invalid install marker");
        require(publicKey.isAbsolute() && evidenceRoot.isAbsolute(),"fixed absolute trust paths required");
    }
    @FunctionalInterface private interface Work<T>{T run(Connection c)throws SQLException;}
    private <T>T transaction(boolean write,Work<T> work){
        if(write && TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("container mutator requires independent transaction");
        try(Connection c=source.getConnection()){
            c.setAutoCommit(false);c.setTransactionIsolation(write?Connection.TRANSACTION_READ_COMMITTED:Connection.TRANSACTION_REPEATABLE_READ);
            if(!write)c.setReadOnly(true);
            try{limits(c);T result=work.run(c);c.commit();return result;}
            catch(SQLException|RuntimeException|Error e){try{c.rollback();}catch(SQLException rollback){e.addSuppressed(rollback);}throw e;}
        }catch(SQLException e){throw new IllegalStateException("container persistence unavailable; outcome unknown",e);}
    }
    private static void limits(Connection c)throws SQLException{
        try(Statement s=c.createStatement()){s.execute("set local lock_timeout='3s'");s.execute("set local statement_timeout='5s'");s.execute("set local synchronous_commit=on");}
    }
    private static PreparedStatement statement(Connection c,String sql,Object...args)throws SQLException{
        PreparedStatement p=c.prepareStatement(sql);p.setQueryTimeout(5);
        for(int i=0;i<args.length;i++){Object a=args[i];if(a instanceof byte[] b)p.setBytes(i+1,b);else if(a instanceof Instant t)p.setTimestamp(i+1,Timestamp.from(t));else p.setObject(i+1,a);}return p;
    }
    private static List<Map<String,Object>> rows(Connection c,String sql,Object...args)throws SQLException{
        try(PreparedStatement p=statement(c,sql,args);ResultSet r=p.executeQuery()){
            List<Map<String,Object>> result=new ArrayList<>();while(r.next()){Map<String,Object> row=new LinkedHashMap<>();for(int i=1;i<=r.getMetaData().getColumnCount();i++)row.put(r.getMetaData().getColumnLabel(i),r.getObject(i));result.add(row);}return result;
        }
    }
    private static Map<String,Object> one(Connection c,String sql,Object...args)throws SQLException{List<Map<String,Object>> result=rows(c,sql,args);require(result.size()<=1,"duplicate durable record");return result.isEmpty()?null:result.getFirst();}
    private static void update(Connection c,String sql,Object...args)throws SQLException{try(PreparedStatement p=statement(c,sql,args)){require(p.executeUpdate()==1,"gate transition conflict");}}
    private static String string(Map<String,Object> m,String key){return (String)m.get(key);}
    private static long number(Map<String,Object> m,String key){Object v=m.get(key);require(v instanceof Number,"missing durable counter");return ((Number)v).longValue();}
    private static byte[] bytes(Map<String,Object> m,String key){return (byte[])m.get(key);}
    private static boolean equal(Object a,Object b){return a instanceof Number x && b instanceof Number y?x.longValue()==y.longValue():Objects.equals(a,b);}
    private static String random(){byte[] b=new byte[32];RANDOM.nextBytes(b);return HexFormat.of().formatHex(b);}
    private static void identity(String s){require(s!=null && !s.isEmpty() && s.length()<=512 && s.chars().allMatch(c->c<=127),"invalid identity");}
    private static void incarnation(String s){require(s!=null && s.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),"canonical incarnation required");}
    private void installation(Map<String,Object> m){
        require(m!=null,"missing explicit installation state");
        require(installation.installationId().equals(m.get("installation_id")) && installation.deploymentId().equals(m.get("deployment_id")) && installation.storageId().equals(m.get("storage_id")) && installation.restoreEpoch().equals(m.get("restore_epoch")) && installation.operationId().equals(m.get("install_operation_id")),"installation identity mismatch");
    }
    private Map<String,Object> meta(Connection c,boolean lock)throws SQLException{
        Map<String,Object> m=one(c,"select * from container_deployment where id=1"+(lock?" for update":""));installation(m);
        require(number(m,"revision")>=0 && number(m,"generation")>=0 && number(m,"deployment_epoch")>=0,"invalid durable counters");
        Map<String,Object> history=one(c,"select count(*) n,min(generation) first,max(generation) last from container_proof_consumption");long generation=number(m,"generation");
        require(number(history,"n")==generation && (generation==0 || (number(history,"first")==1 && number(history,"last")==generation)),"consumption history missing or rolled back");
        if("UNBOUND".equals(m.get("trust_state")))require(m.get("key_id")==null && m.get("host_ledger_id")==null && generation==0 && "UNREGISTERED".equals(m.get("registration_state")),"invalid unbound state");
        else require("PINNED".equals(m.get("trust_state")) && hex(string(m,"key_id")) && hex(string(m,"host_ledger_id")),"invalid pinned trust");
        return m;
    }
    private boolean local(Map<String,Object> m,LocalBinding local){
        return local!=null && installation.installationId().equals(local.installationId()) && installation.deploymentId().equals(local.deploymentId()) && installation.storageId().equals(local.storageId()) && installation.restoreEpoch().equals(local.restoreEpoch()) && Objects.equals(local.incarnation(),m.get("app_incarnation"));
    }
    private void marker(LocalBinding local){require(local!=null && installation.installationId().equals(local.installationId()) && installation.deploymentId().equals(local.deploymentId()) && installation.storageId().equals(local.storageId()) && installation.restoreEpoch().equals(local.restoreEpoch()),"local install mismatch");incarnation(local.incarnation());}
    private PublicKey trusted(Map<String,Object> m){PublicKey key=readPublicKey(publicKey);require("PINNED".equals(m.get("trust_state")) && keyId(key).equals(m.get("key_id")),"pinned trust unavailable or changed");return key;}
    private Map<String,Object> registration(Connection c,String digest,PublicKey key,boolean committed)throws SQLException{
        require(hex(digest),"registration digest required");Map<String,Object> row=one(c,"select * from container_registration where digest=?",digest);require(row!=null,"missing registration history");
        Verified verified=verify(bytes(row,"envelope"),key);require(digest.equals(verified.digest()) && "registration".equals(verified.payload().get("type")),"registration bytes changed");
        Map<String,Object> p=verified.payload();require(number(row,"deployment_epoch")==number(p,"deployment_epoch") && row.get("app_incarnation").equals(p.get("app_incarnation")),"registration index changed");
        require(installation.installationId().equals(p.get("installation_id")) && installation.deploymentId().equals(p.get("deployment_id")) && installation.storageId().equals(p.get("storage_id")) && installation.restoreEpoch().equals(p.get("restore_epoch")),"registration installation mismatch");
        if(row.get("commit_envelope")!=null){Verified commit=verify(bytes(row,"commit_envelope"),key);require(commit.digest().equals(row.get("commit_digest")),"commit digest changed");matchingCommit(p,digest,commit.payload());}
        if(committed)require(row.get("commit_envelope")!=null,"registration not committed");return p;
    }
    private static void matchingCommit(Map<String,Object> proposal,String digest,Map<String,Object> commit){Map<String,Object> expected=new LinkedHashMap<>(proposal);expected.put("type","registration-commit");expected.put("registration_digest",digest);require(Arrays.equals(canonical(expected),canonical(commit)),"registration commit conflict");}
    private Map<String,Object> hold(Connection c,Map<String,Object> m)throws SQLException{
        if(m.get("maintenance_operation")==null)return null;
        Map<String,Object> hold=one(c,"select * from container_maintenance where operation_id=?",m.get("maintenance_operation"));require(hold!=null && !"COMPLETED".equals(hold.get("state")),"missing maintenance hold");return hold;
    }
    private boolean olderEnvironment(Connection c,String current)throws SQLException{
        return one(c,"select 1 present from container_registration r where r.commit_envelope is not null and r.digest<>coalesce(?, '') and not exists (select 1 from container_maintenance h where h.old_registration_digest=r.digest and h.state='COMPLETED') limit 1",current)!=null;
    }
    private Admission admission(Connection c,Map<String,Object> m,LocalBinding binding)throws SQLException{
        long epoch=number(m,"deployment_epoch"),revision=number(m,"revision");String reason;
        if(!local(m,binding))reason="IDENTITY_MISMATCH";
        else if("UNBOUND".equals(m.get("trust_state")))reason="TRUST_NOT_BOUND";
        else if(hold(c,m)!=null)reason="MAINTENANCE";
        else if(!"COMMITTED".equals(m.get("registration_state")))reason="REGISTRATION_REQUIRED";
        else{
            PublicKey key=trusted(m);Map<String,Object> reg=registration(c,string(m,"current_registration"),key,true);currentBinding(m,reg,false);
            if(olderEnvironment(c,string(m,"current_registration")) || one(c,"select 1 present from container_execution where phase in "+OPEN+" and registration_digest<>? limit 1",m.get("current_registration"))!=null)reason="OLD_EXECUTION";
            else return new Admission(true,"ALLOWED",epoch,revision);
        }return new Admission(false,reason,epoch,revision);
    }
    public Admission admission(LocalBinding local){try{return transaction(false,c->admission(c,meta(c,false),local));}catch(RuntimeException e){return new Admission(false,"UNKNOWN",0,0);}}
    private static void currentBinding(Map<String,Object> m,Map<String,Object> p,boolean target){
        for(String field:List.of("installation_id","deployment_id","storage_id","restore_epoch"))require(equal(m.get(field),p.get(field)),"evidence installation mismatch");
        require(number(m,"deployment_epoch")==number(p,target?"target_deployment_epoch":"deployment_epoch") && equal(m.get("startup_challenge"),p.get(target?"target_startup_challenge":"startup_challenge")) && equal(m.get("app_incarnation"),p.get(target?"target_app_incarnation":"app_incarnation")),"evidence target changed");
        if("PINNED".equals(m.get("trust_state")))require(equal(m.get("key_id"),p.get("key_id")) && equal(m.get("host_ledger_id"),p.get("host_ledger_id")),"evidence trust binding mismatch");
    }
    public void initialize(Installation requested){require(installation.equals(requested),"initializer operation mismatch");transaction(true,c->{
        try(Statement s=c.createStatement()){s.execute("lock table container_deployment in exclusive mode");}
        Map<String,Object> old=one(c,"select * from container_deployment where id=1");if(old!=null){meta(c,true);return null;}
        Map<String,String> seeds=new HashMap<>(Map.of(
            "event_clock","singleton and last_seq=0 and retained_after=0 and receipt_count=0",
            "projection_clock","singleton and message_count=0 and text_bytes=0",
            "runner_maintenance","singleton and not requested and requested_at is null",
            "artifact_capacity","singleton and metadata_count=0 and reserved_bytes=0",
            "inspection_capacity","singleton and metadata_count=0 and queued_count=0 and running_count=0 and result_bytes=0",
            "console_setup_state","singleton and generation=0 and code_hash is null and code_expires_at is null and code_consumed_at is null"));
        // V34 has only the six original seeds. Later installations must also account for
        // exactly the rows inserted by the transactional V37 and V41 migrations. Flyway records
        // completion separately, so use the original column definition to bind each seed to its DDL.
        try(Statement s=c.createStatement()){s.execute("lock table flyway_schema_history in share mode");}
        if (migrationInstalled(c,"37")) seeds.put("wf_host_installation", """
            singleton and substring(host_id::text from 15 for 1)='4'
            and substring(host_id::text from 20 for 1) in ('8','9','a','b')
            and xmin=(select a.xmin from pg_catalog.pg_attribute a
                      where a.attrelid='wf_host_installation'::regclass and a.attname='host_id')
            """);
        if (migrationInstalled(c,"41")) {
            seeds.put("wf_projection_format_receipt", """
                writer_epoch=1 and from_state is null and to_state='DUAL_READ_LEGACY_WRITE'
                and prior_receipt_id is null and prior_epoch is null and coordinator_version='migration-v41'
                and coordinator_digest=repeat('0',64) and deployment_scope='database-installation'
                and maintenance_generation is null and drain_attestation_digest is null and reader_floor='legacy'
                and audit_id is null and audit_status is null
                and substring(receipt_id::text from 15 for 1)='4'
                and substring(receipt_id::text from 20 for 1) in ('8','9','a','b')
                and xmin=(select a.xmin from pg_catalog.pg_attribute a
                          where a.attrelid='wf_projection_format_receipt'::regclass and a.attname='receipt_id')
                """);
            seeds.put("wf_projection_format_gate", """
                singleton and state='DUAL_READ_LEGACY_WRITE' and writer_epoch=1
                and not bytes_may_exist and reader_floor='legacy'
                and xmin=(select a.xmin from pg_catalog.pg_attribute a
                          where a.attrelid='wf_projection_format_gate'::regclass and a.attname='singleton')
                and exists (select 1 from wf_projection_format_receipt r
                            where r.receipt_id=wf_projection_format_gate.receipt_id
                              and r.host_id=wf_projection_format_gate.host_id
                              and r.xmin=wf_projection_format_gate.xmin and r.created_at=wf_projection_format_gate.updated_at)
                """);
        }
        List<Map<String,Object>> productTables=rows(c,"""
            select tablename,quote_ident(tablename) as quoted from pg_tables where schemaname=current_schema()
              and tablename not in ('flyway_schema_history','container_deployment') order by tablename
            """);
        for(var table:productTables){
            try(Statement s=c.createStatement()){s.execute("lock table "+string(table,"quoted")+" in share row exclusive mode");}
        }
        Set<String> seen=new HashSet<>();
        for(var table:productTables){
            String name=string(table,"tablename"),quoted=string(table,"quoted");
            long count=number(one(c,"select count(*) n from "+quoted),"n");
            if(seeds.containsKey(name)){seen.add(name);require(count==1 && number(one(c,"select count(*) n from "+quoted+" where "+seeds.get(name)),"n")==1,"nonfresh seed state");}
            else require(count==0,"existing product data or gate history prevents initialization");
        }require(seen.equals(seeds.keySet()),"incomplete seed schema");
        update(c,"insert into container_deployment(id,installation_id,deployment_id,storage_id,restore_epoch,install_operation_id,trust_state,deployment_epoch,revision,generation,registration_state) values(1,?,?,?,?,?,'UNBOUND',0,0,0,'UNREGISTERED')",requested.installationId(),requested.deploymentId(),requested.storageId(),requested.restoreEpoch(),requested.operationId());return null;
    });}
    private static boolean migrationInstalled(Connection c,String version)throws SQLException{
        return one(c,"select 1 present from flyway_schema_history where version=? and success",version)!=null;
    }
    public Challenge beginStartup(LocalBinding binding){return beginStartup(binding,null);}
    public Challenge beginStartup(LocalBinding binding,Long expectedEpoch){marker(binding);return transaction(true,c->{
        Map<String,Object> m=meta(c,true);if(local(m,binding))return challenge(m);
        require(expectedEpoch==null || number(m,"deployment_epoch")==expectedEpoch,"format startup epoch changed");
        require(one(c,"select 1 present from container_registration where app_incarnation=? limit 1",binding.incarnation())==null,"historical incarnation reuse");
        Map<String,Object> held=hold(c,m);String frozen=held!=null && "ACTIVE".equals(held.get("state"))?string(held,"old_registration_digest"):null;
        try(PreparedStatement p=statement(c,"update container_execution set phase='NEVER_SUBMITTED',stop_basis='NEVER_SUBMITTED',observed_at=now() where phase='RESERVED' and (?::varchar is null or registration_digest<>?)",frozen,frozen)){p.executeUpdate();}
        update(c,"update container_deployment set deployment_epoch=deployment_epoch+1,startup_challenge=?,app_incarnation=?,revision=revision+1,current_registration=null,registration_state='UNREGISTERED' where id=1",random(),binding.incarnation());return challenge(meta(c,false));
    });}
    public boolean formatStartupReady(LocalBinding binding,long startedEpoch,long generation,String operation,
                                      Long recordedProofEpoch,String recordedProof) {
        return transaction(false,c->{
            Map<String,Object> m=meta(c,false);
            if(!local(m,binding) || !admission(c,m,binding).allowed()) return false;
            if(operation==null) return number(m,"deployment_epoch")==startedEpoch && number(m,"generation")==generation;
            long targetEpoch=recordedProofEpoch==null?startedEpoch:recordedProofEpoch;
            long completedEpoch=recordedProof==null?Math.addExact(startedEpoch,1):startedEpoch;
            long completedGeneration=recordedProof==null?Math.addExact(generation,1):generation;
            if(number(m,"deployment_epoch")!=completedEpoch || number(m,"generation")!=completedGeneration) return false;
            var receipt=one(c,"""
                select p.* from container_proof_consumption p join container_maintenance h on h.operation_id=p.operation_id
                  and h.consumed_proof_digest=p.proof_digest and h.consumed_generation=p.generation
                where h.state='COMPLETED' and p.operation_id=? and p.target_epoch=? and p.generation=?
                """,operation,targetEpoch,completedGeneration);
            if(receipt==null || (recordedProof==null?!binding.incarnation().equals(receipt.get("target_incarnation")):
                !recordedProof.equals(receipt.get("proof_digest")))) return false;
            var key=trusted(m);
            var proof=verify(bytes(receipt,"envelope"),key);
            require(proof.digest().equals(receipt.get("proof_digest")),"format recovery proof digest changed");
            var certificate=verify(bytes(receipt,"certificate_envelope"),key);
            require(certificate.digest().equals(receipt.get("certificate_digest")),"format recovery certificate digest changed");
            replayCertificate(c,proof.payload(),certificate,key);
            return true;
        });
    }
    private Challenge challenge(Map<String,Object> m){return new Challenge(string(m,"installation_id"),string(m,"deployment_id"),string(m,"storage_id"),string(m,"restore_epoch"),number(m,"deployment_epoch"),string(m,"startup_challenge"),string(m,"app_incarnation"),number(m,"revision"),number(m,"generation"),string(m,"trust_state"),string(m,"key_id"),string(m,"host_ledger_id"));}
    public Challenge readChallenge(LocalBinding binding){return transaction(false,c->{Map<String,Object> m=meta(c,false);require(local(m,binding),"live identity mismatch");return challenge(m);});}
    private static Receipt receipt(Map<String,Object> r){return new Receipt(string(r,"proof_id"),string(r,"proof_digest"),string(r,"operation_id"),string(r,"certificate_digest"),number(r,"generation"));}
    public GateSnapshot status(long after,int limit){require(after>=0 && limit>=1 && limit<=100,"receipt bounds");return transaction(false,c->{Map<String,Object> m=meta(c,false),h=hold(c,m);List<Map<String,Object>> page=rows(c,"select * from container_proof_consumption where generation>? order by generation limit ?",after,limit+1);boolean more=page.size()>limit;if(more)page=page.subList(0,limit);List<Receipt> receipts=page.stream().map(JdbcContainerExecutionGate::receipt).toList();return new GateSnapshot("DB_SNAPSHOT",challenge(m),string(m,"registration_state"),string(m,"current_registration"),string(m,"maintenance_operation"),h==null?null:string(h,"state"),receipts,more?receipts.getLast().generation():null);});}
    private static void executionId(String id,Kind kind){require(id!=null && kind!=null,"execution identity required");String plain=kind==Kind.CATALOG && id.startsWith("catalog-")?id.substring(8):id;incarnation(plain);require(kind!=Kind.CATALOG || id.startsWith("catalog-"),"catalog prefix required");}
    private Intent intent(Map<String,Object> row){return new Intent(string(row,"intent_id"),string(row,"execution_id"),Kind.valueOf(string(row,"kind")),string(row,"registration_digest"),number(row,"deployment_epoch"),string(row,"app_incarnation"),string(row,"command_hash"));}
    private Execution execution(Map<String,Object> row){Intent intent=intent(row);Phase phase=Phase.valueOf(string(row,"phase"));StopFact stop=null;if(row.get("stop_basis")!=null){byte[] evidence=bytes(row,"evidence");if(evidence!=null)require(sha256(evidence).equals(row.get("evidence_digest")),"stored stop evidence corrupted");stop=new StopFact(StopBasis.valueOf(string(row,"stop_basis")),string(row,"evidence_digest"),evidence,((Timestamp)row.get("observed_at")).toInstant(),(Integer)row.get("root_exit_code"));}return new Execution(intent.executionId(),phase,intent,stop);}
    public Optional<Execution> find(String id){return transaction(false,c->{meta(c,false);Map<String,Object> row=one(c,"select * from container_execution where execution_id=?",id);return row==null?Optional.empty():Optional.of(execution(row));});}
    public List<Execution> unresolved(){return transaction(false,c->{meta(c,false);return rows(c,"select * from container_execution where phase in "+OPEN+" order by intent_id").stream().map(this::execution).toList();});}
    private record ClaimTransaction(java.lang.ref.WeakReference<Connection> connection,String transactionId){}
    public ClaimGuard claimGuard(LocalBinding binding){marker(binding);return new ClaimGuard(){
        private final ThreadLocal<ClaimTransaction> checked=new ThreadLocal<>();
        public boolean lockAndCheckClaim(Connection c){checked.remove();try{require(!c.getAutoCommit(),"claim transaction required");limits(c);Map<String,Object> m=meta(c,true);if(!admission(c,m,binding).allowed())return false;checked.set(new ClaimTransaction(new java.lang.ref.WeakReference<>(c),string(one(c,"select pg_current_xact_id()::text id"),"id")));
            if(TransactionSynchronizationManager.isSynchronizationActive())TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){@Override public void afterCompletion(int status){checked.remove();}});
            return true;}catch(SQLException|RuntimeException e){checked.remove();throw new IllegalStateException("claim gate unavailable",e);}}
        public void reserveClaim(Connection c,String id){ClaimTransaction prior=checked.get();checked.remove();try{require(prior!=null && prior.connection().get()==c && !c.getAutoCommit() && prior.transactionId().equals(string(one(c,"select pg_current_xact_id()::text id"),"id")),"claim guard requires same checked transaction");executionId(id,Kind.BUSINESS);Map<String,Object> m=meta(c,false);require(admission(c,m,binding).allowed(),"claim admission changed");insert(c,m,id,Kind.BUSINESS,null,"RESERVED");}catch(SQLException e){throw new IllegalStateException("reservation failed",e);}}
    };}
    private void insert(Connection c,Map<String,Object> m,String id,Kind kind,String hash,String phase)throws SQLException{
        update(c,"insert into container_execution(intent_id,execution_id,kind,registration_digest,deployment_epoch,app_incarnation,phase,command_hash) values(?,?,?,?,?,?,?,?)",random(),id,kind.name(),m.get("current_registration"),m.get("deployment_epoch"),m.get("app_incarnation"),phase,hash);
    }
    public Intent prepareLaunch(LocalBinding binding,String id,Kind kind,String hash){executionId(id,kind);require(hex(hash),"command hash required");return transaction(true,c->{Map<String,Object> m=meta(c,true);require(admission(c,m,binding).allowed(),"execution admission blocked");
        if(kind==Kind.CATALOG)insert(c,m,id,kind,hash,"UNCERTAIN");else{Map<String,Object> row=one(c,"select * from container_execution where execution_id=? for update",id);require(row!=null && "RESERVED".equals(row.get("phase")) && equal(row.get("registration_digest"),m.get("current_registration")) && equal(row.get("app_incarnation"),binding.incarnation()),"exact reserved claim required");update(c,"update container_execution set phase='UNCERTAIN',command_hash=? where execution_id=? and phase='RESERVED'",hash,id);}
        return intent(one(c,"select * from container_execution where execution_id=?",id));});}
    private boolean frozen(Connection c,Map<String,Object> m,Map<String,Object> row)throws SQLException{Map<String,Object> h=hold(c,m);return h!=null && "ACTIVE".equals(h.get("state")) && h.get("old_registration_digest").equals(row.get("registration_digest"));}
    public boolean recordNeverSubmitted(LocalBinding binding,String id){return transaction(true,c->{Map<String,Object> m=meta(c,true);if(!local(m,binding))return false;Map<String,Object> row=one(c,"select * from container_execution where execution_id=? for update",id);if(row==null || !equal(row.get("app_incarnation"),binding.incarnation()) || frozen(c,m,row))return false;if("NEVER_SUBMITTED".equals(row.get("phase")))return true;if(!"RESERVED".equals(row.get("phase")))return false;update(c,"update container_execution set phase='NEVER_SUBMITTED',stop_basis='NEVER_SUBMITTED',observed_at=now() where execution_id=? and phase='RESERVED'",id);return true;});}
    private Map<String,Object> expected(Connection c,Map<String,Object> m,Intent expected)throws SQLException{
        Map<String,Object> row=one(c,"select * from container_execution where intent_id=? for update",expected.intentId());require(row!=null && intent(row).equals(expected),"intent binding changed");
        require(number(m,"deployment_epoch")==expected.epoch() && equal(m.get("app_incarnation"),expected.incarnation()) && equal(m.get("current_registration"),expected.registrationDigest()) && "COMMITTED".equals(m.get("registration_state")),"local launch fenced");
        registration(c,expected.registrationDigest(),trusted(m),true);require(!frozen(c,m,row),"maintenance defers execution writes");return row;
    }
    public void recordRunning(Intent intent){transaction(true,c->{Map<String,Object> row=expected(c,meta(c,true),intent);if("RUNNING".equals(row.get("phase")))return null;require("UNCERTAIN".equals(row.get("phase")),"submitted intent required");update(c,"update container_execution set phase='RUNNING' where intent_id=? and phase='UNCERTAIN'",intent.intentId());return null;});}
    @SuppressWarnings("unchecked") private void helperFact(Intent intent,StopFact fact){
        require(fact!=null && fact.basis()==StopBasis.HELPER_ECHILD && fact.observedAt()!=null && fact.evidence()!=null && fact.evidence().length<=16384 && sha256(fact.evidence()).equals(fact.evidenceDigest()),"authenticated helper evidence required");
        Map<String,Object> envelope=parse(fact.evidence());require(envelope.keySet().equals(Set.of("payload","mac")) && hex(string(envelope,"mac")) && envelope.get("payload") instanceof Map<?,?>,"helper envelope invalid");
        Map<String,Object> p=(Map<String,Object>)envelope.get("payload");require(p.keySet().equals(Set.of("protocol","binding","sequence","nonce","state","no_children","proof","root_pid","root_exit_code","root_started_at_ms","root_ended_at_ms","reaped_count","method","reason")),"helper response fields invalid");
        require(number(p,"protocol")==2 && "CONFIRMED".equals(p.get("state")) && Boolean.TRUE.equals(p.get("no_children")) && "waitpid-ECHILD".equals(p.get("proof")) && hex(string(p,"nonce")) && number(p,"sequence")>=0 && number(p,"reaped_count")>=0 && Set.of("ALREADY_EXITED","TERMINATE","FORCE_KILL").contains(p.get("method")),"helper has no tree death proof");
        Map<String,Object> b=(Map<String,Object>)p.get("binding");require(b!=null && b.keySet().equals(Set.of("installation_id","deployment_id","storage_id","restore_epoch","incarnation","intent_id","execution_id","registration_digest","epoch","command_hash")),"helper binding invalid");
        require(installation.installationId().equals(b.get("installation_id")) && installation.deploymentId().equals(b.get("deployment_id")) && installation.storageId().equals(b.get("storage_id")) && installation.restoreEpoch().equals(b.get("restore_epoch")) && intent.incarnation().equals(b.get("incarnation")) && intent.intentId().equals(b.get("intent_id")) && intent.executionId().equals(b.get("execution_id")) && intent.registrationDigest().equals(b.get("registration_digest")) && intent.epoch()==number(b,"epoch") && intent.commandHash().equals(b.get("command_hash")),"helper intent mismatch");
        Object code=p.get("root_exit_code");require(code==null?fact.rootExitCode()==null:code instanceof Number && fact.rootExitCode()!=null && ((Number)code).longValue()==fact.rootExitCode(),"helper root exit mismatch");
    }
    public void recordStopped(Intent intent,StopFact fact){helperFact(intent,fact);transaction(true,c->{Map<String,Object> row=expected(c,meta(c,true),intent);if("STOP_CONFIRMED".equals(row.get("phase"))){require(equal(row.get("evidence_digest"),fact.evidenceDigest()) && "HELPER_ECHILD".equals(row.get("stop_basis")),"immutable stop fact conflict");return null;}require(Set.of("UNCERTAIN","RUNNING").contains(row.get("phase")),"submitted intent required");update(c,"update container_execution set phase='STOP_CONFIRMED',stop_basis='HELPER_ECHILD',evidence_digest=?,evidence=?,observed_at=?,root_exit_code=? where intent_id=?",fact.evidenceDigest(),fact.evidence(),fact.observedAt(),fact.rootExitCode(),intent.intentId());return null;});}
    private List<Map<String,Object>> frozenItems(Connection c,String registration)throws SQLException{
        List<Map<String,Object>> result=new ArrayList<>();for(Map<String,Object> row:rows(c,"select * from container_execution where registration_digest=? and phase in "+OPEN+" order by intent_id limit 1025 for update",registration)){Map<String,Object> item=new LinkedHashMap<>();item.put("intent_id",row.get("intent_id"));item.put("run_id",row.get("execution_id"));item.put("phase",row.get("phase"));item.put("command_hash",row.get("command_hash"));result.add(item);}require(result.size()<=MAX_INTENTS,"frozen set exceeds supported limit");return result;
    }
    @SuppressWarnings("unchecked") private List<Map<String,Object>> decodeFrozen(byte[] raw){Map<String,Object> wrapper=parse(("{\"items\":"+new String(raw,java.nio.charset.StandardCharsets.US_ASCII)+"}").getBytes(java.nio.charset.StandardCharsets.US_ASCII));return (List<Map<String,Object>>)wrapper.get("items");}
    private MaintenanceSnapshot snapshot(Connection c,Map<String,Object> h)throws SQLException{
        byte[] raw=bytes(h,"frozen_intents");require(sha256(raw).equals(h.get("intent_set_hash")),"frozen snapshot corrupted");List<FrozenIntent> list=decodeFrozen(raw).stream().map(i->new FrozenIntent(string(i,"intent_id"),string(i,"run_id"),Phase.valueOf(string(i,"phase")),string(i,"command_hash"))).toList();Map<String,Object> reg=one(c,"select envelope from container_registration where digest=?",h.get("old_registration_digest"));require(reg!=null,"old registration missing");return new MaintenanceSnapshot(string(h,"operation_id"),string(h,"old_registration_digest"),bytes(reg,"envelope"),number(h,"revision"),string(h,"state"),string(h,"coverage"),string(h,"intent_set_hash"),list);
    }
    public MaintenanceSnapshot beginMaintenance(String operation,String registration){require(hex(operation)&&hex(registration),"maintenance identity required");return transaction(true,c->{Map<String,Object> m=meta(c,true);Map<String,Object> existing=one(c,"select * from container_maintenance where operation_id=?",operation);if(existing!=null){require(registration.equals(existing.get("old_registration_digest")),"maintenance retry conflict");return snapshot(c,existing);}require(hold(c,m)==null,"another maintenance active");registration(c,registration,trusted(m),true);require(one(c,"select 1 present from container_maintenance where old_registration_digest=? limit 1",registration)==null,"environment already maintained");List<Map<String,Object>> list=frozenItems(c,registration);byte[] raw=canonical(list);long revision=Math.addExact(number(m,"revision"),1);update(c,"insert into container_maintenance(operation_id,old_registration_digest,revision,state,coverage,intent_set_hash,frozen_intents) values(?,?,?,'ACTIVE',?,?,?)",operation,registration,revision,list.isEmpty()?"EMPTY":"NONEMPTY",sha256(raw),raw);update(c,"update container_deployment set maintenance_operation=?,revision=? where id=1",operation,revision);return snapshot(c,one(c,"select * from container_maintenance where operation_id=?",operation));});}
    public MaintenanceSnapshot snapshotMaintenance(String operation,String registration){require(hex(operation)&&hex(registration),"maintenance identity required");return transaction(false,c->{meta(c,false);Map<String,Object> h=one(c,"select * from container_maintenance where operation_id=?",operation);require(h!=null && registration.equals(h.get("old_registration_digest")),"matching maintenance required");return snapshot(c,h);});}
    public Acceptance acceptEvidence(LocalBinding binding,String digest){PublicKey key=readPublicKey(publicKey);Verified message=readEvidence(evidenceRoot,digest,key);Verified certificate="recovery-proof".equals(message.payload().get("type"))?certificateFor(message,key):null;return transaction(true,c->{Map<String,Object> m=meta(c,true);require(local(m,binding),"live acceptance identity mismatch");String type=string(message.payload(),"type");if(type.equals("registration"))return acceptRegistration(c,m,message,key);if(type.equals("registration-commit"))return acceptCommit(c,m,message,key);if(type.equals("recovery-proof"))return consume(c,m,message,certificate,key);throw new IllegalArgumentException("certificate is evidence, not an admission command");});}
    /** A stored certificate is reusable only for the exact already-consumed proof envelope. */
    private Verified certificateFor(Verified message,PublicKey key){
        byte[] stored=transaction(false,c->{
            Map<String,Object> m=meta(c,false);
            require(keyId(key).equals(m.get("key_id")),"pinned signer changed");
            Map<String,Object> row=one(c,"select * from container_proof_consumption where proof_digest=?",message.digest());
            if(row==null)return null;
            Map<String,Object> p=message.payload();
            require(Arrays.equals(message.envelope(),bytes(row,"envelope")),"stored proof envelope changed");
            for(String field:List.of("proof_id","operation_id","generation","certificate_digest","proof_revision"))require(equal(row.get(field),p.get(field)),"stored receipt binding changed");
            require(equal(row.get("intent_set_hash"),p.get("old_intent_set_hash")) && equal(row.get("target_epoch"),p.get("target_deployment_epoch")) && equal(row.get("target_challenge"),p.get("target_startup_challenge")) && equal(row.get("target_incarnation"),p.get("target_app_incarnation")),"stored receipt target changed");
            return bytes(row,"certificate_envelope");
        });
        Verified certificate=stored==null?readEvidence(evidenceRoot,string(message.payload(),"certificate_digest"),key):verify(stored,key);
        require(certificate.digest().equals(message.payload().get("certificate_digest")),"stored certificate digest changed");
        return certificate;
    }
    private void replayCertificate(Connection c,Map<String,Object> p,Verified cert,PublicKey key)throws SQLException{
        require(Set.of("stop-certificate","fence-certificate").contains(cert.payload().get("type")),"stored death certificate required");
        Map<String,Object> cp=cert.payload();
        for(String field:List.of("installation_id","key_id","host_ledger_id","deployment_id","storage_id","restore_epoch","engine_id","old_container_id","old_started_at","old_deployment_epoch","old_app_incarnation","old_registration_digest","operation_id","maintenance_revision","coverage","old_intent_set_hash","evidence_hash"))require(equal(p.get(field),cp.get(field)),"stored certificate old binding changed");
        require(Arrays.equals(canonical(p.get("old_intents")),canonical(cp.get("old_intents"))),"stored certificate set changed");
        Map<String,Object> old=registration(c,string(p,"old_registration_digest"),key,true);
        for(String field:List.of("installation_id","key_id","host_ledger_id","deployment_id","storage_id","restore_epoch","engine_id"))require(equal(old.get(field),cp.get(field)),"stored certificate original registration changed");
        for(String field:List.of("container_id","started_at","deployment_epoch","app_incarnation"))require(equal(old.get(field),cp.get("old_"+field)),"stored certificate original incarnation changed");
        if("fence-certificate".equals(cp.get("type")))require(equal(old.get("continuity_digest"),cp.get("continuity_digest")) && !equal(old.get("started_at"),cp.get("fenced_started_at")),"stored controlled-fence binding changed");
        Map<String,Object> history=one(c,"select * from container_maintenance where operation_id=?",p.get("operation_id"));
        require(history!=null && !"ACTIVE".equals(history.get("state")) && equal(history.get("old_registration_digest"),p.get("old_registration_digest")) && equal(history.get("revision"),p.get("maintenance_revision")) && equal(history.get("intent_set_hash"),p.get("old_intent_set_hash")) && equal(history.get("coverage"),p.get("coverage")) && equal(history.get("consumed_proof_digest"),digest(p)) && equal(history.get("consumed_generation"),p.get("generation")) && Arrays.equals(bytes(history,"frozen_intents"),canonical(p.get("old_intents"))),"stored maintenance binding changed");
    }
    private void registrationMaintenance(Connection c,Map<String,Object> m,Map<String,Object> p)throws SQLException{
        Map<String,Object> h=hold(c,m);if("NONE".equals(p.get("maintenance_mode"))){require(h==null && !olderEnvironment(c,string(m,"current_registration")),"fresh registration cannot bypass old environment maintenance");return;}
        require(h!=null && "PROOF_CONSUMED_AWAITING_REGISTRATION".equals(h.get("state")) && equal(h.get("operation_id"),p.get("operation_id")) && equal(h.get("consumed_proof_digest"),p.get("consumed_proof_digest")) && number(h,"consumed_generation")==number(p,"consumed_generation") && number(m,"generation")==number(p,"consumed_generation"),"registration does not complete consumed hold");
    }
    private Acceptance acceptRegistration(Connection c,Map<String,Object> m,Verified v,PublicKey key)throws SQLException{
        Map<String,Object> p=v.payload();currentBinding(m,p,false);require(keyId(key).equals(p.get("key_id")),"trust key mismatch");
        if(v.digest().equals(m.get("current_registration"))){registration(c,v.digest(),key,false);return new Acceptance("ALREADY_ACCEPTED",v.digest(),challenge(m),null);}
        require("UNREGISTERED".equals(m.get("registration_state")),"registration proposal conflicts");registrationMaintenance(c,m,p);
        for(Map<String,Object> old:rows(c,"select digest,commit_envelope from container_registration where commit_envelope is null")){
            require(one(c,"select 1 present from container_execution where registration_digest=? limit 1",old.get("digest"))==null,"uncommitted registration owns execution");
            Map<String,Object> prior=registration(c,string(old,"digest"),key,false);require(number(prior,"deployment_epoch")<number(m,"deployment_epoch") && !equal(prior.get("app_incarnation"),m.get("app_incarnation")),"pending proposal not positively fenced");
            require(one(c,"select 1 present from container_proof_consumption where target_epoch=? and target_incarnation=? limit 1",prior.get("deployment_epoch"),prior.get("app_incarnation"))==null,"pending registration has receipt history");
        }
        update(c,"insert into container_registration(digest,deployment_epoch,app_incarnation,envelope) values(?,?,?,?)",v.digest(),p.get("deployment_epoch"),p.get("app_incarnation"),v.envelope());
        update(c,"update container_deployment set trust_state='PINNED',key_id=?,host_ledger_id=?,current_registration=?,registration_state='PENDING',revision=revision+1 where id=1",p.get("key_id"),p.get("host_ledger_id"),v.digest());return new Acceptance("PENDING",v.digest(),challenge(meta(c,false)),null);
    }
    private Acceptance acceptCommit(Connection c,Map<String,Object> m,Verified v,PublicKey key)throws SQLException{
        Map<String,Object> p=v.payload();currentBinding(m,p,false);String rd=string(p,"registration_digest");require(rd.equals(m.get("current_registration")),"commit is not current proposal");Map<String,Object> proposal=registration(c,rd,key,false);matchingCommit(proposal,rd,p);
        Map<String,Object> row=one(c,"select * from container_registration where digest=?",rd);if(row.get("commit_envelope")!=null){require(v.digest().equals(row.get("commit_digest")) && Arrays.equals(v.envelope(),bytes(row,"commit_envelope")),"commit retry changed");return new Acceptance("ALREADY_ACCEPTED",v.digest(),challenge(m),null);}
        registrationMaintenance(c,m,p);update(c,"update container_registration set commit_digest=?,commit_envelope=? where digest=? and commit_envelope is null",v.digest(),v.envelope(),rd);
        if("RECOVERY".equals(p.get("maintenance_mode")))update(c,"update container_maintenance set state='COMPLETED' where operation_id=? and state='PROOF_CONSUMED_AWAITING_REGISTRATION'",p.get("operation_id"));
        update(c,"update container_deployment set registration_state='COMMITTED',maintenance_operation=null,revision=revision+1 where id=1");return new Acceptance("COMMITTED",v.digest(),challenge(meta(c,false)),null);
    }
    private Acceptance consume(Connection c,Map<String,Object> m,Verified v,Verified cert,PublicKey key)throws SQLException{
        Map<String,Object> p=v.payload();require("PINNED".equals(m.get("trust_state")) && keyId(key).equals(m.get("key_id")),"pinned signer required");
        for(String field:List.of("installation_id","deployment_id","storage_id","restore_epoch","host_ledger_id","key_id"))require(equal(m.get(field),p.get(field)),"proof installation or trust changed");
        Map<String,Object> prior=one(c,"select * from container_proof_consumption where proof_id=? or operation_id=?",p.get("proof_id"),p.get("operation_id"));if(prior!=null){require(v.digest().equals(prior.get("proof_digest")) && Arrays.equals(v.envelope(),bytes(prior,"envelope")) && cert!=null && Arrays.equals(cert.envelope(),bytes(prior,"certificate_envelope")),"consumption retry conflict");replayCertificate(c,p,cert,key);return new Acceptance("ALREADY_CONSUMED",v.digest(),challenge(m),receipt(prior));}
        currentBinding(m,p,true);require(number(p,"target_revision")==number(m,"revision") && number(p,"generation")==Math.addExact(number(m,"generation"),1),"proof generation or revision changed");
        Map<String,Object> h=hold(c,m);require(h!=null && "ACTIVE".equals(h.get("state")) && h.get("operation_id").equals(p.get("operation_id")) && number(h,"revision")==number(p,"maintenance_revision") && h.get("old_registration_digest").equals(p.get("old_registration_digest")),"proof maintenance mismatch");
        require(cert!=null && cert.digest().equals(p.get("certificate_digest")) && Set.of("stop-certificate","fence-certificate").contains(cert.payload().get("type")),"signed death certificate required");Map<String,Object> cp=cert.payload();
        for(String field:List.of("installation_id","key_id","host_ledger_id","deployment_id","storage_id","restore_epoch","engine_id","old_container_id","old_started_at","old_deployment_epoch","old_app_incarnation","old_registration_digest","operation_id","maintenance_revision","coverage","old_intent_set_hash","evidence_hash"))require(equal(p.get(field),cp.get(field)),"certificate proof binding mismatch");
        require(Arrays.equals(canonical(p.get("old_intents")),canonical(cp.get("old_intents"))) && Arrays.equals(bytes(h,"frozen_intents"),canonical(p.get("old_intents"))) && equal(h.get("intent_set_hash"),p.get("old_intent_set_hash")) && equal(h.get("coverage"),p.get("coverage")),"exact frozen coverage required");
        Map<String,Object> old=registration(c,string(p,"old_registration_digest"),key,true);
        for(String field:List.of("installation_id","key_id","host_ledger_id","deployment_id","storage_id","restore_epoch","engine_id"))require(equal(old.get(field),cp.get(field)),"certificate original binding mismatch");
        for(String field:List.of("container_id","started_at","deployment_epoch","app_incarnation"))require(equal(old.get(field),cp.get("old_"+field)),"certificate original incarnation mismatch");
        if("fence-certificate".equals(cp.get("type")))require(equal(old.get("continuity_digest"),cp.get("continuity_digest")) && !equal(old.get("started_at"),cp.get("fenced_started_at")),"controlled fence continuity mismatch");
        require(Arrays.equals(bytes(h,"frozen_intents"),canonical(frozenItems(c,string(p,"old_registration_digest")))),"frozen membership changed");
        for(Map<String,Object> item:decodeFrozen(bytes(h,"frozen_intents"))){boolean reserved="RESERVED".equals(item.get("phase"));update(c,"update container_execution set phase=?,stop_basis=?,evidence_digest=?,evidence=?,observed_at=now(),root_exit_code=null where intent_id=? and phase=?",reserved?"NEVER_SUBMITTED":"STOP_CONFIRMED",reserved?"NEVER_SUBMITTED":"HOST_CERTIFICATE",sha256(cert.envelope()),cert.envelope(),item.get("intent_id"),item.get("phase"));}
        update(c,"insert into container_proof_consumption(proof_id,proof_digest,operation_id,generation,certificate_digest,intent_set_hash,target_epoch,target_challenge,target_incarnation,proof_revision,envelope,certificate_envelope) values(?,?,?,?,?,?,?,?,?,?,?,?)",p.get("proof_id"),v.digest(),p.get("operation_id"),p.get("generation"),p.get("certificate_digest"),p.get("old_intent_set_hash"),p.get("target_deployment_epoch"),p.get("target_startup_challenge"),p.get("target_app_incarnation"),p.get("proof_revision"),v.envelope(),cert.envelope());
        update(c,"update container_maintenance set state='PROOF_CONSUMED_AWAITING_REGISTRATION',consumed_proof_digest=?,consumed_generation=? where operation_id=? and state='ACTIVE'",v.digest(),p.get("generation"),p.get("operation_id"));
        update(c,"update container_deployment set generation=?,deployment_epoch=deployment_epoch+1,startup_challenge=?,current_registration=null,registration_state='UNREGISTERED',revision=revision+1 where id=1",p.get("generation"),random());
        return new Acceptance("CONSUMED",v.digest(),challenge(meta(c,false)),receipt(one(c,"select * from container_proof_consumption where proof_id=?",p.get("proof_id"))));
    }
}

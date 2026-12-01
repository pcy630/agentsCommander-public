package dev.agentsmaster.persistence.workflow;

import static dev.agentsmaster.persistence.workflow.WorkflowFormatGateRepository.D;
import static dev.agentsmaster.persistence.workflow.WorkflowFormatGateRepository.R;
import static dev.agentsmaster.persistence.workflow.WorkflowFormatGateRepository.W;
import static dev.agentsmaster.persistence.workflow.WorkflowWriterContext.DUAL_READER_FLOOR;

import dev.agentsmaster.persistence.container.ContainerProofCodec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Properties;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Single-host format control. The installation ledger and signer live outside the database archive. */
public final class WorkflowFormatMaintenance {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String VERSION = "single-host-format-v1";
    private static final int MAX_FILE = 32768;
    private static final long MAX_PERMIT_SECONDS = 600;
    private static final String DOMAIN = "agentsmaster:workflow-format:v1:";
    private static final String LOCK = "maintenance.lock";
    private static final String FLOOR = "format-floor.json";
    private static final String ENROLLMENT = "legacy-reader.json";
    private static final String PERMIT = "application-open.json";
    private static final String RESTORE = "restore-target.json";

    private WorkflowFormatMaintenance() {}

    public record Installation(UUID host, String installation, String deployment, String storage,
                               String restoreEpoch, long deploymentEpoch, String installOperation) {}
    public record Config(Path ledger, Path publicKey, Installation installation, String cluster, int port,
                         String database, String schema, String legacyRole, String maintenanceRole, String runtimeRole,
                         String systemId, String bridgeAddress) {
        public boolean compose() { return systemId!=null; }
        public static Config load(Path path) throws IOException {
            var p = new Properties();
            p.load(new java.io.ByteArrayInputStream(privateFile(path)));
            var keys=new java.util.HashSet<>(java.util.Set.of("ledger","public-key","host","installation","deployment",
                "storage","restore-epoch","deployment-epoch","install-operation","cluster","port","database","schema","legacy-role","maintenance-role","runtime-role"));
            boolean compose=p.containsKey("system-id") || p.containsKey("bridge-address");
            if(compose) keys.addAll(java.util.Set.of("system-id","bridge-address"));
            require(p.stringPropertyNames().equals(keys),"FORMAT_CONFIG_KEYS");
            var result = new Config(Path.of(p.getProperty("ledger")), Path.of(p.getProperty("public-key")),
                new Installation(UUID.fromString(p.getProperty("host")), token(p.getProperty("installation")),
                token(p.getProperty("deployment")),token(p.getProperty("storage")),p.getProperty("restore-epoch"),
                Long.parseLong(p.getProperty("deployment-epoch")),p.getProperty("install-operation")),
                token(p.getProperty("cluster")), Integer.parseInt(p.getProperty("port")),
                identifier(p.getProperty("database")), identifier(p.getProperty("schema")), identifier(p.getProperty("legacy-role")),
                identifier(p.getProperty("maintenance-role")), identifier(p.getProperty("runtime-role")),
                p.getProperty("system-id"),p.getProperty("bridge-address"));
            require(result.installation.restoreEpoch.matches("[a-f0-9]{64}") && result.installation.installOperation.matches("[a-f0-9]{64}")
                && result.installation.deploymentEpoch >= 0
                && result.port>0 && result.port<=65535,
                "FORMAT_INSTALLATION_CONFIG");
            require(java.util.Set.of(result.legacyRole,result.maintenanceRole,result.runtimeRole).size()==3,
                "FORMAT_ROLES_MUST_BE_DISTINCT");
            if(compose) require(result.port==5432 && result.systemId.matches("[1-9][0-9]{0,19}")
                && result.bridgeAddress.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")
                && !result.bridgeAddress.startsWith("127."),"FORMAT_COMPOSE_REALM_INVALID");
            return result;
        }
    }

    record Envelope(byte[] payload, byte[] signature) {}
    record Realm(String cluster, int port,
                 @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String systemId) {}
    record Enrollment(Installation installation, Realm origin, String database, String schema, String legacyRole,
                      UUID generation, long pid, Instant start, String kernelBoot, String pidNamespace, String socket) {}
    record Mark(UUID host, String state, long epoch, UUID receipt, boolean bytes, String readerFloor) {}
    record Pending(String target, long issued, String coordinatorDigest, String digest) {}
    record Owner(Realm realm, Installation installation,
                 @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Launch launch) {}
    record Floor(Enrollment enrollment, Owner owner, Mark mark, Pending pending, Target restoration) {}
    public record Launch(long epoch, long generation, String operation, Long proofEpoch, String proofDigest) {}
    record Target(Installation installation, Realm realm, String database, String schema, String legacyRole, Mark mark, long expiry,
                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Launch launch) {}

    /** Runtime holds the shared install lock until the application context closes. */
    public static final class Admission implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;
        private final WorkflowWriterContext writer;
        private final Launch launch;
        private final Config config;
        private final Mark mark;
        private Admission(FileChannel channel, FileLock lock, WorkflowWriterContext writer, Launch launch, Config config, Mark mark) {
            this.channel=channel; this.lock=lock; this.writer=writer; this.launch=launch; this.config=config; this.mark=mark;
        }
        public WorkflowWriterContext writer() { return writer; }
        public Launch launch() { return launch; }
        public void recheckAfterContainerStartup(JdbcTemplate jdbc) {
            if(launch==null) return;
            requireRuntimeDatabase(jdbc,config);
            require(lock.isValid() && mark.equals(gate(jdbc)),"FORMAT_OPEN_GATE_MISMATCH");
            requireFence(jdbc,config);
        }
        @Override public void close() throws IOException {
            try { lock.close(); } finally { channel.close(); }
        }
    }

    /** Classic deployments stay on the initial JSONB epoch. Maintained data may not start without an installed guard. */
    public static void requireUnmaintained(JdbcTemplate jdbc) {
        var mark = gate(jdbc);
        require(initial(mark),"FORMAT_MAINTENANCE_GUARD_REQUIRED");
    }

    public static Admission open(JdbcTemplate jdbc, Config config) throws IOException {
        requireRuntimeDatabase(jdbc,config);
        var channel=FileChannel.open(ledger(config).resolve(LOCK),StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
        try {
            FileLock lock=channel.tryLock(0,Long.MAX_VALUE,true);
            require(lock!=null,"FORMAT_MAINTENANCE_EXCLUSIVE");
            var key=ContainerProofCodec.readPublicKey(config.publicKey);
            Floor floor=read(config,FLOOR,Floor.class,key);
            Target permit=read(config,PERMIT,Target.class,key);
            Mark mark=gate(jdbc);
            opening(jdbc,config,floor,mark);
            require(permit.equals(target(config,mark,permit.expiry,launch(jdbc,config))) && permit.expiry>now(),"FORMAT_OPEN_PERMIT_REJECTED");
            require(activeOwner(floor,config),"FORMAT_ACTIVE_TARGET_MISMATCH");
            var pin=permit.mark;
            var writer=initial(pin)?WorkflowWriterContext.bootstrap(jdbc):
                WorkflowWriterContext.maintained(jdbc,pin.host,pin.epoch,pin.receipt,pin.state,pin.readerFloor);
            return new Admission(channel,lock,writer,permit.launch,config,mark);
        } catch (IOException | RuntimeException | Error failure) {
            channel.close();
            throw failure;
        }
    }

    public static void requireRuntimeDatabase(JdbcTemplate jdbc,Config config) {
        checkRealm(jdbc,config,config.runtimeRole,false);
        require(unprivileged(jdbc,config.runtimeRole),"FORMAT_RUNTIME_ROLE_UNSAFE");
    }

    /** Sole production maintenance entry. Role changes use the dedicated operator connection only. */
    public static String run(JdbcTemplate jdbc, Config config, Path signingKey, String command, String argument) throws IOException {
        checkRealm(jdbc,config,config.maintenanceRole,"fence-restore".equals(command));
        Path root=ledger(config);
        var publicKey=ContainerProofCodec.readPublicKey(config.publicKey);
        var key=privateKey(signingKey,publicKey);
        try (var channel=FileChannel.open(root.resolve(LOCK),StandardOpenOption.CREATE,StandardOpenOption.READ,
                 StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
             var lock=channel.tryLock()) {
            require(lock!=null,"FORMAT_MAINTENANCE_EXCLUSIVE");
            return switch(command) {
                case "enroll" -> enroll(jdbc,config,key,publicKey,Long.parseLong(argument));
                case "advance" -> advance(jdbc,config,key,publicKey,argument);
                case "cancel-pending" -> cancelPending(jdbc,config,key,publicKey);
                case "fence-restore" -> fenceRestore(jdbc,config,key,publicKey);
                case "checkpoint" -> checkpoint(jdbc,config,key,publicKey);
                case "permit-open" -> permitOpen(jdbc,config,key,publicKey,Long.parseLong(argument));
                default -> throw new IllegalArgumentException("FORMAT_COMMAND_INVALID");
            };
        }
    }

    private static String enroll(JdbcTemplate jdbc,Config c,PrivateKey key,PublicKey publicKey,long pid) throws IOException {
        checkInstallation(jdbc,c);
        require(initial(gate(jdbc)) && !Files.exists(ledger(c).resolve(FLOOR),LinkOption.NOFOLLOW_LINKS),"FORMAT_ALREADY_MAINTAINED");
        require(pid>1 && ProcessHandle.current().pid()!=pid,"FORMAT_LEGACY_PID");
        var process=ProcessHandle.of(pid).orElseThrow(()->new IllegalStateException("FORMAT_LEGACY_NOT_RUNNING"));
        var start=process.info().startInstant().orElseThrow(()->new IllegalStateException("FORMAT_LEGACY_START_UNKNOWN"));
        require(process.isAlive() && legacyLogin(jdbc,c) && sessions(jdbc,c)==1,"FORMAT_LEGACY_INVENTORY_MISMATCH");
        String inventory=usesComposeRolePolicy(jdbc,c) ? "wf_nul_legacy_inventory()" : "pg_catalog.pg_stat_activity";
        int endpoint=jdbc.queryForObject("""
            select client_port from %s where usename=? and datname=current_database()
               and application_name=? and client_addr='127.0.0.1'::inet
            """.formatted(inventory),Integer.class,c.legacyRole,"legacy-reader-"+pid);
        String socket=legacySocket(pid,endpoint,c.port);
        require(process.isAlive() && process.info().startInstant().filter(start::equals).isPresent()
            && sessions(jdbc,c)==1 && jdbc.queryForObject("""
                select count(*) from %s where usename=? and datname=current_database()
                  and application_name=? and client_addr='127.0.0.1'::inet and client_port=?
                """.formatted(inventory),Integer.class,c.legacyRole,"legacy-reader-"+pid,endpoint)==1,"FORMAT_LEGACY_INVENTORY_MISMATCH");
        var file=ledger(c).resolve(ENROLLMENT);
        var value=new Enrollment(c.installation,realm(c),c.database,c.schema,c.legacyRole,UUID.randomUUID(),pid,start,kernelBoot(),pidNamespace(),socket);
        if (Files.exists(file,LinkOption.NOFOLLOW_LINKS)) {
            var old=read(c,ENROLLMENT,Enrollment.class,publicKey);
            require(old.equals(new Enrollment(c.installation,realm(c),c.database,c.schema,c.legacyRole,old.generation,
                pid,start,value.kernelBoot,value.pidNamespace,socket)),"FORMAT_LEGACY_INVENTORY_MISMATCH");
            return "ALREADY_ENROLLED";
        }
        write(c,ENROLLMENT,value,key);
        return "LEGACY_ENROLLED";
    }

    private static String legacySocket(long pid,int clientPort,int serverPort) throws IOException {
        // Match both ends of the live PostgreSQL connection against an FD owned by the registered Linux task.
        Path task=Path.of("/proc",Long.toString(pid));
        var inodes=new java.util.HashSet<String>();
        try(var fds=Files.newDirectoryStream(task.resolve("fd"))) {
            for(Path fd:fds) {
                try {
                    String value=Files.readSymbolicLink(fd).toString();
                    if(value.startsWith("socket:[") && value.endsWith("]")) inodes.add(value.substring(8,value.length()-1));
                } catch(java.nio.file.NoSuchFileException closed) {
                    // An unrelated descriptor may close while listing; the matching TCP row is still required.
                }
            }
        }
        for(String table:java.util.List.of("tcp","tcp6")) {
            String loopback="tcp".equals(table)?"0100007F":"0000000000000000FFFF00000100007F";
            String client=loopback+":"+String.format(java.util.Locale.ROOT,"%04X",clientPort);
            String server=loopback+":"+String.format(java.util.Locale.ROOT,"%04X",serverPort);
            try(var entries=Files.lines(task.resolve("net").resolve(table))) {
                var found=entries.map(line->line.trim().split("\\s+"))
                    .filter(row->row.length>9 && row[1].equals(client) && row[2].equals(server)
                        && row[3].equals("01") && inodes.contains(row[9])).map(row->row[9]).findFirst();
                if(found.isPresent()) return clientPort+":"+serverPort+":"+found.get();
            }
        }
        throw new IllegalStateException("FORMAT_LEGACY_SOCKET_UNPROVEN");
    }

    private static String advance(JdbcTemplate jdbc,Config c,PrivateKey key,PublicKey pk,String requested) throws IOException {
        checkInstallation(jdbc,c);
        require(java.util.Set.of(D,R,W).contains(requested),"FORMAT_TARGET_INVALID");
        Mark mark=gate(jdbc);
        Floor record;
        if (!Files.exists(ledger(c).resolve(FLOOR),LinkOption.NOFOLLOW_LINKS)) {
            require(initial(mark) && R.equals(requested),"FORMAT_FLOOR_MISSING");
            var enrolled=read(c,ENROLLMENT,Enrollment.class,pk);
            require(origin(enrolled,c) && enrolled.kernelBoot.equals(kernelBoot()) && enrolled.pidNamespace.equals(pidNamespace()),
                "FORMAT_LEGACY_OBSERVATION_SCOPE");
            // An unreadable same-number task is not proof. Exact registered exit is required.
            var now=ProcessHandle.of(enrolled.pid);
            require(now.isEmpty() && Files.notExists(Path.of("/proc", Long.toString(enrolled.pid)),LinkOption.NOFOLLOW_LINKS)
                || (now.isPresent() && now.get().info().startInstant().isPresent()
                && !now.get().info().startInstant().get().equals(enrolled.start)), "FORMAT_LEGACY_STILL_RUNNING_OR_UNKNOWN");
            fence(jdbc,c);
            record=new Floor(enrolled,owner(c),mark,null,null);
            write(c,FLOOR,record,key);
        } else {
            record=read(c,FLOOR,Floor.class,pk);
            require(activeOwner(record,c),"FORMAT_TRANSITION_SOURCE_MISMATCH");
            require(record.restoration==null,"FORMAT_RESTORE_IN_PROGRESS");
            if(c.compose() && record.pending==null && !record.owner.equals(owner(c))) {
                record=new Floor(record.enrollment,new Owner(realm(c),c.installation,record.owner.launch),record.mark,null,null);
                write(c,FLOOR,record,key);
            }
        }
        requireFence(jdbc,c);
        if (record.pending!=null && committed(jdbc,record,mark)) {
            record=new Floor(record.enrollment,record.owner,mark,null,null);
            write(c,FLOOR,record,key);
        }
        require(record.mark.equals(mark),"FORMAT_LEDGER_DATABASE_MISMATCH");
        if (record.pending==null && mark.state.equals(requested)) return "ALREADY_" + mark.state;
        require(WorkflowFormatGateRepository.legal(mark.state,requested),"FORMAT_TRANSITION_EDGE");
        require(record.pending==null || record.pending.target.equals(requested),"FORMAT_PENDING_OTHER_TARGET");
        var pending=record.pending;
        String coordinatorDigest=buildDigest();
        if (!fresh(pending) || !pending.coordinatorDigest.equals(coordinatorDigest)) {
            long issued=now();
            String digest=ContainerProofCodec.sha256(JSON.writeValueAsBytes(
                java.util.List.of(VERSION,coordinatorDigest,record.enrollment,record.owner,mark,requested,issued)));
            pending=new Pending(requested,issued,coordinatorDigest,digest);
            record=new Floor(record.enrollment,record.owner,mark,pending,null);
            write(c,FLOOR,record,key);
        }
        var expected=record;
        var evidence=evidence(c,expected);
        var repo=new WorkflowFormatGateRepository(jdbc,(g,target,provided)->{
            // Only the verified and locked coordinator can construct this production verifier.
            require(mark(g).equals(expected.mark) && target.equals(expected.pending.target)
                && provided.equals(evidence) && fresh(expected.pending),"FORMAT_TRANSITION_PROOF_REJECTED");
            checkInstallation(jdbc,c);
            requireFence(jdbc,c);
        });
        var tx=new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        tx.setTimeout(20);
        var next=tx.execute(status->{
            jdbc.execute("set local synchronous_commit=on");
            var lease=repo.lockForTransition(mark.host,mark.state,mark.epoch,mark.receipt,requested,evidence);
            var audit=W.equals(requested)?repo.auditPending(lease,VERSION):null;
            return repo.transition(lease,audit);
        });
        write(c,FLOOR,new Floor(expected.enrollment,expected.owner,mark(next),null,null),key);
        return "TRANSITION_" + next.state() + "_" + next.epoch();
    }

    private static String cancelPending(JdbcTemplate jdbc,Config c,PrivateKey key,PublicKey pk) throws IOException {
        checkInstallation(jdbc,c);
        requireFence(jdbc,c);
        Floor floor=read(c,FLOOR,Floor.class,pk);
        require(activeOwner(floor,c) && floor.mark.equals(gate(jdbc)),"FORMAT_LEDGER_DATABASE_MISMATCH");
        require(floor.restoration==null,"FORMAT_RESTORE_IN_PROGRESS");
        if (floor.pending==null) return "NO_PENDING_TRANSITION";
        write(c,FLOOR,new Floor(floor.enrollment,floor.owner,floor.mark,null,null),key);
        return "PENDING_CANCELLED";
    }

    private static String fenceRestore(JdbcTemplate jdbc,Config c,PrivateKey key,PublicKey pk) throws IOException {
        var floor=read(c,FLOOR,Floor.class,pk);
        require(scope(floor.enrollment,c) && nextRestoreOwner(floor,c)
            && floor.pending==null && floor.mark.bytes && DUAL_READER_FLOOR.equals(floor.mark.readerFloor),
            "FORMAT_RESTORE_SOURCE_REJECTED");
        var expected=target(c,floor.mark,0,floor.owner.launch);
        boolean alreadyBound=expected.equals(floor.restoration) && Files.exists(ledger(c).resolve(RESTORE),LinkOption.NOFOLLOW_LINKS)
            && expected.equals(read(c,RESTORE,Target.class,pk));
        if(!alreadyBound) require(Boolean.TRUE.equals(jdbc.queryForObject("""
            select not exists(select 1 from pg_class cl join pg_namespace n on n.oid=cl.relnamespace
                where n.nspname<>'information_schema' and n.nspname !~ '^pg_')
            """,Boolean.class)),"FORMAT_RESTORE_TARGET_NOT_EMPTY");
        // A dedicated Compose restore database is provisioned with an already closed old login.
        // Check it before recording the transfer, then recheck on the published side of the intent.
        boolean preclosed = usesComposeRolePolicy(jdbc,c);
        if (preclosed) requireFence(jdbc,c);
        write(c,FLOOR,new Floor(floor.enrollment,floor.owner,floor.mark,null,expected),key);
        if (preclosed) requireFence(jdbc,c); else fence(jdbc,c);
        write(c,RESTORE,expected,key);
        return "RESTORE_TARGET_FENCED";
    }

    private static String permitOpen(JdbcTemplate jdbc,Config c,PrivateKey key,PublicKey pk,long seconds) throws IOException {
        require(seconds>0 && seconds<=MAX_PERMIT_SECONDS,"FORMAT_OPEN_TTL");
        var floor=read(c,FLOOR,Floor.class,pk);
        Mark mark=gate(jdbc);
        opening(jdbc,c,floor,mark);
        var launch=launch(jdbc,c);
        if (!activeOwner(floor,c) || c.compose()) {
            // A verified target becomes the only installation that can advance this ledger.
            write(c,FLOOR,new Floor(floor.enrollment,new Owner(realm(c),c.installation,
                launch!=null && launch.operation!=null?launch:null),mark,null,null),key);
        }
        write(c,PERMIT,target(c,mark,now()+seconds,launch),key);
        return "OPEN_PERMIT_ISSUED";
    }

    private static String checkpoint(JdbcTemplate jdbc,Config c,PrivateKey key,PublicKey pk) throws IOException {
        require(c.compose(),"FORMAT_COMPOSE_ONLY");
        var floor=read(c,FLOOR,Floor.class,pk);
        var mark=gate(jdbc);
        opening(jdbc,c,floor,mark);
        require(activeOwner(floor,c),"FORMAT_TRANSITION_SOURCE_MISMATCH");
        var launch=launch(jdbc,c);
        require(launch.operation!=null && launch.proofDigest==null,"FORMAT_ACTIVE_HOLD_REQUIRED");
        write(c,FLOOR,new Floor(floor.enrollment,new Owner(realm(c),c.installation,launch),mark,null,null),key);
        return "FORMAT_CHECKPOINT_RECORDED";
    }

    private static void opening(JdbcTemplate jdbc,Config c,Floor floor,Mark mark) throws IOException {
        checkInstallation(jdbc,c);
        requireFence(jdbc,c);
        require(scope(floor.enrollment,c) && floor.pending==null && floor.mark.equals(mark)
            && (D.equals(mark.state) || W.equals(mark.state)),"FORMAT_OPEN_GATE_MISMATCH");
        if (activeOwner(floor,c)) {
            require(floor.restoration==null,"FORMAT_RESTORE_IN_PROGRESS");
            if(c.compose() && floor.owner.launch!=null) {
                var previous=floor.owner.launch;
                var current=launch(jdbc,c);
                require(previous.operation.equals(current.operation) || (current.operation==null
                    && Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(select 1 from container_maintenance h join container_proof_consumption p
                      on p.operation_id=h.operation_id and p.proof_digest=h.consumed_proof_digest
                      where h.operation_id=? and h.state='COMPLETED' and p.generation=h.consumed_generation
                      and p.generation<=? and p.target_epoch>=?)
                    """,Boolean.class,previous.operation,current.generation,
                    previous.proofEpoch==null?previous.epoch:previous.proofEpoch))),"FORMAT_RESTORE_HOLD_MISMATCH");
            }
        } else {
            var restore=read(c,RESTORE,Target.class,ContainerProofCodec.readPublicKey(c.publicKey));
            require(nextRestoreOwner(floor,c) && restore.equals(floor.restoration) && restore.equals(target(c,mark,0,floor.owner.launch)),
                "FORMAT_RESTORE_TARGET_MISMATCH");
            if(c.compose()) {
                var archived=launch(jdbc,c);
                var source=floor.owner.launch;
                require(source!=null && source.operation!=null && archived.operation!=null
                    && source.operation.equals(archived.operation) && source.generation==archived.generation
                    && archived.proofDigest==null,"FORMAT_RESTORE_HOLD_MISMATCH");
            }
        }
        if (mark.bytes) require(DUAL_READER_FLOOR.equals(mark.readerFloor) && Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from wf_projection_format_receipt r join wf_projection_eligibility_audit a
              on a.audit_id=r.audit_id and a.host_id=r.host_id and a.target_epoch=r.writer_epoch and a.audit_status='VALID'
              where r.host_id=? and r.to_state=? and r.writer_epoch<=? and r.reader_floor=?)
            """,Boolean.class,mark.host,W,mark.epoch,DUAL_READER_FLOOR)), "FORMAT_REQUIRED_AUDIT_MISSING");
    }

    private static WorkflowFormatGateRepository.MaintenanceEvidence evidence(Config c,Floor record) {
        return new WorkflowFormatGateRepository.MaintenanceEvidence(VERSION,record.pending.coordinatorDigest,c.installation.deployment,
            record.enrollment.generation.toString(),record.pending.digest,DUAL_READER_FLOOR);
    }

    private static boolean committed(JdbcTemplate jdbc,Floor floor,Mark actual) {
        return actual.epoch==floor.mark.epoch+1 && actual.host.equals(floor.mark.host) && actual.state.equals(floor.pending.target)
            && actual.bytes==(floor.mark.bytes || W.equals(actual.state)) && DUAL_READER_FLOOR.equals(actual.readerFloor)
            && Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from wf_projection_format_receipt r where r.receipt_id=? and r.prior_receipt_id=?
              and r.host_id=? and r.writer_epoch=? and r.prior_epoch=? and r.from_state=? and r.to_state=?
              and r.coordinator_version=? and r.coordinator_digest=? and r.deployment_scope=?
              and r.maintenance_generation=? and r.drain_attestation_digest=? and r.reader_floor=?
              and (r.to_state<>? or exists(select 1 from wf_projection_eligibility_audit a
                   where a.audit_id=r.audit_id and a.host_id=r.host_id and a.target_epoch=r.writer_epoch and a.audit_status='VALID')))
            """,Boolean.class,actual.receipt,floor.mark.receipt,actual.host,actual.epoch,floor.mark.epoch,floor.mark.state,
            actual.state,VERSION,floor.pending.coordinatorDigest,floor.owner.installation.deployment,
            floor.enrollment.generation.toString(),floor.pending.digest,actual.readerFloor,W));
    }

    private static boolean fresh(Pending pending) {
        if(pending==null) return false;
        long age=now()-pending.issued;
        return age>=0 && age<MAX_PERMIT_SECONDS;
    }

    private static boolean initial(Mark mark) {
        return D.equals(mark.state) && mark.epoch==1 && !mark.bytes && "legacy".equals(mark.readerFloor);
    }
    private static Mark gate(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
            select host_id,state,writer_epoch,receipt_id,bytes_may_exist,reader_floor
            from wf_projection_format_gate where singleton
            """,(r,n)->new Mark(r.getObject(1,UUID.class),r.getString(2),r.getLong(3),r.getObject(4,UUID.class),
            r.getBoolean(5),r.getString(6)));
    }
    private static Mark mark(WorkflowFormatGateRepository.Gate gate) {
        return new Mark(gate.hostId(),gate.state(),gate.epoch(),gate.receiptId(),gate.bytesMayExist(),gate.readerFloor());
    }
    private static void checkInstallation(JdbcTemplate jdbc,Config c) {
        require(Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from container_deployment d cross join wf_host_installation h where d.id=1 and h.singleton
               and h.host_id=? and d.installation_id=? and d.deployment_id=? and d.storage_id=? and d.restore_epoch=?
               and d.deployment_epoch=? and d.install_operation_id=?)
            """,Boolean.class,c.installation.host,c.installation.installation,c.installation.deployment,c.installation.storage,
            c.installation.restoreEpoch,c.installation.deploymentEpoch,c.installation.installOperation)), "FORMAT_INSTALLATION_MISMATCH");
    }
    private static void checkRealm(JdbcTemplate jdbc,Config c,String role,boolean beforeRestore) {
        String address=c.compose() && role.equals(c.runtimeRole)?c.bridgeAddress:"127.0.0.1";
        require(Boolean.TRUE.equals(jdbc.queryForObject("""
            select current_user=? and session_user=? and current_database()=?
               and (current_schema()=? or (? and current_schema() is null))
               and current_setting('cluster_name',true)=? and inet_server_addr()=?::inet and inet_server_port()=?
            """,Boolean.class, role,role,c.database,c.schema,beforeRestore,c.cluster,address,c.port)),"FORMAT_DATABASE_SCOPE_MISMATCH");
        if(c.compose()) require(c.systemId.equals(jdbc.queryForObject(
            "select system_identifier::text from pg_catalog.pg_control_system()",String.class)),"FORMAT_DATABASE_INSTANCE_MISMATCH");
    }
    private static Launch launch(JdbcTemplate jdbc,Config c) {
        if(!c.compose()) return null;
        var result=jdbc.queryForObject("""
            select d.deployment_epoch,d.generation,d.maintenance_operation,p.target_epoch,p.proof_digest,h.state
            from container_deployment d left join container_maintenance h on h.operation_id=d.maintenance_operation
            left join container_proof_consumption p on p.operation_id=h.operation_id and p.proof_digest=h.consumed_proof_digest
            where d.id=1
            """,(r,n)-> {
                String operation=r.getString(3), proof=r.getString(5), state=r.getString(6);
                require(operation==null || ("ACTIVE".equals(state) && proof==null)
                    || ("PROOF_CONSUMED_AWAITING_REGISTRATION".equals(state) && proof!=null),"FORMAT_CONTAINER_HOLD_INVALID");
                return new Launch(r.getLong(1),r.getLong(2),operation,r.getObject(4,Long.class),proof);
            });
        require(result.epoch==c.installation.deploymentEpoch && result.epoch<Long.MAX_VALUE-2
            && result.generation<Long.MAX_VALUE,"FORMAT_CONTAINER_EPOCH_INVALID");
        return result;
    }
    private static boolean legacyLogin(JdbcTemplate jdbc,Config c) {
        require(unprivileged(jdbc,c.legacyRole),"FORMAT_LEGACY_ROLE_UNSAFE");
        return Boolean.TRUE.equals(jdbc.queryForObject("select rolcanlogin from pg_roles where rolname=?",Boolean.class,c.legacyRole));
    }
    private static boolean unprivileged(JdbcTemplate jdbc,String role) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from pg_roles r where rolname=? and not rolsuper and not rolcreaterole
               and not rolcreatedb and not rolreplication and not rolbypassrls
               and not exists(select 1 from pg_auth_members m where r.oid in (m.roleid,m.member)))
            """,Boolean.class,role));
    }
    private static int sessions(JdbcTemplate jdbc,Config c) {
        return jdbc.queryForObject("select count(*) from pg_stat_activity where usename=?",Integer.class,c.legacyRole);
    }
    private static void requireFence(JdbcTemplate jdbc,Config c) {
        require(!legacyLogin(jdbc,c) && sessions(jdbc,c)==0,"FORMAT_LEGACY_ADMISSION_OPEN");
    }
    private static boolean usesComposeRolePolicy(JdbcTemplate jdbc,Config c) {
        return c.compose() && !Boolean.TRUE.equals(jdbc.queryForObject(
            "select rolsuper from pg_catalog.pg_roles where rolname=current_user",Boolean.class));
    }
    private static void fence(JdbcTemplate jdbc,Config c) {
        // Only validated identifiers from the installed config reach SQL syntax.
        legacyLogin(jdbc,c);
        if (usesComposeRolePolicy(jdbc,c)) {
            require(Boolean.TRUE.equals(jdbc.queryForObject("select wf_nul_fence_legacy_login(?)",
                Boolean.class,c.legacyRole)),"FORMAT_LEGACY_FENCE_REFUSED");
        } else jdbc.execute("alter role \"" + identifier(c.legacyRole) + "\" nologin");
        requireFence(jdbc,c);
    }
    private static boolean scope(Enrollment e,Config c) {
        var origin=e.installation;
        var current=c.installation;
        return origin.host.equals(current.host) && origin.installation.equals(current.installation)
            && origin.deployment.equals(current.deployment) && origin.storage.equals(current.storage)
            && origin.restoreEpoch.equals(current.restoreEpoch) && e.database.equals(c.database)
            && e.schema.equals(c.schema) && e.legacyRole.equals(c.legacyRole);
    }
    private static Realm realm(Config c) { return new Realm(c.cluster,c.port,c.systemId); }
    private static Owner owner(Config c) { return new Owner(realm(c),c.installation,null); }
    private static boolean origin(Enrollment e,Config c) {
        return scope(e,c) && e.origin.equals(realm(c)) && e.installation.equals(c.installation);
    }
    private static boolean activeOwner(Floor f,Config c) {
        if(!scope(f.enrollment,c) || !f.owner.realm.equals(realm(c))) return false;
        var previous=f.owner.installation;
        return previous.equals(c.installation) || (c.compose() && previous.installOperation.equals(c.installation.installOperation)
            && previous.deploymentEpoch<=c.installation.deploymentEpoch);
    }
    private static boolean nextRestoreOwner(Floor f,Config c) {
        boolean newServer=c.compose()?f.owner.realm.systemId!=null && !f.owner.realm.systemId.equals(c.systemId)
            && f.owner.launch!=null: f.owner.realm.systemId==null && f.owner.realm.port!=c.port;
        return !f.owner.realm.cluster.equals(c.cluster) && newServer
            && f.owner.installation.deploymentEpoch<Long.MAX_VALUE
            && c.installation.deploymentEpoch==f.owner.installation.deploymentEpoch+1
            && !c.installation.installOperation.equals(f.owner.installation.installOperation);
    }
    private static Target target(Config c,Mark mark,long expiry,Launch launch) {
        return new Target(c.installation,realm(c),c.database,c.schema,c.legacyRole,mark,expiry,launch);
    }

    private static Path ledger(Config c) throws IOException {
        checkPath(c.ledger);
        require(Files.isDirectory(c.ledger,LinkOption.NOFOLLOW_LINKS)
            && !Files.getPosixFilePermissions(c.ledger).contains(PosixFilePermission.GROUP_WRITE)
            && !Files.getPosixFilePermissions(c.ledger).contains(PosixFilePermission.OTHERS_WRITE),"FORMAT_LEDGER_UNSAFE");
        return c.ledger;
    }
    private static void checkPath(Path path) {
        require(path.isAbsolute() && path.normalize().equals(path),"FORMAT_PATH_INVALID");
        for (Path current=path;current!=null;current=current.getParent())
            require(!Files.isSymbolicLink(current),"FORMAT_PATH_LINK");
    }
    private static byte[] privateFile(Path file) throws IOException {
        checkPath(file);
        require(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS),"FORMAT_FILE_MISSING");
        var parent=Files.getPosixFilePermissions(file.getParent());
        require(!parent.contains(PosixFilePermission.GROUP_WRITE) && !parent.contains(PosixFilePermission.OTHERS_WRITE),"FORMAT_FILE_PARENT_UNSAFE");
        var perms=Files.getPosixFilePermissions(file);
        require(!perms.contains(PosixFilePermission.GROUP_WRITE) && !perms.contains(PosixFilePermission.OTHERS_WRITE),"FORMAT_FILE_UNSAFE");
        try(var input=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) {
            var bytes=input.readNBytes(MAX_FILE+1);
            require(bytes.length>0 && bytes.length<=MAX_FILE,"FORMAT_FILE_SIZE");
            return bytes;
        }
    }
    public static void requireOperatorFile(Path path) throws IOException {
        checkPath(path);
        require(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS),"FORMAT_FILE_MISSING");
        var perms=Files.getPosixFilePermissions(path);
        require(perms.stream().allMatch(p->p==PosixFilePermission.OWNER_READ || p==PosixFilePermission.OWNER_WRITE),
            "FORMAT_OPERATOR_FILE_NOT_PRIVATE");
    }
    private static PrivateKey privateKey(Path path,PublicKey publicKey) throws IOException {
        requireOperatorFile(path);
        try {
            var value=new String(privateFile(path),java.nio.charset.StandardCharsets.US_ASCII)
                .replace("-----BEGIN PRIVATE KEY-----","").replace("-----END PRIVATE KEY-----","").replaceAll("\\s","");
            var key=KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(value)));
            byte[] probe=VERSION.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            require(signed("key",probe,sign("key",probe,key),publicKey),"FORMAT_SIGNER_KEY_MISMATCH");
            return key;
        } catch (GeneralSecurityException e) { throw new IllegalStateException("FORMAT_SIGNER_KEY_INVALID",e); }
    }
    private static <T> T read(Config c,String name,Class<T> type,PublicKey key) throws IOException {
        var env=JSON.readValue(privateFile(ledger(c).resolve(name)),Envelope.class);
        require(env.payload!=null && env.signature!=null && signed(name,env.payload,env.signature,key),"FORMAT_SIGNATURE_REJECTED");
        T result=JSON.readValue(env.payload,type);
        require(Arrays.equals(env.payload,JSON.writeValueAsBytes(result)),"FORMAT_LEDGER_NONCANONICAL");
        return result;
    }
    private static void write(Config c,String name,Object value,PrivateKey key) throws IOException {
        Path root=ledger(c);
        byte[] payload=JSON.writeValueAsBytes(value);
        byte[] envelope=JSON.writeValueAsBytes(new Envelope(payload,sign(name,payload,key)));
        Path tmp=Files.createTempFile(root,".format-",".tmp",java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
            java.nio.file.attribute.PosixFilePermissions.fromString("rw-r-----")));
        try {
            try(var channel=FileChannel.open(tmp,StandardOpenOption.WRITE)) {
                var buffer=ByteBuffer.wrap(envelope);
                while(buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(tmp,root.resolve(name),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            try(var directory=FileChannel.open(root,StandardOpenOption.READ)) { directory.force(true); }
        } finally { Files.deleteIfExists(tmp); }
    }
    private static byte[] sign(String name,byte[] value,PrivateKey key) {
        try {
            var s=Signature.getInstance("Ed25519"); s.initSign(key); domain(s,name,value); return s.sign();
        } catch (GeneralSecurityException e) { throw new IllegalStateException("FORMAT_SIGNATURE_ERROR",e); }
    }
    private static boolean signed(String name,byte[] value,byte[] signature,PublicKey key) {
        try {
            var s=Signature.getInstance("Ed25519"); s.initVerify(key); domain(s,name,value); return s.verify(signature);
        } catch (GeneralSecurityException e) { throw new IllegalStateException("FORMAT_SIGNATURE_REJECTED",e); }
    }
    private static void domain(Signature s,String name,byte[] value) throws GeneralSecurityException {
        s.update((DOMAIN+name+"\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII)); s.update(value);
    }
    private static String buildDigest() throws IOException {
        try(var input=WorkflowFormatMaintenance.class.getResourceAsStream("WorkflowFormatMaintenance.class")) {
            require(input!=null,"FORMAT_COORDINATOR_BINARY_MISSING");
            return ContainerProofCodec.sha256(input.readAllBytes());
        }
    }
    private static String kernelBoot() throws IOException { return Files.readString(Path.of("/proc/sys/kernel/random/boot_id")).trim(); }
    private static String pidNamespace() throws IOException { return Files.readSymbolicLink(Path.of("/proc/self/ns/pid")).toString(); }
    private static long now() { return Instant.now().getEpochSecond(); }
    private static String token(String text) {
        require(text!=null && text.matches("[A-Za-z0-9_.-]{1,128}"),"FORMAT_TOKEN_INVALID"); return text;
    }
    private static String identifier(String text) {
        require(text!=null && text.matches("[a-z][a-z0-9_]{0,62}"),"FORMAT_IDENTIFIER_INVALID"); return text;
    }
    private static void require(boolean ok,String reason) {
        if(!ok) throw new IllegalStateException(reason);
    }
}

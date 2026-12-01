package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ArtifactView;
import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.adapter_api.InspectionOperation;
import dev.agentsmaster.adapter_api.InspectionRequest;
import dev.agentsmaster.adapter_api.InspectionView;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL proof that an immutable DIFF artifact pages by cursor through its chunks. */
class WorkspaceDiffIT {
    static JdbcTemplate admin;
    static javax.sql.DataSource source;
    static String schema;
    JdbcTemplate jdbc;
    TransactionTemplate tx;
    ArtifactRepository artifacts;
    WorkspaceInspectionRepository inspections;
    WorkspaceAvailabilityRepository availability;
    DiffPageReader reader;
    UUID actor, session, copyId, stateId, agentId;

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL"), user = required("AGENTSMASTER_TEST_JDBC_USER"), password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "task14diff_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }
    @AfterAll static void clean() { if (schema != null) admin.execute("drop schema " + schema + " cascade"); }

    @BeforeEach void fixture() {
        jdbc = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        artifacts = new ArtifactRepository(jdbc, tx);
        inspections = new WorkspaceInspectionRepository(jdbc, tx);
        availability = new WorkspaceAvailabilityRepository(jdbc, tx);
        jdbc.execute("delete from task_attachments");
        jdbc.execute("delete from workspace_inspections");
        jdbc.execute("delete from artifacts");
        jdbc.update("update artifact_capacity set metadata_count=0,reserved_bytes=0 where singleton=true");
        jdbc.execute("update inspection_capacity set metadata_count=0,queued_count=0,running_count=0,result_bytes=0 where singleton=true");
        actor = UUID.randomUUID();
        copyId = new WorkspaceRepository(jdbc, tx).register(actor, "bootstrap", "Repo", "/srv/" + actor).workspaceCopyId();
        var sessions = new SessionRepository(jdbc, tx);
        var agent = sessions.registerAgent(actor, "codex");
        agentId = agent.agentId();
        stateId = agent.stateNamespaceId();
        session = sessions.create(actor, agentId, copyId, null).sessionId();
        availability.publish(new WorkspaceAvailabilityRepository.Observation(actor, agentId, copyId, stateId, "READY", Instant.now(), ""));
        reader = new DiffPageReader(artifacts, jdbc);
    }

    private ArtifactRepository.ArtifactOwner owner() { return new ArtifactRepository.ArtifactOwner(actor, session, copyId); }

    /** One READY immutable artifact with the given purpose and content. */
    private ArtifactView artifact(String purpose, byte[] bytes) {
        var reservation = artifacts.reserve(owner(), new ArtifactRepository.ArtifactSpec("workspace.diff", "text/plain; charset=utf-8", purpose, bytes.length, null));
        for (int ordinal = 0, offset = 0; offset < bytes.length; ordinal++, offset += ArtifactRepository.MAX_CHUNK_BYTES) {
            int length = Math.min(ArtifactRepository.MAX_CHUNK_BYTES, bytes.length - offset);
            artifacts.append(reservation, ordinal, Arrays.copyOfRange(bytes, offset, offset + length));
        }
        return artifacts.ready(reservation, bytes.length, sha256(bytes));
    }

    /** A READY DIFF inspection whose result points at the artifact. */
    private UUID diffJob(UUID artifactId, boolean truncated) {
        inspections.create(actor, copyId, "diff-" + artifactId, new InspectionRequest(session, InspectionOperation.DIFF_WORKTREE, "", null));
        var claim = inspections.claim().orElseThrow();
        assertTrue(inspections.complete(claim, new InspectionView(claim.inspectionId(), "READY", claim.operation(),
            List.of(), null, artifactId, truncated, null, Instant.now(), "immutable", false, List.of())));
        return claim.inspectionId();
    }

    private String readAll(UUID artifactId) {
        StringBuilder text = new StringBuilder();
        String cursor = null;
        long previous = -1;
        for (int page = 0; page < 5000; page++) {
            var view = reader.page(actor, artifactId, cursor);
            text.append(view.text());
            if (view.nextCursor() == null) return text.toString();
            String json = new String(Base64.getUrlDecoder().decode(view.nextCursor()), StandardCharsets.UTF_8);
            long offset = Long.parseLong(json.substring(json.indexOf("\"byteOffset\":") + 13, json.length() - 1));
            assertTrue(offset > previous, "each next cursor strictly increases the byte offset");
            previous = offset;
            cursor = view.nextCursor();
        }
        throw new AssertionError("pagination never terminated");
    }

    @Test void pagesReconstructTheExactDiffAndCarryTheResultTruncation() {
        String content = String.join("", java.util.stream.IntStream.range(0, 6000)
            .mapToObj(index -> "+行 %05d 内容 with 中文 and spaces\n".formatted(index)).toList());
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        assertTrue(bytes.length > 4 * ArtifactRepository.MAX_CHUNK_BYTES, "the fixture must span several chunks");
        UUID artifactId = artifact("DIFF", bytes).artifactId();
        diffJob(artifactId, true);

        String first = reader.page(actor, artifactId, null).text();
        assertTrue(first.length() > 0);
        assertEquals(content, readAll(artifactId));
        assertTrue(reader.page(actor, artifactId, null).truncated(), "truncation describes the whole result, not the page");
        var finalPage = reader.page(actor, artifactId, cursorFor(artifactId, bytes.length));
        assertEquals("", finalPage.text());
        assertNull(finalPage.nextCursor());
    }

    @Test void pagingLocatesTheChunkByOrdinalInsteadOfReconstitutingFromZero() {
        byte[] bytes = new byte[200_000];
        for (int index = 0; index < bytes.length; index++) bytes[index] = (byte) ('a' + (index % 26));
        UUID artifactId = artifact("DIFF", bytes).artifactId();
        diffJob(artifactId, false);
        // A second page must still be sliceable to the same bytes as a from-scratch concat.
        String offsetCursor = cursorFor(artifactId, 130_000);
        var page = reader.page(actor, artifactId, offsetCursor);
        assertEquals(new String(bytes, 130_000, page.text().length(), StandardCharsets.UTF_8), page.text());
    }

    @Test void anotherActorCanNeverReadTheDiff() {
        UUID artifactId = artifact("DIFF", "hello\n".getBytes(StandardCharsets.UTF_8)).artifactId();
        diffJob(artifactId, false);
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class,
            () -> reader.page(UUID.randomUUID(), artifactId, null)).code());
    }

    @Test void anExpiredOrCollectedArtifactIsGone() {
        UUID artifactId = artifact("DIFF", "hello\n".getBytes(StandardCharsets.UTF_8)).artifactId();
        diffJob(artifactId, false);
        jdbc.update("update artifacts set expires_at=now()-interval '1 minute' where artifact_id=?", artifactId);
        assertEquals(ErrorCode.ARTIFACT_EXPIRED, assertThrows(RepositoryException.class,
            () -> reader.page(actor, artifactId, null)).code());
        assertEquals(1, artifacts.expire(Instant.now(), 100));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(RepositoryException.class,
            () -> reader.page(actor, artifactId, null)).code());
    }

    @Test void aNonDiffArtifactIsRejected() {
        UUID preview = artifact("PREVIEW", "hello\n".getBytes(StandardCharsets.UTF_8)).artifactId();
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> reader.page(actor, preview, null)).code());
    }

    @Test void aCursorWithAnotherHashIsRejected() {
        UUID artifactId = artifact("DIFF", "hello\n".getBytes(StandardCharsets.UTF_8)).artifactId();
        diffJob(artifactId, false);
        String forged = Base64.getUrlEncoder().withoutPadding().encodeToString(
            ("{\"artifactId\":\"" + artifactId + "\",\"sha256\":\"" + "b".repeat(64) + "\",\"byteOffset\":0}").getBytes(StandardCharsets.UTF_8));
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> reader.page(actor, artifactId, forged)).code());
    }

    @Test void warningsAreReadFromTheInspectionResult() {
        UUID artifactId = artifact("DIFF", "hello\n".getBytes(StandardCharsets.UTF_8)).artifactId();
        UUID inspectionId = diffJob(artifactId, true);
        jdbc.update("update workspace_inspections set result_json = result_json || '{\"warnings\":[\"OUTPUT_LIMIT\"]}'::jsonb where inspection_id=?", inspectionId);
        var page = reader.page(actor, artifactId, null);
        assertEquals(List.of("OUTPUT_LIMIT"), page.warnings());
        assertTrue(page.truncated());
    }

    private String cursorFor(UUID artifactId, long offset) {
        String sha = jdbc.queryForObject("select sha256 from artifacts where artifact_id=?", String.class, artifactId);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
            ("{\"artifactId\":\"" + artifactId + "\",\"sha256\":\"" + sha + "\",\"byteOffset\":" + offset + "}").getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] bytes) {
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}

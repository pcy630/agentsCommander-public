package dev.agentsmaster.persistence;

import java.time.Instant;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real PostgreSQL proof that the server-status snapshot is a single latest row (V11) with a durable
 * round-trip, that a volume we cannot read is stored with its error instead of invented zeroes, and
 * that V11 never fills the deliberate V8 gap.
 */
class ServerStatusRepositoryIT {
    static JdbcTemplate admin;
    static javax.sql.DataSource source;
    static String schema;
    JdbcTemplate jdbc;
    ServerStatusRepository statuses;

    @BeforeAll static void database() {
        String url = required("AGENTSMASTER_TEST_JDBC_URL"), user = required("AGENTSMASTER_TEST_JDBC_USER"), password = required("AGENTSMASTER_TEST_JDBC_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertEquals("180006", admin.queryForObject("show server_version_num", String.class));
        schema = "task11status_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
    }
    @AfterAll static void clean() { if (schema != null) admin.execute("drop schema " + schema + " cascade"); }

    @BeforeEach void fixture() {
        jdbc = new JdbcTemplate(source);
        jdbc.update("delete from server_status_snapshot");
        statuses = new ServerStatusRepository(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
    }

    private static ServerStatusRepository.Snapshot sampled(Instant sampledAt, Instant heartbeat, Double cpuUsagePercent) {
        return new ServerStatusRepository.Snapshot(sampledAt, "host", 8, cpuUsagePercent, List.of(0.1, 0.2, 0.3),
            "host", 1_000_000_000L, 400_000_000L, 600_000_000L, 40.0,
            List.of(new ServerStatusRepository.StorageEntry("workspace", "/var/lib/agentsmaster-runtime", 100L, 40L, 60L, 40.0, null)),
            heartbeat);
    }

    @Test void writeThenReadRoundTripsEveryStoredField() {
        assertTrue(statuses.readOptional().isEmpty(), "an unsampled runner has no snapshot at all");
        var sampledAt = Instant.parse("2026-10-14T00:00:00Z");
        var heartbeat = Instant.parse("2026-10-14T00:00:03Z");
        statuses.write(sampled(sampledAt, heartbeat, 12.5));

        var read = statuses.readOptional().orElseThrow();
        assertEquals(sampledAt, read.sampledAt());
        assertEquals("host", read.sourceScope());
        assertEquals(8, read.cpuCores());
        assertEquals(12.5, read.cpuUsagePercent().doubleValue());
        assertEquals(List.of(0.1, 0.2, 0.3), read.loadAverage());
        assertEquals("host", read.memoryScope());
        assertEquals(1_000_000_000L, read.memoryTotalBytes());
        assertEquals(400_000_000L, read.memoryUsedBytes());
        assertEquals(600_000_000L, read.memoryAvailableBytes());
        assertEquals(40.0, read.memoryUsagePercent().doubleValue());
        assertEquals(heartbeat, read.runnerHeartbeatAt());
        assertEquals(1, read.storage().size());
        var volume = read.storage().getFirst();
        assertEquals("workspace", volume.name());
        assertEquals("/var/lib/agentsmaster-runtime", volume.path());
        assertEquals(100L, volume.totalBytes());
        assertEquals(40L, volume.usedBytes());
        assertEquals(60L, volume.availableBytes());
        assertEquals(40.0, volume.usagePercent().doubleValue());
        assertNull(volume.error());
    }

    @Test void aNullCpuUsageAndNullLoadAverageRoundTripAsUnknownNotZero() {
        var sampledAt = Instant.parse("2026-10-14T00:00:00Z");
        statuses.write(new ServerStatusRepository.Snapshot(sampledAt, "host", 4, null, null, "host",
            0L, 0L, 0L, null, List.of(), sampledAt));

        var read = statuses.readOptional().orElseThrow();
        assertNull(read.cpuUsagePercent(), "the first sample has no baseline and must stay null");
        assertNull(read.loadAverage(), "an unavailable load average must stay null");
        assertNull(read.memoryUsagePercent());
        assertTrue(read.storage().isEmpty());
    }

    @Test void anUnreadableVolumeIsStoredWithItsErrorInsteadOfBytes() {
        var now = Instant.now();
        statuses.write(new ServerStatusRepository.Snapshot(now, "host", 8, null, null, "host",
            0L, 0L, 0L, null,
            List.of(new ServerStatusRepository.StorageEntry("broken", "/does/not/exist", null, null, null, null, "无法读取该目录所在文件系统的容量。")),
            now));

        var volume = statuses.readOptional().orElseThrow().storage().getFirst();
        assertEquals("broken", volume.name());
        assertEquals("/does/not/exist", volume.path());
        assertNull(volume.totalBytes());
        assertNull(volume.usagePercent());
        assertEquals("无法读取该目录所在文件系统的容量。", volume.error());
    }

    @Test void rewritingKeepsExactlyOneLatestRow() {
        statuses.write(sampled(Instant.now(), Instant.now(), null));
        statuses.write(sampled(Instant.now(), Instant.now(), 50.0));

        assertEquals(1, jdbc.queryForObject("select count(*) from server_status_snapshot", Integer.class), "only the latest sample is kept");
        assertEquals(1, jdbc.queryForObject("select count(*) from server_status_snapshot where singleton=true", Integer.class));
        assertEquals(50.0, statuses.readOptional().orElseThrow().cpuUsagePercent().doubleValue());
    }

    @Test void migrationAppliesV11AndStillSkipsV8() {
        var versions = new LinkedHashSet<>(jdbc.queryForList(
            "select version from flyway_schema_history where version is not null order by installed_rank", String.class));
        assertTrue(versions.contains("11"), "V11 must be applied: " + versions);
        assertFalse(versions.contains("8"), "V8 must remain absent: " + versions);
        assertEquals(1, jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=current_schema() and table_name='server_status_snapshot'", Integer.class));
    }

    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Required integration configuration missing: " + key);
        return value;
    }
}

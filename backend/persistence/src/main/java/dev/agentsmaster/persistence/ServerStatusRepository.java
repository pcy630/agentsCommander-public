package dev.agentsmaster.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Latest server-status snapshot. Exactly one row is kept (V11): the Runner upserts every sample and
 * Web reads the current row. Only bounded, curated metrics are stored — never credentials, a host
 * path inventory or a process list. A volume that cannot be read carries its error instead of zeroes.
 */
public final class ServerStatusRepository {
    /**
     * How old a sample may be before it stops describing the host.
     *
     * <p>V11's table comment already documents the same ten seconds ("&gt;10 s 视为过期"). It lives here as
     * the one constant both the reader and the tests use, so the rule cannot drift into two opinions.
     */
    public static final java.time.Duration STALE_AFTER = java.time.Duration.ofSeconds(10);

    /** One business volume addressed by a logical name; unreadable volumes carry an {@code error}. */
    public record StorageEntry(String name, String path, Long totalBytes, Long usedBytes, Long availableBytes, Double usagePercent, String error) {}

    /** The whole curated sample; nullable fields mean "unknown", never a fabricated zero. */
    public record Snapshot(Instant sampledAt, String sourceScope, Integer cpuCores, Double cpuUsagePercent, List<Double> loadAverage,
                           String memoryScope, long memoryTotalBytes, long memoryUsedBytes, long memoryAvailableBytes, Double memoryUsagePercent,
                           List<StorageEntry> storage, Instant runnerHeartbeatAt) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> SCOPES = Set.of("host", "container");
    private static final int MAX_STORAGE_ENTRIES = 16;
    private static final int MAX_STORAGE_JSON_BYTES = 32768;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public ServerStatusRepository(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    public ServerStatusRepository(JdbcTemplate jdbc) { this(jdbc, null); }

    /** Upsert the single latest row. Invalid values are refused before touching the database. */
    public void write(Snapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!SCOPES.contains(snapshot.sourceScope())) throw new IllegalArgumentException("sourceScope must be host or container");
        if (!SCOPES.contains(snapshot.memoryScope())) throw new IllegalArgumentException("memoryScope must be host or container");
        requirePercent(snapshot.cpuUsagePercent(), "cpuUsagePercent");
        requirePercent(snapshot.memoryUsagePercent(), "memoryUsagePercent");
        if (snapshot.cpuCores() != null && (snapshot.cpuCores() < 1 || snapshot.cpuCores() > 8192)) throw new IllegalArgumentException("cpuCores out of range");
        if (snapshot.loadAverage() != null && snapshot.loadAverage().size() != 3) throw new IllegalArgumentException("loadAverage must hold exactly three values");
        if (snapshot.memoryTotalBytes() < 0 || snapshot.memoryUsedBytes() < 0 || snapshot.memoryAvailableBytes() < 0) throw new IllegalArgumentException("memory bytes must not be negative");
        if (snapshot.memoryUsedBytes() > snapshot.memoryTotalBytes() || snapshot.memoryAvailableBytes() > snapshot.memoryTotalBytes()) throw new IllegalArgumentException("used/available memory must not exceed total");
        List<StorageEntry> storage = snapshot.storage() == null ? List.of() : snapshot.storage();
        if (storage.size() > MAX_STORAGE_ENTRIES) throw new IllegalArgumentException("too many storage entries");
        String loadJson = snapshot.loadAverage() == null ? null : JSON.writeValueAsString(snapshot.loadAverage());
        String storageJson = JSON.writeValueAsString(storage);
        if (storageJson.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_STORAGE_JSON_BYTES) throw new IllegalArgumentException("storage projection is too large");
        Runnable upsert = () -> jdbc.update("""
            insert into server_status_snapshot(singleton,sampled_at,source_scope,cpu_cores,cpu_usage_percent,load_average,
                memory_scope,memory_total_bytes,memory_used_bytes,memory_available_bytes,memory_usage_percent,storage,runner_heartbeat_at,updated_at)
            values (true,?,?,?,?,?::jsonb,?,?,?,?,?,?::jsonb,?,now())
            on conflict (singleton) do update set
                sampled_at=excluded.sampled_at, source_scope=excluded.source_scope, cpu_cores=excluded.cpu_cores,
                cpu_usage_percent=excluded.cpu_usage_percent, load_average=excluded.load_average, memory_scope=excluded.memory_scope,
                memory_total_bytes=excluded.memory_total_bytes, memory_used_bytes=excluded.memory_used_bytes,
                memory_available_bytes=excluded.memory_available_bytes, memory_usage_percent=excluded.memory_usage_percent,
                storage=excluded.storage, runner_heartbeat_at=excluded.runner_heartbeat_at, updated_at=now()""",
            timestamp(snapshot.sampledAt()), snapshot.sourceScope(), snapshot.cpuCores(), snapshot.cpuUsagePercent(), loadJson,
            snapshot.memoryScope(), snapshot.memoryTotalBytes(), snapshot.memoryUsedBytes(), snapshot.memoryAvailableBytes(),
            snapshot.memoryUsagePercent(), storageJson, timestamp(snapshot.runnerHeartbeatAt()));
        if (transactions == null) upsert.run();
        else transactions.executeWithoutResult(state -> upsert.run());
    }

    /** The single latest sample, or empty when the Runner has never sampled. */
    public java.util.Optional<Snapshot> readOptional() {
        var rows = jdbc.query("""
            select sampled_at,source_scope,cpu_cores,cpu_usage_percent,load_average,memory_scope,memory_total_bytes,
                   memory_used_bytes,memory_available_bytes,memory_usage_percent,storage,runner_heartbeat_at
            from server_status_snapshot where singleton=true""", (rs, n) -> new Snapshot(
                instant(rs.getTimestamp("sampled_at")), rs.getString("source_scope"),
                rs.getObject("cpu_cores", Integer.class), percent(rs.getObject("cpu_usage_percent")),
                doubles(rs.getString("load_average")), rs.getString("memory_scope"),
                rs.getLong("memory_total_bytes"), rs.getLong("memory_used_bytes"), rs.getLong("memory_available_bytes"),
                percent(rs.getObject("memory_usage_percent")), storage(rs.getString("storage")),
                instant(rs.getTimestamp("runner_heartbeat_at"))));
        return rows.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(rows.getFirst());
    }

    private static void requirePercent(Double value, String field) {
        if (value != null && (value < 0 || value > 100)) throw new IllegalArgumentException(field + " must be within 0..100");
    }
    private static Timestamp timestamp(Instant instant) { return instant == null ? null : Timestamp.from(instant); }
    private static Instant instant(Timestamp timestamp) { return timestamp == null ? null : timestamp.toInstant(); }
    private static Double percent(Object numeric) { return numeric == null ? null : ((java.math.BigDecimal) numeric).doubleValue(); }
    private static List<Double> doubles(String json) {
        if (json == null || json.isBlank()) return null;
        Double[] values = JSON.readValue(json, Double[].class);
        return List.of(values);
    }
    private static List<StorageEntry> storage(String json) {
        if (json == null || json.isBlank()) return List.of();
        return List.of(JSON.readValue(json, StorageEntry[].class));
    }
}

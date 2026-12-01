package dev.agentsmaster.persistence;

import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a provider's own protocol said it can run (defect 3, V28 {@code provider_model_catalog}).
 *
 * <p>One row per provider, replaced on every successful session: this is measured state, not a catalogue
 * somebody maintains. The body keeps the vocabulary both dialects can express —
 *
 * <pre>
 * {"models":[{"id","label","description","default"}],
 *  "thoughtLevels":[{"id","label","description","default"}]}
 * </pre>
 *
 * <p>Nothing here is invented. ACP reports its options in a {@code configOptions} receipt, Codex in
 * {@code model/list}; an adapter that observed neither writes no row, and the console then offers only
 * "the CLI's default" instead of a guess.
 */
public final class ProviderCatalogRepository {

    /** The two native answers that may produce a row. */
    public static final String SOURCE_SESSION = "session";
    public static final String SOURCE_MODEL_LIST = "model-list";

    /** A defensive bound: a model list is a menu, not a data transfer. */
    private static final int MAX_BODY_BYTES = 131_072;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record Catalog(String providerId, String cliVersion, String source, JsonNode body, Instant observedAt) {}

    private final JdbcTemplate jdbc;

    public ProviderCatalogRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /**
     * Replaces the row for this provider in one CLI context.
     *
     * <p>No stored row means no observation. When both model and thought-level nodes are empty, only two
     * explicit arrays establish an observed empty enumeration; missing or non-array nodes do not. Two explicit
     * empty arrays are stored and replace the previous row. This guard leaves existing non-empty catalog
     * behavior unchanged.
     */
    public void upsert(String providerId, String contextKey, String cliVersion, String source, JsonNode body) {
        RequestLimits.text(providerId, 100);
        boundedContext(contextKey);
        if (!SOURCE_SESSION.equals(source) && !SOURCE_MODEL_LIST.equals(source))
            throw new IllegalArgumentException("catalog source must be session or model-list");
        if (body == null || !body.isObject()) throw new IllegalArgumentException("catalog body must be an object");
        // In the empty branch, two explicit arrays are an observation of no offered values.
        // Missing or non-array nodes do not establish that observation; existing non-empty bodies keep their behavior.
        boolean enumeratesBoth = body.path("models").isArray() && body.path("thoughtLevels").isArray();
        boolean empty = body.path("models").isEmpty() && body.path("thoughtLevels").isEmpty();
        if (empty && !enumeratesBoth) return;
        String text = JSON.writeValueAsString(body);
        if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BODY_BYTES)
            throw new IllegalArgumentException("catalog body is too large");
        jdbc.update("""
            insert into provider_model_catalog(provider_id,context_key,cli_version,source,catalog,observed_at)
            values (?,?,?,?,cast(? as jsonb),now())
            on conflict (provider_id,context_key) do update set
                cli_version=excluded.cli_version, source=excluded.source, catalog=excluded.catalog,
                observed_at=now()""",
            providerId, contextKey, cliVersion, source, text);
    }

    /** The deployment-wide observation a pre-context caller reads. */
    public void upsert(String providerId, String cliVersion, String source, JsonNode body) {
        upsert(providerId, "", cliVersion, source, body);
    }

    public Optional<Catalog> find(String providerId, String contextKey) {
        RequestLimits.text(providerId, 100);
        boundedContext(contextKey);
        var rows = jdbc.query("""
            select provider_id,cli_version,source,catalog,observed_at from provider_model_catalog
            where provider_id=? and context_key=?""", (rs, index) -> new Catalog(rs.getString("provider_id"),
                rs.getString("cli_version"), rs.getString("source"), Jsonb.parse(rs.getString("catalog")),
                Jsonb.instant(rs.getTimestamp("observed_at"))), providerId, contextKey);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public Optional<Catalog> find(String providerId) {
        return find(providerId, "");
    }

    /**
     * Whether this project's observation confirms one concrete first-turn selection.
     * A model-specific receipt wins over the project list. Missing model-level options are unknown,
     * whereas an explicitly empty array confirms that no effort may be configured.
     */
    public boolean supportsSelection(String providerId, java.util.UUID projectId, String modelId,
                                     String thoughtLevel) {
        if (modelId == null || modelId.isBlank() || projectId == null) return false;
        var exact = find(providerId, projectId + "|" + modelId);
        var observation = exact.isPresent() ? exact : find(providerId, projectId.toString());
        if (observation.isEmpty()) return false;
        JsonNode body = observation.get().body();
        for (JsonNode model : body.path("models")) {
            if (!modelId.equals(model.path("id").asString(null))) continue;
            JsonNode levels = model.path("thoughtLevels");
            if (!levels.isArray() && model.path("default").asBoolean(false)) {
                levels = body.path("thoughtLevels");
                if (levels.isEmpty()) return false;
            }
            if (!levels.isArray()) return false;
            if (levels.isEmpty()) return thoughtLevel == null;
            if (thoughtLevel == null) return false;
            for (JsonNode level : levels)
                if (thoughtLevel.equals(level.path("id").asString(null))) return true;
            return false;
        }
        return false;
    }

    /** Whether the exact or project-wide observation used by selection validation exists. */
    public boolean hasSelectionObservation(String providerId, java.util.UUID projectId, String modelId) {
        if (projectId == null) return false;
        if (modelId != null && !modelId.isBlank() && find(providerId, projectId + "|" + modelId).isPresent())
            return true;
        return find(providerId, projectId.toString()).isPresent();
    }

    /** The empty key is the deployment-wide context; it is legal and stays readable after V29. */
    private static void boundedContext(String key) {
        if (key == null || key.length() > 300 || key.indexOf('\0') >= 0)
            throw new IllegalArgumentException("catalog context key is invalid");
    }

    /**
     * True when a model or a thought level exists in any catalog observed for this project.
     *
     * <p>The default context and every model-specific context count: a model switch is observed under the
     * model it switched to, and a value the CLI offered there is a real value even though the project's
     * default receipt never named it.
     */
    public boolean offers(String providerId, java.util.UUID projectId, String field, String value) {
        RequestLimits.text(providerId, 100);
        String prefix = projectId == null ? "" : projectId.toString();
        var rows = jdbc.query("""
            select catalog from provider_model_catalog
            where provider_id=? and (?='' or context_key=? or context_key like ?||'|%')""",
            (rs, index) -> Jsonb.parse(rs.getString("catalog")), providerId, prefix, prefix, prefix);
        return rows.stream().anyMatch(body -> body.path(field).isArray()
            && java.util.stream.StreamSupport.stream(body.path(field).spliterator(), false)
                .anyMatch(entry -> value.equals(entry.path("id").asString(null))));
    }

    /** True when a model or a thought level exists in the catalog; false only for an observed provider. */
    public boolean offers(String providerId, String field, String value) {
        return offers(providerId, null, field, value);
    }
}

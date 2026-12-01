package dev.agentsmaster.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The V21 freeze markers, checked against the tables that actually exist.
 *
 * <p>{@code comment on table} fails the whole migration when the relation is unknown, so a typo here is
 * not a cosmetic problem: it aborts the deploy. That is the first thing this test rules out, and it needs
 * no database to do it -- the set of legacy tables is right there in V1..V18.
 *
 * <p>The second thing it rules out is a silent omission: a table nobody froze is read by a future reader
 * as "still in use", which is the opposite of what the refactor promises. So the frozen set must be
 * exactly "everything legacy, minus the tables that stay live".
 */
class WorkbenchSchemaFreezeTest {
    /** Kept live on purpose: single-account login, its session store, and the diagnostics snapshot (Q6). */
    private static final Set<String> LIVE_TABLES = Set.of(
        "console_administrator", "console_recovery_codes", "console_login_limits",
        "spring_session", "spring_session_attributes", "server_status_snapshot");

    @Test void everyFrozenTableIsALegacyTableThatExists() {
        Set<String> legacy = legacyTables();
        List<String> frozen = frozenTables();
        assertFalse(frozen.isEmpty(), "V21 must mark the legacy tables");
        for (String table : frozen)
            assertTrue(legacy.contains(table), "V21 freezes " + table + ", which no V1..V18 migration creates");
    }

    @Test void theFrozenSetIsEveryLegacyTableThatIsNotKeptLive() {
        Set<String> expected = new LinkedHashSet<>(legacyTables());
        expected.removeAll(LIVE_TABLES);
        assertEquals(Set.copyOf(frozenTables()), Set.copyOf(expected),
            "every legacy table must be either frozen or explicitly kept live");
    }

    @Test void nothingIsFrozenTwice() {
        List<String> frozen = frozenTables();
        assertEquals(Set.copyOf(frozen).size(), frozen.size(), "a duplicate comment would hide a missing table");
    }

    private static List<String> frozenTables() {
        List<String> tables = new ArrayList<>();
        Matcher matcher = Pattern.compile("comment on table ([A-Za-z_0-9]+) is 'FROZEN: read-only archive'")
            .matcher(migration("V21__archive.sql"));
        while (matcher.find()) tables.add(matcher.group(1).toLowerCase(java.util.Locale.ROOT));
        return tables;
    }

    private static Set<String> legacyTables() {
        Set<String> tables = new LinkedHashSet<>();
        for (int version : new int[] {1, 2, 3, 4, 5, 6, 7, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18}) {
            Matcher matcher = Pattern.compile("create table (?:if not exists )?([A-Za-z_0-9]+)", Pattern.CASE_INSENSITIVE)
                .matcher(migration("V" + version + "__" + nameOf(version) + ".sql"));
            while (matcher.find()) tables.add(matcher.group(1).toLowerCase(java.util.Locale.ROOT));
        }
        return tables;
    }

    /** The exact file names, so a renamed migration is a test failure instead of a silently empty scan. */
    private static String nameOf(int version) {
        return switch (version) {
            case 1 -> "core";
            case 2 -> "events";
            case 3 -> "runtime_leases";
            case 4 -> "pending_requests";
            case 5 -> "console_authentication";
            case 6 -> "runtime_prompt_catalog";
            case 7 -> "recovery_and_retention";
            case 9 -> "completed_message_search";
            case 10 -> "workspace_delivery";
            case 11 -> "server_status_snapshot";
            case 12 -> "production_agent_controls";
            case 13 -> "project_provision_operations";
            case 14 -> "agent_probe_runtime_leases";
            case 15 -> "template_execution_and_turn_identity";
            case 16 -> "session_presentation";
            case 17 -> "capability_discovery";
            case 18 -> "project_creation_workflow";
            default -> throw new IllegalArgumentException("unmapped migration " + version);
        };
    }

    private static String migration(String name) {
        String path = "db/migration/" + name;
        try (InputStream stream = WorkbenchSchemaFreezeTest.class.getClassLoader().getResourceAsStream(path)) {
            if (stream == null) throw new IllegalStateException("missing classpath resource " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("unreadable " + path, failure);
        }
    }
}

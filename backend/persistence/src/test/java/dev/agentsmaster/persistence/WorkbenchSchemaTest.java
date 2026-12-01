package dev.agentsmaster.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.domain.RunEndReason;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The V19/V20/V21 DDL against the Java vocabulary it has to agree with.
 *
 * <p>These are the checks a live database would otherwise be the only witness to, and a live database is
 * exactly what a unit test cannot have. Three drifts matter and each gets an assertion:
 *
 * <ul>
 *   <li>the {@code end_reason} CHECK grows a value the enum does not know (a settle would fail at runtime),
 *   <li>the enum grows a value the CHECK does not allow (a valid settle is refused by the database),
 *   <li>the event payload bound drifts from {@code AgentSignal.MAX_PAYLOAD_BYTES} (a signal the contract
 *       accepts is rejected on insert).
 * </ul>
 */
class WorkbenchSchemaTest {
    private static final List<String> NEW_TABLES = List.of(
        "project", "conversation", "task_run", "decision", "attachment", "import_operation", "event", "message");

    @Test void theEndReasonCheckListsExactlyThePersistedVocabularyInEnumOrder() {
        String ddl = migration("V19__workbench_core.sql");
        Matcher matcher = Pattern.compile("task_run_end_reason_vocabulary check \\(end_reason is null or end_reason in \\(([^)]*)\\)")
            .matcher(ddl);
        assertTrue(matcher.find(), "V19 must constrain end_reason with a named check");
        List<String> listed = Arrays.stream(matcher.group(1).split(","))
            .map(value -> value.trim().replace("'", ""))
            .toList();
        // Order matters as much as membership: the literal list is meant to be readable next to the enum.
        assertEquals(Arrays.stream(RunEndReason.values()).map(Enum::name).toList(), listed);
        assertEquals(9, listed.size(), "the vocabulary is closed at nine values (SOP D6)");
    }

    @Test void everyNewTableIsDeclaredExactlyOnceAndIsNotFrozen() {
        Set<String> declared = new LinkedHashSet<>();
        for (String file : List.of("V19__workbench_core.sql", "V20__workbench_events.sql")) {
            Matcher matcher = Pattern.compile("create table ([a-z_]+) \\(").matcher(migration(file));
            while (matcher.find()) declared.add(matcher.group(1));
        }
        assertEquals(Set.copyOf(NEW_TABLES), declared, "V19+V20 must declare exactly the eight new tables");

        String freeze = migration("V21__archive.sql");
        for (String table : NEW_TABLES)
            assertFalse(freeze.contains("comment on table " + table + " is"),
                table + " is a new table; freezing it would say the new core does not write it");
    }

    @Test void theEventPayloadCeilingIsTheSameNumberAsTheSignalContract() {
        String ddl = migration("V20__workbench_events.sql");
        Matcher matcher = Pattern.compile("octet_length\\(payload::text\\) <= (\\d+)").matcher(ddl);
        assertTrue(matcher.find(), "V20 must bound the event payload");
        assertEquals(AgentSignal.MAX_PAYLOAD_BYTES, Integer.parseInt(matcher.group(1)),
            "a signal the contract accepts must be persistable");
    }

    @Test void theReplayAndOrderingUniquenessTheDesignNamesAreAllPresent() {
        String core = migration("V19__workbench_core.sql");
        assertTrue(core.contains("constraint task_run_project_admission unique (project_id, admission_seq)"),
            "per-project FIFO order must be unique");
        assertTrue(core.contains("constraint task_run_idempotency unique (idempotency_key)"),
            "one idempotency key must not produce two runs");
        assertTrue(core.contains("constraint task_run_unit_name unique (unit_name)"),
            "a unit name must never be reused");
        assertTrue(core.contains("constraint decision_run_native_ref unique (run_id, native_ref_hash)"),
            "the same native question must not be answerable twice");
        assertTrue(core.contains("constraint task_run_terminal_end_reason check"),
            "terminal/end_reason biconditional must be enforced by the database");
        assertTrue(migration("V20__workbench_events.sql").contains("constraint event_run_revision unique (run_id, revision)"),
            "one revision per run must be unique");
    }

    private static String migration(String name) {
        String path = "db/migration/" + name;
        try (InputStream stream = WorkbenchSchemaTest.class.getClassLoader().getResourceAsStream(path)) {
            if (stream == null) throw new IllegalStateException("missing classpath resource " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("unreadable " + path, failure);
        }
    }
}

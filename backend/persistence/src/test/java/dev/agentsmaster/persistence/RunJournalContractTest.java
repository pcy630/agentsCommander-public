package dev.agentsmaster.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.UUID;
import dev.agentsmaster.adapter_api.ErrorCode;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The parts of {@link RunJournal} that must hold before a database is involved: an event draft is a
 * complete statement (identity, type, time, payload) and a reservation says whether it wrote anything.
 *
 * <p>Every rejection here is a caller bug that would otherwise become a silent gap in a run's event log.
 */
class RunJournalContractTest {

    @Test
    void unsupportedSelectionIsDiagnosedOnlyWhenCatalogMissingAndGateKnownBlocked() {
        assertEquals(ErrorCode.EXECUTION_ADMISSION_BLOCKED,
            RunJournal.diagnoseUnsupportedSelection(false, "model", () -> true));
        assertEquals(ErrorCode.INVALID_REQUEST,
            RunJournal.diagnoseUnsupportedSelection(true, "model", () -> true));
        assertEquals(ErrorCode.INVALID_REQUEST,
            RunJournal.diagnoseUnsupportedSelection(false, "model", () -> false));
        assertEquals(ErrorCode.INVALID_REQUEST,
            RunJournal.diagnoseUnsupportedSelection(false, "model", () -> { throw new IllegalStateException(); }));
    }

    @Test
    void missingConcreteModelIsAlwaysInvalidEvenWhenGateIsBlocked() {
        assertEquals(ErrorCode.INVALID_REQUEST, RunJournal.diagnoseUnsupportedSelection(false, null, () -> true));
        assertEquals(ErrorCode.INVALID_REQUEST, RunJournal.diagnoseUnsupportedSelection(false, " ", () -> true));
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant WHEN = Instant.parse("2026-10-21T02:00:00Z");

    @Test
    void anEventDraftNeedsIdentityTypeTimeAndPayload() {
        var payload = JSON.createObjectNode();
        assertThrows(NullPointerException.class, () -> new RunJournal.EventDraft(null, "text.delta", WHEN, payload));
        assertThrows(IllegalArgumentException.class,
            () -> new RunJournal.EventDraft(UUID.randomUUID(), " ", WHEN, payload));
        assertThrows(NullPointerException.class,
            () -> new RunJournal.EventDraft(UUID.randomUUID(), "text.delta", null, payload));
        assertThrows(NullPointerException.class,
            () -> new RunJournal.EventDraft(UUID.randomUUID(), "text.delta", WHEN, null));
    }

    @Test
    void aCompleteDraftKeepsItsIdentity() {
        var id = UUID.randomUUID();
        var draft = new RunJournal.EventDraft(id, "text.delta", WHEN, JSON.createObjectNode().put("text", "hi"));
        assertEquals(id, draft.eventId());
        assertEquals("text.delta", draft.type());
        assertEquals(WHEN, draft.occurredAt());
        assertEquals("hi", draft.payload().path("text").asString(""));
    }

    @Test
    void aReservationSaysWhetherItWrote() {
        var written = new RunJournal.Reservation(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 7, false);
        var replayed = new RunJournal.Reservation(written.runId(), written.projectId(), written.conversationId(),
            written.admissionSeq(), true);

        assertFalse(written.replay());
        assertTrue(replayed.replay());
        assertEquals(written.runId(), replayed.runId());
    }
}

package dev.agentsmaster.runner.run;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Reading a run's frozen selection is a pure mapping with exactly one required field.
 *
 * <p>What this test can prove: the frozen JSON names are the record components, an absent choice stays
 * absent instead of being replaced by a default, a document that names no provider is rejected before any
 * dispatch could turn it into a launch, and a document that states an explicit choice without describing it
 * natively is refused rather than executed as the CLI's default. It also proves the native session is not
 * part of the frozen selection: an old document that still carries one cannot smuggle it into a dispatch.
 * It cannot prove that a submit always freezes a good document — that belongs to the submit boundary and
 * the schema.
 */
class RunSelectionTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test void allFourFrozenChoicesAreReadUnderTheirOwnNames() {
        var selection = usable("""
            {"providerId":"fixture","model":"m-1","approvalPolicy":"on-request","sandbox":"workspace-write"}""");

        assertEquals("fixture", selection.providerId());
        assertEquals("m-1", selection.model());
        assertEquals("on-request", selection.approvalPolicy());
        assertEquals("workspace-write", selection.sandbox());
    }

    @Test void aLegacyNativeSessionInTheFrozenDocumentIsIgnored() {
        var selection = usable("""
            {"providerId":"fixture","model":"m-1","nativeSessionId":"stale-session"}""");

        assertEquals("fixture", selection.providerId());
        assertEquals("m-1", selection.model(),
            "an old frozen pointer must not become a second source of the resume decision");
    }

    @Test void choicesTheDocumentDoesNotCarryStayNullSoTheCliKeepsItsOwnConfiguration() {
        var selection = usable("{\"providerId\":\"fixture\"}");

        assertNull(selection.model(), "no model was frozen, so no model may be invented here");
        assertNull(selection.approvalPolicy());
        assertNull(selection.sandbox());
    }

    @Test void anExplicitJsonNullIsStillAbsentRatherThanAnEmptyString() {
        var selection = usable(
            "{\"providerId\":\"fixture\",\"model\":null,\"approvalMode\":null,\"approvalPolicy\":null,"
                + "\"sandbox\":null,\"nativeSessionId\":null}");

        assertNull(selection.model());
        assertNull(selection.approvalPolicy());
        assertNull(selection.sandbox());
    }

    @Test void unknownFieldsInTheSnapshotAreIgnored() {
        var selection = usable(
            "{\"providerId\":\"fixture\",\"model\":\"m-1\",\"somethingElse\":{\"nested\":true}}");

        assertEquals("fixture", selection.providerId());
        assertEquals("m-1", selection.model());
    }

    @Test void templateExtraIsCopiedVerbatimWithoutReadingAVendorKey() {
        var selection = usable("""
            {"providerId":"fixture","model":"m-1","approvalMode":"read-only",
             "approvalPolicy":"default","sandbox":null,"extra":{"readOnly":"true"}}""");

        assertEquals(Map.of("readOnly", "true"), selection.extra(),
            "the runner forwards the map; which keys exist is the adapter's business");
    }

    @Test void nonStringOrBlankExtraEntriesAreDroppedInsteadOfCoerced() {
        var selection = usable(
            "{\"providerId\":\"fixture\",\"extra\":{\"flag\":true,\"blank\":\" \",\"note\":\"kept\"}}");

        assertEquals(Map.of("note", "kept"), selection.extra(),
            "a flag the admission layer did not freeze as text is not silently stringified");
    }

    @Test void anAbsentExtraIsAnEmptyMap() {
        var selection = usable("{\"providerId\":\"fixture\"}");

        assertTrue(selection.extra().isEmpty());
    }

    /**
     * The S01-U shape: admission before the native freeze stored the wire token and nothing native.
     *
     * <p>Reading that as "no choice" is exactly the silent downgrade the audit found: a queued
     * {@code read-only} run reached the adapter as a default execution. Each old token is therefore
     * refused with the one reason that tells the user what to do about it.
     */
    @Test void everyLegacyExplicitChoiceWithoutTheNativePairIsNotExecutable() {
        for (String mode : List.of("read-only", "on-request", "full-access")) {
            var refused = assertInstanceOf(RunSelection.Reading.NotExecutable.class,
                RunSelection.from(JSON.readTree(
                    "{\"providerId\":\"codex\",\"model\":\"m-1\",\"approvalMode\":\"" + mode + "\"}")),
                "the pre-upgrade " + mode + " selection must not be executed as the CLI default");
            assertEquals(RunSelection.LEGACY_SELECTION_INCOMPLETE, refused.reason());
            assertFalse(refused.reason().isBlank(), "the terminal row has to explain itself to the user");
        }
    }

    @Test void aPartialNativePairIsAsIncompleteAsAnAbsentOne() {
        var refused = assertInstanceOf(RunSelection.Reading.NotExecutable.class,
            RunSelection.from(JSON.readTree(
                "{\"providerId\":\"codex\",\"approvalMode\":\"read-only\",\"approvalPolicy\":\"never\"}")),
            "half a frozen pair does not describe what the token means natively");

        assertEquals(RunSelection.LEGACY_SELECTION_INCOMPLETE, refused.reason());
    }

    @Test void anExplicitChoiceBesideTheFrozenNativePairStaysExecutable() {
        var selection = usable(
            "{\"providerId\":\"codex\",\"approvalMode\":\"read-only\",\"approvalPolicy\":\"never\","
                + "\"sandbox\":\"read-only\"}");

        assertEquals("never", selection.approvalPolicy());
        assertEquals("read-only", selection.sandbox());
    }

    /**
     * The native-default shape has nothing explicit to lose: the same absence the old and the new document
     * produce for "the CLI decides" must keep working, or every untouched queued run would be refused.
     */
    @Test void aNativeDefaultDocumentStaysExecutableWhicheverShapeItHas() {
        for (String frozen : List.of(
            "{\"providerId\":\"fixture\"}",
            "{\"providerId\":\"fixture\",\"model\":null,\"approvalMode\":null,"
                + "\"approvalPolicy\":null,\"sandbox\":null}",
            "{\"providerId\":\"fixture\",\"nativeSessionId\":\"stale\"}")) {
            var selection = usable(frozen);
            assertNull(selection.approvalPolicy(), "the CLI's own configuration is the absence of a choice");
            assertNull(selection.sandbox());
        }
    }

    @Test void aDocumentWithoutAProviderIsRejected() {
        var missing = assertThrows(IllegalArgumentException.class,
            () -> RunSelection.from(JSON.readTree("{\"model\":\"m-1\"}")));
        assertTrue(missing.getMessage().contains("providerId"), missing.getMessage());
    }

    @Test void aBlankProviderIsRejectedJustLikeAMissingOne() {
        var blank = assertThrows(IllegalArgumentException.class,
            () -> RunSelection.from(JSON.readTree("{\"providerId\":\"   \"}")));
        assertTrue(blank.getMessage().contains("providerId"), blank.getMessage());
    }

    @Test void aRunWithoutAFrozenSelectionAtAllIsRejected() {
        var absent = assertThrows(IllegalArgumentException.class, () -> RunSelection.from(null));
        assertTrue(absent.getMessage().contains("frozenSelection"), absent.getMessage());
    }

    /** The executable branch, or a failure naming what was read instead. */
    private static RunSelection usable(String frozen) {
        return usable(JSON.readTree(frozen));
    }

    private static RunSelection usable(JsonNode frozen) {
        return switch (RunSelection.from(frozen)) {
            case RunSelection.Reading.Executable executable -> executable.selection();
            case RunSelection.Reading.NotExecutable refused ->
                fail("expected an executable selection but was refused: " + refused.reason());
        };
    }
}

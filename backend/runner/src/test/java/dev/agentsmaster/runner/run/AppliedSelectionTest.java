package dev.agentsmaster.runner.run;

import dev.agentsmaster.adapter_api.driver.DriverSession;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Comparing the frozen request with the native receipt (design §4.2).
 *
 * <p>Only an observed value may contradict a request. The cases below are the ones a blanket
 * {@code verified == false} check would get wrong: a receipt that reports nothing, a request that left the
 * choice to the CLI, and a sandbox token that differs only in its spelling.
 */
class AppliedSelectionTest {
    private static final RunSelection CODEX =
        new RunSelection("codex", "m-1", "on-request", "workspace-write", Map.of());

    @Test void anObservedModelThatDiffersIsAMismatch() {
        assertEquals(List.of("model"),
            AppliedSelection.mismatchedFields(CODEX, new DriverSession.Applied("m-2", null, null, false)));
    }

    @Test void anObservedPolicyThatDiffersIsAMismatch() {
        assertEquals(List.of("approvalPolicy"),
            AppliedSelection.mismatchedFields(CODEX, new DriverSession.Applied(null, "never", null, false)));
    }

    @Test void anObservedSandboxThatDiffersIsAMismatch() {
        assertEquals(List.of("sandbox"),
            AppliedSelection.mismatchedFields(CODEX,
                new DriverSession.Applied(null, null, "danger-full-access", false)));
    }

    @Test void everyContradictionIsReportedInAStableOrder() {
        assertEquals(List.of("model", "approvalPolicy", "sandbox"),
            AppliedSelection.mismatchedFields(CODEX,
                new DriverSession.Applied("m-2", "never", "danger-full-access", true)));
    }

    @Test void aReceiptThatReportsNothingCannotContradictAnything() {
        assertEquals(List.of(),
            AppliedSelection.mismatchedFields(CODEX, DriverSession.Applied.UNOBSERVED));
    }

    @Test void aRequestLeftToTheNativeDefaultImposesNoConstraint() {
        var nativeDefault = new RunSelection("codex", null, null, null, Map.of());

        assertEquals(List.of(),
            AppliedSelection.mismatchedFields(nativeDefault,
                new DriverSession.Applied("whatever-the-cli-chose", null, null, true)));
    }

    @Test void aSandboxAliasWithTheSameMeaningStillAgrees() {
        var readOnly = new RunSelection("codex", "m-1", "read-only", "read-only", Map.of());

        assertEquals(List.of(),
            AppliedSelection.mismatchedFields(readOnly,
                new DriverSession.Applied("m-1", "read-only", "readonly", true)),
            "the shared normalisation is what makes the two spellings comparable");
    }

    @Test void anObservedEffortThatContradictsTheChoiceIsAMismatch() {
        var chosen = new RunSelection("codebuddy", null, null, null, "high", Map.of());

        assertEquals(List.of("thoughtLevel"),
            AppliedSelection.mismatchedFields(chosen, new DriverSession.Applied(null, null, null, true, "enabled")),
            "the receipt reported another effort, so the run must not claim the one that was asked for");
        assertEquals(List.of(),
            AppliedSelection.mismatchedFields(chosen, new DriverSession.Applied(null, null, null, true, "high")));
        assertEquals(List.of(),
            AppliedSelection.mismatchedFields(chosen, new DriverSession.Applied(null, null, null, true)),
            "an absent effort is not reported, which is not a contradiction");
    }

    @Test void aVerifiedFlagAloneNeitherAcceptsNorRejects() {
        assertEquals(List.of(),
            AppliedSelection.mismatchedFields(CODEX, new DriverSession.Applied("m-1", null, null, false)));
        assertEquals(List.of("model"),
            AppliedSelection.mismatchedFields(CODEX, new DriverSession.Applied("m-2", null, null, true)));
    }
}

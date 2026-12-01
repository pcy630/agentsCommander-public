package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_codebuddy.AcpProvider;
import dev.agentsmaster.adapter_codex.CodexProvider;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.runner.run.RunSelection;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import static org.junit.jupiter.api.Assertions.*;

/**
 * What a submit freezes about how a run will start (design §4.1, §6.1).
 *
 * <p>Two facts are worth a test rather than a comment: the document carries only choices the user made, so
 * a native session pointer can never be frozen into it, and an unmapped provider keeps the CLI's own
 * approval configuration instead of borrowing the Codex pair.
 *
 * <p>Because the dispatcher now refuses a document that states a choice without describing it natively,
 * every document this class writes is also read back through {@code RunSelection}: a mapping change that
 * dropped the native pair would make newly admitted runs unexecutable, and that must fail here rather than
 * in the first dispatch after a deploy.
 */
class AdmissionSelectionTest {

    /** The two production providers, so admission reads the real descriptors' templates. */
    private static final ProviderRegistry PROVIDERS =
        new ProviderRegistry(List.of(new CodexProvider(), new AcpProvider()));

    @Test void frozenDocumentNeverCarriesANativeSession() {
        var frozen = AdmissionSelection.freeze(PROVIDERS, "codex", "m-1", "on-request");

        assertEquals("codex", frozen.path("providerId").asString());
        assertEquals("m-1", frozen.path("model").asString());
        assertEquals("on-request", frozen.path("approvalMode").asString());
        assertFalse(frozen.has("nativeSessionId"),
            "the resume pointer is read from the conversation at dispatch time, never frozen at admission");
    }

    @Test void nativeDefaultModelStaysAbsentInsteadOfBecomingAString() {
        var frozen = AdmissionSelection.freeze(PROVIDERS, "codex", AdmissionSelection.NATIVE_DEFAULT, null);

        assertTrue(frozen.path("model").isNull(), "the CLI's own default is the absence of a choice");
        assertTrue(frozen.path("approvalMode").isNull());
        assertTrue(frozen.path("approvalPolicy").isNull());
        assertTrue(frozen.path("sandbox").isNull());
    }

    /**
     * C1: a provider with no native approval surface refuses an explicit product mode.
     *
     * <p>The regression this pins: the document used to record {@code approvalMode=read-only} beside
     * {@code approvalPolicy=null}, so the user's choice was stored and then silently ignored by the
     * dispatcher.
     */
    @Test void aProviderWithoutNativeApprovalRefusesEveryExplicitMode() {
        var providers = new ProviderRegistry(List.of(new NoModeProvider()));
        for (String mode : List.of("on-request", "read-only", "full-access")) {
            var refusal = assertThrows(RepositoryException.class,
                () -> AdmissionSelection.freeze(providers, NoModeProvider.ID, "m-1", mode));
            assertEquals(dev.agentsmaster.adapter_api.ErrorCode.EXECUTION_MODE_NOT_DECLARED, refusal.code(),
                "an explicit mode with no template is refused, never downgraded to null");
        }
    }

    /** The same provider still freezes a legitimate run: no mode means the CLI's own configuration. */
    @Test void aProviderWithoutNativeApprovalKeepsTheNativeConfigurationWhenNoModeIsChosen() {
        var providers = new ProviderRegistry(List.of(new NoModeProvider()));
        var frozen = AdmissionSelection.freeze(providers, NoModeProvider.ID, "m-1", null);
        assertTrue(frozen.has("approvalPolicy") && frozen.has("sandbox"),
            "the absence of a native pair is written, not omitted");
        var selection = executable(frozen);

        assertEquals(NoModeProvider.ID, selection.providerId());
        assertEquals("m-1", selection.model());
        assertTrue(frozen.path("approvalMode").isNull(), "no choice means no product mode either");
        assertNull(selection.approvalPolicy(),
            "a provider without a pinned template must not receive the Codex approval pair");
        assertNull(selection.sandbox());
    }

    /**
     * A provider the registry does not know cannot be checked, so an explicit mode is refused too: with no
     * descriptor there is no declaration to honour and no template to freeze.
     */
    @Test void anUnknownProviderWithAnExplicitModeIsRefused() {
        assertThrows(RepositoryException.class,
            () -> AdmissionSelection.freeze(PROVIDERS, "custom", "m-1", "read-only"));
    }

    /** Without a registry nothing is known about any provider, which is also not permission to drop a mode. */
    @Test void aMissingRegistryNeverDropsAnExplicitMode() {
        assertThrows(RepositoryException.class,
            () -> AdmissionSelection.freeze(null, "codex", "m-1", "on-request"));
    }

    @Test void anUnknownApprovalModeIsRejectedRatherThanDefaulted() {
        assertThrows(RepositoryException.class, () -> AdmissionSelection.freeze(PROVIDERS, "codex", "m-1", "yolo"));
    }

    @Test void aMissingProviderIsRejected() {
        assertThrows(RepositoryException.class, () -> AdmissionSelection.freeze(PROVIDERS, "  ", "m-1", null));
    }

    @Test void codeBuddyOnRequestFreezesTheMeasuredNativeDefault() {
        var selection = executable(AdmissionSelection.freeze(PROVIDERS, "codebuddy", "hy4-preview", "on-request"));

        assertEquals("default", selection.approvalPolicy(),
            "on-request must reach the driver as the measured native default, not null");
        assertNull(selection.sandbox(), "CodeBuddy must never borrow the Codex sandbox token");
    }

    @Test void codeBuddyFullAccessFreezesTheNativeFullAccessMode() {
        var selection = executable(AdmissionSelection.freeze(PROVIDERS, "codebuddy", "hy4-preview", "full-access"));

        assertEquals("fullAccess", selection.approvalPolicy(),
            "full-access must reach the driver as the measured native fullAccess value");
        assertNull(selection.sandbox());
    }

    @Test void codeBuddyReadOnlyKeepsDefaultAndCarriesTheEnforcementFlag() {
        var frozen = AdmissionSelection.freeze(PROVIDERS, "codebuddy", "hy4-preview", "read-only");
        var selection = executable(frozen);

        assertEquals("default", selection.approvalPolicy(),
            "read-only must be the measured default mode, never plan");
        assertNull(selection.sandbox());
        assertEquals("true", frozen.path("extra").path("readOnly").asString(null),
            "the adapter-enforcement flag must be frozen beside the mode");
    }

    @Test void codeBuddyNativeDefaultFreezesNoModeAndNoFlag() {
        var frozen = AdmissionSelection.freeze(PROVIDERS, "codebuddy", AdmissionSelection.NATIVE_DEFAULT, null);
        var selection = executable(frozen);

        assertNull(selection.model(), "the CLI's own model stays absent");
        assertNull(selection.approvalPolicy(), "no chosen mode means no native mode may be invented");
        assertNull(selection.sandbox());
        assertTrue(frozen.path("extra").isMissingNode(), "no read-only flag is invented either");
    }

    @Test void codexStillFreezesItsOwnNativePair() {
        var selection = executable(AdmissionSelection.freeze(PROVIDERS, "codex", "m-1", "on-request"));

        assertEquals("on-request", selection.approvalPolicy());
        assertEquals("workspace-write", selection.sandbox());
    }

    /**
     * The three product modes keep exactly one native pair each on Codex, and the runner must not invent a
     * second mapping: what admission froze is what the adapter will be asked to apply.
     */
    @Test void codexKeepsOneUniqueNativePairPerProductMode() {
        assertEquals("never|read-only", pair("read-only"));
        assertEquals("on-request|workspace-write", pair("on-request"));
        assertEquals("never|danger-full-access", pair("full-access"));
    }

    @Test
    void theThinkingEffortIsFrozenVerbatimAndNullMeansTheCliDefault() {
        var chosen = executable(AdmissionSelection.freeze(PROVIDERS, "codebuddy", null, null, "high"));
        assertEquals("high", chosen.thoughtLevel(), "the provider's own token travels unchanged");
        assertNull(executable(AdmissionSelection.freeze(PROVIDERS, "codebuddy", null, null, null)).thoughtLevel());
        assertThrows(RepositoryException.class,
            () -> AdmissionSelection.freeze(PROVIDERS, "codebuddy", null, null, "x".repeat(41)),
            "an unbounded effort would be a way to smuggle a long string into the frozen document");
    }

    /**
     * M2: an empty thinking token is a real value some dialects offer ("provider default" is selectable),
     * so admission keeps it verbatim; null still means "not specified", and a whitespace-only value is not
     * a token any receipt declared.
     */
    @Test
    void anEmptyThinkingTokenIsPreservedWhileNullStaysUnspecified() {
        assertEquals("", executable(AdmissionSelection.freeze(PROVIDERS, "codebuddy", null, null, "")).thoughtLevel(),
            "the empty provider-default token must survive admission unchanged");
        assertNull(executable(AdmissionSelection.freeze(PROVIDERS, "codebuddy", null, null, null)).thoughtLevel(),
            "null is the absence of a choice, not the empty token");
        assertThrows(RepositoryException.class,
            () -> AdmissionSelection.freeze(PROVIDERS, "codebuddy", null, null, "   "),
            "a whitespace-only value is not a token any receipt declared");
    }

    /** The native pair one product mode freezes, read the way the dispatcher reads it. */
    private static String pair(String mode) {
        var selection = executable(AdmissionSelection.freeze(PROVIDERS, "codex", "m-1", mode));
        return selection.approvalPolicy() + "|" + selection.sandbox();
    }

    /** Reads the document the way the dispatcher will, and requires it to be executable. */
    private static RunSelection executable(JsonNode frozen) {
        return switch (RunSelection.from(frozen)) {
            case RunSelection.Reading.Executable executable -> executable.selection();
            case RunSelection.Reading.NotExecutable refused ->
                fail("a freshly admitted document must stay executable but was refused: " + refused.reason());
        };
    }
}

package dev.agentsmaster.runner.run;

import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * The choices a run was submitted with, read back from its frozen selection (design §8.3).
 *
 * <p>Only {@code providerId} is required. The other fields are nullable on purpose and stay absent when the
 * frozen document does not carry them: null or an empty map means "use the CLI's own native configuration",
 * and filling a default here would silently create the second mapping the design forbids. A run whose user
 * did not choose a model must start with whatever the installed CLI considers its default, not with a value
 * this layer invented.
 *
 * <p>{@code thoughtLevel} is the provider's own effort token frozen at admission — not a product
 * low/medium/high. The dispatcher copies it into the session request and never interprets it.
 *
 * <p>{@code extra} carries template-specific session values the admission layer froze (for CodeBuddy, the
 * adapter-enforced read-only flag). This layer copies it verbatim into the launch and session requests and
 * never reads a vendor key: which keys exist is the mapping's and the adapter's business, not the runner's.
 *
 * <p>The native session pointer is deliberately <b>not</b> part of this record: it is not a user choice and
 * cannot be frozen at admission. A second turn queued before the first one returned must resume whatever the
 * first one saved, so the dispatcher reads the conversation's reference when it actually gets the slot
 * (design §4.1). A leftover {@code nativeSessionId} in an old frozen document is ignored, never preferred.
 *
 * <p>The JSON field names are exactly the record components, so a frozen document can be read without a
 * translation table; an unknown field is ignored rather than rejected, because the frozen document is a
 * snapshot of a larger submit request.
 */
public record RunSelection(String providerId, String model, String approvalPolicy, String sandbox,
                           String thoughtLevel, Map<String, String> extra) {

    /** The pre-effort form: a run that leaves the thinking level to the CLI. */
    public RunSelection(String providerId, String model, String approvalPolicy, String sandbox,
                        Map<String, String> extra) {
        this(providerId, model, approvalPolicy, sandbox, null, extra);
    }

    /**
     * The reason a pre-upgrade selection carries into the run's terminal row.
     *
     * <p>It is a stable token rather than a sentence because it is written to {@code native_outcome}, the
     * field the failure panel shows for an ended run: the console has no second text channel for a
     * refusal that never reached a native side. It names both facts a person needs — the selection is the
     * old shape, and sending the message again is what produces an executable one.
     */
    public static final String LEGACY_SELECTION_INCOMPLETE = "legacy_selection_requires_resubmit";

    /**
     * What a frozen document turned out to be: the choices, or the reason they cannot be executed.
     *
     * <p>Two branches rather than an exception, because "this document predates the native freeze" is a
     * data fact about one queued row, not a programming error at the submit boundary. The dispatcher has
     * to settle that row with an explanation, which is a normal outcome of reading it.
     */
    public sealed interface Reading {
        /** The document is complete enough to launch exactly what the user asked for. */
        record Executable(RunSelection selection) implements Reading {}

        /** The document states a choice it does not describe natively; launching it would downgrade it. */
        record NotExecutable(String reason) implements Reading {}
    }

    public RunSelection {
        if (providerId == null || providerId.isBlank())
            throw new IllegalArgumentException("A frozen selection must name its provider: providerId is missing");
        extra = extra == null ? Map.of() : Map.copyOf(extra);
    }

    /**
     * Reads the frozen choices from a selection document.
     *
     * <p>A document that states an explicit {@code approvalMode} but does not describe it natively is
     * refused instead of read as "no choice". Admission before the native freeze wrote exactly that shape,
     * and treating it as absent is what turned a queued {@code read-only} run into a default execution:
     * the user's only explicit instruction silently disappeared. A run that cannot be executed as asked is
     * settled with {@link #LEGACY_SELECTION_INCOMPLETE} and never launched, so the user resends the
     * message and gets a freshly frozen selection (design D-8).
     *
     * @throws IllegalArgumentException when the document is absent or does not name a provider; both are
     *     programming errors at the submit boundary, not a run that may be dispatched with a guess
     */
    public static Reading from(JsonNode frozenSelection) {
        if (frozenSelection == null || frozenSelection.isNull())
            throw new IllegalArgumentException("A run must carry a frozen selection: frozenSelection is missing");
        String providerId = frozenSelection.path("providerId").asString(null);
        if (providerId == null || providerId.isBlank())
            throw new IllegalArgumentException("A frozen selection must name its provider: providerId is missing");
        if (legacyExplicitChoice(frozenSelection))
            return new Reading.NotExecutable(LEGACY_SELECTION_INCOMPLETE);
        return new Reading.Executable(new RunSelection(providerId,
            frozenSelection.path("model").asString(null),
            frozenSelection.path("approvalPolicy").asString(null),
            frozenSelection.path("sandbox").asString(null),
            frozenSelection.path("thoughtLevel").asString(null),
            extra(frozenSelection.path("extra"))));
    }

    /**
     * True when the document names an explicit product mode but freezes none of the native pair.
     *
     * <p>Presence, not value, is the marker. Admission always writes both native keys — as a value or as an
     * explicit null — for every provider it admits, including one whose dialect it cannot map. A document
     * that carries neither key therefore was not written by this admission, and one that carries only half
     * of the pair is as incomplete as one that carries none. Reading the value instead would make a
     * legitimately null pair (the CLI's own configuration, which unmapped providers freeze) look like the
     * legacy shape and refuse runs that are perfectly executable.
     */
    private static boolean legacyExplicitChoice(JsonNode frozenSelection) {
        JsonNode mode = frozenSelection.path("approvalMode");
        boolean explicitMode = mode.isString() && !mode.asString().isBlank();
        return explicitMode && !(frozenSelection.has("approvalPolicy") && frozenSelection.has("sandbox"));
    }

    /** String-valued template flags only; a non-string or blank entry is dropped, never coerced. */
    private static Map<String, String> extra(JsonNode frozenExtra) {
        if (!frozenExtra.isObject()) return Map.of();
        var values = new LinkedHashMap<String, String>();
        for (var property : frozenExtra.properties()) {
            JsonNode value = property.getValue();
            if (value.isString() && !value.asString().isBlank())
                values.put(property.getKey(), value.asString());
        }
        return Map.copyOf(values);
    }
}

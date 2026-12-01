/**
 * The four execution facts a submit carries, reduced to exactly what may travel.
 *
 * <p>It lives in the API layer because it is wire-shaping, not presentation: the same function decides what
 * `POST /messages` sends and what a retry re-sends, so a frozen body cannot mean one thing on screen and
 * another on the wire.
 *
 * <p>Emptiness is not one rule. A thinking-effort id may legitimately be the **empty string** — a provider
 * can name its default effort with an empty token — so `''` is a value and travels as itself. `null` /
 * `undefined` mean "not specified" and are the *absence* of the key, which is a different fact. A model id
 * is never empty, and an approval mode is never empty either: for those two, `''` is "nothing chosen".
 *
 * <p>`selectionRevision` follows the same distinction with numbers: `0` is a value, `null` is absent.
 */

/**
 * @param execution the frozen execution of one message
 * @returns the exact object that belongs under `body.execution`
 */
export function executionRequestFields(execution) {
    const source = execution && typeof execution === 'object' ? execution : {};
    const fields = {};
    // Never empty: a blank model id or approval mode is "no choice", not a token to send.
    if (typeof source.requestedModelId === 'string' && source.requestedModelId.length > 0) {
        fields.requestedModelId = source.requestedModelId;
    }
    if (typeof source.approvalMode === 'string' && source.approvalMode.length > 0) {
        fields.approvalMode = source.approvalMode;
    }
    // Empty is a real token here, so only the absence of a string is dropped.
    if (typeof source.thoughtLevel === 'string') fields.thoughtLevel = source.thoughtLevel;
    if (typeof source.selectionRevision === 'number') fields.selectionRevision = source.selectionRevision;
    return fields;
}

/**
 * The optional segment list of one stored message, as display segments.
 *
 * <p>This is the only place the future `MessageView.segments` shape is read. Everything else works with
 * these segments, so a contract field name change stays local. A message without the field is one segment
 * holding its body — the pre-segment contract and the fallback the plan requires for old records.
 * Segments whose join does not equal the body are discarded in favour of the body: a display improvement
 * must never be the reason a character disappears.
 *
 * <p>`messageId` here is the native message identity carried by a segment, never the stored row's
 * `MessageView.messageId` (a database UUID). The two are not comparable.
 *
 * @param {{body?: unknown, segments?: unknown}} message
 * @returns {{key: string, messageId: string | null, phase: string | null, text: string}[]}
 */
export function messageSegments(message) {
    const body = typeof message?.body === 'string' ? message.body : '';
    const raw = Array.isArray(message?.segments) ? message.segments : null;
    if (!raw || raw.length === 0) return body ? [{key: 'body', messageId: null, phase: null, text: body,
        firstRevision: null, lastRevision: null}] : [];
    const segments = raw
        .filter(segment => segment && typeof segment === 'object' && typeof segment.text === 'string')
        .map((segment, index) => ({
            key: typeof segment.segmentId === 'string' && segment.segmentId.length > 0
                ? segment.segmentId : `segment-${index}`,
            messageId: typeof segment.messageId === 'string' && segment.messageId.length > 0
                ? segment.messageId : null,
            phase: typeof segment.phase === 'string' && segment.phase.length > 0 ? segment.phase : null,
            text: segment.text,
            firstRevision: typeof segment.firstRevision === 'number' ? segment.firstRevision : null,
            lastRevision: typeof segment.lastRevision === 'number' ? segment.lastRevision : null,
        }));
    if (segments.length === 0 || segments.map(segment => segment.text).join('') !== body) {
        return body ? [{key: 'body', messageId: null, phase: null, text: body,
            firstRevision: null, lastRevision: null}] : [];
    }
    return segments;
}

/**
 * Whether this message's `segments` can be used as the saved segmentation.
 *
 * <p>The contract is exact: non-empty, every text present, and the concatenation equal to the body byte
 * for byte. Anything else is a legacy/inconsistent row and the caller must fall back to the whole body
 * (including the saved row's `runRevision` as its coverage).
 */
export function usableSegments(message) {
    const raw = message?.segments;
    if (!Array.isArray(raw) || raw.length === 0) return false;
    if (raw.some(segment => !segment || typeof segment !== 'object' || typeof segment.text !== 'string')) {
        return false;
    }
    const body = typeof message.body === 'string' ? message.body : '';
    return raw.map(segment => segment.text).join('') === body;
}

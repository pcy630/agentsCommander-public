/**
 * Which answer may still write the page.
 *
 * <p>Every response this console reads is a snapshot of a selection the user can change while the
 * request is in flight: a conversation switch, a project switch, a created conversation, a page of
 * history. The page therefore never trusts "the request finished" as "the answer is current". A request
 * carries the generation it was issued in and a monotonic sequence, and only an answer that still reads
 * the current conversation in the current generation, newer than every answer already committed, is
 * written. Everything else is dropped whole — not merged, not shown as an error, not used to navigate.
 *
 * <p>The modules here are the same ones `App.tsx` and `HistoryArchive.tsx` call; the components only
 * supply the request and the setters.
 */

/**
 * The guard for the conversation snapshot (initial read, explicit refresh, slow poll).
 *
 * <p>Conversation id and generation answer "is this still the page the user is on"; the sequence answers
 * "is this the newest answer this page has actually shown". Both are needed: A→B→A produces responses
 * whose conversation id matches again, and within one conversation a poll that started before a refresh
 * can finish after it.
 */
export function createSnapshotGuard() {
    let conversationId = '';
    let generation = 0;
    let issued = 0;
    let committed = 0;
    const accepts = ticket => Boolean(ticket)
        && ticket.conversationId === conversationId
        && ticket.generation === generation
        && ticket.seq > committed;
    return {
        /** The page now shows `id`: everything in flight belongs to an older generation. */
        enter(id) {
            conversationId = id ?? '';
            generation += 1;
            issued = 0;
            committed = 0;
            return generation;
        },
        generation() {
            return generation;
        },
        /** 已发出的快照请求数：用来判断一次快照是否“开始于”某个事件之后。 */
        seq() {
            return issued;
        },
        conversationId() {
            return conversationId;
        },
        /** A ticket for one request; it names the conversation the request must be made against. */
        begin() {
            issued += 1;
            return {conversationId, generation, seq: issued};
        },
        accepts,
        /** Marks the answer as the newest shown one. False means the caller must not set state from it. */
        commit(ticket) {
            if (!accepts(ticket)) return false;
            committed = ticket.seq;
            return true;
        },
    };
}

/** The project a create request was issued for; its answer may only extend that project's list. */
export function createClaim(projectId) {
    return {projectId: projectId ?? ''};
}

/**
 * Whether a create answer still belongs to the project on screen.
 *
 * <p>A conversation created for project A must never be inserted into project B's list, and must never
 * become the selected conversation of B: the title in the header would name a conversation the list
 * does not contain. Such an answer is dropped completely — the list on screen was re-read for B and is
 * the authority there.
 */
export function createSettles(claim, projectId) {
    return Boolean(claim?.projectId) && claim.projectId === (projectId ?? '');
}

/**
 * The one navigation a create produces: the new conversation is first in its own project's list *and*
 * selected, in a single result so the page cannot render "selected but not listed" in between.
 *
 * @returns {{conversations: Array<object>, conversationId: string} | null} null when the answer is stale.
 */
export function settleCreate({claim, projectId, conversations, created}) {
    if (!created?.conversationId || !createSettles(claim, projectId)) return null;
    const list = Array.isArray(conversations) ? conversations : [];
    return {
        conversations: [created, ...list.filter(item => item?.conversationId !== created.conversationId)],
        conversationId: created.conversationId,
    };
}

/** A page is only usable when the server's own order (newest first) holds inside it. */
function descending(messages) {
    for (let index = 1; index < messages.length; index += 1) {
        if (!(messages[index].ordinal < messages[index - 1].ordinal)) return false;
    }
    return true;
}

/**
 * Adds one older page to the archive that is already on screen.
 *
 * <p>The server answers newest-first and `before` walks towards older ordinals, so the merged list stays
 * newest-first only when the older page is appended; prepending it would interleave 120…71 with 70…21.
 * Rows are deduplicated by `messageId` before merging, because a page can repeat the boundary row, and a
 * page that is not strictly older than the archive (or is internally out of order) is refused as a whole
 * rather than spliced into the middle of what is already correct.
 *
 * <p>The current array is returned unchanged when nothing can be added, so a duplicate answer does not
 * re-render the archive.
 */
export function mergeHistoryPage(current, page) {
    const existing = Array.isArray(current) ? current : [];
    const incoming = Array.isArray(page) ? page : [];
    if (!descending(incoming)) return existing;
    const seen = new Set(existing.map(message => message.messageId));
    const fresh = [];
    for (const message of incoming) {
        if (!message?.messageId || seen.has(message.messageId)) continue;
        seen.add(message.messageId);
        fresh.push(message);
    }
    if (fresh.length === 0) return existing;
    const oldest = existing.length > 0 ? existing[existing.length - 1].ordinal : null;
    if (oldest !== null && fresh[0].ordinal >= oldest) return existing;
    return [...existing, ...fresh];
}

/**
 * The guard for the history archive: one conversation's record, read backwards page by page.
 *
 * <p>A page request names the generation it was issued in; a page that arrives after the archive was
 * switched to another conversation is dropped instead of being appended to a stranger's record.
 */
export function createHistoryPager() {
    let conversationId = '';
    let generation = 0;
    const accepts = ticket => Boolean(ticket)
        && ticket.conversationId === conversationId
        && ticket.generation === generation;
    return {
        /** The archive now shows `id`; pages issued for the previous conversation are void. */
        enter(id) {
            conversationId = id ?? '';
            generation += 1;
            return generation;
        },
        generation() {
            return generation;
        },
        conversationId() {
            return conversationId;
        },
        begin() {
            return {conversationId, generation};
        },
        accepts,
        /**
         * Merges one page answer into `current`, or returns null when the page may not be written at all.
         */
        commit(ticket, current, page) {
            if (!accepts(ticket)) return null;
            return {
                messages: mergeHistoryPage(current, page?.messages),
                nextBefore: Number.isInteger(page?.nextBefore) ? page.nextBefore : null,
            };
        },
    };
}

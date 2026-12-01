import {
    readWorkflowEventsPage,
    readWorkflowSnapshotPage,
    WorkflowReadError,
} from '../../api/workflow.ts';
import {
    applyEventPage,
    applySnapshotPage,
    beginSnapshotRefetch,
    createWorkflowProjection,
    markSnapshotNeeded,
    sameProjectionScope,
} from './workflow-projection.mjs';

/**
 * The independent workflow read loop: fetch a complete snapshot, then page events from its watermark,
 * reconnecting with the string cursor and never letting a superseded scope/generation write the state.
 *
 * <p>It is intentionally a paged reader, not the native SSE tailer: workflow events are a finite GET page
 * with an opaque continuation cursor. A gap/unknown version asks for a new snapshot; an expired cursor
 * keeps the old facts visible while the snapshot is re-read; PAGE_ENTITY_TOO_LARGE stops and reports the
 * page-limit condition instead of silently truncating or polling forever.
 */
export function createWorkflowTailer({
    open = readWorkflowEventsPage,
    loadSnapshot = readWorkflowSnapshotPage,
    publish = () => {},
    onSync = () => {},
    onError = () => {},
    retryMs = 3000,
    timer = setTimeout,
    clear = clearTimeout,
    maxPages = 100,
} = {}) {
    let state = null;
    let controller = null;
    let retry = null;
    let stopped = true;
    let generation = 0;

    function follow(scope, retained = null) {
        stop();
        stopped = false;
        state = retained && sameProjectionScope(retained, scope)
            ? retained : createWorkflowProjection(scope);
        const token = ++generation;
        controller = new AbortController();
        publish(state);
        void sync(token);
        return state;
    }

    function current() {
        return state;
    }

    function schedule(token) {
        if (stopped || token !== generation) return;
        if (retry) clear(retry);
        retry = timer(() => {
            retry = null;
            void sync(token);
        }, retryMs);
    }

    function stop() {
        stopped = true;
        controller?.abort();
        if (retry) clear(retry);
        retry = null;
    }

    function close() {
        stop();
        state = null;
        publish(null);
    }

    function setState(next, token) {
        if (stopped || token !== generation) return false;
        state = next;
        publish(state);
        return true;
    }

    function readFailure(error) {
        if (error instanceof WorkflowReadError) return error;
        if (error && typeof error === 'object') return error;
        return null;
    }

    async function refreshSnapshot(token, signal) {
        let cursor;
        if (state.snapshotStaging) {
            cursor = state.snapshotStaging.pages.at(-1)?.nextCursor ?? undefined;
        }
        let pages = 0;
        while (!stopped && token === generation) {
            if (++pages > maxPages) {
                setState(markSnapshotNeeded(state, 'SNAPSHOT_PAGE_LIMIT'), token);
                return false;
            }
            let page;
            try {
                page = await loadSnapshot(state.scope, {cursor, signal});
            } catch (error) {
                if (stopped || token !== generation) return false;
                const failure = readFailure(error);
                onError(error);
                if ([401, 403, 404].includes(failure?.status)) return false;
                if (failure?.trustedWorkflowError && failure.operation === 'snapshot'
                    && failure.status === 410 && failure.reasonCode === 'CURSOR_EXPIRED') {
                    setState(beginSnapshotRefetch(state, 'CURSOR_EXPIRED'), token);
                } else if (failure?.trustedWorkflowError && failure.operation === 'snapshot'
                    && failure.status === 409 && failure.reasonCode === 'PAGE_ENTITY_TOO_LARGE') {
                    setState(markSnapshotNeeded(state, 'PAGE_ENTITY_TOO_LARGE'), token);
                    return false;
                } else {
                    schedule(token);
                    return false;
                }
                schedule(token);
                return false;
            }
            if (stopped || token !== generation) return false;
            const applied = applySnapshotPage(state, page);
            if (applied.rejected) {
                setState(markSnapshotNeeded(state, `SNAPSHOT_REJECTED:${applied.rejected}`), token);
                schedule(token);
                return false;
            }
            if (!setState(applied.state, token)) return false;
            if (page.complete) {
                onSync();
                return true;
            }
            cursor = page.nextCursor;
        }
        return false;
    }

    async function sync(token) {
        if (stopped || token !== generation || !state) return;
        const signal = controller.signal;
        let pages = 0;
        while (!stopped && token === generation) {
            if (!state.snapshotComplete || state.snapshotStaging || state.needsSnapshot) {
                const ready = await refreshSnapshot(token, signal);
                if (!ready) return;
                continue;
            }
            if (++pages > maxPages) {
                schedule(token);
                return;
            }
            const query = state.eventContinuation
                ? {cursor: state.eventContinuation}
                : {afterSeq: state.eventCursor};
            let page;
            try {
                page = await open(state.scope, query, {signal});
            } catch (error) {
                if (stopped || token !== generation) return;
                const failure = readFailure(error);
                onError(error);
                if ([401, 403, 404].includes(failure?.status)) return;
                if (failure?.trustedWorkflowError && failure.operation === 'events'
                    && failure.status === 410 && failure.reasonCode === 'CURSOR_EXPIRED') {
                    setState(beginSnapshotRefetch(state, 'CURSOR_EXPIRED'), token);
                    continue;
                }
                if (failure?.trustedWorkflowError && failure.operation === 'events'
                    && failure.status === 409 && failure.reasonCode === 'PAGE_ENTITY_TOO_LARGE') {
                    setState(markSnapshotNeeded(state, 'PAGE_ENTITY_TOO_LARGE'), token);
                    return;
                }
                // A transient event-read failure is retried from the same string cursor; it is not
                // evidence that the snapshot is stale or that a protocol recovery branch is active.
                schedule(token);
                return;
            }
            if (stopped || token !== generation) return;
            const applied = applyEventPage(state, page);
            if (applied.rejected) {
                setState(markSnapshotNeeded(state, `EVENTS_REJECTED:${applied.rejected}`), token);
                schedule(token);
                return;
            }
            if (!setState(applied.state, token)) return;
            if (state.needsUpgrade) {
                // Unknown vocabulary must not be silently skipped or polled as if understood.
                return;
            }
            if (state.needsSnapshot) continue;
            if (state.eventContinuation) continue;
            onSync();
            schedule(token);
            return;
        }
    }

    return {follow, stop, close, current};
}

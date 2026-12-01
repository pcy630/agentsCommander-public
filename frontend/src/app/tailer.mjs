import {createTail, reduceTail} from './projection.mjs';

/**
 * The one subscription that keeps a run's tail alive across a dropped stream.
 *
 * <p>It owns three decisions the page used to make inline: when to (re)connect, what to send as the
 * cursor, and when a terminal frame means "stop reading". Everything it needs from the outside is an
 * `open` function, so a test can drive it without a browser or a server.
 *
 * <p>The cursor is the last applied revision, never a timestamp and never a local counter: a reconnect
 * asks for `after=cursor`, so the frames that arrived during the gap are replayed exactly once.
 */
export function createTailer({
    open,
    publish = () => {},
    retryMs = 3000,
    timer = setTimeout,
    clear = clearTimeout,
    stopOnTerminal = false,
}) {
    let tail = null;
    let controller = null;
    let retry = null;
    let stopped = true;
    let generation = 0;

    /**
     * Subscribes to one run.
     *
     * <p>`retained` is the tail this page already folded for the *same* run: it resumes at its own applied
     * cursor, so a re-render does not replay text the user already read. Nothing else may set a starting
     * point — in particular not the snapshot's cursor, which records how far the server had written when
     * the snapshot was taken, not what this client has applied. A new tail therefore starts at revision 0
     * and replays the run from the beginning (design §6.4).
     */
    function follow(runId, retained = null) {
        stop();
        stopped = false;
        const resumed = retained && retained.runId === runId ? retained : null;
        tail = resumed ?? createTail(runId, 0);
        publish(tail);
        // A closed run whose frames are already folded needs no stream at all.
        if (stopOnTerminal && tail.terminal) { stopped = true; return tail; }
        controller = new AbortController();
        const token = ++generation;
        void connect(token);
        return tail;
    }

    async function connect(token) {
        if (stopped || token !== generation || !tail) return;
        const runId = tail.runId;
        try {
            await open({
                runId,
                after: tail.cursor,
                signal: controller.signal,
                onFrame: frame => {
                    if (stopped || token !== generation || !tail || tail.runId !== runId) return;
                    const next = reduceTail(tail, frame);
                    if (next === tail) return;
                    tail = next;
                    publish(tail);
                    if (stopOnTerminal && tail.terminal) stop();
                },
            });
            // A stream that ends without an error is still a gap: the next frame may already be stored.
            if (!stopped && token === generation) retry = timer(() => void connect(token), retryMs);
        } catch {
            // The run is unaffected by a broken stream; the snapshot poll is the independent safety net.
            if (!stopped && token === generation) retry = timer(() => void connect(token), retryMs);
        }
    }

    function stop() {
        stopped = true;
        controller?.abort();
        if (retry) clear(retry);
        retry = null;
    }

    /** Stops reading and forgets the tail (a different conversation, or a run that no longer exists). */
    function close() {
        stop();
        tail = null;
        publish(tail);
    }

    return {follow, stop, close, current: () => tail};
}

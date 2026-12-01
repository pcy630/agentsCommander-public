import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {request} from '../src/api/http-client.mjs';
import {
    abandonIntent, browserStorage, createDeliveryGuard, deliverIntent, enterConversation,
} from '../src/app/message-delivery.mjs';
import {createIntent, loadPending, savePending} from '../src/app/submit-intent.mjs';

/** sessionStorage is a map of strings; the flags model quota/security refusals at each method. */
function memory({failWrites = false, failRemove = false, failGets = false} = {}) {
    const values = new Map();
    return {
        values,
        writes: 0,
        getItem: key => {
            if (failGets) throw new Error('SecurityError');
            return values.has(key) ? values.get(key) : null;
        },
        setItem(key, value) {
            if (failWrites) throw new Error('QuotaExceededError');
            this.writes += 1;
            values.set(key, String(value));
        },
        removeItem: key => {
            if (failRemove) throw new Error('SecurityError');
            values.delete(key);
        },
    };
}

/** What the page shows after each attempt; the last value is what a person would see. */
function page() {
    return {
        busyStates: [],
        pendingStates: [],
        errors: [],
        errorStates: [],
        acceptedEvents: [],
        busy(value) { this.busyStates.push(value); },
        pending(intent) { this.pendingStates.push(intent); },
        error(cause) {
            this.errorStates.push(cause ?? null);
            if (cause !== null && cause !== undefined) this.errors.push(cause);
        },
        accepted(intent, receipt) { this.acceptedEvents.push({intent, receipt}); },
        lastPending() { return this.pendingStates.at(-1) ?? null; },
        lastError() { return this.errorStates.at(-1) ?? null; },
    };
}

function deferred() {
    let resolve;
    let reject;
    const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
    return {promise, resolve, reject};
}

const receipt = (conversationId, runId = 'run-1') => ({conversationId, runId, admissionSeq: 1, replay: false});

test('pendingIsDurableBeforeFetchStarts', async () => {
    const storage = memory();
    const guard = createDeliveryGuard();
    guard.enter('conversation-a');
    const intent = createIntent('conversation-a', {text: '把按钮改成主色', execution: {approvalMode: 'on-request'}},
        'key-1');
    const view = page();
    let durableAtFetch = null;
    let writesAtFetch = -1;
    const submit = async item => {
        durableAtFetch = loadPending(storage, item.conversationId);
        writesAtFetch = storage.writes;
        return receipt(item.conversationId);
    };

    assert.equal(await deliverIntent({intent, storage, submit, guard, visible: view}), true);
    assert.equal(durableAtFetch?.key, 'key-1', 'no fetch may start before the intent is stored');
    assert.deepEqual(durableAtFetch?.body, intent.body, 'what is stored at fetch time is the frozen body');
    assert.equal(writesAtFetch, 1, 'exactly one durable write happened before the POST');
    assert.equal(loadPending(storage, 'conversation-a'), null, 'a complete receipt clears the slot');
    assert.equal(view.lastPending()?.status, 'ACCEPTED');
});

test('definite attachment budget rejection releases the intent so the tray can be adjusted', async () => {
    const storage = memory();
    const guard = createDeliveryGuard(); guard.enter('conversation-a');
    const intent = createIntent('conversation-a', {text: 'files', execution: {}}, 'rejected-key');
    const visible = page();
    const submit = async () => { throw Object.assign(new Error('too many bytes'),
        {status: 400, code: 'ATTACHMENT_LIMIT_EXCEEDED'}); };
    assert.equal(await deliverIntent({intent, storage, submit, guard, visible}), false);
    assert.equal(loadPending(storage, 'conversation-a'), null);
    assert.equal(visible.lastPending(), null);
    assert.equal(visible.lastError().code, 'ATTACHMENT_LIMIT_EXCEEDED');
});

test('storageFailureNeverSends', async () => {
    const storage = memory({failWrites: true});
    const guard = createDeliveryGuard();
    guard.enter('conversation-a');
    const view = page();
    let fetched = false;

    const refused = await deliverIntent({
        intent: createIntent('conversation-a', {text: '第二条', execution: {}}, 'key-2'),
        storage,
        guard,
        submit: async () => { fetched = true; return receipt('conversation-a', 'run-2'); },
        visible: view,
    });
    assert.equal(fetched, false, 'a storage failure must never silently continue to the POST');
    assert.equal(refused, false, 'no durable intent means no admission');
    assert.equal(view.acceptedEvents.length, 0, 'nothing may be reported as accepted');
    assert.equal(view.errors.length, 1, 'the page is told the message was not sent');
    assert.match(String(view.errors[0]?.message ?? view.errors[0]), /保存/);
    assert.equal(loadPending(storage, 'conversation-a'), null, 'no half entry was left behind');
});

test('missingStorageNeverSends', async () => {
    for (const storage of [null, undefined]) {
        const guard = createDeliveryGuard();
        guard.enter('conversation-a');
        const view = page();
        let fetched = false;
        const result = await deliverIntent({
            intent: createIntent('conversation-a', {text: '没有存储', execution: {}}, 'key-no-storage'),
            storage,
            guard,
            submit: async () => { fetched = true; return receipt('conversation-a'); },
            visible: view,
        });
        assert.equal(fetched, false, 'a missing storage must never become a request');
        assert.equal(result, false);
        assert.equal(view.acceptedEvents.length, 0);
        assert.equal(view.errors[0]?.code, 'INTENT_STORAGE_FAILED');
    }
});

test('truncated202RetainsOriginalIntent', async () => {
    const original = globalThis.fetch;
    try {
        // The 202 head arrived; the body stopped in the middle. That is not an explicit admission.
        globalThis.fetch = async () => new Response('{"conversationId":"conversation-a","runId":"run-1"',
            {status: 202, headers: {'Content-Type': 'application/json'}});

        const storage = memory();
        const guard = createDeliveryGuard();
        guard.enter('conversation-a');
        const intent = createIntent('conversation-a', {text: '保留我', execution: {approvalMode: 'read-only'}},
            'key-202');
        const view = page();
        const submit = item => request('/api/conversations/conversation-a/messages',
            {text: item.body.text}, item.key);

        assert.equal(await deliverIntent({intent, storage, submit, guard, visible: view}), false,
            'a truncated 202 is not an admission');
        assert.equal(view.acceptedEvents.length, 0, 'nothing was confirmed');
        assert.equal(view.lastPending()?.key, 'key-202', 'the retry line still names the original key');
        assert.equal(view.lastPending()?.status, 'PENDING');
        const kept = loadPending(storage, 'conversation-a');
        assert.equal(kept?.key, 'key-202', 'the same key is still retryable');
        assert.deepEqual(kept?.body, intent.body, 'the same frozen body is still retryable');

        // An explicit retry replays exactly that request; a complete answer may clear it.
        let replayed = null;
        const retryView = page();
        const accepted = await deliverIntent({
            intent: kept,
            storage,
            guard,
            visible: retryView,
            submit: async item => {
                replayed = {key: item.key, body: item.body};
                return receipt('conversation-a', 'run-1');
            },
        });
        assert.equal(accepted, true);
        assert.equal(replayed.key, 'key-202');
        assert.deepEqual(replayed.body, intent.body);
        assert.equal(loadPending(storage, 'conversation-a'), null);
    } finally {
        globalThis.fetch = original;
    }
});

test('serverFailureKeepsOriginalIntent', async () => {
    const original = globalThis.fetch;
    try {
        globalThis.fetch = async () => new Response('{"code":"RUNTIME_UNAVAILABLE"}',
            {status: 503, headers: {'Content-Type': 'application/json'}});
        const storage = memory();
        const guard = createDeliveryGuard();
        guard.enter('conversation-a');
        const intent = createIntent('conversation-a', {text: '别丢', execution: {}}, 'key-503');
        const view = page();
        const submit = item => request('/api/conversations/conversation-a/messages',
            {text: item.body.text}, item.key);

        assert.equal(await deliverIntent({intent, storage, submit, guard, visible: view}), false);
        assert.equal(view.lastPending()?.key, 'key-503');
        assert.equal(loadPending(storage, 'conversation-a')?.key, 'key-503');
        assert.equal(view.acceptedEvents.length, 0);
    } finally {
        globalThis.fetch = original;
    }
});

test('incompleteReceiptRetainsIntent', async () => {
    const storage = memory();
    const guard = createDeliveryGuard();
    guard.enter('conversation-a');
    const view = page();
    const result = await deliverIntent({
        intent: createIntent('conversation-a', {text: '缺字段回执', execution: {}}, 'key-partial'),
        storage,
        guard,
        // Legal JSON, but not an admitted run: admissionSeq and replay are missing.
        submit: async () => ({conversationId: 'conversation-a', runId: 'run-1'}),
        visible: view,
    });
    assert.equal(result, false, 'parsing JSON is not the same as admitting the run');
    assert.equal(view.acceptedEvents.length, 0);
    assert.equal(view.errors[0]?.code, 'INVALID_RESPONSE');
    assert.equal(loadPending(storage, 'conversation-a')?.key, 'key-partial');
});

test('foreignReceiptRetainsIntent', async () => {
    const storage = memory();
    const guard = createDeliveryGuard();
    guard.enter('conversation-a');
    const view = page();
    const result = await deliverIntent({
        intent: createIntent('conversation-a', {text: '错会话回执', execution: {}}, 'key-foreign'),
        storage,
        guard,
        submit: async () => receipt('conversation-b', 'run-b'),
        visible: view,
    });
    assert.equal(result, false, "another conversation's run cannot admit this intent");
    assert.equal(view.acceptedEvents.length, 0);
    assert.equal(view.errors[0]?.code, 'INVALID_RESPONSE');
    assert.equal(loadPending(storage, 'conversation-a')?.key, 'key-foreign');
});

test('lateASuccessCannotOverwriteBIntent', async () => {
    const storage = memory();
    // B already has an unconfirmed intent of its own before A's request is answered.
    savePending(storage, createIntent('conversation-b',
        {text: 'B 的原消息', execution: {approvalMode: 'read-only'}}, 'key-b'));

    const guard = createDeliveryGuard();
    const view = page();
    enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});

    const first = deferred();
    const aIntent = createIntent('conversation-a', {text: 'A 的消息', execution: {}}, 'key-a');
    const sendingA = deliverIntent({intent: aIntent, storage, guard, visible: view, submit: () => first.promise});
    assert.equal(view.busyStates.at(-1), true, 'the sending page shows its own spinner');
    const shownB = enterConversation({guard, storage, conversationId: 'conversation-b', visible: view});
    assert.equal(shownB?.key, 'key-b');
    assert.equal(view.lastPending()?.key, 'key-b');
    assert.equal(view.busyStates.at(-1), false, 'B is not waiting on A');

    // A completes successfully after B is on screen.
    first.resolve(receipt('conversation-a', 'run-a'));
    assert.equal(await sendingA, true);
    assert.equal(view.lastPending()?.key, 'key-b', 'a late A success must not replace B');
    assert.equal(view.errors.length, 0, 'A has nothing to report on B');
    assert.equal(view.acceptedEvents.length, 0, 'A acceptance is not shown on B');
    assert.equal(view.busyStates.at(-1), false, 'a late completion cannot re-enable the old page');
    assert.equal(loadPending(storage, 'conversation-a'), null, "A's own slot is cleared");
    assert.equal(loadPending(storage, 'conversation-b')?.key, 'key-b', "B's slot is untouched");

    // Going back to A shows the run, not a stale retry line.
    enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});
    assert.equal(view.lastPending(), null, 'an accepted A has nothing to retry');
});

test('lateAFailureCannotOverwriteBIntent', async () => {
    const storage = memory();
    savePending(storage, createIntent('conversation-b',
        {text: 'B 的原消息', execution: {approvalMode: 'read-only'}}, 'key-b'));

    const guard = createDeliveryGuard();
    const view = page();
    enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});

    const first = deferred();
    const aIntent = createIntent('conversation-a', {text: 'A 的消息', execution: {}}, 'key-a');
    const sendingA = deliverIntent({intent: aIntent, storage, guard, visible: view, submit: () => first.promise});
    enterConversation({guard, storage, conversationId: 'conversation-b', visible: view});
    assert.equal(view.busyStates.at(-1), false, 'B is not waiting on A');

    // A fails after B is on screen.
    first.reject(new Error('network down'));
    assert.equal(await sendingA, false);
    assert.equal(view.lastPending()?.key, 'key-b', 'a late A failure must not show its retry line on B');
    assert.equal(view.lastPending()?.conversationId, 'conversation-b',
        'the retry button on B can only name B');
    assert.equal(view.errors.length, 0, 'a late A failure must not raise an error on B');
    assert.equal(view.busyStates.at(-1), false, 'a late A failure must not spin B');
    assert.equal(loadPending(storage, 'conversation-a')?.key, 'key-a', 'A keeps its own retry');
    assert.equal(loadPending(storage, 'conversation-b')?.key, 'key-b');

    // Going back to A shows A's own retry, not B's.
    enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});
    assert.equal(view.lastPending()?.key, 'key-a');
});

test('lateOldSuccessCannotClearNewKeyInSameConversation', async () => {
    const storage = memory();
    const guard = createDeliveryGuard();
    const view = page();
    enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});

    const old = deferred();
    const oldIntent = createIntent('conversation-a', {text: '旧消息', execution: {}}, 'key-old');
    const sendingOld = deliverIntent({
        intent: oldIntent, storage, guard, visible: view, submit: () => old.promise,
    });
    const next = deferred();
    const newIntent = createIntent('conversation-a', {text: '新消息', execution: {}}, 'key-new');
    const sendingNew = deliverIntent({
        intent: newIntent, storage, guard, visible: view, submit: () => next.promise,
    });
    assert.equal(loadPending(storage, 'conversation-a')?.key, 'key-new');
    assert.equal(view.busyStates.at(-1), true);

    // The old key's answer arrives after the newer message took the slot.
    old.resolve(receipt('conversation-a', 'run-old'));
    assert.equal(await sendingOld, true);
    assert.equal(loadPending(storage, 'conversation-a')?.key, 'key-new',
        'a late old success must not clear the newer key');
    assert.equal(view.acceptedEvents.length, 0, 'the old success is not shown as the current intent');
    assert.equal(view.busyStates.at(-1), true, 'the newer attempt still owns the spinner');

    next.resolve(receipt('conversation-a', 'run-new'));
    assert.equal(await sendingNew, true);
    assert.equal(loadPending(storage, 'conversation-a'), null, 'the newer intent clears its own slot');
    assert.equal(view.busyStates.at(-1), false);
});

test('lateOldFailureCannotOverwriteNewKeyInSameConversation', async () => {
    const storage = memory();
    const guard = createDeliveryGuard();
    const view = page();
    enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});

    const old = deferred();
    const oldIntent = createIntent('conversation-a', {text: '旧消息', execution: {}}, 'key-old');
    const sendingOld = deliverIntent({
        intent: oldIntent, storage, guard, visible: view, submit: () => old.promise,
    });
    const next = deferred();
    const newIntent = createIntent('conversation-a', {text: '新消息', execution: {}}, 'key-new');
    const sendingNew = deliverIntent({
        intent: newIntent, storage, guard, visible: view, submit: () => next.promise,
    });

    old.reject(new Error('network down'));
    assert.equal(await sendingOld, false);
    assert.equal(loadPending(storage, 'conversation-a')?.key, 'key-new',
        'a late old failure must not overwrite the newer key');
    assert.equal(loadPending(storage, 'conversation-a')?.body.text, '新消息');
    assert.equal(view.errors.length, 0, 'the old failure is not raised on the newer attempt');
    assert.equal(view.busyStates.at(-1), true, 'the newer attempt still owns the spinner');

    next.resolve(receipt('conversation-a', 'run-new'));
    assert.equal(await sendingNew, true);
    assert.equal(view.busyStates.at(-1), false);
});

test('abandoningDuringRetryReleasesSpinnerWithoutResurrection', async () => {
    const storage = memory();
    const guard = createDeliveryGuard();
    const view = page();
    enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});

    const first = deferred();
    const intent = createIntent('conversation-a', {text: '重试中放弃', execution: {}}, 'key-abandoned');
    const sending = deliverIntent({intent, storage, guard, visible: view, submit: () => first.promise});
    assert.equal(view.busyStates.at(-1), true);

    const failure = abandonIntent({guard, storage, intent, visible: view});
    assert.equal(failure, null, 'dismissing a retry is not an error when the slot was cleared');
    assert.equal(loadPending(storage, 'conversation-a'), null);
    assert.equal(view.lastPending(), null);
    assert.equal(view.busyStates.at(-1), false, 'abandoning releases the composer');

    // The abandoned request answers late: it no longer owns the page and must not write anything back.
    first.reject(new Error('network down'));
    assert.equal(await sending, false);
    assert.equal(loadPending(storage, 'conversation-a'), null, 'a late failure must not resurrect it');
    assert.equal(view.busyStates.at(-1), false, 'a late answer must not re-lock the composer');
    assert.equal(view.errors.length, 0);
});

test('abandonWithoutStorageKeepsRetryVisible', () => {
    const guard = createDeliveryGuard();
    guard.enter('conversation-a');
    const view = page();
    const intent = createIntent('conversation-a', {text: '没有存储', execution: {}}, 'key-no-abandon');
    view.pending(intent);

    const failure = abandonIntent({guard, storage: null, intent, visible: view});
    assert.equal(failure?.code, 'INTENT_STORAGE_FAILED');
    assert.equal(view.lastPending()?.key, 'key-no-abandon', 'the retry line is not hidden');
});

test('abandonWithUnremovableSlotKeepsRetryVisible', () => {
    const storage = memory({failRemove: true});
    const guard = createDeliveryGuard();
    guard.enter('conversation-a');
    const view = page();
    const intent = createIntent('conversation-a', {text: '删不掉', execution: {}}, 'key-stuck');
    savePending(storage, intent);
    view.pending(intent);

    const failure = abandonIntent({guard, storage, intent, visible: view});
    assert.equal(failure?.code, 'INTENT_STORAGE_FAILED');
    assert.equal(view.lastPending()?.key, 'key-stuck', 'the retry line is not hidden');
    assert.equal(loadPending(storage, 'conversation-a')?.key, 'key-stuck', 'the stored retry still exists');
});

test('cleanupFailureKeepsAcceptedFactInsteadOfResending', async () => {
    for (const storage of [memory({failRemove: true}), memory({failGets: true})]) {
        const guard = createDeliveryGuard();
        guard.enter('conversation-a');
        const view = page();
        let calls = 0;
        const result = await deliverIntent({
            intent: createIntent('conversation-a', {text: '已受理', execution: {}}, 'key-accepted'),
            storage,
            guard,
            submit: async () => { calls += 1; return receipt('conversation-a'); },
            visible: view,
        });
        assert.equal(result, true, 'an admitted run is never turned back into a retry');
        assert.equal(calls, 1, 'the admitted attempt is not sent again');
        assert.equal(view.acceptedEvents.length, 1);
        assert.equal(view.lastPending()?.status, 'ACCEPTED');
        assert.equal(view.errors[0]?.code, 'INTENT_CLEANUP_FAILED', 'the cleanup failure is reported');
        const raw = storage.values.get('am.submit-intent.conversation-a');
        assert.equal(JSON.parse(raw).key, 'key-accepted',
            'the surviving slot holds the same key, so a later replay is the same request');
    }
});

test('browserStorageIsNullWhenAccessThrows', () => {
    const descriptor = Object.getOwnPropertyDescriptor(globalThis, 'sessionStorage');
    try {
        Object.defineProperty(globalThis, 'sessionStorage', {
            configurable: true,
            get() { throw new Error('SecurityError'); },
        });
        assert.equal(browserStorage(), null);
    } finally {
        if (descriptor) Object.defineProperty(globalThis, 'sessionStorage', descriptor);
        else delete globalThis.sessionStorage;
    }
});

test('sameKeyFirstSuccessThenLateFailureStaysAccepted', async () => {
    const storage = memory();
    const guard = createDeliveryGuard();
    const view = page();
    enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});

    // First attempt for this intent.
    const first = deferred();
    const intent = createIntent('conversation-a', {text: '同一条消息', execution: {}}, 'key-same');
    const sendingFirst = deliverIntent({intent, storage, guard, visible: view, submit: () => first.promise});

    // Leave A and come back before the answer: the same key is restored on the new generation.
    enterConversation({guard, storage, conversationId: 'conversation-b', visible: view});
    const restored = enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});
    assert.equal(restored?.key, 'key-same');
    assert.equal(view.busyStates.at(-1), false, 'returning to A releases the old spinner');

    // The explicit retry of the restored intent.
    const second = deferred();
    const sendingSecond = deliverIntent({intent: restored, storage, guard, visible: view,
        submit: () => second.promise});
    assert.equal(view.busyStates.at(-1), true);

    // The first request is admitted while the retry is still in flight.
    first.resolve(receipt('conversation-a', 'run-1'));
    assert.equal(await sendingFirst, true);
    assert.equal(view.busyStates.at(-1), true, 'the retry still owns the spinner');
    assert.equal(loadPending(storage, 'conversation-a'), null, 'admission clears the same-key slot');

    // The retry then fails: it must not downgrade the intent that was already admitted.
    second.reject(new Error('network down'));
    assert.equal(await sendingSecond, true, 'the intent was already admitted');
    assert.equal(view.lastPending()?.status, 'ACCEPTED', 'no retry line survives an admitted intent');
    assert.equal(view.errors.length, 0, 'a later failure is not raised for an admitted intent');
    assert.equal(view.lastError(), null);
    assert.equal(view.busyStates.at(-1), false, 'the failed retry no longer spins the page');
    assert.equal(loadPending(storage, 'conversation-a'), null);
});

test('sameKeyLateFailureThenFirstSuccessClearsStaleRetry', async () => {
    const storage = memory();
    const guard = createDeliveryGuard();
    const view = page();
    enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});

    const first = deferred();
    const intent = createIntent('conversation-a', {text: '同一条消息', execution: {}}, 'key-same-2');
    const sendingFirst = deliverIntent({intent, storage, guard, visible: view, submit: () => first.promise});
    enterConversation({guard, storage, conversationId: 'conversation-b', visible: view});
    const restored = enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});
    const second = deferred();
    const sendingSecond = deliverIntent({intent: restored, storage, guard, visible: view,
        submit: () => second.promise});

    // The retry fails first and shows its retry line.
    second.reject(new Error('network down'));
    assert.equal(await sendingSecond, false);
    assert.equal(view.lastPending()?.status, 'PENDING');
    assert.equal(view.errors.length, 1);
    assert.equal(view.busyStates.at(-1), false,
        'the first attempt still being in flight must not keep the current retry busy');

    // The first request is then admitted: its acceptance must replace the stale retry and error.
    first.resolve(receipt('conversation-a', 'run-1'));
    assert.equal(await sendingFirst, true);
    assert.equal(view.lastPending()?.status, 'ACCEPTED', 'the admitted answer replaces the stale retry');
    assert.equal(view.lastError(), null, 'the stale error is cleared');
    assert.equal(loadPending(storage, 'conversation-a'), null, 'the slot is cleared');
    assert.equal(view.busyStates.at(-1), false);
});

test('cleanupFailureThenReturnShowsAcceptedInsteadOfRetry', async () => {
    const storage = memory({failRemove: true});
    const guard = createDeliveryGuard();
    const view = page();
    enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});

    const intent = createIntent('conversation-a', {text: '清理失败', execution: {}}, 'key-cleanup');
    const result = await deliverIntent({
        intent, storage, guard, visible: view, submit: async () => receipt('conversation-a'),
    });
    assert.equal(result, true);
    assert.equal(view.acceptedEvents.length, 1);
    assert.equal(view.errors[0]?.code, 'INTENT_CLEANUP_FAILED');

    // Leaving and returning restores the same key from the slot that could not be cleared.
    enterConversation({guard, storage, conversationId: 'conversation-b', visible: view});
    const restored = enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});
    assert.equal(restored?.status, 'ACCEPTED', 'the known receipt is restored as accepted');
    assert.equal(view.lastPending()?.status, 'ACCEPTED', 'no retry line for an admitted intent');
    assert.equal(loadPending(storage, 'conversation-a')?.key, 'key-cleanup',
        'the stale entry may remain; the page still knows the fact');
});

test('cleanupFailureThenRetryDoesNotPostOrDowngrade', async () => {
    const storage = memory({failRemove: true});
    const guard = createDeliveryGuard();
    const view = page();
    enterConversation({guard, storage, conversationId: 'conversation-a', visible: view});

    let calls = 0;
    const submit = async () => { calls += 1; return receipt('conversation-a'); };
    await deliverIntent({
        intent: createIntent('conversation-a', {text: '清理失败重试', execution: {}}, 'key-cleanup-retry'),
        storage, guard, visible: view, submit,
    });
    assert.equal(calls, 1);

    const retry = loadPending(storage, 'conversation-a');
    assert.equal(retry?.status, 'PENDING', 'the stale slot still looks retryable');

    const retryView = page();
    const result = await deliverIntent({intent: retry, storage, guard, visible: retryView, submit});
    assert.equal(result, true);
    assert.equal(calls, 1, 'a known admitted intent is not posted again');
    assert.equal(retryView.lastPending()?.status, 'ACCEPTED');
    assert.equal(retryView.errors[0]?.code, 'INTENT_CLEANUP_FAILED');

    // Even a completely unavailable storage cannot downgrade the known receipt at the start.
    const noStorageView = page();
    const noStorage = await deliverIntent({intent: retry, storage: null, guard, visible: noStorageView, submit});
    assert.equal(noStorage, true);
    assert.equal(calls, 1);
    assert.equal(noStorageView.lastPending()?.status, 'ACCEPTED');
    assert.equal(noStorageView.errors.length, 0, 'a missing storage is not raised over an admitted intent');
});

test('appSourceUsesTheTestedLifecycle', () => {
    // Static wiring check only: it proves App calls the tested implementation, not that a browser ran it.
    // Real browser interaction with a pending intent remains A16's evidence.
    const source = readFileSync(new URL('../src/app/App.tsx', import.meta.url), 'utf8');
    assert.match(source, /deliverIntent\(/, 'the page runs the tested lifecycle, not a private copy');
    assert.match(source, /enterConversation\(/);
    assert.match(source, /abandonIntent\(/);
    assert.match(source, /browserStorage\(\)/, 'storage is obtained through the guarded accessor');
    assert.equal(source.includes('sessionStorage'), false,
        'the page never evaluates the storage global directly');
    assert.match(source, /deliveryBusy/, 'the send spinner is separate from create/resume');
    assert.match(source, /key=\{conversationId\}/, 'a composer belongs to one conversation');
    const retry = source.slice(source.indexOf('async function retryPending'), source.indexOf('async function stop'));
    assert.equal(retry.includes('setPending(null)'), false,
        'a late retry result cannot blank the current conversation');
});

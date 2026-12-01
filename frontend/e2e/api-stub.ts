/**
 * The one place the acceptance suite answers the console's REST surface.
 *
 * <p>Installed with `page.addInitScript`, so it replaces `window.fetch` before the application's modules
 * run. It returns real `Response` objects (status, headers, body), which means the console's own
 * `http-client.mjs` parsing — `text()`, `ok`, `status`, the empty-body rule — is exercised instead of
 * being bypassed by returning plain objects.
 *
 * <p>Two deliberate refusals:
 *
 * <ul>
 *   <li>A cross-origin URL throws. The suite must never reach a real deployment, and a quiet
 *       `return native(...)` would be exactly that.</li>
 *   <li>An unrouted `/api/**` path answers 404 and is recorded in `window.__e2eApi.unexpected`; the spec
 *       asserts that list is empty. A fixture that has drifted away from the page fails loudly.</li>
 * </ul>
 *
 * <p>Keep this function self-contained: Playwright serialises its source into the page, so it may only
 * use its parameter and browser globals.
 */
import type {ApiFixtures} from './fixtures';

/** The bookkeeping the spec reads back after the page settled. */
export interface StubState {
    calls: string[];
    unexpected: string[];
    refreshBodies: unknown[];
    submissions: {body: unknown; key: string | null}[];
}

export function installApiStub(data: ApiFixtures): void {
    const state: StubState = {calls: [], unexpected: [], refreshBodies: [], submissions: []};
    (window as unknown as {__e2eApi: StubState}).__e2eApi = state;
    // The live fixture itself, so a spec can change what the server answers (another tab froze this
    // conversation, a provider left the registry) without reloading the page.
    (window as unknown as {__e2eData: ApiFixtures}).__e2eData = data;

    const json = (status: number, body: unknown) => new Response(JSON.stringify(body), {
        status,
        headers: {'Content-Type': 'application/json'},
    });
    const notFound = (what: string) => json(404, {
        code: 'NOT_FOUND', message: `e2e fixture: ${what}`, retryable: false,
    });
    const conflict = () => json(409, {code: 'STATE_CONFLICT', retryable: false});
    const invalid = () => json(400, {code: 'INVALID_REQUEST', retryable: false});
    const rows = () => Object.values(data.conversationsByProject).flat();
    const find = (id: string) => rows().find(row => row.conversationId === id);
    const refreshView = (row: ReturnType<typeof find>) => {
        if (!row) return;
        const snapshot = data.snapshotsByConversation[row.conversationId];
        row.awaitingReview = !row.deletedAt && Boolean(snapshot?.decisions.some(decision =>
            decision.deliveryState === 'QUEUED' && decision.answer == null && snapshot.runs.some(run =>
                run.runId === decision.runId && (run.state === 'RUNNING' || run.state === 'WAITING'))));
        // Playwright's serialisation need not preserve the list/snapshot object's shared identity.
        if (snapshot) snapshot.conversation = row;
        return row;
    };
    let lastTimestamp = Math.max(0, ...rows().map(row => Date.parse(row.lastUsedAt) || 0));
    const timestamp = () => {
        lastTimestamp = Math.max(Date.now(), lastTimestamp + 1);
        return new Date(lastTimestamp).toISOString();
    };
    const touch = (row: NonNullable<ReturnType<typeof find>>) => {
        row.lastUsedAt = timestamp();
        row.updatedAt = row.lastUsedAt;
        return refreshView(row);
    };
    const admitted = new Map<string, {fingerprint: string; receipt: {
        conversationId: string; runId: string; admissionSeq: number; replay: boolean;
    }}>();

    const native = window.fetch.bind(window);
    window.fetch = (async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
        const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
        let url: URL;
        try {
            url = new URL(raw, location.origin);
        } catch {
            return native(input, init);
        }
        if (url.origin !== location.origin) {
            throw new Error(`e2e fixture refuses to leave the page's origin: ${url.href}`);
        }
        const path = url.pathname;
        // Static assets and the SPA shell belong to the fixture server, not to this stub.
        if (!path.startsWith('/api/')) return native(input, init);

        const method = (init?.method ?? (input instanceof Request ? input.method : 'GET')).toUpperCase();
        // The search is part of what a spec must be able to see: the probe's context is a query parameter.
        state.calls.push(`${method} ${path}${url.search}`);

        if (path === '/api/auth/session') return json(200, data.session);
        if (path === '/api/setup/result') return json(401, {code:'UNAUTHENTICATED',retryable:false});
        if (path === '/api/setup/status') return json(200, {initialized:true});
        if (path === '/api/projects' && method === 'GET') return json(200, data.projects);
        if (path === '/api/providers' && method === 'GET') return json(200, {providers: data.providers});
        if (path === '/api/attachment-policy' && method === 'GET') return json(200, data.attachmentPolicy);
        if (path === '/api/queue' && method === 'GET') return json(200, data.queue);
        if (path === '/api/queue/resume' && method === 'POST') return json(200, data.queue);

        if (/^\/api\/providers\/[^/]+\/catalog$/.test(path) && method === 'GET') {
            // A controllable delay lets a regression hold one answer in flight while the page moves on.
            // Every other fixture leaves it undefined, so nothing else changes speed.
            const askedModel = url.searchParams.get('modelId');
            const delay = (askedModel !== null ? data.catalogDelayByModel?.[askedModel] : undefined)
                ?? data.catalogDelayMs;
            if (delay) await new Promise(resolve => setTimeout(resolve, delay));
            // Per-provider and per-model catalogues make "this answer belongs to another context" observable.
            const providerId = decodeURIComponent(path.split('/')[3] ?? '');
            const base = (askedModel !== null ? data.catalogByModel?.[askedModel] : undefined)
                ?? data.catalogByProvider?.[providerId] ?? data.catalog;
            return json(200, {...base, modelId: askedModel ?? base.modelId});
        }
        const refresh = path.match(/^\/api\/providers\/([^/]+)\/catalog\/refresh$/);
        if (refresh && method === 'POST') {
            state.refreshBodies.push(JSON.parse(String(init?.body ?? '{}')));
            if (data.catalogAfterRefresh) data.catalog = data.catalogAfterRefresh;
            return json(202, {
                providerId: decodeURIComponent(refresh[1]),
                state: 'READY',
                discoveryId: '77777777-7777-4777-8777-777777777777',
            });
        }

        const conversationPath = path.match(/^\/api\/conversations\/([^/]+)(?:\/(.*))?$/);
        if (conversationPath) {
            const conversationId = decodeURIComponent(conversationPath[1]);
            const row = find(conversationId);
            if (!row) return notFound(`no conversation ${conversationId}`);
            const action = conversationPath[2] ?? '';
            if (action === 'restore' && method === 'POST') {
                if (row.deletedAt) {row.deletedAt = null; row.updatedAt = timestamp();}
                return json(200, refreshView(row));
            }
            if (!action && method === 'DELETE') {
                if (row.deletedAt) return new Response(null, {status: 204});
                if (data.snapshotsByConversation[conversationId]?.runs.some(run => run.state !== 'ENDED')) {
                    return conflict();
                }
                row.deletedAt = timestamp(); row.updatedAt = row.deletedAt;
                refreshView(row);
                return new Response(null, {status: 204});
            }
            // The bin retains its rows and attachment metadata; all normal content/write paths hide it.
            if (row.deletedAt) return notFound(`conversation ${conversationId} is in the recycle bin`);
            if (!action && method === 'GET') return json(200, refreshView(row));
            // 兼容路由：旧客户端仍可能调用，但按新口径它**只读**——使用时间只由新消息首次受理写入。
            if (action === 'touch' && method === 'POST') return json(200, refreshView(row));
            if (action === 'history' && method === 'GET') {
                const messages = data.snapshotsByConversation[conversationId]?.messages ?? [];
                const before = url.searchParams.get('before');
                const page = messages.filter(message => before === null || message.ordinal < Number(before))
                    .slice(-Number(url.searchParams.get('limit') ?? 50));
                return json(200, {messages: page, nextBefore: null});
            }
        }

        const attachment = path.match(/^\/api\/conversations\/[^/]+\/attachments\/([^/]+)$/);
        if (attachment && method === 'GET') {
            const item = data.attachments?.find(item => item.attachmentId === attachment[1]);
            return item ? json(200, item) : notFound('no attachment');
        }
        if (attachment && method === 'DELETE') return new Response(null, {status: 204});
        const message = path.match(/^\/api\/conversations\/([^/]+)\/messages$/);
        if (message && method === 'POST') {
            const body = JSON.parse(String(init?.body ?? '{}'));
            const key = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined))
                .get('Idempotency-Key');
            state.submissions.push({body, key});
            const conversationId = decodeURIComponent(message[1]);
            const row = find(conversationId)!;
            // F1: the admission rules come before anything is written. An empty turn is refused, and a
            // request without its replay authority is not admitted at all — no run, no message, and above
            // all no touch, because a refused message is not a user action that happened.
            const text = typeof body.text === 'string' ? body.text : '';
            const attachments = Array.isArray(body.attachmentIds) ? body.attachmentIds : [];
            if (!key) return invalid();
            if (!text.trim() && attachments.length === 0) return invalid();
            const scopedKey = `${conversationId}:${key}`;
            const fingerprint = JSON.stringify(body);
            const replay = admitted.get(scopedKey);
            // The same key with the same frozen body is the same request; anything else is a conflict.
            if (replay) return replay.fingerprint === fingerprint
                ? json(202, {...replay.receipt, replay: true}) : conflict();
            if (data.submitError) {
                const error = data.submitError;
                delete data.submitError;
                return json(error.status, {code: error.code, retryable: false});
            }
            if (row?.executionState === 'EDITABLE') {
                row.executionState = 'LOCKED';
                row.modelId = body.execution?.requestedModelId ?? null;
                row.thoughtLevel = body.execution?.thoughtLevel ?? null;
                row.executionRevision += 1;
            }
            touch(row);
            const snapshot = data.snapshotsByConversation[conversationId];
            const runId = crypto.randomUUID();
            const admissionSeq = Math.max(0, ...(snapshot?.runs.map(run => run.admissionSeq) ?? [])) + 1;
            snapshot?.runs.unshift({runId, conversationId, projectId: row.projectId, admissionSeq,
                state: 'QUEUED', revision: 0, outputComplete: false});
            if (snapshot) snapshot.messages.push({messageId: crypto.randomUUID(), conversationId, runId,
                role: 'user', body: body.text ?? '',
                ordinal: Math.max(0, ...snapshot.messages.map(item => item.ordinal)) + 1,
                attachments: (body.attachmentIds ?? []).flatMap((id: string) =>
                    data.attachments?.filter(item => item.attachmentId === id) ?? []), createdAt: row.lastUsedAt});
            const receipt = {conversationId, runId, admissionSeq, replay: false};
            admitted.set(scopedKey, {fingerprint, receipt});
            return json(202, receipt);
        }

        const list = path.match(/^\/api\/projects\/([^/]+)\/conversations$/);
        if (list && method === 'GET') {
            const deleted = url.searchParams.get('deleted');
            if (deleted !== null && deleted !== 'true' && deleted !== 'false') return invalid();
            const result = (data.conversationsByProject[decodeURIComponent(list[1])] ?? [])
                .filter(row => Boolean(row.deletedAt) === (deleted === 'true'));
            result.forEach(refreshView);
            result.sort((a, b) => deleted === 'true'
                ? (b.deletedAt ?? '').localeCompare(a.deletedAt ?? '') || a.conversationId.localeCompare(b.conversationId)
                : b.lastUsedAt.localeCompare(a.lastUsedAt)
                    || (b.createdAt ?? '').localeCompare(a.createdAt ?? '')
                    || a.conversationId.localeCompare(b.conversationId));
            return json(200, result);
        }

        const runPage = path.match(/^\/api\/conversations\/([^/]+)\/runs\/([^/]+)\/events$/);
        if (runPage && method === 'GET') {
            const conversationId = decodeURIComponent(runPage[1]);
            const runId = decodeURIComponent(runPage[2]);
            const snapshot = data.snapshotsByConversation[conversationId];
            const run = snapshot?.runs.find(item => item.runId === runId);
            if (!snapshot || !run) return notFound('no run in this conversation');
            const after = Number(url.searchParams.get('after') ?? 0);
            const limit = Number(url.searchParams.get('limit') ?? 200);
            if (!Number.isInteger(after) || after < 0 || !Number.isInteger(limit) || limit < 1 || limit > 500) {
                return invalid();
            }
            // Ascending, strictly after the cursor, exactly like the server's page. `complete` is the joint
            // fact "no more rows and the run is closed", not a guess from a terminal event.
            const remaining = (data.runEventsByRun?.[runId] ?? [])
                .filter(frame => frame.revision > after)
                .sort((left, right) => left.revision - right.revision);
            const page = remaining.slice(0, limit);
            const nextAfter = page.length > 0 ? page[page.length - 1].revision : after;
            const hasMore = remaining.length > page.length;
            return json(200, {
                conversationId, runId, after, nextAfter, hasMore,
                complete: !hasMore && run.state === 'ENDED',
                run, events: page,
            });
        }

        const events = path.match(/^\/api\/conversations\/([^/]+)\/events$/);
        if (events) {
            const conversationId = decodeURIComponent(events[1]);
            const snapshot = data.snapshotsByConversation[conversationId];
            if (url.searchParams.get('runId')) {
                const run = snapshot?.runs.find(item => item.runId === url.searchParams.get('runId'));
                return run ? new Response(': e2e fixture has no output frames\n\n', {
                    headers: {'Content-Type': 'text/event-stream'},
                }) : notFound('no run in this fixture');
            }
            refreshView(find(conversationId));
            return snapshot ? json(200, snapshot) : notFound(`no snapshot for ${conversationId}`);
        }

        const runPath = path.match(/^\/api\/runs\/([^/]+)(?:\/(stop))?$/);
        if (runPath) {
            const snapshot = Object.values(data.snapshotsByConversation).find(snapshot =>
                snapshot.runs.some(run => run.runId === decodeURIComponent(runPath[1])));
            const run = snapshot?.runs.find(run => run.runId === decodeURIComponent(runPath[1]));
            if (!run || !snapshot || find(snapshot.conversation.conversationId)?.deletedAt) return notFound('no run');
            if (!runPath[2] && method === 'GET') return json(200, run);
            if (runPath[2] === 'stop' && method === 'POST') {
                // F3: the receipt is the contract's own StopReceipt — stopped / already-ended / unconfirmed.
                // “unconfirmed” means the process group is not proven gone, so the run keeps its slot and a
                // delete of its conversation stays refused; the fixture never claims a process exited.
                if (run.state === 'ENDED') return json(202, {runId: run.runId, status: 'already-ended'});
                if (data.stopUnconfirmed) {
                    delete data.stopUnconfirmed;
                    return json(202, {runId: run.runId, status: 'unconfirmed'});
                }
                run.state = 'ENDED'; run.endReason = 'CANCELLED'; run.revision += 1;
                for (const decision of snapshot.decisions) if (decision.runId === run.runId) {
                    decision.deliveryState = 'EXPIRED';
                }
                refreshView(find(snapshot.conversation.conversationId));
                return json(202, {runId: run.runId, status: 'stopped'});
            }
        }

        const answerPath = path.match(/^\/api\/decisions\/([^/]+)\/answer$/);
        if (answerPath && method === 'POST') {
            const snapshot = Object.values(data.snapshotsByConversation).find(snapshot =>
                [...snapshot.decisions, ...snapshot.closedDecisions].some(d => d.decisionId === decodeURIComponent(answerPath[1])));
            const decision = snapshot && [...snapshot.decisions, ...snapshot.closedDecisions]
                .find(d => d.decisionId === decodeURIComponent(answerPath[1]));
            const row = snapshot && find(snapshot.conversation.conversationId);
            if (!row || row.deletedAt || !snapshot || !decision) return notFound('no decision');
            const request = JSON.parse(String(init?.body ?? '{}'));
            const answer = request.answer ?? request;
            let stored: NonNullable<typeof decision.answer>;
            if (decision.questions?.length) {
                if (!answer.answers || Object.keys(answer).length !== 1
                    || Object.keys(answer.answers).length !== decision.questions.length) return invalid();
                const answers: Record<string, string[]> = {};
                for (const question of decision.questions) {
                    const value = answer.answers[question.id];
                    if (!value || Object.keys(value).length !== 1) return invalid();
                    if (typeof value.optionId === 'string') {
                        const option = question.options?.find(option => option.id === value.optionId);
                        if (!option) return invalid();
                        answers[question.id] = [option.label];
                    } else if (question.allowText && typeof value.text === 'string' && value.text.trim()) {
                        answers[question.id] = [value.text];
                    } else return invalid();
                }
                stored = {kind: 'questions', answers};
            } else {
                if (typeof answer.optionId !== 'string' || Object.keys(answer).length !== 1
                    || !decision.options?.some(option => option.id === answer.optionId)) return invalid();
                stored = {kind: 'permission', optionId: answer.optionId};
            }
            // C-03: an answer is accepted with 202 (never 200). SENDING is already claimed — a second
            // attempt is 409 even with the same answer. A DELIVERED decision with the same stored answer
            // replays successfully (202, replay), which is the only idempotent case; and a replay never
            // touches the conversation again, because the acceptance already happened once.
            const accepted = (state: string, answer: unknown) => json(202, {
                decisionId: decision.decisionId, state, deliveredNow: false, answer,
            });
            if (decision.deliveryState === 'SENDING') return conflict();
            if (decision.deliveryState === 'DELIVERED') {
                return JSON.stringify(decision.answer) === JSON.stringify(stored)
                    ? accepted('DELIVERED', decision.answer) : conflict();
            }
            const run = snapshot.runs.find(run => run.runId === decision.runId);
            if (decision.deliveryState !== 'QUEUED' || !run
                || (run.state !== 'RUNNING' && run.state !== 'WAITING')) return conflict();
            if (data.answerError) {
                const error = data.answerError; delete data.answerError;
                return json(error.status, {code: error.code, retryable: false});
            }
            decision.answer = stored; decision.deliveryState = 'SENDING'; decision.answeredAt = timestamp();
            // 审核回答不是“使用”：不改 lastUsedAt（用户口径 2026-10-30），也不改变列表顺序。
            return accepted('SENDING', stored);
        }

        const execution = path.match(/^\/api\/conversations\/([^/]+)\/execution$/);
        if (execution && method === 'PUT') {
            const conversationId = decodeURIComponent(execution[1]);
            const row = find(conversationId);
            if (!row) return notFound(`no conversation ${conversationId}`);
            if (row.deletedAt) return notFound(`conversation ${conversationId} is in the recycle bin`);
            // F2: the first accepted message froze model and effort for the whole conversation. A PUT on a
            // LOCKED row is refused, and a refusal changes no field, no revision and no user time.
            if (row.executionState === 'LOCKED') {
                return json(409, {code: 'CONVERSATION_EXECUTION_LOCKED', retryable: false});
            }
            const body = typeof init?.body === 'string' ? JSON.parse(init.body) as {
                modelId?: string | null; thoughtLevel?: string | null;
            } : {};
            row.modelId = body.modelId ?? null;
            row.thoughtLevel = body.thoughtLevel ?? null;
            row.executionRevision = (row.executionRevision ?? 0) + 1;
            return json(200, refreshView(row));
        }

        state.unexpected.push(`${method} ${path}`);
        return notFound(`no answer for ${method} ${path}`);
    }) as typeof fetch;
}

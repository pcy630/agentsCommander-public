import type {components} from './generated/contracts';
import {request, upload} from './http-client.mjs';
import {executionRequestFields} from './execution-request.mjs';

/**
 * The eight groups of the converged core API, in one typed place (card T2.4).
 *
 * <p>Every view here is the server's own record: the console translates none of them into a second
 * status word, derives no "done" from a timestamp, and keeps no copy of a selection the server already
 * froze. Anything a page needs beyond these calls is something the server does not know yet.
 */
type S = components['schemas'];

export type Project = S['ProjectView'];
/**
 * One conversation row, including the lifecycle facts the contract now carries: `lastUsedAt` (the user
 * operation order), `deletedAt` (the trash) and `awaitingReview` (a question is still answerable).
 *
 * <p>The page reads them and derives none of them — `awaitingReview` in particular is never recomputed
 * from the timeline, because only the server knows which questions are still answerable.
 */
export type Conversation = S['ConversationView'];
export type Message = S['MessageView'];
export type Run = S['RunView'];
export type Decision = S['DecisionView'];
export type Snapshot = S['ConversationSnapshot'];
export type Provider = S['ProviderView'];
export type Admitted = S['AdmittedRun'];
export type ImportOperation = S['ImportOperationView'];
/** The one optional repair a retry may carry: a provider for an operation that never recorded one. */
export type ImportRetry = S['ImportRetryRequest'];
export type MessagePage = S['MessagePage'];
export type QueueState = S['QueueState'];
/** The runner's last sample; `stale` is the server's own verdict, not a client-side age comparison. */
export type ServerStatus = S['ServerStatusView'];
/** What a provider's own protocol last said it can run; `observedAt` null means it never reported one. */
export type ProviderCatalog = S['ProviderCatalogView'];
export type CatalogEntry = S['CatalogEntry'];
/** One uploaded draft; `storageKey` is not in the contract — the server resolves the bytes from the id. */
export type Attachment = S['AttachmentView'];
/** The server's own limits; the console reads them instead of hard-coding a second policy. */
export type AttachmentPolicy = S['AttachmentPolicyView'];

/** One stored run event as the tail carries it; `revision` is also the SSE id. */
export type RunFrame = {
    eventId: string;
    runId: string;
    revision: number;
    type: string;
    occurredAt: string;
    payload: Record<string, unknown>;
};

/**
 * One bounded page of a run's stored events, for reading a finished run on demand.
 *
 * <p>This is deliberately not the SSE contract: history reads are finite, so the server says whether more
 * exists (`hasMore`) whether there is nothing more to wait for (`complete`), and carries the real RunView
 * for runs outside the snapshot's recent window. The front end never opens a long-lived stream for a
 * historical turn.
 */
export type RunEventPage = S['RunEventPage'];

export type DecisionAnswer = S['DecisionAnswer'];

/**
 * One complete answer, in the only two shapes the server accepts (design §5.1).
 *
 * <p>A permission request is answered by `{optionId}`; a form by one entry per question id, with the key
 * set exactly equal to the questions the native request asked. Never a bare string: the console says
 * which offered value the user picked and leaves the wording sent to the agent to the server.
 *
 * <p>This is the generated contract's own union, not a second declaration of it: the page, the normalizer
 * and the schema cannot drift apart into three slightly different answers.
 */
export type DecisionAnswerInput = S['DecisionAnswerValue'];

const enc = encodeURIComponent;

export function listProjects(signal?: AbortSignal): Promise<Project[]> {
    return request<Project[]>('/api/projects', undefined, undefined, signal);
}

export function getProject(projectId: string, signal?: AbortSignal): Promise<Project> {
    return request<Project>(`/api/projects/${enc(projectId)}`, undefined, undefined, signal);
}

/**
 * Removes the project and its conversations/runs from the console; the directory on disk is untouched.
 *
 * <p>204 is the answer, so `null` here is the success value (see the client's no-body rule), not a missing
 * result. A project with an unfinished run answers 409 STATE_CONFLICT and must be stopped first.
 */
export function deleteProject(projectId: string, signal?: AbortSignal): Promise<void> {
    return request<void>(`/api/projects/${enc(projectId)}`, undefined, undefined, signal, 'DELETE');
}

/** Pins or unpins a project; the server writes the timestamp and returns the whole project back. */
export function patchProject(projectId: string, pinned: boolean, signal?: AbortSignal): Promise<Project> {
    return request<Project>(`/api/projects/${enc(projectId)}`, {pinned}, undefined, signal, 'PATCH');
}

/**
 * Registers an existing absolute directory. Idempotent by directory: the server answers the row that
 * already holds it. Kept for the legacy absolute-path path; the console's folder form uses
 * {@link inspectLocalProject} and {@link createLocalProject} instead.
 */
export function registerProject(body: S['RegisterProjectRequest'], signal?: AbortSignal): Promise<Project> {
    return request<Project>('/api/projects/register', body, undefined, signal);
}

/** The folder's state under the server's projects root; asking creates nothing. */
export type LocalDirectory = S['LocalDirectoryView'];

/**
 * Asks what one folder name currently is: missing, present but unregistered, or already a project.
 * Only a name travels — the root belongs to the deployment, never to the form.
 */
export function inspectLocalProject(body: S['InspectLocalProjectRequest'],
                                    signal?: AbortSignal): Promise<LocalDirectory> {
    return request<LocalDirectory>('/api/projects/local/inspect', body, undefined, signal);
}

/**
 * Creates the folder when missing and registers it, or opens the project that already claims it.
 *
 * <p>200 means the folder was already a project and nothing changed; 201 means this request created it.
 * Both carry the project, so the caller does not need a second read.
 */
export function createLocalProject(body: S['CreateLocalProjectRequest'],
                                   signal?: AbortSignal): Promise<Project> {
    return request<Project>('/api/projects/local', body, undefined, signal);
}

/**
 * Starts a Git URL import. The answer is the operation, not the project: nothing exists until the clone
 * finished and was renamed into place. The provider is chosen by the caller: the server no longer fills
 * in the first registered provider.
 */
export function importProject(body: {url: string; branch?: string | null; name?: string | null; providerId: string},
                              key: string, signal?: AbortSignal): Promise<ImportOperation> {
    return request<ImportOperation>('/api/projects', body, key, signal);
}

export function getImportOperation(operationId: string, signal?: AbortSignal): Promise<ImportOperation> {
    return request<ImportOperation>(`/api/import-operations/${enc(operationId)}`, undefined, undefined, signal);
}

/**
 * Retries a failed operation. The body is optional: the server reuses the stored selection, and a clone
 * that already finished is only registered. An operation failed with `MISSING_IMPORT_SELECTION` accepts
 * `{providerId, name}` exactly once; anything else is a conflict the caller must not paper over.
 */
export function retryImportOperation(operationId: string, body?: ImportRetry | null,
                                     signal?: AbortSignal): Promise<ImportOperation> {
    // `@RequestBody(required = false)` accepts an omitted body; an empty JSON object is the same request
    // without inventing a selection the user never made.
    return request<ImportOperation>(`/api/import-operations/${enc(operationId)}/retry`, body ?? {},
        undefined, signal);
}

/**
 * The project's conversations, in the server's order: last used first.
 *
 * <p>`deleted` selects which list is meant: the normal one (the default, also spelled `deleted=false`
 * by the contract) or the trash, ordered by deletion time. The page renders the answer as it arrives
 * and never sorts it — the order is the server's statement about what the user actually did.
 */
export function listConversations(projectId: string, deleted = false,
                                  signal?: AbortSignal): Promise<Conversation[]> {
    // Only the non-default travels: an absent flag already means "the normal list", and a query string
    // that changes nothing is one more thing a fixture has to match.
    const query = deleted ? '?deleted=true' : '';
    return request<Conversation[]>(`/api/projects/${enc(projectId)}/conversations${query}`,
        undefined, undefined, signal);
}

/**
 * Moves the conversation into the trash; 204 is the whole answer.
 *
 * <p>Nothing is deleted: messages, runs, review rows and attachments stay, and {@link restoreConversation}
 * brings the row back with its own `lastUsedAt`. A conversation with a run that has not ended answers
 * 409 STATE_CONFLICT — the caller stops that run first, because a delete never stops one implicitly.
 */
export function trashConversation(conversationId: string, signal?: AbortSignal): Promise<void> {
    return request<void>(`/api/conversations/${enc(conversationId)}`, undefined, undefined, signal, 'DELETE');
}

/**
 * Takes a conversation out of the trash and answers its row.
 *
 * <p>Restoring is not opening: `lastUsedAt` keeps its old value, so the row returns where it belongs in
 * the user-operation order instead of jumping to the top.
 */
export function restoreConversation(conversationId: string, signal?: AbortSignal): Promise<Conversation> {
    return request<Conversation>(`/api/conversations/${enc(conversationId)}/restore`, {}, undefined, signal);
}

export function createConversation(body: {projectId: string; providerId?: string | null; title?: string | null},
                                   signal?: AbortSignal): Promise<Conversation> {
    return request<Conversation>('/api/conversations', body, undefined, signal);
}

export function getConversation(conversationId: string, signal?: AbortSignal): Promise<Conversation> {
    return request<Conversation>(`/api/conversations/${enc(conversationId)}`, undefined, undefined, signal);
}

/**
 * Sets the conversation's default model and thinking level. PUT replaces both, so `null` is a real value:
 * "go back to the CLI's default". It affects the next submit only — a queued run keeps its frozen choice.
 */
export function updateConversationExecution(conversationId: string,
                                            body: {modelId: string | null; thoughtLevel: string | null},
                                            signal?: AbortSignal): Promise<Conversation> {
    return request<Conversation>(`/api/conversations/${enc(conversationId)}/execution`, body, undefined, signal,
        'PUT');
}

/** The models and thinking levels the provider's own protocol reported; empty before the first run. */
export function providerCatalog(providerId: string, projectId?: string | null, modelId?: string | null,
                                signal?: AbortSignal): Promise<ProviderCatalog> {
    const query = new URLSearchParams();
    if (projectId) query.set('projectId', projectId);
    if (modelId) query.set('modelId', modelId);
    const suffix = query.toString();
    return request<ProviderCatalog>(
        `/api/providers/${enc(providerId)}/catalog${suffix ? `?${suffix}` : ''}`, undefined, undefined, signal);
}

/** The receipt of a discovery request; progress is read back through {@link providerCatalog}. */
export type CatalogRefresh = S['CatalogRefreshView'];

/**
 * Asks the provider to observe its CLI again for one project context.
 *
 * <p>202 means the discovery started (or was merged into a running one); it is not a promise that the
 * catalog is ready. A live run in the same project answers WAITING rather than competing for the writer.
 */
export function refreshProviderCatalog(providerId: string,
                                       body: {projectId: string; requestedModelId?: string | null},
                                       signal?: AbortSignal): Promise<CatalogRefresh> {
    const chosen: {projectId: string; requestedModelId?: string} = {projectId: body.projectId};
    if (body.requestedModelId) chosen.requestedModelId = body.requestedModelId;
    return request<CatalogRefresh>(`/api/providers/${enc(providerId)}/catalog/refresh`, chosen, undefined,
        signal);
}

/**
 * The one way a message becomes a run. `Idempotency-Key` is the replay authority: a retried submit is
 * the same run, so the caller must keep the key until the answer arrives.
 *
 * <p>`attachmentIds` is the frozen, user-ordered list; the admission transaction binds exactly that
 * order. Text may be empty when the list is not, and an empty turn is refused by the server.
 */
export function submitMessage(conversationId: string,
                              text: string,
                              execution: {requestedModelId?: string | null; approvalMode?: string | null;
                                  thoughtLevel?: string | null; selectionRevision?: number | null},
                              attachmentIds: string[],
                              key: string, signal?: AbortSignal): Promise<Admitted> {
    // Only the fields the user actually chose travel: an absent value means "the CLI's own default",
    // and sending `null` would freeze a guess instead. The revision is different: 0 is a value, so it is
    // included whenever it is a number. The thought level is the third case: an empty string can be a real
    // provider token, so it is kept while `null` (not specified) stays absent — see execution-request.mjs.
    const chosen = executionRequestFields(execution) as NonNullable<S['SubmitMessageRequest']['execution']>;
    // The list always travels, possibly empty: the admission transaction binds exactly this order, and an
    // absent field would turn "no attachments" into a null the server has to interpret. An empty turn is
    // still refused, because the text is then required.
    const body: S['SubmitMessageRequest'] = {text, execution: chosen, attachmentIds};
    return request<Admitted>(`/api/conversations/${enc(conversationId)}/messages`, body, key, signal);
}

/** The limits and allowlist the server owns: sizes, kinds and how many files one message may carry. */
export function attachmentPolicy(signal?: AbortSignal): Promise<AttachmentPolicy> {
    return request<AttachmentPolicy>('/api/attachment-policy', undefined, undefined, signal);
}

/**
 * Uploads one file as a draft of this conversation and returns the stored row.
 *
 * <p>`key` is the request's own idempotency key, so a retry of the same bytes under the same key replays
 * the stored draft instead of creating a second one. The id travels to submit, never a path.
 */
export function uploadAttachment(conversationId: string, file: Blob, key: string,
                                 onProgress?: (progress: number) => void,
                                 signal?: AbortSignal): Promise<Attachment> {
    return upload<Attachment>(`/api/conversations/${enc(conversationId)}/attachments`, file, key,
        onProgress, signal);
}

/**
 * Reads one attachment's metadata — the contract's own `AttachmentView`, never a copy of it.
 *
 * <p>This is the one proof a page can get that a stored draft still exists: the route answers 404 for
 * another conversation's id, an id this actor may not see, and no row at all, so a success is the only
 * answer that says "the bytes behind this id are still here". The bytes themselves stay on their own
 * route; nothing here names a path.
 */
export function readAttachment(conversationId: string, attachmentId: string,
                               signal?: AbortSignal): Promise<Attachment> {
    return request<Attachment>(`/api/conversations/${enc(conversationId)}/attachments/${enc(attachmentId)}`,
        undefined, undefined, signal);
}

/** Drops one unbound draft. 204 also means "already deleted"; a bound attachment answers 409 and stays. */
export function deleteAttachment(conversationId: string, attachmentId: string,
                                 signal?: AbortSignal): Promise<void> {
    return request<void>(`/api/conversations/${enc(conversationId)}/attachments/${enc(attachmentId)}`,
        undefined, undefined, signal, 'DELETE');
}

/**
 * The authenticated bytes of one attachment, resolved by the server from the id.
 *
 * <p>Same-origin and CSP-allowed, so an `<img>`/`<a href>` can use it directly and the session cookie
 * travels with it. No storage path is ever constructed on this side.
 */
export function attachmentContentUrl(conversationId: string, attachmentId: string): string {
    return `/api/conversations/${enc(conversationId)}/attachments/${enc(attachmentId)}/content`;
}

export function getRun(runId: string, signal?: AbortSignal): Promise<Run> {
    return request<Run>(`/api/runs/${enc(runId)}`, undefined, undefined, signal);
}

export function stopRun(runId: string, signal?: AbortSignal): Promise<{runId: string; status: string}> {
    return request<{runId: string; status: string}>(`/api/runs/${enc(runId)}/stop`, {}, undefined, signal);
}

/**
 * Answers one open decision, once, with the whole answer (`{answer: ...}` is the request body).
 *
 * <p>`answer` is typed rather than `unknown` because the page must not be able to send a bare string or a
 * partial form: those are refused by the server and would surface as an unexplainable 400.
 */
export function answerDecision(decisionId: string, answer: DecisionAnswerInput, signal?: AbortSignal): Promise<DecisionAnswer> {
    return request<DecisionAnswer>(`/api/decisions/${enc(decisionId)}/answer`, {answer}, undefined, signal);
}

/**
 * The latest CPU/memory/volume sample. Read-only, and it answers 200 even before the runner ever sampled:
 * `stale=true` with no `sampledAt` is the honest answer, not a 404 the card would have to guess about.
 */
export function serverStatus(signal?: AbortSignal): Promise<ServerStatus> {
    return request<ServerStatus>('/api/diagnostics/server', undefined, undefined, signal);
}

export function listProviders(signal?: AbortSignal): Promise<Provider[]> {
    return request<{providers: Provider[]}>('/api/providers', undefined, undefined, signal)
        .then(page => page.providers);
}

/**
 * The queue as the server commits it: `paused` is the human decision, `ready` says the restart's
 * inventory of previous runs has been read. They are reported separately because a restart is paused in
 * both cases, and a page that only knew "paused" could not tell "waiting for the user" from "still
 * reading what the last process left behind".
 */
export function queueState(signal?: AbortSignal): Promise<QueueState> {
    return request<QueueState>('/api/queue', undefined, undefined, signal);
}

/**
 * The one way to continue the queue. Nothing else — not sending a message, not a poll — resumes it.
 * Answers 409 STATE_CONFLICT while the startup inventory is unreadable; the caller surfaces that as
 * "not yet", never as "already continuing".
 */
export function resumeQueue(signal?: AbortSignal): Promise<QueueState> {
    return request<QueueState>('/api/queue/resume', {}, undefined, signal);
}

/** The conversation's single read: parents, recent runs, the timeline, open questions, per-run cursors. */
export function conversationSnapshot(conversationId: string, limit = 50, signal?: AbortSignal): Promise<Snapshot> {
    return request<Snapshot>(`/api/conversations/${enc(conversationId)}/events?limit=${limit}`,
        undefined, undefined, signal);
}

export function conversationHistory(conversationId: string, before?: number | null,
                                   limit = 50, signal?: AbortSignal): Promise<MessagePage> {
    const query = before === null || before === undefined ? `limit=${limit}` : `before=${before}&limit=${limit}`;
    return request<MessagePage>(`/api/conversations/${enc(conversationId)}/history?${query}`,
        undefined, undefined, signal);
}

/**
 * One bounded page of one run's stored events. Used only when a person expands an old turn.
 *
 * <p>`after` is the last revision already held; the response's `nextAfter` is the next cursor. The route
 * answers a finite page, so history must not be read through the SSE endpoint (which keeps polling a
 * finished run and is limited per actor). `complete` means: no more events and the run is closed.
 */
export function runEventsPage(conversationId: string, runId: string, after = 0, limit = 100,
                              signal?: AbortSignal): Promise<RunEventPage> {
    return request<RunEventPage>(
        `/api/conversations/${enc(conversationId)}/runs/${enc(runId)}/events?after=${after}&limit=${limit}`,
        undefined, undefined, signal);
}

/**
 * Tails one run from `after` (a revision). The stream replays what is already stored before it starts
 * polling, so a reconnect never waits one interval to learn where it was.
 */
export async function tailRun(conversationId: string, runId: string, after: number, signal: AbortSignal,
                              onFrame: (frame: RunFrame) => void, onOpen: () => void = () => {}): Promise<void> {
    const query = `runId=${enc(runId)}&after=${after}`;
    const response = await fetch(`/api/conversations/${enc(conversationId)}/events?${query}`, {
        credentials: 'same-origin',
        signal,
        headers: {Accept: 'text/event-stream'},
    });
    if (response.status === 401) window.dispatchEvent(new Event('console-auth-expired'));
    if (!response.ok || !response.body
        || !response.headers.get('Content-Type')?.startsWith('text/event-stream')) {
        throw new Error(response.status === 404 ? 'NOT_FOUND' : 'STREAM_UNAVAILABLE');
    }
    onOpen();
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';
    try {
        while (!signal.aborted) {
            const next = await reader.read();
            if (next.done) break;
            buffer += decoder.decode(next.value, {stream: true});
            if (buffer.length > 262_144) throw new Error('STREAM_OVERRUN');
            let boundary: number;
            while ((boundary = buffer.indexOf('\n')) >= 0) {
                const line = buffer.slice(0, boundary).replace(/\r$/, '');
                buffer = buffer.slice(boundary + 1);
                if (!line.startsWith('data:')) continue;
                const parsed = JSON.parse(line.slice(5).trim()) as RunFrame;
                if (!parsed?.eventId || typeof parsed.revision !== 'number') throw new Error('STREAM_INVALID');
                onFrame(parsed);
            }
        }
    } finally {
        await reader.cancel().catch(() => {});
        reader.releaseLock();
    }
}

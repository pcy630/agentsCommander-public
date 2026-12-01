import type {components} from '../api/generated/contracts';

/** The server-owned limits this module reads; the rest of `AttachmentPolicyView` is irrelevant here. */
export interface AttachmentPolicy {
    maxFilesPerMessage: number;
    maxFileBytes: number;
    maxMessageBytes: number;
    maxImageBytes: number;
    imageMimeTypes: string[];
    fileExtensions: string[];
}

export type AttachmentKind = 'image' | 'file' | 'archive';

export type DraftStatus = 'uploading' | 'ready' | 'failed';

/** One file chosen for one message; `key` is the caller's identity for this upload attempt. */
export interface DraftPick {
    key: string;
    file: {name: string; size: number; type: string};
}

/** One card in the tray. Pure data: the bytes live in the page, never in this list. */
export interface AttachmentDraft {
    key: string;
    name: string;
    size: number;
    kind: AttachmentKind;
    status: DraftStatus;
    /** 0..1 as the transport reported it. */
    progress: number;
    /** The server's id once the upload was stored; null while uploading or after a failure. */
    attachmentId: string | null;
    /** The failure text shown on a failed card; null while uploading and once ready. */
    error: string | null;
    contentType: string;
}

/** Why one picked file did not become a draft; `count` is the per-message cap. */
export interface AttachmentRejection {
    name: string;
    reason: 'size' | 'type' | 'empty' | 'count' | 'message-total' | 'image-total';
}

export interface AttachmentAddResult {
    drafts: AttachmentDraft[];
    rejected: AttachmentRejection[];
}

/** What the frozen intent keeps about one ready attachment, in user order. */
export interface AttachmentSummary {
    attachmentId: string;
    fileName: string;
    sizeBytes: number;
    mime: string;
    kind: AttachmentKind;
}

export type SendReason = 'empty' | 'uploading' | 'failed' | 'count' | 'message-total' | 'image-total' | 'policy';

/** sessionStorage-shaped storage; the module only reads and writes strings. */
export interface AttachmentStorage {
    getItem(key: string): string | null;
    setItem(key: string, value: string): void;
    removeItem(key: string): void;
}

/**
 * One attachment as it survives a reload: the server's id and what the card shows.
 *
 * <p>Deliberately no `File`, Blob, bytes or preview URL: those live only in the page that chose them.
 */
export interface StoredAttachment {
    attachmentId: string;
    name: string;
    sizeBytes: number;
    kind: AttachmentKind;
    contentType: string;
}

/** The whole session-storage value of one conversation: metadata only, locked to this module's version. */
export interface AttachmentDraftEntry {
    version: number;
    conversationId: string;
    savedAt: number;
    expiresAt: number;
    drafts: StoredAttachment[];
}

/** How a slot is written and read back; every value has a fallback, so a policy read failure is not fatal. */
export interface DraftPersistenceOptions {
    /** The caller's clock in epoch milliseconds, so an expiry decision is reproducible in a test. */
    now?: number;
    /** The server's draft lifetime; this module's own 24h fallback is used when the policy is unknown. */
    ttlSeconds?: number;
    /** The server's per-message cap; a tray beyond it could never be sent, so it is not restored. */
    maxFiles?: number;
}

/** The contract's own attachment record: the probe reads it back, it does not invent a second shape. */
export type ProbedAttachment = components['schemas']['AttachmentView'];

/** One probe's answer: the server's record, or the failure that left the card unconfirmed. */
export type ProbeAnswer =
    | {ok: true; attachment: ProbedAttachment}
    | {ok: false; cause: unknown};

/** Which conversation a probe belongs to, and the generation the page was on when it was issued. */
export interface ProbeTicket {
    conversationId: string;
    generation: number;
}

/** The page's probe generation; a ticket from an older conversation is not accepted. */
export interface ProbeGuard {
    /** Notes the conversation now on screen; re-entering the same one does not start a generation. */
    enter(conversationId: string): number;
    /** A ticket for one probe batch, naming the conversation the reads are about. */
    begin(): ProbeTicket;
    /** Whether an answer issued under `ticket` may still write the tray. */
    accepts(ticket: ProbeTicket | null | undefined): boolean;
}

/** The card one successful probe confirms, or null when the server says the draft is gone. */
export declare function probedDraft(draft: AttachmentDraft,
                                    attachment: ProbedAttachment | null | undefined,
                                    options?: {now?: number}): AttachmentDraft | null;
/** The tray after one probe answer; the same array means "nothing may be written". */
export declare function applyProbe(drafts: AttachmentDraft[], expected: AttachmentDraft | null | undefined,
                                   answer: ProbeAnswer | null | undefined,
                                   options?: {now?: number}): AttachmentDraft[];
/** The generation guard for restore probes: switching conversations voids answers still in flight. */
export declare function createProbeGuard(): ProbeGuard;

export declare function extensionOf(name: string | null | undefined): string;
export declare function isImageFile(file: {name?: string; type?: string} | null | undefined,
                                     policy: AttachmentPolicy | null | undefined): boolean;
export declare function fileKind(file: {name?: string; type?: string} | null | undefined,
                                  policy: AttachmentPolicy | null | undefined): AttachmentKind;
export declare function validateFile(file: {name?: string; size?: number; type?: string} | null | undefined,
                                      policy: AttachmentPolicy | null | undefined):
    {ok: true} | {ok: false; reason: 'size' | 'type' | 'empty'};
export declare function addFiles(drafts: AttachmentDraft[] | null | undefined,
                                  picks: DraftPick[] | null | undefined,
                                  policy: AttachmentPolicy | null | undefined): AttachmentAddResult;
export declare function markProgress(drafts: AttachmentDraft[], key: string, progress: number): AttachmentDraft[];
export declare function markReady(drafts: AttachmentDraft[], key: string,
                                  attachment: {attachmentId?: string} | null | undefined): AttachmentDraft[];
export declare function markFailed(drafts: AttachmentDraft[], key: string, message: string): AttachmentDraft[];
export declare function removeDraft(drafts: AttachmentDraft[], key: string): AttachmentDraft[];
export declare function removeByIds(drafts: AttachmentDraft[], ids: Array<string | null | undefined>):
    AttachmentDraft[];
export declare function replaceDraft(drafts: AttachmentDraft[], key: string, draft: AttachmentDraft): AttachmentDraft[];
export declare function readyIds(drafts: AttachmentDraft[]): string[];
export declare function canSend(text: string, drafts: AttachmentDraft[], policy: AttachmentPolicy | null | undefined):
    {ok: true} | {ok: false; reason: SendReason};
export declare function attachmentSummary(drafts: AttachmentDraft[]): AttachmentSummary[];
/** The design's suggested 24h, used only when the server's `draftTtlSeconds` could not be read. */
export declare const DRAFT_TTL_SECONDS: number;
/** The serializable slot of one conversation; null when there is no ready card to remember. */
export declare function draftEntry(drafts: AttachmentDraft[] | null | undefined,
                                   options: {conversationId: string} & DraftPersistenceOptions):
    AttachmentDraftEntry | null;
/** The ready cards one stored value describes; expired, foreign or unreadable values answer no cards. */
export declare function restoreDrafts(raw: string | null | undefined,
                                      options: {conversationId: string} & DraftPersistenceOptions):
    AttachmentDraft[];
/** The live tray plus restored ready cards the page does not already hold; live cards win. */
export declare function mergeDrafts(drafts: AttachmentDraft[] | null | undefined,
                                    restored: AttachmentDraft[] | null | undefined): AttachmentDraft[];
/** Writes (or forgets) one conversation's slot; returns whether it changed and never throws. */
export declare function saveDrafts(storage: AttachmentStorage | null | undefined, conversationId: string,
                                   drafts: AttachmentDraft[] | null | undefined,
                                   options?: DraftPersistenceOptions): boolean;
/** The cards to restore after a reload; an unreadable or expired slot is forgotten and answers []. */
export declare function loadDrafts(storage: AttachmentStorage | null | undefined, conversationId: string,
                                   options?: DraftPersistenceOptions): AttachmentDraft[];
/** Forgets one conversation's slot, answering whether there was one. */
export declare function clearDrafts(storage: AttachmentStorage | null | undefined,
                                    conversationId: string): boolean;
export declare function formatBytes(bytes: number): string;

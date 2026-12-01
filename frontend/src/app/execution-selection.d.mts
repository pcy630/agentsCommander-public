/** One model or thinking level, structurally the contract's CatalogEntry. */
export interface SelectionCatalogEntry {
    id: string;
    label: string;
    description?: string | null;
    isDefault: boolean;
    /** Present on model entries only: that model's own levels, never a provider-wide union. */
    thoughtLevels?: SelectionCatalogEntry[] | null;
}

/**
 * The part of ProviderCatalogView this module reads.
 *
 * <p>Answers are matched to a model: READY carrying the context default's levels is not an observation
 * of the selected model, so `effortKnownFor` requires the entry itself.
 */
export interface SelectionCatalog {
    state: 'NOT_OBSERVED' | 'LOADING' | 'READY' | 'FAILED' | 'WAITING';
    stale?: boolean;
    error?: string | null;
    modelId?: string | null;
    models: SelectionCatalogEntry[];
    thoughtLevels: SelectionCatalogEntry[];
    observedAt?: string | null;
}

/** The conversation facts the draft depends on; the rest of ConversationView is irrelevant here. */
export interface SelectionConversation {
    modelId?: string | null;
    thoughtLevel?: string | null;
    executionState: 'LEGACY' | 'EDITABLE' | 'LOCKED';
    executionRevision: number;
}

/** What the user has on screen before sending: an explicit choice, or undefined for "not chosen". */
export interface ExecutionSelection {
    modelId?: string | null;
    thoughtLevel?: string | null;
    approvalMode?: string | null;
    catalog?: SelectionCatalog | null;
}

export interface ExecutionDraft {
    /** LOCKED: the model/effort chips are presentation only; approval still travels per message. */
    readOnly: boolean;
    requestedModelId: string | null;
    /** `null` = not specified; `''` is a real provider token and is kept exactly. */
    thoughtLevel: string | null;
    approvalMode: string | null;
    /** null for LEGACY, whose old semantics have no revision and must not start needing one. */
    selectionRevision: number | null;
    /** The levels were actually observed for this model; false means the value is not confirmed. */
    effortKnown: boolean;
    sendable: boolean;
    problem: string | null;
    /** Which of the five reasons `problem` states, so a page or a test need not match prose. */
    problemCode: 'NO_MODELS' | 'NO_MODELS_STALE' | 'MODEL_UNKNOWN' | 'EFFORT_UNKNOWN' | 'EFFORT_UNSPECIFIED'
        | null;
}

export interface FrozenExecution {
    requestedModelId: string | null;
    thoughtLevel: string | null;
    approvalMode: string | null;
    selectionRevision: number | null;
}

export type CatalogPhase = 'ready' | 'loading' | 'waiting' | 'failed' | 'unobserved' | 'stale';

export declare function effortOptionsFor(catalog: SelectionCatalog | null | undefined,
                                          modelId: string | null | undefined): SelectionCatalogEntry[];

/** `observed-empty` is a successful observation that named zero models; it is not "unobserved". */
export type CatalogEmptiness = 'observed-empty' | 'models' | 'unobserved';

export declare function catalogPhase(catalog: SelectionCatalog | null | undefined): CatalogPhase;

export declare function modelCatalogEmptiness(catalog: SelectionCatalog | null | undefined): CatalogEmptiness;

/** A display name for one effort token; `null` when nothing is chosen. Never used as the wire value. */
export declare function effortLabel(thoughtLevel: string | null | undefined,
                                    options: {id: string; label?: string}[] | null | undefined): string | null;

/** `'YYYY-MM-DD HH:mm'` in UTC, or null when no readable observation time was reported. */
export declare function observedAtMinute(observedAt: string | null | undefined): string | null;

export declare function executionDraft(conversation: SelectionConversation,
                                        selection?: ExecutionSelection): ExecutionDraft;

export declare function freezeExecution(draft: ExecutionDraft | null | undefined): Readonly<FrozenExecution>;

export declare function nextCatalogRequest(conversation: SelectionConversation | null | undefined,
                                           catalog: SelectionCatalog | null | undefined,
                                           options?: {retry?: boolean}):
    {poll: boolean; refresh: boolean; refreshModelId: string | null};

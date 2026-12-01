/**
 * What the first message of a new conversation will freeze, derived from what the CLI actually reported.
 *
 * <p>A model's thinking levels belong to that model: the provider's top-level list is the context
 * default's, not a menu every model accepts. The console therefore never builds a union — choosing a
 * model only offers what that model declared, and an effort the new model does not list is dropped
 * instead of being sent and refused.
 *
 * <p>Everything here is a pure function of the server's rows. The page owns the selection; this module
 * decides what such a selection means, so the same decisions are exercised by Node tests rather than
 * re-described in a component.
 */

/** The value an absent choice has in the API: "the provider's own default". */
const NONE = null;

/**
 * The levels to offer for one model.
 *
 * <p>An absent nested list is unknown unless the top-level list belongs to this exact model or the
 * context's confirmed default. An explicit empty nested list means confirmed "unsupported".
 */
export function effortOptionsFor(catalog, modelId) {
    if (!catalog) return [];
    const id = modelId || NONE;
    const top = Array.isArray(catalog.thoughtLevels) ? catalog.thoughtLevels : [];
    if (!id) return top.slice();
    const models = Array.isArray(catalog.models) ? catalog.models : [];
    const entry = models.find(model => model && model.id === id);
    if (!entry) return [];
    if (Array.isArray(entry.thoughtLevels)) return entry.thoughtLevels.slice();
    return entry.isDefault && (!catalog.modelId || catalog.modelId === id) ? top.slice() : [];
}

/**
 * Whether this observation actually listed any model.
 *
 * <p>`READY` with an empty `models` array is a fact the CLI reported: it answered, and it named nothing we
 * may run. That is a different state from "nothing has been observed yet", from a failed discovery and
 * from "a live run owns the project", and each of them has its own explanation and its own recovery. Only
 * an observation counts as evidence here; `stale` still is one (it is an older answer, not a missing one).
 *
 * @returns `'observed-empty'` when the answer carried zero models, `'models'` when it carried some, and
 *          `'unobserved'` for every state that has no successful answer to read
 */
export function modelCatalogEmptiness(catalog) {
    const phase = catalogPhase(catalog);
    if (phase !== 'ready' && phase !== 'stale') return 'unobserved';
    const models = Array.isArray(catalog?.models) ? catalog.models : [];
    return models.length === 0 ? 'observed-empty' : 'models';
}

/**
 * The one phase the chips speak in.
 *
 * <p>`stale` is READY whose last successful observation is past the server's cache TTL: the list is
 * still usable but the page must not present it as current. A failed refresh does not erase the last
 * list, so FAILED is its own phase rather than a flavour of stale.
 */
export function catalogPhase(catalog) {
    if (!catalog) return 'unobserved';
    switch (catalog.state) {
        case 'LOADING':
            return 'loading';
        case 'WAITING':
            return 'waiting';
        case 'FAILED':
            return 'failed';
        case 'READY':
            return catalog.stale ? 'stale' : 'ready';
        default:
            return 'unobserved';
    }
}

/** The model entry this catalog carries levels for, or null when the answer is about the context default. */
function modelEntry(catalog, modelId) {
    if (!catalog || !modelId) return null;
    const models = Array.isArray(catalog.models) ? catalog.models : [];
    return models.find(model => model && model.id === modelId) ?? null;
}

/** Why a draft cannot be sent, in the one place both the button and the reason read it. */
const PROBLEMS = Object.freeze({
    NO_MODELS: '这个 Provider 已观察过，但没有报告任何可用模型；请检查运行主机上的模型配置，重新读取后再发送。',
    NO_MODELS_STALE: '上次读取的模型清单已经过期，当时没有报告任何可用模型；请检查运行主机上的模型配置，重新读取后再发送。',
    MODEL_UNKNOWN: '请选择已确认的具体模型；无法确认 CLI 默认模型。',
    EFFORT_UNKNOWN: '尚未确认这个模型的思考强度，请重新读取 CLI 能力。',
    EFFORT_UNSPECIFIED: '请选择具体思考强度；无法确认 CLI 默认强度。',
});

/**
 * When the observation happened, to the minute and explicitly in UTC.
 *
 * <p>A stale (or old-but-usable) directory is only honest if the page can say when it was read; a localised
 * time would differ per reader and make the same stored fact look like two different ones.
 *
 * @returns `'YYYY-MM-DD HH:mm'`, or null when no readable time was reported
 */
export function observedAtMinute(observedAt) {
    const at = typeof observedAt === 'string' ? Date.parse(observedAt) : NaN;
    if (!Number.isFinite(at)) return null;
    return new Date(at).toISOString().slice(0, 16).replace('T', ' ');
}

/**
 * The execution a send would carry, plus the facts the chips need to explain it.
 *
 * <ul>
 *   <li>LOCKED: model and effort come from the conversation; only approval is per message. `readOnly`
 *       is the explicit marker the header renders, and no editable draft is produced.</li>
 *   <li>LEGACY: unchanged behaviour. The conversation's stored defaults apply server-side, so the
 *       body carries neither model/effort nor a revision.</li>
 *   <li>EDITABLE: the selection is the draft. Its revision is the conversation's, and an effort the
 *       selected model does not offer is dropped. Confirmed defaults become concrete values.</li>
 * </ul>
 *
 * <p>`effortKnown` says whether the levels were actually observed for this model. It is false while
 * discovery is pending or failed, which is what lets the page say "unconfirmed" instead of presenting a
 * default as the frozen value.
 */
export function executionDraft(conversation, selection = {}) {
    const source = conversation ?? {};
    const state = source.executionState ?? 'LEGACY';
    const revision = typeof source.executionRevision === 'number' ? source.executionRevision : 0;
    const approvalMode = selection.approvalMode || NONE;

    if (state === 'LOCKED') {
        return {
            readOnly: true,
            requestedModelId: source.modelId || NONE,
            // `??`, not `||`: a provider may name its default effort with the empty string, and that is a
            // frozen value to display, not a missing one.
            thoughtLevel: source.thoughtLevel ?? NONE,
            approvalMode,
            selectionRevision: revision,
            effortKnown: true,
            sendable: true,
            problem: null,
            problemCode: null,
        };
    }

    if (state === 'LEGACY') {
        return {
            readOnly: false,
            requestedModelId: NONE,
            thoughtLevel: NONE,
            approvalMode,
            selectionRevision: NONE,
            effortKnown: false,
            sendable: true,
            problem: null,
            problemCode: null,
        };
    }

    const catalog = selection.catalog ?? NONE;
    const chosenModel = selection.modelId !== undefined
        ? (selection.modelId || NONE)
        : (source.modelId || NONE);
    const modelId = chosenModel ?? defaultId(catalog?.models);
    const options = effortOptionsFor(catalog, modelId);
    const chosen = selection.thoughtLevel !== undefined
        ? (selection.thoughtLevel ?? NONE)
        : (source.thoughtLevel ?? NONE);
    const thoughtLevel = chosen !== null && options.some(option => option.id === chosen)
        ? chosen : defaultId(options);
    const effortKnown = effortKnownFor(catalog, modelId);
    const modelKnown = modelEntry(catalog, modelId) !== null;
    // An observed but empty directory is not "choose a model from the list": there is no list, so the
    // reason has to name the directory itself instead of sending the person into an empty menu. A stale
    // empty directory is still an observation — it just also has to say how old it is.
    const emptiness = modelCatalogEmptiness(catalog);
    const problemCode = emptiness === 'observed-empty'
        ? (catalogPhase(catalog) === 'stale' ? 'NO_MODELS_STALE' : 'NO_MODELS')
        : !modelKnown ? 'MODEL_UNKNOWN'
            : !effortKnown ? 'EFFORT_UNKNOWN'
                : options.length > 0 && thoughtLevel === null ? 'EFFORT_UNSPECIFIED' : null;
    return {
        readOnly: false,
        requestedModelId: modelId,
        thoughtLevel,
        approvalMode,
        selectionRevision: revision,
        effortKnown,
        sendable: problemCode === null,
        problem: problemCode === null ? null : PROBLEMS[problemCode],
        problemCode,
    };
}

/** True only when an observation exists for this model (or for the context default when none is chosen). */
function effortKnownFor(catalog, modelId) {
    const phase = catalogPhase(catalog);
    if (phase !== 'ready' && phase !== 'stale') return false;
    const entry = modelEntry(catalog, modelId);
    return entry !== null && (Array.isArray(entry.thoughtLevels)
        || (Array.isArray(catalog.thoughtLevels) && catalog.thoughtLevels.length > 0
            && entry.isDefault && (!catalog.modelId || catalog.modelId === modelId)));
}

/**
 * How one effort token is named on screen.
 *
 * <p>It is display-only: the token that is sent stays exactly what the provider declared. The empty string is
 * a real token some providers use for "their own default", so it must never render as a blank chip (and must
 * never be confused with `null`, which means "not specified" and is the caller's job to word).
 *
 * @returns null when nothing is chosen, otherwise the entry's own label or a readable token
 */
export function effortLabel(thoughtLevel, options) {
    if (thoughtLevel === null || thoughtLevel === undefined) return null;
    const hit = (Array.isArray(options) ? options : [])
        .find(option => option && option.id === thoughtLevel);
    if (hit && typeof hit.label === 'string' && hit.label.length > 0) return hit.label;
    return thoughtLevel.length === 0 ? 'Provider 默认' : thoughtLevel;
}

/** A default is concrete only when the observation names exactly one. */
function defaultId(entries) {
    const defaults = Array.isArray(entries) ? entries.filter(entry => entry?.isDefault) : [];
    return defaults.length === 1 ? defaults[0].id : NONE;
}

/**
 * The submit body, stripped of presentation-only fields and frozen before the first attempt.
 *
 * <p>A retry re-sends this exact object (the submit-intent machinery persists it), so it must hold
 * values, not references into React state.
 */
export function freezeExecution(draft) {
    return Object.freeze({
        requestedModelId: draft?.requestedModelId ?? NONE,
        thoughtLevel: draft?.thoughtLevel ?? NONE,
        approvalMode: draft?.approvalMode ?? NONE,
        selectionRevision: typeof draft?.selectionRevision === 'number' ? draft.selectionRevision : NONE,
    });
}

/**
 * What the page should do with the catalog it just read.
 *
 * <p>Only a new conversation asks: LEGACY keeps the old read-only list, and LOCKED has nothing left to
 * choose. NOT_OBSERVED starts a discovery; LOADING/WAITING mean one is under way (WAITING means a live
 * run owns the project and discovery did not compete, so polling is the only honest move). FAILED is
 * terminal until the user retries — an automatic loop would hammer a provider that just refused.
 */
export function nextCatalogRequest(conversation, catalog, {retry = false} = {}) {
    const state = conversation?.executionState ?? 'LEGACY';
    if (state !== 'EDITABLE') return {poll: false, refresh: false, refreshModelId: NONE};
    // No answer yet: the first GET is still in flight.
    if (!catalog) return {poll: false, refresh: false, refreshModelId: NONE};
    const phase = catalogPhase(catalog);
    if (phase === 'unobserved' || retry) return {poll: false, refresh: true, refreshModelId: conversation.modelId || NONE};
    if (phase === 'loading' || phase === 'waiting') return {poll: true, refresh: false, refreshModelId: NONE};
    return {poll: false, refresh: false, refreshModelId: NONE};
}

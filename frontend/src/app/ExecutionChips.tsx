import * as core from '../api/core';
import {Menu} from './Menu';
import {effortLabel, effortOptionsFor, executionDraft, modelCatalogEmptiness, observedAtMinute}
    from './execution-selection.mjs';
import type {CatalogPhase, ExecutionSelection} from './execution-selection.mjs';

/** The sentence under a locked pair: the design's wording, not a paraphrase. */
const LOCKED_NOTE = '当前会话的模型和思考强度已固定，新建会话可修改';

/**
 * Menu ids are a display concern, the tokens are the protocol's.
 *
 * <p>A provider may name its default effort with the **empty string**, so "nothing chosen" cannot itself use
 * `''` as a menu id: the two would be the same value in the picker. Every real token therefore travels under a
 * prefix, and the `-` entry means "not specified". The prefix is stripped before the value leaves this file,
 * so what is stored, frozen and sent is still the exact original token.
 */
const NOTHING = '-';
const tokenKey = (id: string) => `=${id}`;
const keyToken = (key: string) => (key.startsWith('=') ? key.slice(1) : null);

/**
 * The two choices that belong to the conversation rather than to one message (defect 2).
 *
 * <p>On a new conversation they are a draft until the first message is admitted: the selection lives in
 * `App`, the answer about what the CLI can run is the provider's own, and the two meet in
 * `execution-selection.mjs`. A legacy conversation keeps the old rules — every change is a PUT and takes
 * effect next turn. A locked one is read-only and says so; no PUT is attempted because the server would
 * refuse it, and after a successful admission the row arrives already locked.
 *
 * <p>The effort list is the selected model's own; the provider's context list is only a fallback when
 * that model reported none. A model that explicitly declares no levels says "unsupported" instead of
 * offering another model's values.
 *
 * <p>Two states are not choices at all and get their own sentence instead of a menu: a conversation whose
 * executor left the registry (nothing may be sent or written), and an observation that succeeded while
 * naming zero models (there is nothing to pick, so the empty menu would be a dead end).
 */
export function ExecutionChips({conversation, catalog, phase, selection, busy, problem, unavailable,
                                   onSelectModel, onSelectLevel, onRefresh}: {
    conversation: core.Conversation;
    catalog: core.ProviderCatalog | null;
    phase: CatalogPhase;
    selection: ExecutionSelection;
    busy: boolean;
    /** Discovery's own failure/timeout text; null while it is progressing or done. */
    problem: string | null;
    /** Non-null when this conversation's provider is no longer in the deployment's registry. */
    unavailable: string | null;
    onSelectModel: (modelId: string | null) => void;
    onSelectLevel: (thoughtLevel: string | null) => void;
    onRefresh: () => void;
}) {
    const draft = executionDraft(conversation, {...selection, catalog});
    const locked = conversation.executionState === 'LOCKED';
    const legacy = conversation.executionState === 'LEGACY';
    const models = catalog?.models ?? [];
    // Legacy keeps the provider's context list, exactly as before the per-model observations.
    const options = legacy ? (catalog?.thoughtLevels ?? []) : effortOptionsFor(catalog, draft.requestedModelId);
    const modelListed = !draft.requestedModelId || models.some(model => model.id === draft.requestedModelId);
    const observing = !legacy && (phase === 'unobserved' || phase === 'loading' || phase === 'waiting');
    const retryable = !legacy && (phase === 'failed' || phase === 'stale' || phase === 'waiting');
    const observed = Boolean(catalog?.observedAt);
    const levelsKnown = legacy ? observed : draft.effortKnown;
    const effortUnsupported = !legacy && levelsKnown && modelListed && options.length === 0;
    // Legacy is deliberately excluded: its stored defaults are not redefined by this wording.
    const noModels = !legacy && modelCatalogEmptiness(catalog) === 'observed-empty';
    // A stale observation is still an observation; it only has to say that it is old.
    const noModelsAt = noModels && phase === 'stale' ? observedAtMinute(catalog?.observedAt) : null;

    if (unavailable) {
        return <>
            <StaticChip text={draft.requestedModelId ?? '不可用'} title="这个会话的执行器已不在本部署中"/>
            {draft.thoughtLevel !== null
                && <StaticChip text={effortLabel(draft.thoughtLevel, catalog?.thoughtLevels) ?? 'Provider 默认'}
                               title="这个会话已固定的思考强度"/>}
            <span className="conversation-sub" style={{whiteSpace: 'normal', maxWidth: '24em'}}>{unavailable}</span>
        </>;
    }

    if (locked) {
        return <>
            <StaticChip text={draft.requestedModelId ?? 'CLI 默认'} title="这一会话的模型已固定"/>
            <StaticChip text={effortLabel(draft.thoughtLevel, catalog?.thoughtLevels) ?? 'CLI 默认'}
                        title="这一会话的思考强度已固定"/>
            <span className="conversation-sub" style={{whiteSpace: 'normal', maxWidth: '20em'}}>{LOCKED_NOTE}</span>
        </>;
    }

    if (noModels) {
        return <>
            <StaticChip text={noModelsAt ? '已观察但无可用模型 · 清单已过期' : '已观察但无可用模型'}
                        title="CLI 已经回应，但没有报告任何可用模型"/>
            <StaticChip text="无可用思考强度" title="没有可选模型，无法确定思考强度"/>
            <button className="text-button touch-target" disabled={busy} onClick={onRefresh}>重新读取</button>
            <span className="conversation-sub" style={{whiteSpace: 'normal', maxWidth: '26em'}}>
                {draft.problem}
                {noModelsAt && ` 上次读取：${noModelsAt}（UTC）。`}
            </span>
        </>;
    }

    return <>
        <Menu variant="chip" label="模型" ariaLabel="这一会话的模型" placement="bottom-end"
              disabled={busy || observing}
              value={draft.requestedModelId ?? ''}
              placeholder={modelPlaceholder(phase, draft.requestedModelId)}
              items={[
                  {id: '', label: 'CLI 默认', description: legacy ? '不指定模型，用它自己配置的那个'
                      : '使用已确认的具体默认模型；默认无法确认时须选择模型'},
                  ...models.map(model => ({
                      id: model.id,
                      label: model.label,
                      description: model.description ?? undefined,
                      hint: model.isDefault ? '默认' : undefined,
                  })),
              ]}
              footer={modelFooter({phase, legacy, observed, problem})}
              onChange={modelId => onSelectModel(modelId || null)}/>

        {observing && <span className="conversation-sub" style={{whiteSpace: 'normal', maxWidth: '16em'}}>
            {phase === 'waiting'
                ? '服务端正在检查这个项目的能力，结果回来后会继续读取…'
                : '正在读取 CLI 能力…'}
        </span>}

        {effortUnsupported
            ? <StaticChip text="该模型不支持设置思考强度" title="这个模型没有报告任何思考强度；发送时不带强度。"/>
            : <Menu variant="chip" label="思考强度" ariaLabel="这一会话的思考强度" placement="bottom-end"
                    disabled={busy || (!legacy && (!levelsKnown || observing))}
                    value={draft.thoughtLevel === null ? NOTHING : tokenKey(draft.thoughtLevel)}
                    placeholder={effortPlaceholder(phase, legacy, modelListed, draft.thoughtLevel, options)}
                    items={[
                        // "Not specified" is an absence, never a fake token: ids are namespaced so a real
                        // provider entry with id '' stays a separate, selectable choice.
                        {id: NOTHING, label: '未指定（不发送强度）', description: legacy
                                ? '不指定强度，用它自己配置的那个'
                                : '不发送强度；需要具体值时请选择目录里的那一项'},
                        ...options.map(level => ({
                            id: tokenKey(level.id),
                            label: level.label || (level.id === '' ? 'Provider 默认' : level.id),
                            description: level.description ?? undefined,
                            hint: level.isDefault ? '默认' : undefined,
                        })),
                    ]}
                    footer={effortFooter({phase, legacy, observed, problem})}
                    onChange={key => onSelectLevel(keyToken(key))}/>}

        {retryable && <button className="text-button touch-target" disabled={busy} onClick={onRefresh}>
            {phase === 'waiting' ? '继续读取' : '重新读取'}
        </button>}
        {!legacy && phase === 'failed' && !draft.effortKnown
            && <span className="conversation-sub" style={{whiteSpace: 'normal', maxWidth: '16em'}}>
                配置尚未确认，重新读取并选择具体配置后才能发送。
            </span>}
    </>;
}

/** A value the user may read but not change: the same chip shape, without a menu. */
function StaticChip({text, title}: {text: string; title: string}) {
    return <span className="menu menu-chip">
        <button type="button" className="menu-trigger" disabled title={title} aria-label={`${title}：${text}`}>
            <span className="menu-value">{text}</span>
        </button>
    </span>;
}

function modelPlaceholder(phase: CatalogPhase, modelId: string | null): string {
    if (modelId) return modelId;
    if (phase === 'loading' || phase === 'unobserved') return '正在读取 CLI 能力…';
    if (phase === 'waiting') return '等待读取模型清单…';
    if (phase === 'failed') return '读取失败';
    return '默认模型';
}

function effortPlaceholder(phase: CatalogPhase, legacy: boolean, modelListed: boolean,
                           thoughtLevel: string | null, options: {id: string; label: string}[]): string {
    // `null` means "not specified"; the empty string is a real token and gets its own label.
    const labelled = effortLabel(thoughtLevel, options);
    if (labelled) return labelled;
    if (legacy) return '默认强度';
    if (phase === 'failed') return '读取失败';
    if (phase === 'ready' || phase === 'stale') {
        return modelListed ? '默认强度' : '清单里没有这个模型';
    }
    return '正在读取该模型的思考强度…';
}

function modelFooter({phase, legacy, observed, problem}: {
    phase: CatalogPhase; legacy: boolean; observed: boolean; problem: string | null;
}): string {
    if (legacy) {
        return observed ? '下一轮生效；已经在跑的这一轮不变。'
            : '还没观测到这个 Provider 的模型清单；跑过一轮后会出现在这里。';
    }
    switch (phase) {
        case 'loading':
        case 'unobserved':
            return '正在读取 CLI 能力…';
        case 'waiting':
            return '服务端正在检查这个项目的能力；结果回来前页面会继续读取。';
        case 'failed':
            return problem ?? '读取 CLI 能力失败；请重新读取并确认具体配置后发送。';
        case 'stale':
            return '这份清单已经过期，仍可查看；重新读取会刷新它。';
        default:
            return '模型清单来自 Provider 自己的观测，不发送任何任务；重新读取会在运行后端的主机上启动它一次，'
                + '并保留它自己的原生会话。';
    }
}

function effortFooter({phase, legacy, observed, problem}: {
    phase: CatalogPhase; legacy: boolean; observed: boolean; problem: string | null;
}): string {
    if (legacy) {
        return observed ? '按 Provider 自己的取值展示，不做低/中/高换算。'
            : '还没观测到这个 Provider 的强度选项；跑过一轮后会出现在这里。';
    }
    switch (phase) {
        case 'loading':
        case 'unobserved':
            return '正在读取 CLI 能力…；读取完成前不能确定这个模型的强度选项。';
        case 'waiting':
            return '检查还在进行；结果回来前强度保持只读。';
        case 'failed':
            return problem ?? '读取失败；强度无法确认，发送时不会假装它是固定值。';
        case 'stale':
            return '这份清单已经过期；选项仍按 Provider 的取值展示。';
        default:
            return '选项来自这个模型自己的思考强度，不做低/中/高换算。';
    }
}

import {useEffect, useRef, useState} from 'react';
import type {Provider, ProviderCatalog, Run} from '../api/core';
import * as core from '../api/core';
import {endLabel} from './projection.mjs';
import {
    capabilityRows, capabilitySummary, diagnosticsRows, isKnownProbeError, probeErrorText, supportLabel,
} from './provider-diagnostics.mjs';
import {observedAtMinute} from './execution-selection.mjs';
import {focusableIn, handleModalKey, visibleTarget} from './modal-focus.mjs';
import {HistoryArchive} from './HistoryArchive';
import {ServerMetricsCard} from './ServerMetricsCard';
import {Icon} from './Icon';

/**
 * Which provider/project/model context a probe answer belongs to (D1: diagnostics share the catalogue's
 * context). The raw token is kept, never the menu label, and `null` means "no model chosen" rather than a
 * guessed default.
 */
type Scope = {projectId: string; providerId: string; modelId: string | null};

/** The one shot this drawer makes: the provider's catalogue, which also carries its last probe's facts. */
type Probe =
    | {phase: 'idle'}
    | {phase: 'loading'; scope: Scope}
    | {phase: 'ready'; catalog: ProviderCatalog; scope: Scope}
    | {phase: 'failed'; problem: string; scope: Scope};

/** Whether the selected conversation's executor is still in the registry the server reported. */
type Registration = 'member' | 'removed' | 'unknown';

const sameScope = (a: Scope, b: Scope) => a.projectId === b.projectId && a.providerId === b.providerId
    && a.modelId === b.modelId;

/**
 * The diagnostics drawer: everything an operator needs and a user does not.
 *
 * <p>It is one entry at the bottom of the project rail, so the main flow never shows it — not in the
 * header, not in the composer, not in a menu a user has to read. Nothing here starts work: it reads what the
 * registry declares, what the provider's own last probe established, and why the last run did not finish.
 *
 * <p>Two different facts are kept apart on purpose (see `provider-diagnostics.mjs`): an adapter's capability
 * declarations — where a key it does not name is *unverified*, never "unsupported" — and the structured
 * result of one probe. The probe read is a plain `GET`: it never launches a CLI and never claims the account
 * works.
 *
 * <p>The drawer is a real top layer: opening it moves focus inside, Tab stays in it, Escape closes only the
 * topmost layer (the archive when it is open), and closing returns focus to the visible entry that opened it.
 */
export function AdvancedPanel({providers, providersRead, latestRun, conversationId, projectId, providerId,
                                  modelId, onClose}: {
    providers: Provider[];
    /** The registry has answered at least once; only then is "not listed" evidence of removal. */
    providersRead: boolean;
    latestRun: Run | null;
    conversationId: string;
    /** The selected conversation's project, provider and requested model token; all three scope the probe. */
    projectId: string;
    providerId: string;
    /** The raw model token this conversation would request (frozen value when LOCKED); null when none. */
    modelId: string | null;
    onClose: () => void;
}) {
    const [archive, setArchive] = useState(false);
    const [probe, setProbe] = useState<Probe>({phase: 'idle'});
    const failed = latestRun && latestRun.state === 'ENDED' && latestRun.endReason !== 'COMPLETED'
        ? latestRun : null;

    const listed = providers.some(item => item.providerId === providerId);
    const registration: Registration = !providersRead ? 'unknown'
        : providerId && !listed ? 'removed' : 'member';
    const scope: Scope = {projectId, providerId, modelId};

    const panel = useRef<HTMLElement | null>(null);
    const overlay = useRef<HTMLDivElement | null>(null);
    const opener = useRef<HTMLElement | null>(null);
    const archiveTrigger = useRef<HTMLButtonElement | null>(null);
    /** The newest render's nesting and close action, read by the document-level key rule. */
    const newest = useRef({archive, onClose});
    newest.current = {archive, onClose};

    useEffect(() => {
        // A closed registry, a removed executor or no conversation means no read at all: the API answers
        // 404 for an unknown provider, and that is not a fact about this deployment's executor.
        if (registration !== 'member' || !projectId || !providerId) {
            setProbe({phase: 'idle'});
            return;
        }
        const controller = new AbortController();
        setProbe({phase: 'loading', scope});
        // Model is part of the key: the same provider serves different diagnostics per requested model.
        core.providerCatalog(providerId, projectId, modelId, controller.signal)
            .then(catalog => {
                if (!controller.signal.aborted) setProbe({phase: 'ready', catalog, scope});
            })
            .catch(cause => {
                if (!controller.signal.aborted) setProbe({phase: 'failed', problem: describe(cause), scope});
            });
        return () => controller.abort();
    }, [registration, projectId, providerId, modelId]);

    useEffect(() => {
        opener.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        // Taking focus is what makes this the top layer for the keyboard, from every viewport.
        const inside = panel.current ? focusableIn(panel.current) : [];
        (inside[0] ?? panel.current)?.focus({preventScroll: true});
        return () => {
            const target = visibleTarget(opener.current)
                ?? visibleTarget(document.querySelector<HTMLElement>('.rail-advanced'))
                ?? visibleTarget(document.querySelector<HTMLElement>('.composer textarea'));
            opener.current = null;
            // Never focus an element that is hidden or gone: only a visible entry point takes focus back.
            target?.focus({preventScroll: true});
        };
    }, []);

    // Keys are handled on the document in the capture phase: a click on plain text leaves focus on body, and
    // the drawer's own Escape fallback must not also close while this layer is on top.
    useEffect(() => {
        const keys = (event: globalThis.KeyboardEvent) => {
            const closeArchive = () => {
                setArchive(false);
                (visibleTarget(archiveTrigger.current) ?? (panel.current ? focusableIn(panel.current)[0] : null))
                    ?.focus({preventScroll: true});
            };
            const top = newest.current.archive
                ? {root: overlay.current?.querySelector<HTMLElement>('.history-panel') ?? null, onClose: closeArchive}
                : {root: panel.current, onClose: () => newest.current.onClose()};
            if (handleModalKey(event, top)) event.stopPropagation();
        };
        document.addEventListener('keydown', keys, true);
        return () => document.removeEventListener('keydown', keys, true);
    }, []);

    // 档案打开就是新的顶层：焦点进入它，下面的面板不再单独围限（只有一个 trap）。
    useEffect(() => {
        if (!archive) return;
        const layer = overlay.current?.querySelector<HTMLElement>('.history-panel') ?? null;
        const first = layer ? focusableIn(layer)[0] : null;
        first?.focus({preventScroll: true});
    }, [archive]);

    return <div className="advanced-overlay" role="dialog" aria-modal="true" aria-label="高级与诊断" ref={overlay}>
        <section className="advanced-panel" ref={panel} tabIndex={-1}>
            <header>
                <h2>高级与诊断</h2>
                <button className="icon-button" aria-label="关闭" onClick={onClose}><Icon name="close" size={15}/></button>
            </header>

            <section>
                <h3>已注册的执行器</h3>
                {providers.length === 0
                    ? <p className="advanced-note">应用没有注册任何 Provider。</p>
                    : <> <ul className="advanced-providers">{providers.map(item => <li key={item.providerId}>
                        <span className="advanced-name">{item.displayName}</span>
                        <code>{item.providerId}</code>
                        <span className="advanced-meta">{item.protocol} · {item.executable}</span>
                        <span className="advanced-meta">审批：{item.supportedApprovalModes.join(' / ') || '未声明'}</span>
                        <Capabilities provider={item}/>
                    </li>)}</ul>
                    {/* 标题说“注册”就说到底：这份列表来自服务端声明，不代表程序已找到、能启动或账号可用。 */}
                    <p className="advanced-note">这里只列出服务端注册的执行器；注册不代表程序已找到或能启动，也不代表账号已验证。</p>
                    </>}
            </section>

            <section>
                <h3>最近一次检查</h3>
                <ProbeFacts probe={probe} registration={registration} providerId={providerId} projectId={projectId}
                            scope={scope}/>
                <p className="advanced-note">
                    「重新读取」会在<strong>运行后端的主机</strong>上启动这个执行器一次，并保留它自己的原生会话；
                    列表读取与这里的打开动作不会启动进程，也不会发送任何任务。
                </p>
            </section>

            <ServerMetricsCard/>

            <section>
                <h3>最近一次未完成</h3>
                {failed
                    ? <p className="advanced-note">
                        <strong>{endLabel(failed.endReason, failed.outputComplete)}</strong>
                        {failed.nativeOutcome && <> · {failed.nativeOutcome}</>}
                        <br/>受理序号 {failed.admissionSeq} · run {failed.runId}
                    </p>
                    : <p className="advanced-note">当前会话没有未完成的执行记录。</p>}
            </section>

            <section>
                <h3>日志与命令</h3>
                <pre className="advanced-command">journalctl --user -u mc-web -n 200 --no-pager{'\n'}/srv/agentsmaster/logs/</pre>
                <p className="advanced-note">进程由 systemd 用户单元托管；控制台只读对话与仓库，不保存日志副本。</p>
            </section>

            <section>
                <h3>本机 CLI</h3>
                <p className="advanced-note">
                    <code>frontend/local-cli</code> 与 <code>frontend/local-runtime</code> 是独立进程，需要在本机单独启动，
                    只服务本机的编辑器与模型连接。<strong>它不与服务器共享文件</strong>，控制台也不内嵌它的管理界面。
                </p>
            </section>

            <section>
                <h3>历史档案</h3>
                <p className="advanced-note">只读；按条分页读取消息记录，不依赖事件回放。</p>
                <button className="secondary-button" ref={archiveTrigger} onClick={() => setArchive(true)}
                        disabled={!conversationId}>
                    <Icon name="clock" size={14}/>打开历史档案
                </button>
            </section>
        </section>
        {archive && <HistoryArchive conversationId={conversationId}
                                    onClose={() => {
                                        setArchive(false);
                                        archiveTrigger.current?.focus({preventScroll: true});
                                    }}/>}
    </div>;
}

/** What one adapter declares about itself. Never "supported" for a key it did not name. */
function Capabilities({provider}: {provider: Provider}) {
    const rows = capabilityRows(provider.capabilities);
    if (rows === null) return null;
    const summary = capabilitySummary(rows);
    return <div className="advanced-capabilities">
        <span className="advanced-meta">
            能力：{summary.supported} 支持 · {summary.unsupported} 不支持 · {summary.unverified} 未验证
            {provider.capabilityBaselineVersion && `（基线 ${provider.capabilityBaselineVersion}）`}
        </span>
        <details>
            <summary>能力明细</summary>
            <ul>{rows.map(row => <li key={row.key}>
                {/* A person reads the Chinese name; the protocol key stays as secondary information. */}
                <span className="advanced-capability-name">{row.label}</span>
                {row.label !== row.key && <code>{row.key}</code>}
                <span className={`advanced-support advanced-support-${row.support.toLowerCase()}`}>{supportLabel(row.support)}</span>
                {row.detail && <span className="advanced-meta">{row.detail}</span>}
            </li>)}</ul>
        </details>
    </div>;
}

/**
 * The structured facts of the provider's last probe, scoped to the selected project's model context.
 *
 * <p>Three independent inputs are projected separately: what this probe established, the server's own
 * de-identified sentence, and what the catalogue itself has observed. "The catalogue was never read" must
 * not erase a failed check that did happen, and a missing structured field must not hide the old error.
 */
function ProbeFacts({probe, registration, providerId, projectId, scope}: {
    probe: Probe; registration: Registration; providerId: string; projectId: string; scope: Scope;
}) {
    if (registration === 'removed') {
        return <p className="advanced-note" role="status">
            执行器 <code>{providerId}</code> 已经不在注册表里：这个会话保留原来的 id，但不再读取它的检查记录。
        </p>;
    }
    if (registration === 'unknown') {
        return <p className="advanced-note">还没有读到执行器注册表，暂时不能确定要检查哪一个。</p>;
    }
    if (!providerId || !projectId) {
        return <p className="advanced-note">当前没有选中会话，无法确定要检查哪个执行器。</p>;
    }
    if (probe.phase === 'idle') {
        return <p className="advanced-note">正在读取最近一次检查记录…</p>;
    }
    // A late answer for another context never becomes this context's facts.
    if (!sameScope(probe.scope, scope)) {
        return <p className="advanced-note">正在读取最近一次检查记录…</p>;
    }
    if (probe.phase === 'failed') {
        return <p className="advanced-note" role="status">{probe.problem}</p>;
    }
    if (probe.phase === 'loading') {
        return <p className="advanced-note">正在读取最近一次检查记录…</p>;
    }
    const catalog = probe.catalog;
    const diagnostics = catalog.diagnostics ?? null;
    const rows = diagnosticsRows(diagnostics, catalog.cliVersion ?? null);
    // A row list can exist without structured diagnostics: the top-level version is a catalogue fact, not a
    // field of the diagnostics object. "Nothing structured came back" must be decided on the object itself.
    const structured = diagnostics !== null && typeof diagnostics === 'object'
        && Object.keys(diagnostics).length > 0;
    const problem = probeErrorText(diagnostics?.errorCode ?? null);
    // The server's sentence is the only description an unrecognised code has; a code the contract names is
    // already turned into a stage sentence, so repeating the raw line would only add noise.
    const raw = typeof catalog.error === 'string' ? catalog.error.trim() : '';
    const serverSaid = raw && (!diagnostics || !isKnownProbeError(diagnostics.errorCode)) ? raw : null;
    const observed = observedAtMinute(catalog.observedAt);
    return <>
        {problem && <p className="advanced-note" role="status">{problem}</p>}
        {serverSaid && <p className="advanced-note">执行器报告的说明：{serverSaid}</p>}
        {rows.length > 0 && <ul className="advanced-diagnostics">
            {rows.map(row => <li key={row.label}>
                <span className="advanced-meta">{row.label}</span>
                <span>{row.value}</span>
            </li>)}
        </ul>}
        {!structured && <p className="advanced-note">
            这次检查没有返回结构化诊断；只有执行器自己报告过的检查才会出现在这里。
        </p>}
        {/* The version is a catalogue fact; when diagnostics did not come back, name exactly what is missing
            instead of borrowing source/path/checkedAt from another scope. */}
        {!structured && rows.length > 0 && <p className="advanced-note">
            这次读取只返回了程序版本；版本来源、程序路径和检查时间没有随它返回。
        </p>}
        {catalog.state === 'NOT_OBSERVED' && <p className="advanced-note">
            还没有观察过这个执行器的模型与能力{observed && <>（最后一次成功观测在 {observed}（UTC））</>}；
            上面的检查事实仍然成立，但目录本身是空的。
        </p>}
        {catalog.state === 'FAILED' && !problem && <p className="advanced-note">这次读取模型与能力失败。</p>}
        {catalog.state === 'FAILED' && observed && <p className="advanced-note">
            最后一次成功的模型清单观测于 {observed}（UTC），它和上面这次检查不是同一个时刻。
        </p>}
        {catalog.state === 'READY' && catalog.stale && <p className="advanced-note">
            模型清单观测于 {observed ?? '未知时间'}（UTC），已经过期；
            上面是最近一次检查的事实（检查时间不等于清单观测时间），两者不是同一个时刻。
        </p>}
    </>;
}

/** The page's own words for a refused read; the server's sentence is already de-identified. */
function describe(cause: unknown): string {
    const shaped = cause as {code?: string; message?: string} | null;
    if (shaped?.message) return shaped.message;
    return '读取最近一次检查记录失败。';
}

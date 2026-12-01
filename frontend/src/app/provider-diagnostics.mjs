/**
 * What a provider declared about itself, and what its last probe actually established.
 *
 * <p>Two different facts, deliberately kept apart:
 *
 * <ul>
 *   <li><b>capabilities</b> are the adapter's statements under a named baseline. They describe the dialect
 *       and this adapter, not the current account or run, and a key the map does not name is
 *       <em>UNVERIFIED</em> — never "unsupported". A provider that declares nothing at all keeps the panel
 *       empty instead of looking broken.</li>
 *   <li><b>diagnostics</b> describe one probe: where the program was, which user ran it, when the attempt
 *       ended. A null field means the probe did not establish it — never a default. A failed probe may keep
 *       the last successful catalogue, so `checkedAt` and the catalogue's `observedAt` are not the same
 *       moment and must not be shown as one.</li>
 * </ul>
 *
 * <p>Nothing here is vendor-specific and nothing here gates a send or an approval: an unverified capability
 * is a statement about the evidence, not a reason to refuse a permission request the server actually sent.
 */

import {observedAtMinute} from './execution-selection.mjs';

/** The ten capability names the contract fixes, in the order the console reads them, with their labels. */
export const CAPABILITY_KEYS = Object.freeze([
    ['MESSAGE_STREAM', '消息流'],
    ['REASONING_PUBLIC', '思考内容可见'],
    ['TOOL_EVENTS', '工具事件'],
    ['APPROVAL', '权限审批'],
    ['USER_INPUT', '原生选择题'],
    ['RESUME', '会话恢复'],
    ['INTERRUPT_NATIVE', '原生取消'],
    ['ATTACHMENTS', '附件与图片'],
    ['USAGE', '用量'],
    ['HISTORY_REPLAY', '历史重放'],
]);

const SUPPORT_STATES = new Set(['SUPPORTED', 'UNSUPPORTED', 'UNVERIFIED']);

/**
 * The declared capabilities as rows.
 *
 * <p>An absent map is "declares nothing" (`null`), which is different from a map with no entries. Every
 * known key appears once; a key the adapter did not name is `UNVERIFIED`. Keys outside the ten are kept and
 * shown by their own name rather than dropped, so a newer adapter is not silently truncated.
 *
 * @returns `null` when the provider declares no capability map at all, otherwise one row per key
 */
export function capabilityRows(capabilities) {
    if (!capabilities || typeof capabilities !== 'object' || Array.isArray(capabilities)) return null;
    const rows = [];
    const seen = new Set();
    for (const [key, label] of CAPABILITY_KEYS) {
        seen.add(key);
        const declared = capabilities[key];
        rows.push(row(key, label, declared));
    }
    for (const key of Object.keys(capabilities)) {
        if (seen.has(key)) continue;
        rows.push(row(key, null, capabilities[key]));
    }
    return rows;
}

function row(key, label, declared) {
    const support = declared && typeof declared === 'object' && SUPPORT_STATES.has(declared.support)
        ? declared.support : 'UNVERIFIED';
    const detail = declared && typeof declared === 'object' && typeof declared.detail === 'string'
        && declared.detail.length > 0 ? declared.detail : null;
    return {key, label: label ?? key, support, detail};
}

/** How many of each state the rows hold, for the one-line summary. */
export function capabilitySummary(rows) {
    const summary = {supported: 0, unsupported: 0, unverified: 0};
    for (const item of Array.isArray(rows) ? rows : []) {
        if (item.support === 'SUPPORTED') summary.supported += 1;
        else if (item.support === 'UNSUPPORTED') summary.unsupported += 1;
        else summary.unverified += 1;
    }
    return summary;
}

/** The sentence one capability state deserves; never "supported" for something unverified. */
export function supportLabel(support) {
    if (support === 'SUPPORTED') return '支持';
    if (support === 'UNSUPPORTED') return '不支持';
    return '未验证';
}

const KNOWN_PROBE_ERRORS = new Set([
    'provider_not_installed',
    'provider_launch_failed',
    'provider_handshake_failed',
    'catalog_discovery_failed',
    'catalog_discovery_timed_out',
    'catalog_stop_unconfirmed',
]);

/**
 * Whether this code is one the contract names.
 *
 * <p>The page uses it to decide whether the server's own `error` sentence adds something: for a known code the
 * sentence is redundant, for an unrecognised code it is the only real description, so the page shows the
 * generic failure <em>and</em> the server's words instead of guessing a stage.
 */
export function isKnownProbeError(errorCode) {
    return typeof errorCode === 'string' && KNOWN_PROBE_ERRORS.has(errorCode);
}

/**
 * The readable sentence for a probe's error code.
 *
 * <p>Only codes the contract fixes get a specific sentence. Anything else — a code from a newer backend, a
 * plugin's own code — gets the generic failure: the console must not guess which stage failed from a string
 * it does not know.
 *
 * @returns null when the probe reported no code
 */
export function probeErrorText(errorCode) {
    if (typeof errorCode !== 'string' || errorCode.length === 0) return null;
    switch (errorCode) {
        case 'provider_not_installed':
            return '运行工作台的主机没有找到这个执行器的程序。';
        // Each sentence stays on what its own code can prove. A later failure does not establish an earlier
        // stage: "launch failed" does not mean the program was found, and "discovery failed" does not mean
        // the handshake succeeded.
        case 'provider_launch_failed':
            return '无法启动这个执行器。';
        case 'provider_handshake_failed':
            return '与执行器的握手失败。';
        case 'catalog_discovery_failed':
            return '读取模型与能力失败。';
        case 'catalog_discovery_timed_out':
            return '读取模型与能力超时。';
        case 'catalog_stop_unconfirmed':
            return '检查结束后未能确认执行器已经停止。';
        default:
            return '最近一次检查失败（未识别的错误类别）；具体原因见执行器与工作台日志。';
    }
}

const CLI_VERSION_SOURCE = {
    'cli-version-command': '执行器自身报告的版本',
    'package-metadata': '安装包元数据',
    protocol: '协议握手报告',
};

/**
 * The diagnostic facts that were actually established, as label/value rows.
 *
 * <p>A field the probe left null is omitted: an empty row saying "unknown" adds noise to every line without
 * telling anyone anything. `checkedAt` is shown in UTC to the minute, because a localized time would make the
 * same stored fact read differently on a second device.
 *
 * <p>`cliVersion` is a top-level catalogue fact, not a field of `diagnostics`: a model-scoped read can answer
 * READY with the version but without any diagnostics object (the diagnostic attempt belongs to the requested
 * scope). That version is still this answer's version and is shown on its own; the fields that were not
 * returned stay absent instead of being borrowed from another scope.
 */
export function diagnosticsRows(diagnostics, cliVersion) {
    const facts = diagnostics && typeof diagnostics === 'object' ? diagnostics : null;
    const rows = [];
    const push = (label, value) => {
        if (typeof value !== 'string' || value.length === 0) return;
        rows.push({label, value});
    };
    if (facts) {
        push('错误类别', typeof facts.errorCode === 'string' ? facts.errorCode : null);
        const checkedAt = observedAtMinute(facts.checkedAt);
        push('检查于', checkedAt ? `${checkedAt}（UTC）` : null);
        push('程序路径', facts.executablePath);
    }
    // A handshake-bridge version and the CLI binary's version are different facts; the value is only ever
    // shown next to the source that produced it — and when no source came back, no source row is invented.
    push('程序版本', typeof cliVersion === 'string' && cliVersion.length > 0 ? cliVersion : null);
    if (facts) {
        push('版本来源', CLI_VERSION_SOURCE[facts.cliVersionSource] ?? facts.cliVersionSource);
        push('运行身份', facts.runtimeUser);
        push('配置目录', facts.configHome);
        push('启动档位', facts.profile);
        push('会话持久目录', facts.persistenceRoot);
    }
    return rows;
}

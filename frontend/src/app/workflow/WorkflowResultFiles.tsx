import {useLayoutEffect, useRef, useState} from 'react';
import {conversationHistory} from '../../api/core';
import {downloadWorkspaceFiles} from '../../api/project-files';
import {sha256Hex} from '../../api/workflow';

type Artifact = {path: string; size: number; sha256: string};
type DevelopmentResult = {files: Artifact[]; validation: Record<string, unknown> | null};

function artifact(value: unknown): value is Artifact {
    if (!value || typeof value !== 'object') return false;
    const {path, size, sha256} = value as Partial<Artifact>;
    return typeof path === 'string' && !path.includes('\\') && !path.includes('\0')
        && path.split('/').every(part => part && part !== '.' && part !== '..')
        && typeof size === 'number' && Number.isSafeInteger(size) && size >= 0
        && typeof sha256 === 'string' && /^[a-f0-9]{64}$/.test(sha256);
}

function manifest(body: string): DevelopmentResult | null {
    try {
        const value = JSON.parse(body);
        const files = value?.result?.artifacts;
        if (!(value?.schemaVersion === 1 && value.complete === true
            && /^sha256:[a-f0-9]{64}$/.test(value.acceptedAssignmentDigest)
            && Array.isArray(files) && files.every(artifact)
            && new Set(files.map(file => file.path)).size === files.length)) return null;
        const validation = value.result.validation;
        return {files, validation: validation && typeof validation === 'object' && !Array.isArray(validation)
            && Object.keys(validation).length > 0 ? validation : null};
    } catch {
        return null;
    }
}

async function resultManifest(conversationId: string, runId: string, signal: AbortSignal): Promise<DevelopmentResult | null> {
    let before: number | null = null;
    let found: DevelopmentResult | null = null;
    for (;;) {
        const page = await conversationHistory(conversationId, before, 50, signal);
        signal.throwIfAborted();
        let oldest: number | null = before;
        for (const message of page.messages) {
            if (!message || message.conversationId !== conversationId || !Number.isSafeInteger(message.ordinal)
                || message.ordinal < 0 || (oldest !== null && message.ordinal >= oldest)) {
                throw new Error('History page does not belong to the requested conversation and cursor');
            }
            oldest = message.ordinal;
            if (message.role !== 'agent' || message.runId !== runId) continue;
            const result = manifest(message.body);
            if (!result) continue;
            if (found) return null;
            found = result;
        }
        const next = page.nextBefore;
        if (next == null) return found;
        // The server's exclusive cursor is the oldest ordinal it just returned. Never resume on a
        // repeated, non-advancing or skipped page, and do not expose a manifest before uniqueness is known.
        if (!page.messages.length || !Number.isSafeInteger(next) || next !== oldest) {
            throw new Error('History cursor does not identify the previous page');
        }
        before = next;
    }
}

/** The current result is registered by Workflow; history identifies the manifest of its bound run. */
export function WorkflowResultFiles({resultId, runId, conversationId}: {
    resultId: string; runId: string; conversationId: string;
}) {
    const [result, setResult] = useState<DevelopmentResult | null>(null);
    const [status, setStatus] = useState('正在核对已登记结果的文件清单…');
    const [busy, setBusy] = useState(false);
    const download = useRef<AbortController | null>(null);
    useLayoutEffect(() => {
        const controller = new AbortController();
        const {signal} = controller;
        setResult(null);
        setStatus('正在核对已登记结果的文件清单…');
        void resultManifest(conversationId, runId, signal).then(value => {
            if (signal.aborted) return;
            setResult(value);
            setStatus(value?.files.length ? '' : '当前结果未返回可核对的文件清单。');
        }).catch(() => { if (!signal.aborted) setStatus('当前结果的文件清单无法核对。'); });
        return () => { controller.abort(); download.current?.abort(); };
    }, [conversationId, runId, resultId]);

    async function save(file: Artifact) {
        if (download.current) return;
        const controller = new AbortController();
        download.current = controller;
        const {signal} = controller;
        setBusy(true);
        setStatus('正在读取并核对文件…');
        try {
            const {blob} = await downloadWorkspaceFiles(conversationId, [file.path], signal);
            const bytes = blob.size === file.size ? await blob.arrayBuffer() : null;
            const digest = bytes && globalThis.crypto?.subtle
                ? new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)) : null;
            if (signal.aborted) return;
            const sha256 = digest ? [...digest].map(b => b.toString(16).padStart(2, '0')).join('')
                : bytes ? sha256Hex(new Uint8Array(bytes)) : null;
            if (sha256 !== file.sha256) {
                setStatus('下载字节与登记清单不符，文件未保存。');
                return;
            }
            const url = URL.createObjectURL(blob);
            const anchor = document.createElement('a');
            anchor.href = url;
            anchor.download = file.path.split('/').at(-1)!;
            document.body.append(anchor);
            anchor.click();
            anchor.remove();
            setTimeout(() => URL.revokeObjectURL(url), 1000);
            setStatus('已核对文件长度和 SHA-256，已开始下载。');
        } catch {
            if (!signal.aborted) setStatus('无法核对并下载该结果文件。');
        } finally {
            if (!signal.aborted) {
                download.current = null;
                setBusy(false);
            }
        }
    }

    return <section className="wf-progress" aria-label="开发结果文件">
        <h2>开发结果文件</h2>
        <p>从开发任务取件。独立 QA 使用 Host 发布的固定候选。</p>
        {result?.validation && <details>
            <summary>开发自测记录</summary>
            <pre className="wf-evidence-text">{JSON.stringify(result.validation, null, 2)}</pre>
        </details>}
        {result?.files.map(file => <p key={file.path} className="wf-wrap">
            <button type="button" className="wf-button" disabled={busy} onClick={() => void save(file)}>下载 {file.path}</button>
            {' '}{file.size} 字节
        </p>)}
        <p role="status">{status}</p>
    </section>;
}

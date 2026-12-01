import {useLayoutEffect, useRef, useState} from 'react';
import {HttpError} from '../../api/http-client.mjs';
import {downloadCandidate, readCandidateDiff, readCandidateManifest,
    type ArtifactManifest, type Candidate, type CandidateDiff} from '../../api/workflow-candidate';
import type {WorkflowScope} from '../../api/workflow';

type Resource = 'manifest' | 'diff' | 'download';
const ACTIONS: Record<Resource, string> = {
    manifest: '查看候选清单',
    diff: '查看候选差异',
    download: '下载候选归档',
};

type CandidateProps = {
    scope: WorkflowScope;
    candidate: Candidate;
};

function ReadCandidate({scope, candidate}: CandidateProps) {
    const active = useRef<AbortController | null>(null);
    const [busy, setBusy] = useState<Resource | null>(null);
    const [manifest, setManifest] = useState<ArtifactManifest | null>(null);
    const [diff, setDiff] = useState<CandidateDiff | null>(null);
    const [feedback, setFeedback] = useState('');
    useLayoutEffect(() => () => active.current?.abort(), []);

    async function read(resource: Resource) {
        if (active.current) return;
        const controller = new AbortController();
        const {signal} = controller;
        active.current = controller;
        setFeedback('');
        setBusy(resource);
        if (resource === 'manifest') setManifest(null);
        if (resource === 'diff') setDiff(null);
        try {
            if (resource === 'manifest') {
                const value = await readCandidateManifest(scope, candidate, signal);
                if (!signal.aborted) setManifest(value);
                return;
            }
            if (resource === 'diff') {
                const value = await readCandidateDiff(scope, candidate, signal);
                if (signal.aborted) return;
                if (value.expiresAt && Date.parse(value.expiresAt) <= Date.now()) {
                    setFeedback('候选差异已过期。');
                } else {
                    setDiff(value);
                }
                return;
            }
            const blob = await downloadCandidate(scope, candidate, signal);
            if (signal.aborted) return;
            const url = URL.createObjectURL(blob);
            const link = document.createElement('a');
            link.href = url;
            link.download = `candidate-${candidate.resultId}-r${candidate.candidateRevision}.zip`;
            document.body.append(link);
            link.click();
            link.remove();
            setTimeout(() => URL.revokeObjectURL(url), 1000);
            setFeedback('已开始下载候选归档。');
        } catch (error) {
            if (signal.aborted) return;
            const status = error instanceof HttpError ? error.status : null;
            if (status === 401 || status === 403 || status === 404 || status === 410) {
                setManifest(null);
                setDiff(null);
            }
            setFeedback(status === 410 ? '此候选内容已过期。'
                : status === 401 || status === 403 || status === 404 ? '当前身份无法读取此候选内容。'
                : '无法读取与当前候选一致的内容，请重试。');
        } finally {
            if (!signal.aborted) {
                active.current = null;
                setBusy(null);
            }
        }
    }

    return <>
        <div className="wf-route-actions">
            {(Object.keys(ACTIONS) as Resource[]).map(resource => <button className="wf-button"
                type="button" key={resource} disabled={busy !== null} onClick={() => void read(resource)}>
                {ACTIONS[resource]}
            </button>)}
        </div>
        <p role="status">{busy ? '正在从 Host 读取候选内容…' : feedback}</p>
        {manifest && <section aria-label="候选清单">
            <h3>候选清单</h3>
            <p className="wf-wrap">基准版本 {manifest.baseRevision}</p>
            {manifest.originKind && <p className="wf-wrap">{manifest.originKind === 'MANUAL_RETURN' ? '人工归还改件，原开发运行' : '受管开发运行'} {manifest.originatingRunId}</p>}
            {manifest.entries.length ? <ul className="wf-candidate-files">
                {manifest.entries.map(entry => <li key={entry.path} className="wf-wrap">
                    <strong>{entry.path}</strong> · {entry.sizeBytes} 字节 · {entry.kind}<br/>
                    <code>{entry.digest}</code>
                </li>)}
            </ul> : <p>清单没有文件。</p>}
        </section>}
        {diff && <section aria-label="候选差异">
            <h3>候选差异</h3>
            {diff.truncated && <p>Host 返回的差异已截断。</p>}
            {diff.binaryPaths.length > 0 && <p className="wf-wrap">二进制文件 {diff.binaryPaths.join('、')}</p>}
            {diff.content ? <pre className="wf-evidence-text">{diff.content}</pre> : <p>没有文本差异。</p>}
        </section>}
    </>;
}

export function WorkflowCandidate({scope, candidate, canRead}: CandidateProps & {canRead: boolean}) {
    return <section className="wf-progress" aria-label="固定候选">
        <h2>固定候选 r{candidate.candidateRevision}</h2>
        <dl className="wf-route-ids">
            <div><dt>成果 ID</dt><dd>{candidate.resultId}</dd></div>
            <div><dt>清单摘要</dt><dd>{candidate.manifestDigest}</dd></div>
            <div><dt>源版本</dt><dd>{candidate.sourceRevision}</dd></div>
            <div><dt>环境摘要</dt><dd>{candidate.environmentDigest}</dd></div>
        </dl>
        {!candidate.complete && <p>Host 标记此候选为不完整。</p>}
        {canRead ? <ReadCandidate scope={scope} candidate={candidate}/> : <p>当前无法读取此候选的清单、差异和归档。</p>}
    </section>;
}

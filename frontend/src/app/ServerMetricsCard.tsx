import {useEffect, useState} from 'react';
import * as core from '../api/core';
import {Meter} from './Meter';

/** How often the card re-reads while it is open. The runner samples every three seconds. */
const POLL_MS = 5000;

/**
 * What the host is doing right now, read from the runner's own sample.
 *
 * <p>The card owns its data: the drawer it lives in does not pass metrics down and `App` keeps no copy, so
 * closing the drawer stops the poll (the effect unmounts) and nothing else in the console re-renders.
 *
 * <p>A sample older than ten seconds is shown as stale and its numbers are muted: the runner writes every
 * three seconds, so an old row means the sampler stopped, and a confident "12% CPU" from ten minutes ago
 * would be a lie. The volumes are addressed by the name the operator configured — the API never publishes
 * a host path.
 */
export function ServerMetricsCard() {
    const [status, setStatus] = useState<core.ServerStatus | null>(null);
    const [failure, setFailure] = useState('');

    useEffect(() => {
        const controller = new AbortController();
        const read = () => core.serverStatus(controller.signal)
            .then(next => {
                if (controller.signal.aborted) return;
                setStatus(next);
                setFailure('');
            })
            .catch(() => {
                if (!controller.signal.aborted) setFailure('读不到服务器指标。');
            });
        void read();
        const timer = setInterval(() => void read(), POLL_MS);
        return () => { controller.abort(); clearInterval(timer); };
    }, []);

    const stale = !status || status.stale;
    const cpu = status?.cpu ?? null;
    const memory = status?.memory ?? null;
    return <section className="metric-card" aria-label="服务器占用">
        <header className="metric-head">
            <h3>服务器占用</h3>
            <span className={`metric-sampled${stale ? ' stale' : ''}`}>{sampled(status)}</span>
        </header>
        {failure && <p className="metric-error" role="status">{failure}</p>}
        {!status
            ? <p className="metric-note">正在读取…</p>
            : <>
                <div className="metric-row">
                    <span className="metric-label">CPU</span>
                    <Meter percent={cpu?.usagePercent} label="CPU 使用率"/>
                    <span className="metric-value">{percent(cpu?.usagePercent)}</span>
                    <span className="metric-detail">
                        {cpu?.cores ? `${cpu.cores} 核` : ''}
                        {cpu?.loadAverage ? ` · 负载 ${cpu.loadAverage.map(item => item.toFixed(2)).join(' / ')}` : ''}
                    </span>
                </div>
                <div className="metric-row">
                    <span className="metric-label">内存</span>
                    <Meter percent={memory?.usagePercent} label="内存使用率"/>
                    <span className="metric-value">{percent(memory?.usagePercent)}</span>
                    <span className="metric-detail">
                        {memory ? `${bytes(memory.usedBytes)} / ${bytes(memory.totalBytes)}` : '未采样'}
                    </span>
                </div>
                {status.storage.map(entry => <div className="metric-row" key={entry.name}>
                    <span className="metric-label">{entry.name}</span>
                    <Meter percent={entry.usagePercent} label={`${entry.name} 使用率`}/>
                    <span className="metric-value">{percent(entry.usagePercent)}</span>
                    <span className="metric-detail">
                        {entry.error
                            ? entry.error
                            : entry.totalBytes === null || entry.totalBytes === undefined
                                ? '未采样'
                                : `${bytes(entry.usedBytes)} / ${bytes(entry.totalBytes)}`}
                    </span>
                </div>)}
                {status.storage.length === 0 && <p className="metric-note">
                    没有配置要测量的存储卷。用 <code>AGENTSMASTER_STATUS_VOLUMES</code> 指定，例如
                    {' '}<code>workspace:/srv/agentsmaster</code>。
                </p>}
                {stale && status.sampledAt && <p className="metric-note">
                    数据已经过期：采样停在 {age(status.ageSeconds)}，Runner 可能没有在跑。
                </p>}
                {stale && !status.sampledAt && <p className="metric-note">
                    还没有采到任何样本。Runner 正常启动后三秒内会出现第一行数据。
                </p>}
            </>}
    </section>;
}

/** When the sample was taken, in the words the rest of the console uses. */
function sampled(status: core.ServerStatus | null): string {
    if (!status?.sampledAt) return '尚未采样';
    if (status.stale) return `已过期 · ${age(status.ageSeconds)}`;
    return `${age(status.ageSeconds)}前`;
}

function age(seconds: number | null | undefined): string {
    if (seconds === null || seconds === undefined) return '未知';
    if (seconds < 60) return `${Math.max(0, Math.round(seconds))} 秒`;
    const minutes = Math.floor(seconds / 60);
    if (minutes < 60) return `${minutes} 分钟`;
    return `${Math.floor(minutes / 60)} 小时`;
}

function percent(value: number | null | undefined): string {
    return value === null || value === undefined ? '—' : `${value.toFixed(0)}%`;
}

/** Bytes as the unit a person reads, with one decimal: the card is about proportion, not exactness. */
function bytes(value: number | null | undefined): string {
    if (value === null || value === undefined) return '—';
    const units = ['B', 'KB', 'MB', 'GB', 'TB'];
    let amount = value;
    let unit = 0;
    while (amount >= 1024 && unit < units.length - 1) { amount /= 1024; unit += 1; }
    return `${amount >= 100 || unit === 0 ? amount.toFixed(0) : amount.toFixed(1)} ${units[unit]}`;
}

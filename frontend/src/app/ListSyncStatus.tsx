const timestamp = new Intl.DateTimeFormat('zh-CN', {dateStyle: 'short', timeStyle: 'medium'});

export function ListSyncStatus({lastSync, staleLabel, onRetry}: {
    lastSync?: string;
    staleLabel: string | null;
    onRetry: () => void;
}) {
    if (!lastSync && !staleLabel) return null;
    return <div className={staleLabel ? 'conversation-stale' : 'conversation-sync'}>
        {staleLabel && <span role="status">{staleLabel}</span>}
        {lastSync && <span>上次成功同步 <time dateTime={lastSync}>{timestamp.format(new Date(lastSync))}</time></span>}
        {staleLabel && <button className="text-button" onClick={onRetry}>重试</button>}
    </div>;
}

import {useCallback, useEffect, useRef, useState} from 'react';
import {HttpError} from '../../api/client';
import {listProjectWorkflows, type WorkflowListItem, type WorkflowListView} from '../../api/workflow-list';

export function useWorkflowIndex(projectId: string, view: WorkflowListView) {
    const [items, setItems] = useState<WorkflowListItem[] | null>(null);
    const [failed, setFailed] = useState(false);
    const request = useRef<AbortController | null>(null);

    const cancel = useCallback(() => { request.current?.abort(); }, []);

    const refresh = useCallback((supersede = true) => {
        if (!supersede && request.current && !request.current.signal.aborted) return;
        cancel();
        const read = new AbortController();
        request.current = read;
        const signal = AbortSignal.any([read.signal, AbortSignal.timeout(15_000)]);
        void listProjectWorkflows(projectId, view, signal).then(result => {
            if (!read.signal.aborted) {
                setFailed(false);
                setItems(result);
            }
        }).catch(error => {
            if (read.signal.aborted) return;
            if (error instanceof HttpError && (error.status === 403 || error.status === 404)) setItems(null);
            setFailed(true);
        }).finally(() => {
            if (request.current === read) request.current = null;
        });
    }, [cancel, projectId, view]);

    useEffect(() => cancel, [cancel]);
    return {items, failed, refresh, cancel, setItems};
}

import {businessRejectionDetail, formatWhen, nativeEvidenceLabels, pathModeLabels, queueStateLabels, shortId,
    type WorkflowHandoff} from './workflow-view-model';

const BUSINESS: Record<'PENDING' | 'ACCEPTED' | 'REJECTED', string> = {
    PENDING: '等待任务接收回执',
    ACCEPTED: '任务接收已确认',
    REJECTED: '业务接收已拒绝',
};

const ACTUAL_PATH: Record<'NEXT_TURN' | 'STEER', string> = {
    NEXT_TURN: '下一轮',
    STEER: 'Steer',
};

/**
 * One handoff row: Host queue -> task receipt. The native and business axes are printed side by side; a
 * green native ACK never becomes a business acceptance here.
 */
export function HandoffRow({handoff}: {handoff: WorkflowHandoff}) {
    const {delivery} = handoff;
    if (!delivery) {
        return <section className="wf-handoff" aria-labelledby="wf-handoff-title">
            <h3 id="wf-handoff-title">交接记录</h3>
            <p className="wf-muted">{handoff.deliveryAmbiguous ? '业务接收记录归属待核对。' : '未提供投递/接收记录。'}</p>
        </section>;
    }
    const target = handoff.bindingRole ? `开发者任务（${handoff.bindingRole}）` : '任务（角色未提供）';
    return <section className="wf-handoff" aria-labelledby="wf-handoff-title">
        <h3 id="wf-handoff-title">交接记录</h3>
        <p className="wf-handoff-route">
            <span>Host 投递</span>
            <span aria-hidden="true">→</span>
            <span>{target}</span>
        </p>
        <dl className="wf-detail-grid">
            <div><dt>任务</dt><dd className="wf-code">{shortId(handoff.taskId)}</dd></div>
            <div><dt>队列状态</dt><dd>{queueStateLabels[delivery.queueState]}</dd></div>
            <div><dt>接收模式</dt><dd>{handoff.acceptanceMode}</dd></div>
            <div><dt>请求路径</dt><dd>{pathModeLabels[delivery.requestedMode]}</dd></div>
            <div><dt>实际路径</dt><dd>{delivery.actualPath ? ACTUAL_PATH[delivery.actualPath] : '未提供'}</dd></div>
            <div><dt>原生投递</dt><dd>{delivery.nativeEvidence
                ? nativeEvidenceLabels[delivery.nativeEvidence] : '暂无原生观察'}</dd></div>
            <div><dt>业务接收</dt><dd>{BUSINESS[delivery.businessAcceptance]}</dd></div>
            {delivery.businessAcceptance === 'REJECTED' && <div><dt>业务拒收原因</dt><dd>{businessRejectionDetail(delivery)}</dd></div>}
            <div><dt>观察时间</dt><dd>{formatWhen(delivery.observedAt) ?? '未提供'}</dd></div>
            <div><dt>发送开始</dt><dd>{formatWhen(delivery.sendStartedAt) ?? '未提供'}</dd></div>
            <div><dt>记录引用</dt><dd className="wf-code wf-wrap">{delivery.evidenceRef ?? '未提供'}</dd></div>
            {delivery.acceptanceReceipt && <>
                <div><dt>接收回执来源</dt><dd>{delivery.acceptanceReceipt.source}</dd></div>
                <div><dt>Host 观察到接收</dt><dd>{formatWhen(delivery.acceptanceReceipt.receivedAt) ?? '未提供'}</dd></div>
                <div><dt>接收身份</dt><dd className="wf-code wf-wrap">
                    task {shortId(delivery.acceptanceReceipt.taskId)} · attempt {shortId(delivery.acceptanceReceipt.attemptId)}
                </dd></div>
            </>}
        </dl>
        <p className="wf-handoff-note">
            原生投递、业务接收是两件事；原生 ACK 不能单独证明业务已接收。首层未以一个“已发送”吞并各轴。
        </p>
    </section>;
}

import {StrictMode, useState} from 'react';
import {createRoot} from 'react-dom/client';
import '../src/styles/layout.css';
import './workflow-preview.css';
import {WorkflowView} from '../src/app/workflow/WorkflowView';
import {validateWorkflowSchema} from '../src/api/workflow-runtime-validator.mjs';
import {snapshotForScenario, VIEW_SCENARIOS} from './workflow-view.fixture';

function Preview() {
    const [scenarioId, setScenarioId] = useState('execution');
    const scenario = VIEW_SCENARIOS.find(item => item.id === scenarioId) ?? VIEW_SCENARIOS[0];
    const snapshot = snapshotForScenario(scenario.id);
    const validation = validateWorkflowSchema('SnapshotPage', snapshot);
    return <div className="workflow-preview-page" data-scenario={scenario.id}>
        <header className="workflow-preview-banner">
            <div>
                <p className="workflow-preview-kicker">FE-11 · 组件展示夹具</p>
                <h1>工作流概览 · 只读展示</h1>
                <p>这是静态测试夹具，不是真实 Host 页面；不会发送命令、停止执行或写入业务状态。</p>
            </div>
            <div className="workflow-preview-controls">
                <label htmlFor="scenario-select">展示场景</label>
                <select id="scenario-select" value={scenarioId}
                        onChange={event => setScenarioId(event.currentTarget.value)}>
                    {VIEW_SCENARIOS.map(item => <option key={item.id} value={item.id}>{item.label}</option>)}
                </select>
                <p className="workflow-preview-fixture" data-testid="fixture-schema">
                    SnapshotPage schema: {validation.ok ? 'PASS' : 'FAIL'}
                    {!validation.ok && <span> · {validation.errors[0]?.path ?? ''} {validation.errors[0]?.message ?? ''}</span>}
                </p>
            </div>
        </header>
        <p className="workflow-preview-description">{scenario.description}</p>
        <WorkflowView key={scenario.id} input={scenario.input}/>
        <footer className="workflow-preview-footer">
            场景 id: <code>{scenario.id}</code> · snapshot <code>{snapshot.snapshotId}</code> ·
            未接真实连接/模型/命令 API；未知实体只在详情中原样展示。
        </footer>
    </div>;
}

createRoot(document.getElementById('root')!).render(<StrictMode><Preview/></StrictMode>);

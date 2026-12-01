import { randomUUID } from 'node:crypto';
import path from 'node:path';

const terminal=new Set(['succeeded','failed','cancelled','interrupted']);
const safeErrors={CLI_NOT_INSTALLED:'未找到本机 CLI。',CLI_CANCELLED:'已停止本机 CLI 任务。',CLI_TIMEOUT:'模型响应超时，请重试。',CLI_REJECTED:'CLI 或模型拒绝了请求，请在本机 CLI 检查账号认证与模型配置。',CLI_EXITED:'CLI 执行失败，请在终端检查账号认证与模型配置。',CLI_SPAWN_FAILED:'本机 CLI 无法启动。',CLI_CONTEXT_LIMIT:'会话上下文达到限制，请新建会话。',CLI_OUTPUT_LIMIT:'模型输出达到本地限制。',CLI_INCOMPLETE:'CLI 未返回完整模型回复。',NOT_CONNECTED:'请先在本机 CLI 与模型中连接 CodeBuddy。',UNKNOWN_MODEL:'请选择当前真实模型目录中的模型。'};
export function createLocalStore({runner,root,now=()=>new Date().toISOString()}={}) {
  const projects=[{id:randomUUID(),name:'Agents Master',path:path.resolve(root),description:'本机真实 CLI 工作区',physicalStatus:'AVAILABLE'}];
  const agents=['Codex','CodeBuddy'].map((name,i)=>({id:randomUUID(),name,mark:i?'B':'C',description:'本机真实模型 · 只读'}));
  const newSession=(agentId,workspaceCopyId,title)=>{const createdAt=now();return {sessionId:randomUUID(),agentId,workspaceCopyId,nativeSessionId:null,model:null,title,createdAt,lastUsedAt:createdAt,deletedAt:null,awaitingReview:false};};
  const sessions=agents.map(a=>newSession(a.id,projects[0].id,`${a.name} 新会话`));
  const tasks=[],events=[],keys=new Map(),controllers=new Map(),running=new Map(),blockedSessions=new Set();let closing=false,totalBytes=0;
  const fail=(safeStatus,code,message)=>{throw Object.assign(new Error(message),{safeStatus,code});};
  const getSession=(id,includeDeleted=false)=>{const s=sessions.find(s=>s.sessionId===id);if(!s||(!includeDeleted&&s.deletedAt))fail(404,'NOT_FOUND','会话不存在');return s;};
  const task=id=>{const t=tasks.find(t=>t.taskId===id);if(!t)fail(404,'NOT_FOUND','任务不存在');getSession(t.sessionId);return t;};
  const timestamp=previous=>new Date(Math.max(Date.parse(now()),(Date.parse(previous)||0)+1)).toISOString();
  const touch=s=>{s.lastUsedAt=timestamp(s.lastUsedAt);return structuredClone(s);};
  const listSessions=(deleted=false)=>structuredClone(sessions.filter(s=>Boolean(s.deletedAt)===deleted).sort((a,b)=>
    deleted?b.deletedAt.localeCompare(a.deletedAt)||a.sessionId.localeCompare(b.sessionId):
      b.lastUsedAt.localeCompare(a.lastUsedAt)||b.createdAt.localeCompare(a.createdAt)||a.sessionId.localeCompare(b.sessionId)));
  function event(t,kind,text,id=randomUUID()) {const e={id,taskId:t.taskId,sessionId:t.sessionId,kind,text,at:now()};events.push(e);return e;}
  function startNext(sessionId) {
    if(closing||controllers.has(sessionId)||blockedSessions.has(sessionId))return;
    const t=tasks.find(t=>t.sessionId===sessionId&&t.state==='queued');if(!t)return;
    const s=getSession(sessionId), agent=agents.find(a=>a.id===s.agentId).name.toLowerCase(),p=projects.find(p=>p.id===s.workspaceCopyId);
    const controller=new AbortController();controllers.set(sessionId,{controller,taskId:t.taskId});t.state='running';t.version++;
    event(t,'status',`已启动本机 ${agent==='codex'?'Codex':'CodeBuddy'}，正在等待真实模型回复。`);
    const messages=tasks.filter(previous=>previous.sessionId===sessionId&&previous.state==='succeeded').flatMap(previous=>[{role:'user',content:previous.text},{role:'assistant',content:events.filter(e=>e.taskId===previous.taskId&&e.kind==='assistant').map(e=>e.text).join('\n')}]);
    messages.push({role:'user',content:t.text});
    const outputs=new Map();
    const work=Promise.resolve().then(()=>runner.run({agent,cwd:p.path,model:t.model,messages,signal:controller.signal,onEvent(value){
      if(controller.signal.aborted||t.state!=='running')return;
      if(value.kind==='model'){s.model=value.model;t.model=value.model;return;}
      if(value.kind!=='assistant'||typeof value.text!=='string')return;
      const old=outputs.get(value.id),next=value.replace?value.text:(old?.text||'')+value.text;
      const bytes=Buffer.byteLength(next)-Buffer.byteLength(old?.text||'');
      if(totalBytes+bytes>16*1024*1024){controller.abort();throw Object.assign(new Error('CLI_OUTPUT_LIMIT'),{code:'CLI_OUTPUT_LIMIT'});}
      totalBytes+=bytes;
      if(old)old.text=next;else outputs.set(value.id,event(t,'assistant',next));
    }})).then(()=>{
      if(controller.signal.aborted){t.state='cancelled';event(t,'status','已停止本机 CLI 任务。');}
      else if(!outputs.size){t.state='failed';event(t,'error',safeErrors.CLI_INCOMPLETE);}
      else {t.state='succeeded';event(t,'status','真实模型回复完成。');}
    },cause=>{
      if(cause.code==='CLEANUP_FAILED'){
        blockedSessions.add(sessionId);t.state='interrupted';event(t,'error','本机 CLI 进程未能确认退出，此会话暂停执行后续任务。请关闭本地服务并检查进程后重启。');return;
      }
      t.state=controller.signal.aborted?'cancelled':'failed';
      const code=controller.signal.aborted?'CLI_CANCELLED':cause.code||cause.message;
      event(t,t.state==='failed'?'error':'status',safeErrors[code]||'本机 CLI 执行失败，请检查本机账号与模型配置。');
    }).finally(()=>{t.version++;controllers.delete(sessionId);running.delete(sessionId);startNext(sessionId);});
    running.set(sessionId,work);
  }
  function createSession(body) {
    if(!body||Object.keys(body).some(key=>!['workspaceCopyId','agentId','model'].includes(key)))throw new Error('请求参数无效');
    if(!agents.some(a=>a.id===body.agentId)||!projects.some(p=>p.id===body.workspaceCopyId))throw new Error('Agent 或项目不存在');
    if(sessions.length>=100)throw new Error('会话数量达到本地限制');
    const s=newSession(body.agentId,body.workspaceCopyId,'新会话');sessions.unshift(s);return structuredClone(s);
  }
  return {
    // This independent legacy runner has no interactive decision protocol, so awaitingReview stays false.
    snapshot:()=>{const visible=listSessions(),ids=new Set(visible.map(s=>s.sessionId));return structuredClone({projects,agents,sessions:visible,tasks:tasks.filter(t=>ids.has(t.sessionId)),events:events.filter(e=>ids.has(e.sessionId)),requests:[],files:[],mock:false,execution:'local',capabilities:runner.describe()});},task,listSessions,
    touchSession(id){return structuredClone(getSession(id));},createSession,
    trashSession(id){
      const s=getSession(id,true);if(s.deletedAt)return;
      if(tasks.some(t=>t.sessionId===id&&!terminal.has(t.state))||controllers.has(id)||blockedSessions.has(id))fail(409,'STATE_CONFLICT','请先停止任务并确认本机 CLI 已结束，再移入回收站。');
      s.deletedAt=timestamp(s.lastUsedAt);
    },
    restoreSession(id){const s=getSession(id,true);s.deletedAt=null;return structuredClone(s);},
    createProjectSession({path:directory,name,agentId}){
      if(!agents.some(a=>a.id===agentId))throw new Error('Agent 不存在');
      if(projects.length>=100)throw new Error('项目数量达到限制');
      let p=projects.find(p=>process.platform==='win32'?p.path.toLowerCase()===directory.toLowerCase():p.path===directory);
      if(!p){p={id:randomUUID(),name,path:directory,description:'本机真实 CLI 工作区',physicalStatus:'AVAILABLE'};projects.push(p);}
      return {project:structuredClone(p),session:createSession({workspaceCopyId:p.id,agentId})};
    },
    submit(sessionId,body,key){
      if(closing)throw new Error('本机执行服务正在关闭');const s=getSession(sessionId);
      if(blockedSessions.has(sessionId))throw new Error('此会话的 CLI 清理未完成，请重启本机服务');
      if(!body||typeof body!=='object'||Array.isArray(body)||Object.keys(body).some(k=>!['text','model','approvalMode','attachmentIds'].includes(k)))throw new Error('请求参数无效');
      if(typeof body.text!=='string'||!body.text.trim()||body.text.length>16000)throw new Error('请输入 1–16000 字符');
      if(body.approvalMode!==undefined&&body.approvalMode!=='read-only')throw new Error('本机真实输出当前仅支持只读模式');
      if(body.attachmentIds!==undefined&&(!Array.isArray(body.attachmentIds)||body.attachmentIds.length))throw new Error('本机真实输出暂不支持附件');
      if(typeof key!=='string'||!key||key.length>128)throw new Error('需要有效幂等键');
      const fingerprint=JSON.stringify({sessionId,body});const existing=keys.get(key);
      if(existing){if(existing.fingerprint!==fingerprint)throw new Error('幂等键对应了不同请求');return structuredClone(existing.receipt);}
      if(tasks.length>=200)throw new Error('任务数量达到本地限制，请重启本机服务');
      const agent=agents.find(a=>a.id===s.agentId).name.toLowerCase();runner.validate(agent,body.model);
      const t={taskId:randomUUID(),commandId:randomUUID(),sessionId,state:'queued',version:0,runtimeEpoch:1,text:body.text,model:body.model||'native-default',approvalMode:'read-only',scenario:'normal',attachments:[],createdAt:now()};tasks.push(t);
      event(t,'user',body.text);event(t,'status','已加入本机执行队列。');touch(s);if(s.title==='新会话'||s.title.endsWith('新会话'))s.title=body.text.slice(0,22);
      const receipt={taskId:t.taskId,commandId:t.commandId,state:'queued'};keys.set(key,{fingerprint,receipt});startNext(sessionId);return structuredClone(receipt);
    },
    cancel(id){
      const t=task(id);if(terminal.has(t.state))throw new Error('任务已结束');
      if(t.state==='queued'){t.state='cancelled';t.version++;event(t,'status','已取消排队任务。');}
      else {t.state='cancelling';t.version++;event(t,'status','正在终止此任务的本机 CLI 进程。');controllers.get(t.sessionId)?.controller.abort();}
      return {commandId:randomUUID(),status:'accepted'};
    },
    async close(){closing=true;for(const {controller}of controllers.values())controller.abort();await Promise.allSettled([...running.values()]);await runner.close();},
  };
}

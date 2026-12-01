import { spawn, execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { access, readFile } from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import { StringDecoder } from 'node:string_decoder';

const fail = code => Object.assign(new Error(code), { code });
const OUTPUT_LIMIT = 1024 * 1024;
const safeSettings = {disableAllHooks:true,autoUpdates:false,promptSuggestionEnabled:false,apiKeyHelper:null,hooks:{},statusLine:null};
const executeFile=promisify(execFile);

/** Only public assistant text and native completion markers cross this boundary. */
export function createOutputParser(agent, emit) {
  const decoder = new StringDecoder('utf8');
  let buffer='', bytes=0, done=false, messageId='response', seenText=false;
  function frame(line) {
    if(!line.trim())return;
    let value;try{value=JSON.parse(line);}catch{throw fail('CLI_PROTOCOL');}
    if(!value||typeof value!=='object')throw fail('CLI_PROTOCOL');
    if(agent==='codebuddy') {
      if(value.type==='stream_event') {
        const e=value.event;
        if(e?.type==='message_start')messageId=e.message?.id||messageId;
        if(e?.type==='content_block_delta'&&e.delta?.type==='text_delta'&&typeof e.delta.text==='string'){
          seenText=true;emit({kind:'assistant',id:messageId,text:e.delta.text,replace:false});
        }
      } else if(value.type==='assistant') {
        const text=(value.message?.content||[]).filter(b=>b.type==='text'&&typeof b.text==='string').map(b=>b.text).join('\n');
        if(text){seenText=true;emit({kind:'assistant',id:value.message.id||messageId,text,replace:true});}
      } else if(value.type==='result') {
        if(value.is_error||value.subtype!=='success')throw fail('CLI_REJECTED');
        if(!seenText&&typeof value.result==='string'&&value.result){seenText=true;emit({kind:'assistant',id:messageId,text:value.result,replace:true});}
        done=true;
      } else if(value.type==='system'&&value.subtype==='init'&&typeof value.model==='string')emit({kind:'model',model:value.model});
    } else {
      if(['item.started','item.updated','item.completed'].includes(value.type)&&value.item?.type==='agent_message'&&typeof value.item.text==='string'){
        seenText=true;emit({kind:'assistant',id:value.item.id||messageId,text:value.item.text,replace:true});
      } else if(value.type==='turn.completed')done=true;
      else if(value.type==='turn.failed')throw fail('CLI_REJECTED');
    }
  }
  function consume(text) {
    buffer+=text;
    let next;while((next=buffer.indexOf('\n'))>=0){const line=buffer.slice(0,next);buffer=buffer.slice(next+1);frame(line);}
  }
  return {
    push(chunk){bytes+=chunk.length;if(bytes>OUTPUT_LIMIT)throw fail('CLI_OUTPUT_LIMIT');consume(decoder.write(chunk));},
    end(){consume(decoder.end());if(buffer){frame(buffer);buffer='';}},
    completed:()=>done&&seenText,
  };
}

async function stopChild(child) {
  if(child.exitCode!==null||child.signalCode!==null)return;
  if(process.platform!=='win32')child.kill('SIGKILL');
  else await new Promise(resolve=>{
    const killer=spawn(path.join(process.env.SystemRoot||'C:/Windows','System32','taskkill.exe'),['/PID',String(child.pid),'/T','/F'],{windowsHide:true,shell:false,stdio:'ignore'});
    let finished=false;
    const finish=failed=>{if(finished)return;finished=true;clearTimeout(timer);if(failed&&child.exitCode===null&&child.signalCode===null){try{child.kill('SIGKILL');}catch{}}resolve();};
    const timer=setTimeout(()=>{killer.kill();finish(true);},5000);
    killer.once('error',()=>finish(true));killer.once('close',code=>finish(code!==0));
  });
  if(child.exitCode!==null||child.signalCode!==null)return;
  await new Promise((resolve,reject)=>{
    const finish=()=>{clearTimeout(timer);resolve();};
    const timer=setTimeout(()=>{child.off('close',finish);reject(fail('CLEANUP_FAILED'));},1000);
    child.once('close',finish);
  });
}

/** Inherit the machine's local proxy without changing user or global CLI configuration. */
export function loopbackProxyEnvironment(enabled,server,env) {
  if(enabled!=='1'||typeof server!=='string')return {};
  const result={};
  for(const protocol of ['http','https']){
    const name=protocol.toUpperCase()+'_PROXY';
    if(Object.keys(env).some(key=>key.toUpperCase()===name))continue;
    const part=server.includes('=')?server.split(';').find(s=>s.startsWith(protocol+'='))?.slice(protocol.length+1):server;
    if(!part||! /^(?:127\.0\.0\.1|localhost):\d{1,5}$/.test(part))continue;
    const port=Number(part.split(':')[1]);if(port<1||port>65535)continue;
    result[name]='http://'+part;
  }
  return result;
}

async function systemProxyEnvironment() {
  if(process.platform!=='win32')return {};
  try{
    const reg=path.join(process.env.SystemRoot||'C:/Windows','System32','reg.exe'),key='HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings';
    const values=await Promise.all(['ProxyEnable','ProxyServer'].map(name=>executeFile(reg,['query',key,'/v',name],{windowsHide:true,timeout:3000,maxBuffer:8192})));
    const enabled=values[0].stdout.match(/ProxyEnable\s+REG_DWORD\s+0x1\b/)?'1':'0';
    return loopbackProxyEnvironment(enabled,values[1].stdout.match(/ProxyServer\s+REG_SZ\s+([^\r\n]+)/)?.[1].trim(),process.env);
  }catch{return {};}
}

function promptFor(messages) {
  if(!Array.isArray(messages)||!messages.length)throw fail('CLI_PROMPT');
  if(messages.length===1)return messages[0].content;
  // Independent processes receive only this workbench session's transcript, never another CLI session.
  const previous=messages.slice(0,-1).map(m=>JSON.stringify({role:m.role,content:m.content})).join('\n');
  return `以下 JSONL 是本会话之前的对话上下文，请延续上下文回答最后一条用户消息。\n<conversation>\n${previous}\n</conversation>\n\n当前用户消息：\n${messages.at(-1).content}`;
}

export function createNativeRunner({launchers={},codebuddyConfig=async()=>({}),codexConfig=async()=>({}),codexModel='',timeoutMs=180000}={}) {
  const children=new Set();let closed=false;
  const describe=()=>({codex:{installed:!!launchers.codex,defaultModel:codexModel,models:codexModel?[{id:codexModel,name:codexModel}]:[]},codebuddy:{installed:!!launchers.codebuddy,models:[]}});
  function validate(agent,model) {
    if(!['codex','codebuddy'].includes(agent)||!launchers[agent])throw fail('CLI_NOT_INSTALLED');
    if(model&&model!=='native-default'&&!/^[a-zA-Z0-9][a-zA-Z0-9._:/-]{0,127}$/.test(model))throw fail('UNKNOWN_MODEL');
  }
  async function run({agent,cwd,model,messages,signal,onEvent}) {
    validate(agent,model);if(closed||signal.aborted)throw fail('CLI_CANCELLED');
    const launcher=launchers[agent];const env={...process.env};delete env.NODE_OPTIONS;
    let selected=model==='native-default'?'':model||'', args;
    if(agent==='codebuddy') {
      const config=await codebuddyConfig();if(signal.aborted)throw fail('CLI_CANCELLED');
      selected=selected||config.model||'';
      if(selected&&!config.models?.some(m=>m.id===selected))throw fail('UNKNOWN_MODEL');
      // API keys stay in the child environment and never enter arguments, HTTP snapshots or logs.
      if(config.runtime){for(const name of Object.keys(env))if(/^CODEBUDDY_|^WORKBUDDY_|^AGENTS_MASTER_MODEL_KEY$/i.test(name))delete env[name];Object.assign(env,config.runtime.env);}
      Object.assign(env,{DISABLE_TELEMETRY:'1',DISABLE_ERROR_REPORTING:'1',DISABLE_AUTOUPDATER:'1',CODEBUDDY_DISABLE_CRON:'1',CODEBUDDY_CODE_DISABLE_BACKGROUND_TASKS:'1'});
      args=['--print','--verbose','--output-format','stream-json','--include-partial-messages','--input-format','text','--no-session-persistence','--tools','','--permission-mode','plan','--setting-sources','none','--strict-mcp-config','--mcp-config','{"mcpServers":{}}','--settings',JSON.stringify({...config.runtime?.settings,...safeSettings})];
      if(selected)args.push('--model',selected);
    } else {
      const config=await codexConfig(cwd);if(signal.aborted)throw fail('CLI_CANCELLED');
      Object.assign(env,config.env);
      selected=selected||codexModel;
      args=['exec','--json','--ephemeral','--ignore-rules','--sandbox','read-only','--skip-git-repo-check','--color','never','--disable','hooks','--disable','plugins','--disable','apps','--disable','skill_mcp_dependency_install','-c','approval_policy="never"','-c','features.multi_agent=false',...(config.args||[])];
      if(selected)args.push('--model',selected);
      args.push('-');
    }
    const prompt=promptFor(messages);if(Buffer.byteLength(prompt)>2*OUTPUT_LIMIT)throw fail('CLI_CONTEXT_LIMIT');
    if(selected)onEvent({kind:'model',model:selected});
    await new Promise((resolve,reject)=>{
      let error, settled=false, stderrBytes=0;
      const child=spawn(launcher.command,[...(launcher.args||[]),...args],{cwd,env,shell:false,windowsHide:true,stdio:['pipe','pipe','pipe']});children.add(child);
      const parser=createOutputParser(agent,e=>{if(!error&&!signal.aborted)onEvent(e);});
      const stop=code=>{if(!error){error=fail(code);void stopChild(child).catch(()=>{error=fail('CLEANUP_FAILED');finish(-1);});}};
      const aborted=()=>stop('CLI_CANCELLED');signal.addEventListener('abort',aborted,{once:true});if(signal.aborted)aborted();
      const timer=setTimeout(()=>stop('CLI_TIMEOUT'),timeoutMs);
      const finish=code=>{
        if(settled)return;settled=true;clearTimeout(timer);signal.removeEventListener('abort',aborted);
        if(child.exitCode!==null||child.signalCode!==null||code==='spawn-error')children.delete(child);
        try{if(!error)parser.end();}catch(e){error=e;}
        if(error)reject(error);else if(code!==0)reject(fail('CLI_EXITED'));else if(!parser.completed())reject(fail('CLI_INCOMPLETE'));else resolve();
      };
      child.once('error',()=>{error=fail('CLI_SPAWN_FAILED');finish('spawn-error');});child.once('close',code=>{children.delete(child);finish(code);});
      child.stdout.on('data',chunk=>{if(error)return;try{parser.push(chunk);}catch(e){stop(e.code||'CLI_PROTOCOL');}});
      child.stderr.on('data',chunk=>{stderrBytes+=chunk.length;if(stderrBytes>OUTPUT_LIMIT)stop('CLI_OUTPUT_LIMIT');});
      for(const stream of [child.stdin,child.stdout,child.stderr])stream.on('error',()=>stop('CLI_IO_ERROR'));
      child.stdin.end(prompt);
    });
  }
  return {describe,validate,run,async close(){closed=true;const results=await Promise.allSettled([...children].map(stopChild));if(results.some(r=>r.status==='rejected'))throw fail('CLEANUP_FAILED');}};
}

export async function createHostNativeRunner(localCli) {
  const launchers={};
  for(const directory of (process.env.PATH||process.env.Path||'').split(path.delimiter)){
    if(!directory)continue;const command=path.join(directory.replace(/^"|"$/g,''),process.platform==='win32'?'codex.exe':'codex');
    try{await access(command);launchers.codex={command};break;}catch{}
  }
  const codebuddy=path.join(process.env.APPDATA||'', 'npm','node_modules','@tencent-ai','codebuddy-code','bin','codebuddy');
  try{await access(codebuddy);launchers.codebuddy={command:process.execPath,args:[codebuddy]};}catch{}
  let codexModel='';const modelArgs=[];
  try{const config=await readFile(path.join(process.env.CODEX_HOME||path.join(os.homedir(),'.codex'),'config.toml'),'utf8');const top=config.split(/^\s*\[/m)[0];codexModel=top.match(/^\s*model\s*=\s*["']([a-zA-Z0-9._:/-]+)["']/m)?.[1]||'';
    for(const key of ['model_reasoning_effort','service_tier']){const value=top.match(new RegExp('^\\s*'+key+'\\s*=\\s*["\']([a-zA-Z0-9_-]+)["\']','m'))?.[1];if(value)modelArgs.push('-c',key+'='+JSON.stringify(value));}
  }catch{}
  const proxy=await systemProxyEnvironment();
  async function codexConfig(cwd){
    // Listing configuration does not start any server. Disable every discovered project/user MCP;
    // an empty table alone would merge with, rather than remove, existing configuration.
    let servers;
    try{const result=await executeFile(launchers.codex.command,['mcp','list','--json','--disable','plugins','--disable','apps','--disable','hooks'],{cwd,windowsHide:true,timeout:10000,maxBuffer:OUTPUT_LIMIT});servers=JSON.parse(result.stdout);if(!Array.isArray(servers))throw new Error();}catch{throw fail('CLI_CONFIG_FAILED');}
    const args=[...modelArgs];
    for(const server of servers){if(typeof server.name!=='string'||!/^[a-zA-Z0-9_-]{1,128}$/.test(server.name))throw fail('CLI_CONFIG_FAILED');args.push('-c','mcp_servers.'+server.name+'.enabled=false');}
    return {args,env:proxy};
  }
  return createNativeRunner({launchers,codexModel,codexConfig,codebuddyConfig:localCli.executionConfig});
}

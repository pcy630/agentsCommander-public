import {useEffect,useRef,useState,type FormEvent} from 'react';
import QRCode from 'qrcode';
import {acknowledgeSetup,authSession,authorizeSetup,completeSetup,HttpError,setupEnrollment,setupResult,type SetupEnrollment,type SetupResult} from '../api/client';
import {completeWithRecovery} from './setup-flow.mjs';
import {APP_NAME,BRAND_MARK} from './brand';

type Step='loading'|'code'|'enrollment'|'password'|'totp'|'result';
export function SetupWizard({initialResult,onRefresh}:{initialResult?:SetupResult;onRefresh:()=>void}){
 const [step,setStep]=useState<Step>(initialResult?'result':'loading');
 const [enrollment,setEnrollment]=useState<SetupEnrollment>(),[result,setResult]=useState(initialResult);
 const [authorizationExpiresAt,setAuthorizationExpiresAt]=useState<string>();
 const [code,setCode]=useState(''),[password,setPassword]=useState(''),[confirmation,setConfirmation]=useState(''),[totp,setTotp]=useState('');
 const [qr,setQr]=useState(''),[saved,setSaved]=useState(false),[error,setError]=useState(''),[notice,setNotice]=useState(''),[busy,setBusy]=useState(false);
 const locked=useRef(false),controller=useRef(new AbortController());
 const heading=useRef<HTMLHeadingElement>(null);
 function clearSecrets(){setEnrollment(undefined);setAuthorizationExpiresAt(undefined);setQr('');setPassword('');setConfirmation('');setCode('');setTotp('');}
 function showResult(value:SetupResult){clearSecrets();setResult(value);setSaved(false);setStep('result');}
 async function readEnrollment(signal:AbortSignal){
  const value=await setupEnrollment(signal);
  if(!signal.aborted){setEnrollment(value);setAuthorizationExpiresAt(undefined);setStep('password');}
 }

 useEffect(()=>{
  const current=new AbortController();controller.current=current;
  if(!initialResult)void readEnrollment(current.signal).catch(cause=>{
   if(current.signal.aborted)return;
   if(cause instanceof HttpError&&cause.status===401)setStep('code');
   else{setStep('enrollment');setError('无法连接初始化服务，请重试读取验证器信息。');}
  });
  return()=>current.abort();
 },[initialResult]);
 useEffect(()=>{if(step!=='loading')heading.current?.focus();},[step]);
 useEffect(()=>{
  if(step!=='totp'||!enrollment){setQr('');return;}
  let active=true;
  void QRCode.toDataURL(enrollment.otpauthUri,{width:240,margin:2,errorCorrectionLevel:'M'}).then(value=>{if(active)setQr(value);}).catch(()=>{if(active)setError('二维码生成失败，请使用下方密钥手动绑定。');});
  return()=>{active=false;};
 },[step,enrollment]);
 useEffect(()=>{
  const deadline=result?.expiresAt??enrollment?.expiresAt??authorizationExpiresAt;if(!deadline)return;
  const timer=window.setTimeout(()=>{
   controller.current.abort();controller.current=new AbortController();locked.current=false;setBusy(false);
   clearSecrets();setResult(undefined);setSaved(false);
   if(result){onRefresh();return;}
   setStep('code');setError('初始化会话已过期，请在服务器重新签发初始化码。');
   void authSession(controller.current.signal).catch(()=>setError('初始化会话已过期，无法连接认证服务，请刷新重试。'));
  },Math.max(0,Date.parse(deadline)-Date.now()));
  return()=>window.clearTimeout(timer);
 },[enrollment,result,authorizationExpiresAt,onRefresh]);

 async function fail(cause:unknown,stage:Step,signal:AbortSignal){
  if(signal.aborted)return;
  if(cause instanceof HttpError){
   if(cause.status===429){setError('尝试过多，请稍后重试。');return;}
   if(cause.status===403){
    setTotp('');if(stage==='code')setCode('');
    try{await authSession(signal);if(!signal.aborted)setError(stage==='enrollment'?'验证信息已刷新，请重试读取验证器信息。':'验证信息已刷新，请重新输入验证码并提交。');}catch{if(!signal.aborted)setError('无法连接认证服务，请重试。');}
    return;
   }
   if(cause.status===409){clearSecrets();setResult(undefined);onRefresh();return;}
   if(cause.status===401){
    if(stage==='result'){clearSecrets();setResult(undefined);onRefresh();return;}
    if(stage==='totp'){
     // Invalid TOTP and expired authorization share 401. Only a live enrollment allows retry.
     try{await setupEnrollment(signal);if(!signal.aborted){setTotp('');setError('验证码不正确，请检查验证器时间并重试。');}return;}
     catch(checkError){if(signal.aborted)return;if(!(checkError instanceof HttpError&&checkError.status===401)){setTotp('');setError('无法连接初始化服务，请稍后重试验证码。');return;}}
    }
    clearSecrets();setStep('code');setError(stage==='code'?'初始化码无效或已过期，请检查后重试。':'初始化会话已过期，请在服务器重新签发初始化码。');
    try{await authSession(signal);}catch{if(!signal.aborted)setError('无法连接认证服务，请重试。');}
    return;
   }
   if(cause.status===400){setTotp('');setError('请检查密码确认和六位验证码后重试。');return;}
  }
  setError(stage==='result'?'确认失败，恢复码仍保留在此页，请重试。':stage==='enrollment'?'无法连接初始化服务，请重试读取验证器信息。':'无法连接初始化服务；若创建已完成，可重试或刷新取回恢复码。');
 }
 async function run(work:(signal:AbortSignal)=>Promise<void>){
  if(locked.current)return;
  locked.current=true;setBusy(true);setError('');setNotice('');const signal=controller.current.signal,currentStep=step;
  try{await work(signal);}catch(cause){await fail(cause,currentStep,signal);}finally{if(!signal.aborted){locked.current=false;setBusy(false);}}
 }
 function submit(event:FormEvent){
  event.preventDefault();
  if(step==='password'){
   if(password.length<12||password!==confirmation){setError('密码至少需要 12 个字符，且两次输入必须相同。');return;}
   setError('');setStep('totp');return;
  }
  if(step==='code')void run(async signal=>{
   const authorization=await authorizeSetup(code.trim(),signal);if(signal.aborted)return;
   setCode('');setAuthorizationExpiresAt(authorization.expiresAt);setStep('enrollment');
   // The code is consumed now. A failed read must retry GET enrollment, never authorize again.
   try{await readEnrollment(signal);}catch(cause){await fail(cause,'enrollment',signal);}
  });
  if(step==='enrollment')void run(readEnrollment);
  if(step==='totp')void run(async signal=>{const value=await completeWithRecovery(()=>completeSetup({password,passwordConfirmation:confirmation,totp},signal),()=>setupResult(signal));if(!signal.aborted)showResult(value);});
  if(step==='result'&&saved)void run(async signal=>{await acknowledgeSetup(signal);if(!signal.aborted){clearSecrets();setResult(undefined);onRefresh();}});
 }
 async function copyCodes(){
  if(!result)return;
  try{await navigator.clipboard.writeText(result.recoveryCodes.join('\n'));setNotice('恢复码已复制，请存放在安全位置。');}catch{setError('无法复制，请下载或手动保存恢复码。');}
 }
 function downloadCodes(){
  if(!result)return;
  const url=URL.createObjectURL(new Blob([result.recoveryCodes.join('\n')+'\n'],{type:'text/plain;charset=utf-8'}));
  const link=document.createElement('a');link.href=url;link.download='agentsCommander-recovery-codes.txt';link.click();window.setTimeout(()=>URL.revokeObjectURL(url),0);setNotice('请确认下载文件已妥善保存。');
 }
 const title=step==='result'?'保存恢复码':step==='password'?'设置管理员密码':step==='totp'?'绑定验证器':step==='enrollment'?'读取验证器信息':'初始化工作台';
 return <main className="login-screen"><section className="login-card setup-card" aria-busy={busy||step==='loading'}>
  <div className="login-brand"><span className="login-brand-mark">{BRAND_MARK}</span><span>{APP_NAME}</span></div>
  <h1 className="login-title" ref={heading} tabIndex={-1}>{title}</h1>
  <p className="login-sub">{step==='result'?'每个恢复码仅可使用一次。请在离开前保存；确认后服务器会清除这份恢复码。':step==='totp'?'使用验证器扫描二维码，或手动输入密钥，然后输入当前六位验证码。':step==='password'?'密码至少需要 12 个字符。此账户用于管理整个工作台。':step==='enrollment'?'连接恢复后可继续读取验证器信息，无需再次输入已使用的初始化码。':'在服务器本地签发一次性初始化码后继续。初始化授权在 15 分钟后过期。'}</p>
  {step==='loading'?<p role="status">正在检查初始化会话…</p>:<form className="login-form" onSubmit={submit}>
   {step==='code'&&<label className="login-field">初始化码<input type="password" autoComplete="off" value={code} onChange={e=>setCode(e.target.value)} maxLength={256} required disabled={busy}/></label>}
   {step==='password'&&<><label className="login-field">设置密码<input type="password" autoComplete="new-password" minLength={12} maxLength={1024} value={password} onChange={e=>setPassword(e.target.value)} required/></label><label className="login-field">确认密码<input type="password" autoComplete="new-password" minLength={12} maxLength={1024} value={confirmation} onChange={e=>setConfirmation(e.target.value)} required/></label></>}
   {step==='totp'&&enrollment&&<><div className="setup-qr">{qr?<img src={qr} alt="验证器绑定二维码" width={240} height={240}/>:<p role="status">正在本地生成二维码…</p>}</div><p className="login-note">手动绑定密钥：<code className="setup-secret">{enrollment.secret}</code></p><label className="login-field">六位验证码<input type="text" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" minLength={6} maxLength={6} value={totp} onChange={e=>setTotp(e.target.value)} required disabled={busy}/></label></>}
   {step==='result'&&result&&<><ul className="setup-codes" aria-label="单次恢复码">{result.recoveryCodes.map(value=><li key={value}><code>{value}</code></li>)}</ul><div className="setup-actions"><button type="button" onClick={()=>void copyCodes()}>复制恢复码</button><button type="button" onClick={downloadCodes}>下载恢复码</button></div><label className="login-checkbox"><input type="checkbox" checked={saved} onChange={e=>setSaved(e.target.checked)} disabled={busy}/>我已安全保存恢复码</label></>}
   {error&&<p className="form-error" role="alert">{error}</p>}{notice&&<p className="login-note" role="status">{notice}</p>}
   <button className="login-submit" type="submit" disabled={busy||(step==='result'&&!saved)}>{busy?'正在处理…':step==='code'?'验证初始化码':step==='enrollment'?'重试读取验证器信息':step==='password'?'继续绑定验证器':step==='totp'?'创建管理员':'已保存，返回登录'}</button>
  </form>}
 </section></main>;
}

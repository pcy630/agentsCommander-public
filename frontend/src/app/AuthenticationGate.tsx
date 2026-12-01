import {useEffect,useRef,useState,type ReactNode,type FormEvent} from 'react';
import {authSession,login,HttpError,setupResult,setupStatus,type AuthSession,type SetupResult} from '../api/client';
import {loginAttempt} from '../api/login-attempt.mjs';
import {submitLabel,toggleRecovery,verificationField} from './login-form.mjs';
import {APP_NAME,BRAND_MARK} from './brand';
import {SetupWizard} from './SetupWizard';
import {loadAuthentication} from './setup-flow.mjs';
export function AuthenticationGate({children}:{children:(session:AuthSession,expired:()=>void)=>ReactNode}){
 const [session,setSession]=useState<AuthSession>(),[error,setError]=useState(''),[password,setPassword]=useState(''),[code,setCode]=useState(''),[recovery,setRecovery]=useState(false),[busy,setBusy]=useState(false);
 const [mode,setMode]=useState<'setup'|'login'|'application'>(),[result,setResult]=useState<SetupResult>(),[loading,setLoading]=useState(true);
 const active=useRef<AbortController|undefined>(undefined),generation=useRef(0),authenticated=useRef(false),submitting=useRef(false);
 async function refresh(){
  active.current?.abort();const controller=new AbortController();active.current=controller;const current=++generation.current;
  authenticated.current=false;setSession(undefined);setResult(undefined);setMode(undefined);setPassword('');setCode('');setError('');setLoading(true);
  try{const state=await loadAuthentication({signal:controller.signal,authSession:()=>authSession(controller.signal),setupResult:()=>setupResult(controller.signal),setupStatus:()=>setupStatus(controller.signal)});
   if(controller.signal.aborted||generation.current!==current)return;
   setSession(state.session);setResult(state.result);setMode(state.mode);authenticated.current=state.mode==='application'&&state.session.authenticated;
  }catch{if(!controller.signal.aborted&&generation.current===current)setError('无法连接认证与初始化服务，请重试。');}
  finally{if(!controller.signal.aborted&&generation.current===current)setLoading(false);}
 }
 useEffect(()=>{
  void refresh();
  // Setup probes and invalid TOTP legitimately return 401; only an active business session expires here.
  const expired=()=>{if(authenticated.current)void refresh();};
  window.addEventListener('console-auth-expired',expired);
  return()=>{active.current?.abort();generation.current++;authenticated.current=false;window.removeEventListener('console-auth-expired',expired);};
 },[]);
 async function submit(event:FormEvent){event.preventDefault();if(submitting.current)return;submitting.current=true;setBusy(true);setError('');const current=generation.current;try{const result=await loginAttempt(()=>login(password,code,recovery),authSession);if(current!==generation.current)return;setSession(result.session);setMode(result.session.authenticated?'application':'login');authenticated.current=result.session.authenticated;setError(result.retry?'登录表单已过期，已刷新验证信息；请重新输入验证码并点击登录。':'');if(!result.retry)setPassword('');setCode('');}catch(e){if(current===generation.current){setError(e instanceof HttpError&&e.status===429?'尝试过多，请稍后重试。':'登录失败，请检查密码和验证码。');setCode('');}}finally{submitting.current=false;setBusy(false);}}
 if(mode==='application'&&session?.authenticated)return <>{children(session,()=>{void refresh();})}</>;
 if(mode==='setup')return <SetupWizard initialResult={result} onRefresh={()=>{void refresh();}}/>;
 if(mode!=='login')return <main className="login-screen"><section className="login-card"><div className="login-brand"><span className="login-brand-mark">{BRAND_MARK}</span><span>{APP_NAME}</span></div><h1 className="login-title">连接工作台</h1>{loading?<p className="login-sub" role="status">正在检查认证与初始化状态…</p>:<><p className="form-error" role="alert">{error}</p><button className="login-submit" onClick={()=>{void refresh();}}>重试连接</button></>}</section></main>;
 const verification=verificationField(recovery);
 return <main className="login-screen"><section className="login-card"><div className="login-brand"><span className="login-brand-mark">{BRAND_MARK}</span><span>{APP_NAME}</span></div><h1 className="login-title">登录到工作台</h1><p className="login-sub">使用服务器管理员账户继续。</p><form className="login-form" onSubmit={submit}><label className="login-field">密码<input type="password" autoFocus autoComplete="current-password" value={password} onChange={e=>setPassword(e.target.value)} required maxLength={1024}/></label><label className="login-field">{verification.label}<input aria-label={verification.ariaLabel} type="password" autoComplete={verification.autoComplete} inputMode={verification.inputMode} value={code} onChange={e=>setCode(e.target.value)} required maxLength={verification.maxLength}/></label><label className="login-checkbox"><input type="checkbox" checked={recovery} onChange={e=>{const next=toggleRecovery({recovery,code},e.target.checked);setRecovery(next.recovery);setCode(next.code);}}/>使用单次恢复码</label>{error&&<p className="form-error" role="alert">{error}</p>}<button className="login-submit" type="submit" disabled={busy||!session?.csrfToken}>{submitLabel(busy)}</button></form><p className="login-note">管理员由服务器本地维护命令初始化。</p></section></main>;
}

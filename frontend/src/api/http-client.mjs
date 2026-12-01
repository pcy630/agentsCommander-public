let csrf='';
export function setCsrfToken(value){csrf=value;}
export class HttpError extends Error{constructor(status,code,details){super(code||`请求失败 (${status})`);this.name='HttpError';this.status=status;this.code=code;this.details=details&&typeof details==='object'&&!Array.isArray(details)?details:null;}}
/**
 * Reads one answer. A 2xx must carry the JSON its contract promises: a truncated or non-JSON body is a
 * failed read, never an empty object the caller could mistake for an explicit receipt. The only empty
 * answers are the statuses that mean "no body" by contract (204/205), returned as an explicit null.
 */
async function parseBody(response){
 const text=await response.text();
 if(!text.trim()){
  if(response.status===204||response.status===205)return null;
  if(response.ok)throw new HttpError(response.status,'INVALID_RESPONSE');
  return null;
 }
 try{return JSON.parse(text);}catch{
  if(response.ok)throw new HttpError(response.status,'INVALID_RESPONSE');
  return null;
 }
}
/**
 * The status is the authority for a failed request, so an unreadable error body is best effort: the
 * caller still gets its HttpError(status) and the 401 notice. A 2xx body that cannot be read is a failed
 * read and must reject — the request may have committed, but this answer proves nothing.
 */
async function bodyOf(response){
 try{return await parseBody(response);}catch(cause){if(response.ok)throw cause;return null;}
}
/**
 * One request. `method` defaults to GET when there is no body and POST when there is, which is what every
 * pre-existing call site means; the write verbs the console now needs (PATCH, DELETE) pass it explicitly.
 *
 * <p>A DELETE carries no body but is still a write, so the CSRF token travels whenever the verb is not GET
 * — deriving it from "has a body" was only ever true while the client had no body-less write.
 */
export async function request(path,body,key,signal,method){
 const verb=method??(body===undefined?'GET':'POST');
 const response=await fetch(path,{method:verb,credentials:'same-origin',signal,headers:{'Content-Type':'application/json',...(key?{'Idempotency-Key':key}:{}),...(verb!=='GET'&&csrf?{'X-CSRF-Token':csrf}:{})},body:body===undefined?undefined:JSON.stringify(body)});
 const data=await bodyOf(response);
 if(!response.ok){if(response.status===401&&typeof window!=='undefined')window.dispatchEvent(new Event('console-auth-expired'));throw new HttpError(response.status,data?.code||data?.message,data);}
 return data;
}
/** Binary responses share the authenticated client's CSRF state and error semantics. */
export async function download(path,body,signal){
 const response=await fetch(path,body===undefined
  ?{method:'GET',credentials:'same-origin',cache:'no-store',redirect:'error',signal}
  :{method:'POST',credentials:'same-origin',signal,
    headers:{'Content-Type':'application/json',...(csrf?{'X-CSRF-Token':csrf}:{})},body:JSON.stringify(body)});
 if(!response.ok){
  const data=await bodyOf(response);
  if(response.status===401&&typeof window!=='undefined')window.dispatchEvent(new Event('console-auth-expired'));
  throw new HttpError(response.status,data?.code||data?.message,data);
 }
 const contentType=(response.headers.get('Content-Type')??'').split(';')[0].toLowerCase().trim();
 if(body===undefined&&response.status!==200)throw new HttpError(response.status,'INVALID_RESPONSE');
 if(contentType!=='application/octet-stream'&&contentType!=='application/zip')throw new HttpError(response.status,'INVALID_RESPONSE');
 const disposition=response.headers.get('Content-Disposition')??'';
 let fileName='workspace-files';
 const encoded=disposition.match(/filename\*\s*=\s*UTF-8''([^;]+)/i);
 if(encoded){try{fileName=decodeURIComponent(encoded[1].trim());}catch{/* Fall back to the plain filename below. */}}
 if(fileName==='workspace-files'){
  const plain=disposition.match(/filename\s*=\s*(?:"([^"\r\n]*)"|([^;\r\n]*))/i);
  if(plain)fileName=plain[1]??plain[2].trim();
 }
 return {blob:await response.blob(),fileName};
}
/**
 * The upload answer, read with the same rule as every other answer: a 2xx must carry its JSON.
 *
 * <p>An upload is created by the contract's 200/201 with the stored attachment, so an empty 2xx (204 in
 * particular) is a broken answer, not "the server stored it quietly": accepting it would only surface
 * later as a card that looks ready with no id to bind, which says nothing about the real problem.
 */
function uploadBody(xhr){
 const text=typeof xhr.responseText==='string'?xhr.responseText:'';
 if(!text.trim())throw new HttpError(xhr.status,'INVALID_RESPONSE');
 try{return JSON.parse(text);}catch{throw new HttpError(xhr.status,'INVALID_RESPONSE');}
}
/**
 * One file upload with progress.
 *
 * <p>`fetch` cannot report how much of a request body has been sent, and an upload without a progress
 * bar is a card that looks stuck — so this is the one place the client uses `XMLHttpRequest`. Everything
 * else matches `request`: the CSRF token travels with the write, `Idempotency-Key` is the caller's, the
 * browser sets the multipart boundary (so no `Content-Type` here), a 2xx body must parse, and a 401
 * announces the expired session exactly once.
 *
 * <p>`onProgress` receives a 0..1 fraction; the transport's own 0..1 is used so the caller never divides
 * two numbers it cannot see. An aborted request rejects with `ABORTED`, which the page drops quietly
 * because the draft it belonged to is already gone.
 */
export function upload(path,file,key,onProgress,signal){
 return new Promise((resolve,reject)=>{
  const xhr=new XMLHttpRequest();
  let settled=false;
  let abortHandler=null;
  /** Settles once and detaches the signal listener, so a finished upload leaves nothing to abort. */
  const settle=()=>{
   if(settled)return false;
   settled=true;
   if(signal&&abortHandler)signal.removeEventListener('abort',abortHandler);
   return true;
  };
  const fail=error=>{if(settle())reject(error);};
  const done=value=>{if(settle())resolve(value);};
  xhr.open('POST',path,true);
  xhr.withCredentials=true;
  if(key)xhr.setRequestHeader('Idempotency-Key',key);
  if(csrf)xhr.setRequestHeader('X-CSRF-Token',csrf);
  if(xhr.upload){
   xhr.upload.onprogress=event=>{
    if(!settled&&event.lengthComputable&&onProgress)onProgress(event.total>0?event.loaded/event.total:0);
   };
  }
  xhr.onload=()=>{
   let data=null;
   let invalid=null;
   try{data=uploadBody(xhr);}catch(cause){invalid=cause;}
   if(xhr.status<200||xhr.status>=300){
    if(xhr.status===401&&typeof window!=='undefined')window.dispatchEvent(new Event('console-auth-expired'));
    fail(new HttpError(xhr.status,data?.code||data?.message,data));
    return;
   }
   if(invalid)fail(invalid);else done(data);
  };
  xhr.onerror=()=>fail(new HttpError(0,'NETWORK_ERROR'));
  xhr.onabort=()=>fail(new HttpError(0,'ABORTED'));
  if(signal){
   if(signal.aborted){fail(new HttpError(0,'ABORTED'));return;}
   abortHandler=()=>xhr.abort();
   signal.addEventListener('abort',abortHandler,{once:true});
  }
  const form=new FormData();
  form.append('file',file);
  xhr.send(form);
 });
}
export async function requestMultipart(path,form,key,signal){
 const response=await fetch(path,{method:'POST',credentials:'same-origin',signal,headers:{...(key?{'Idempotency-Key':key}:{}),...(csrf?{'X-CSRF-Token':csrf}:{})},body:form});
 const data=await bodyOf(response);
 if(!response.ok){if(response.status===401&&typeof window!=='undefined')window.dispatchEvent(new Event('console-auth-expired'));throw new HttpError(response.status,data?.code||data?.message,data);}
 return data;
}

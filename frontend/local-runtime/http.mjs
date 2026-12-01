import http from 'node:http';
import { randomBytes, timingSafeEqual } from 'node:crypto';

export function createLocalRuntimeServer({store,allowedHosts,allowedOrigins,handlers=[],token=randomBytes(32).toString('hex')}) {
  const hosts=new Set(allowedHosts),origins=new Set(allowedOrigins);
  const fail=(status,message)=>{throw Object.assign(new Error(message),{safeStatus:status});};
  return http.createServer(async(req,res)=>{
    const send=(status,body)=>{if(res.destroyed||res.writableEnded)return;res.writeHead(status,{'Content-Type':'application/json; charset=utf-8','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'});res.end(status===204?undefined:JSON.stringify(body));};
    try {
      if(!hosts.has(req.headers.host)||(req.headers.origin!==undefined&&!origins.has(req.headers.origin))||req.headers['sec-fetch-site']==='cross-site')fail(403,'请求来源校验失败，请刷新页面。');
      // Existing file/profile tools retain their own independent CSRF tokens and validations.
      for(const handler of handlers)if(handler&&await handler(req,res,store))return;
      const url=new URL(req.url,'http://127.0.0.1'),pathname=url.pathname;
      if(req.method==='GET'){
        if(pathname==='/api/demo/bootstrap')return send(200,{...store.snapshot(),csrfToken:token});
        if(pathname==='/api/sessions'){
          const deleted=url.searchParams.get('deleted');
          if(deleted!==null&&deleted!=='true'&&deleted!=='false')fail(400,'请求参数无效。');
          return send(200,store.listSessions(deleted==='true'));
        }
        if(pathname==='/api/requests')return send(200,[]);
      }
      if(req.method!=='POST'&&req.method!=='DELETE')fail(404,'本机执行接口不存在。');
      const supplied=req.headers['x-csrf-token'];
      if(!origins.has(req.headers.origin)||typeof supplied!=='string'||Buffer.byteLength(supplied)!==Buffer.byteLength(token)||!timingSafeEqual(Buffer.from(supplied),Buffer.from(token)))fail(403,'请求来源校验失败，请刷新页面。');
      const deletedSession=pathname.match(/^\/api\/sessions\/([^/]+)$/);
      if(req.method==='DELETE'){
        if(!deletedSession)fail(404,'本机执行接口不存在。');
        store.trashSession(decodeURIComponent(deletedSession[1]));return send(204);
      }
      if(!/^application\/json(?:\s*;\s*charset=utf-8)?$/i.test(req.headers['content-type']||''))fail(415,'请求必须使用 JSON。');
      let size=0;const chunks=[];for await(const chunk of req){size+=chunk.length;if(size>100000)fail(413,'请求内容过大。');chunks.push(chunk);}
      if(req.aborted||!req.complete||res.destroyed)return;
      let body;try{body=JSON.parse(Buffer.concat(chunks).toString());}catch{fail(400,'请求参数无效。');}
      if(!body||typeof body!=='object'||Array.isArray(body))fail(400,'请求参数无效。');
      if(pathname==='/api/sessions')return send(201,store.createSession(body));
      let match=pathname.match(/^\/api\/(?:demo\/)?sessions\/([^/]+)\/(touch|restore)$/);
      if(match){if(Object.keys(body).length)fail(400,'请求参数无效。');return send(200,match[2]==='touch'?store.touchSession(decodeURIComponent(match[1])):store.restoreSession(decodeURIComponent(match[1])));}
      match=pathname.match(/^\/api\/sessions\/([^/]+)\/tasks$/);
      if(match)return send(202,store.submit(match[1],body,req.headers['idempotency-key']));
      match=pathname.match(/^\/api\/tasks\/([^/]+)\/cancel$/);
      if(match){if(Object.keys(body).length)fail(400,'请求参数无效。');return send(202,store.cancel(match[1]));}
      fail(404,'本机执行接口不存在。');
    }catch(error){send(error.safeStatus||400,{...(error.code==='NOT_FOUND'||error.code==='STATE_CONFLICT'?{code:error.code,retryable:false}:{}),message:error.safeStatus?error.message:/^(请求参数|会话不存在|Agent 或项目|请输入|需要有效|本机真实输出|幂等键|任务数量|会话数量|任务已结束|本机执行服务)/.test(error.message)?error.message:'本机操作失败，请检查 CLI 安装和模型配置。'});}
  });
}

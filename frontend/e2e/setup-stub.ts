/** Isolated setup server double. No API request can reach a real service. */
export interface SetupOptions {
 initialized?: boolean; authorized?: boolean; result?: boolean; authorizeFailures?: number;
 wrongTotp?: boolean; loseComplete?: boolean; acknowledgeFailures?: number; offline?: boolean;
 csrfExpired?: boolean; enrollmentLifetime?: number;
 completeDelay?: number; expiredDuringComplete?: boolean; authorizeStatus?: number;
 networkEnrollmentAfterComplete?: boolean; resultLifetime?: number;
 firstSessionDelay?: number;
 enrollmentFailures?: number; enrollmentFailure?: 'network'|'503'; enrollmentFailureAfterReload?: boolean;
}
export function installSetupStub(options: SetupOptions) {
 const calls: string[] = [];
 (window as unknown as {__setupCalls: string[]}).__setupCalls = calls;
 let authorized = options.authorized ?? sessionStorage.getItem('fake-setup-authorized') === 'yes';
 let completed = options.result ?? sessionStorage.getItem('fake-setup-completed') === 'yes';
 let acknowledged = sessionStorage.getItem('fake-setup-acknowledged') === 'yes';
 let initialized = options.initialized ?? (completed || acknowledged);
 let failures = options.authorizeFailures ?? 0, ackFailures = options.acknowledgeFailures ?? 0;
 let csrfExpired = options.csrfExpired ?? false;
 let completeAttempted = false;
 let sessionCalls = 0;
 let enrollmentFailures=options.enrollmentFailures??0;
 const isReload=sessionStorage.getItem('fake-setup-loaded')==='yes';sessionStorage.setItem('fake-setup-loaded','yes');
 let consumed=sessionStorage.getItem('fake-setup-consumed')==='yes';
 const json = (status: number, body: unknown) => new Response(JSON.stringify(body), {status, headers: {'Content-Type':'application/json'}});
 const error = (status: number, code: string) => json(status, {code, retryable:false});
 const expiresAt = () => new Date(Date.now() + 900_000).toISOString();
 const resultExpiry=Date.now()+(options.resultLifetime??900_000);
 const result = () => ({actorId:'11111111-1111-4111-8111-111111111111', recoveryCodes:['AAAA-BBBB-CCCC-DDDD', 'EEEE-FFFF-GGGG-HHHH'], expiresAt:new Date(resultExpiry).toISOString()});
 const native = window.fetch.bind(window);
 window.fetch = async (input, init) => {
  const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
  const url = new URL(raw, location.origin);
  if (url.origin !== location.origin) throw new Error('External requests forbidden in setup test');
  if (!url.pathname.startsWith('/api/')) return native(input, init);
  const path = url.pathname, method = init?.method ?? 'GET';
  calls.push(`${method} ${path}`);
  if (path === '/api/auth/session') {
   if(sessionCalls++===0&&options.firstSessionDelay){
    await new Promise(resolve=>setTimeout(resolve,options.firstSessionDelay));
    (window as unknown as {__firstSessionReleased:boolean}).__firstSessionReleased=true;
    return json(200,{authenticated:true,csrfToken:'abandoned-old-csrf'});
   }
   return json(200, {authenticated:false, csrfToken:authorized ? 'setup-csrf' : 'anonymous-csrf'});
  }
  if (path === '/api/setup/result') return completed && !acknowledged && Date.now()<resultExpiry ? json(200, result()) : error(401,'UNAUTHENTICATED');
  if (path === '/api/setup/status') {if (options.offline) throw new TypeError('Network unavailable'); return json(200,{initialized});}
  if (path === '/api/setup/enrollment') {
   // An abandoned StrictMode probe must not consume the server's one active-read failure.
   await Promise.resolve();if(init?.signal?.aborted)throw new DOMException('Aborted','AbortError');
   if(authorized&&(!options.enrollmentFailureAfterReload||isReload)&&enrollmentFailures>0){
    enrollmentFailures--;if(options.enrollmentFailure==='network')throw new TypeError('Enrollment transport unavailable');return error(503,'UNAVAILABLE');
   }
   if (completeAttempted && options.networkEnrollmentAfterComplete) throw new TypeError('Enrollment transport unavailable');
   return authorized && !completed ? json(200, {secret:'JBSWY3DPEHPK3PXP',otpauthUri:'otpauth://totp/agentsCommander:admin?secret=JBSWY3DPEHPK3PXP&issuer=agentsCommander',expiresAt:new Date(Date.now() + (options.enrollmentLifetime ?? 900_000)).toISOString()}) : error(401,'UNAUTHENTICATED');
  }
  if (method !== 'GET') {
   if (new Headers(init?.headers).get('X-CSRF-Token') !== (authorized ? 'setup-csrf' : 'anonymous-csrf')) return error(403,'CSRF_REJECTED');
   if (csrfExpired) {csrfExpired=false; return error(403,'CSRF_REJECTED');}
  }
  if (path === '/api/setup/authorize') {
   if (options.authorizeStatus) {if(options.authorizeStatus===409)initialized=true;return error(options.authorizeStatus,'STATE_CONFLICT');}
   if (failures-- > 0) return error(401,'UNAUTHENTICATED');
   const body = JSON.parse(String(init?.body));
   if (consumed || body.code !== 'local-one-time-code') return error(401,'UNAUTHENTICATED');
   consumed=true;sessionStorage.setItem('fake-setup-consumed','yes');
   authorized=true; sessionStorage.setItem('fake-setup-authorized','yes');
   return json(200,{authorized:true,csrfToken:'setup-csrf',expiresAt:expiresAt()});
  }
  if (path === '/api/setup/complete') {
   completeAttempted=true;
   if(options.completeDelay)await new Promise(resolve=>setTimeout(resolve,options.completeDelay));
   if(options.expiredDuringComplete){authorized=false;sessionStorage.removeItem('fake-setup-authorized');}
   if (!authorized) return error(401,'UNAUTHENTICATED');
   const body = JSON.parse(String(init?.body));
   if (options.wrongTotp && body.totp !== '123456') return error(401,'UNAUTHENTICATED');
   if (body.password !== 'a secure password' || body.passwordConfirmation !== body.password) return error(400,'INVALID_REQUEST');
   completed=true; initialized=true; sessionStorage.setItem('fake-setup-completed','yes');
   if (options.loseComplete) throw new TypeError('Lost completion response');
   return json(200,result());
  }
  if (path === '/api/setup/acknowledge') {
   if (ackFailures-- > 0) return error(503,'UNAVAILABLE');
   if (!completed || JSON.parse(String(init?.body)).saved !== true) return error(400,'INVALID_REQUEST');
   acknowledged=true; authorized=false; sessionStorage.setItem('fake-setup-acknowledged','yes');
   return new Response(null,{status:204});
  }
  throw new Error(`Unexpected setup API: ${method} ${path}`);
 };
}

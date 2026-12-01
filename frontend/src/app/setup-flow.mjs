/** Probe the owner-only completion receipt before initialized can hide it after a reload. */
export async function loadAuthentication(api) {
 const session = await api.authSession();
 api.signal?.throwIfAborted();
 try { const result=await api.setupResult();api.signal?.throwIfAborted();return {mode:'setup', session, result}; }
 catch (error) { if (error.status !== 401 && error.status !== 404) throw error; }
 api.signal?.throwIfAborted();
 if (session.authenticated) return {mode:'application', session};
 const status = await api.setupStatus();
 api.signal?.throwIfAborted();
 return {mode:status.initialized ? 'login' : 'setup', session};
}
/** Complete is idempotent, but try the receipt before asking the operator to submit again. */
export async function completeWithRecovery(complete, result) {
 try { return await complete(); }
 catch (error) { try { return await result(); } catch { throw error; } }
}

import test from 'node:test';
import assert from 'node:assert/strict';
import {loadAuthentication, completeWithRecovery} from '../src/app/setup-flow.mjs';

const missing = () => Promise.reject({status:401});
test('completed setup result takes priority over initialized status and never grants application access',async()=>{
 const state=await loadAuthentication({authSession:async()=>({authenticated:false,csrfToken:'fresh'}),setupResult:async()=>({recoveryCodes:['saved-code']}),setupStatus:async()=>{throw Error('must not discard result');}});
 assert.equal(state.mode,'setup'); assert.deepEqual(state.result.recoveryCodes,['saved-code']);
});
test('missing result in an initialized instance selects existing login',async()=>{
 const state=await loadAuthentication({authSession:async()=>({authenticated:false,csrfToken:'fresh'}),setupResult:missing,setupStatus:async()=>({initialized:true})});
 assert.equal(state.mode,'login'); assert.equal(state.session.csrfToken,'fresh');
});
test('setup status transport failure remains an error, never an initialized login',async()=>{
 await assert.rejects(loadAuthentication({authSession:async()=>({authenticated:false}),setupResult:missing,setupStatus:async()=>{throw Error('offline');}}),/offline/);
});
test('empty instance selects setup with anonymous CSRF',async()=>{
 assert.equal((await loadAuthentication({authSession:async()=>({authenticated:false}),setupResult:missing,setupStatus:async()=>({initialized:false})})).mode,'setup');
});
test('lost completion answer recovers result without resubmitting credentials',async()=>{
 let attempts=0;
 const result=await completeWithRecovery(async()=>{attempts++;throw TypeError('lost response');},async()=>({recoveryCodes:['original-code']}));
 assert.deepEqual(result.recoveryCodes,['original-code']); assert.equal(attempts,1);
});
test('failed completion and absent result preserve the original error',async()=>{
 const original={status:429}; await assert.rejects(completeWithRecovery(async()=>{throw original;},missing),e=>e===original);
});
test('abandoned authentication reads cannot continue probing or overwrite a replacement refresh',async()=>{
 let release;const controller=new AbortController();let probes=0;
 const pending=loadAuthentication({signal:controller.signal,authSession:()=>new Promise(resolve=>{release=resolve;}),setupResult:async()=>{probes++;return {};},setupStatus:async()=>({initialized:true})});
 controller.abort();release({authenticated:true,csrfToken:'old-token'});
 await assert.rejects(pending,{name:'AbortError'});assert.equal(probes,0);
});

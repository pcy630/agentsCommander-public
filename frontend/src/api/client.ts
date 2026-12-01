import type {components} from './generated/contracts';
import {request,setCsrfToken} from './http-client.mjs';
export {HttpError} from './http-client.mjs';
export type AuthSession=components['schemas']['AuthSession'];
export async function authSession(signal?:AbortSignal){const session=await request<AuthSession>('/api/auth/session',undefined,undefined,signal);if(!signal?.aborted)setCsrfToken(session.csrfToken);return session;}
export async function login(password:string,code:string,recovery:boolean){const session=await request<AuthSession>('/api/auth/login',recovery?{password,recoveryCode:code}:{password,totp:code});setCsrfToken(session.csrfToken);return session;}
export async function logout(){await request('/api/auth/logout',{});setCsrfToken('');}
export const client=request;
export type SetupEnrollment=components['schemas']['SetupEnrollment'];
export type SetupResult=components['schemas']['SetupResult'];
export const setupStatus=(signal?:AbortSignal)=>request<components['schemas']['SetupStatus']>('/api/setup/status',undefined,undefined,signal);
export async function authorizeSetup(code:string,signal?:AbortSignal){const session=await request<components['schemas']['SetupSession']>('/api/setup/authorize',{code},undefined,signal);if(!signal?.aborted)setCsrfToken(session.csrfToken);return session;}
export const setupEnrollment=(signal?:AbortSignal)=>request<SetupEnrollment>('/api/setup/enrollment',undefined,undefined,signal);
export const setupResult=(signal?:AbortSignal)=>request<SetupResult>('/api/setup/result',undefined,undefined,signal);
export const completeSetup=(body:components['schemas']['SetupCompleteRequest'],signal?:AbortSignal)=>request<SetupResult>('/api/setup/complete',body,undefined,signal);
export async function acknowledgeSetup(signal?:AbortSignal){await request('/api/setup/acknowledge',{saved:true},undefined,signal);if(!signal?.aborted)setCsrfToken('');}

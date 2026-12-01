import type {AuthSession, SetupResult} from '../api/client';
export interface GateState {mode:'setup'|'login'|'application';session:AuthSession;result?:SetupResult;}
export function loadAuthentication(api:{signal?:AbortSignal;authSession:()=>Promise<AuthSession>;setupResult:()=>Promise<SetupResult>;setupStatus:()=>Promise<{initialized:boolean}>}):Promise<GateState>;
export function completeWithRecovery(complete:()=>Promise<SetupResult>,result:()=>Promise<SetupResult>):Promise<SetupResult>;

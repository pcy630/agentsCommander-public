export function setCsrfToken(value:string):void;
export function download(path:string,body:unknown,signal?:AbortSignal):Promise<{blob:Blob;fileName:string}>;
export class HttpError extends Error{constructor(status:number,code?:string,details?:Record<string,unknown>|null);status:number;code:string;details:Record<string,unknown>|null;}
export function request<T>(path:string,body?:unknown,key?:string,signal?:AbortSignal,method?:'GET'|'POST'|'PUT'|'PATCH'|'DELETE'):Promise<T>;
export function upload<T>(path:string,file:Blob,key?:string,onProgress?:(progress:number)=>void,signal?:AbortSignal):Promise<T>;
export function requestMultipart<T>(path:string,form:FormData,key?:string,signal?:AbortSignal):Promise<T>;

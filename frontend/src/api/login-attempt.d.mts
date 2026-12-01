export function loginAttempt<T>(login:()=>Promise<T>,refresh:()=>Promise<T>):Promise<{session:T;retry:boolean}>;

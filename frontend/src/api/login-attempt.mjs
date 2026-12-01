export async function loginAttempt(login,refresh){try{return {session:await login(),retry:false};}catch(error){if(error.status!==403)throw error;return {session:await refresh(),retry:true};}}

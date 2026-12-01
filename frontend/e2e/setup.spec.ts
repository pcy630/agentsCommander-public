import {test, expect, type Page} from '@playwright/test';
import {installSetupStub, type SetupOptions} from './setup-stub';
import {installApiStub} from './api-stub';
import {API_FIXTURES} from './fixtures';

async function open(page: Page, options: SetupOptions = {}) {
 await page.addInitScript(installSetupStub, options); await page.goto('/');
}
async function authorize(page: Page) {
 await page.getByLabel('初始化码', {exact:true}).fill('local-one-time-code');
 await page.getByRole('button',{name:'验证初始化码',exact:true}).click();
 await expect(page.getByLabel('设置密码',{exact:true})).toBeVisible();
}
async function password(page: Page) {
 await page.getByLabel('设置密码',{exact:true}).fill('a secure password');
 await page.getByLabel('确认密码',{exact:true}).fill('a secure password');
 await page.getByRole('button',{name:'继续绑定验证器',exact:true}).click();
 await expect(page.getByRole('img',{name:'验证器绑定二维码'})).toBeVisible();
}
async function complete(page: Page) {
 await page.getByLabel('六位验证码',{exact:true}).fill('123456');
 await page.getByRole('button',{name:'创建管理员',exact:true}).click();
 await expect(page.getByRole('heading',{name:'保存恢复码'})).toBeVisible();
}
const calls = (page: Page) => page.evaluate(() => (window as unknown as {__setupCalls:string[]}).__setupCalls);

for(const failure of ['503','network'] as const){
 test(`enrollment ${failure} after single-use authorization retries only the enrollment read`,async({page})=>{
  await open(page,{enrollmentFailures:1,enrollmentFailure:failure});
  await page.getByLabel('初始化码',{exact:true}).fill('local-one-time-code');
  await page.getByRole('button',{name:'验证初始化码',exact:true}).click();
  await expect(page.getByRole('button',{name:'重试读取验证器信息',exact:true})).toBeVisible();
  await expect(page.getByLabel('初始化码',{exact:true})).toHaveCount(0);
  await page.getByRole('button',{name:'重试读取验证器信息',exact:true}).click();
  await expect(page.getByLabel('设置密码',{exact:true})).toBeVisible();
  expect((await calls(page)).filter(x=>x==='POST /api/setup/authorize')).toHaveLength(1);
 });
 test(`authorized reload enrollment ${failure} offers a read retry without consuming another code`,async({page})=>{
  await open(page,{enrollmentFailures:1,enrollmentFailure:failure,enrollmentFailureAfterReload:true});
  await authorize(page);await page.reload();
  await expect(page.getByRole('button',{name:'重试读取验证器信息',exact:true})).toBeVisible();
  await expect(page.getByLabel('初始化码',{exact:true})).toHaveCount(0);
  await page.getByRole('button',{name:'重试读取验证器信息',exact:true}).click();
  await expect(page.getByLabel('设置密码',{exact:true})).toBeVisible();
  expect((await calls(page)).filter(x=>x==='POST /api/setup/authorize')).toHaveLength(0);
 });
}

test('empty instance completes setup at 320px by keyboard, rotates CSRF, saves and clears secrets', async ({page},info) => {
 const diagnostics:string[]=[];page.on('console',message=>diagnostics.push(message.text()));page.on('pageerror',error=>diagnostics.push(error.message));
 await page.setViewportSize({width:320,height:760}); await open(page);
 await expect(page.getByRole('heading',{name:'初始化工作台'})).toBeVisible();
 await authorize(page); await password(page);
 await expect(page.getByText('JBSWY3DPEHPK3PXP',{exact:true})).toBeVisible();
 await page.screenshot({path:info.outputPath('setup-320-qr.png'),fullPage:true});
 await page.getByLabel('六位验证码',{exact:true}).fill('123456'); await page.keyboard.press('Enter');
 await expect(page.getByRole('heading',{name:'保存恢复码'})).toBeVisible();
 await expect(page.getByText('JBSWY3DPEHPK3PXP',{exact:true})).toHaveCount(0);
 await expect(page.getByRole('button',{name:'已保存，返回登录'})).toBeDisabled();
 await page.screenshot({path:info.outputPath('setup-320-result.png'),fullPage:true});
 const download = page.waitForEvent('download'); await page.getByRole('button',{name:'下载恢复码'}).click();
 expect((await download).suggestedFilename()).toBe('agentsCommander-recovery-codes.txt');
 await page.getByLabel('我已安全保存恢复码').check();
 await page.getByRole('button',{name:'已保存，返回登录'}).click();
 await expect(page.getByRole('heading',{name:'登录到工作台'})).toBeVisible();
 await expect(page.getByText('AAAA-BBBB-CCCC-DDDD',{exact:true})).toHaveCount(0);
 expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
 const stored = await page.evaluate(() => JSON.stringify(localStorage));
 expect(stored).not.toMatch(/JBSW|AAAA-BBBB|local-one-time-code|secure password/);
 expect(page.url()).not.toMatch(/JBSW|AAAA-BBBB|code=/);
 expect(diagnostics.join('\n')).not.toMatch(/JBSW|AAAA-BBBB|local-one-time-code|secure password/);
 const seen = await calls(page);
 expect(seen.filter(x=>x==='POST /api/setup/complete')).toHaveLength(1);
 expect(seen.filter(x=>x==='POST /api/setup/acknowledge')).toHaveLength(1);
});

test('password confirmation mismatch stays before enrollment and does not create an administrator',async({page})=>{
 await open(page);await authorize(page);
 await page.getByLabel('设置密码',{exact:true}).fill('a secure password');await page.getByLabel('确认密码',{exact:true}).fill('a different password');
 await page.getByRole('button',{name:'继续绑定验证器',exact:true}).click();
 await expect(page.getByRole('alert')).toContainText('两次输入必须相同');
 await expect(page.getByLabel('设置密码',{exact:true})).toBeVisible();
 expect(await calls(page)).not.toContain('POST /api/setup/complete');
});

test('existing administrator retains original login with no error on missing setup result', async ({page}) => {
 await open(page,{initialized:true});
 await expect(page.getByRole('heading',{name:'登录到工作台'})).toBeVisible();
 await expect(page.getByRole('alert')).toHaveCount(0);
 await expect(page.getByLabel('密码',{exact:true})).toBeVisible();
 expect((await calls(page)).filter(x=>x==='GET /api/setup/result')).toHaveLength(1);
});

test('wrong initialization code can retry and a stale CSRF requires a fresh explicit submit', async ({page}) => {
 await open(page,{authorizeFailures:1,csrfExpired:true});
 await page.getByLabel('初始化码',{exact:true}).fill('local-one-time-code');
 await page.getByRole('button',{name:'验证初始化码',exact:true}).click();
 await expect(page.getByRole('alert')).toContainText('刷新');
 await page.getByLabel('初始化码',{exact:true}).fill('local-one-time-code');
 await page.getByRole('button',{name:'验证初始化码',exact:true}).click();
 await expect(page.getByRole('alert')).toContainText('初始化码');
 await authorize(page);
});

test('lost completion response and reload recover the same result before initialized status', async ({page}) => {
 await open(page,{loseComplete:true}); await authorize(page); await password(page); await complete(page);
 await page.reload();
 await expect(page.getByRole('heading',{name:'保存恢复码'})).toBeVisible();
 await expect(page.getByText('AAAA-BBBB-CCCC-DDDD',{exact:true})).toBeVisible();
 expect(await calls(page)).not.toContain('GET /api/setup/status');
});

test('authorized refresh resumes enrollment while failed acknowledgement retains codes for retry', async ({page}) => {
 await open(page,{acknowledgeFailures:1}); await authorize(page); await page.reload(); await password(page); await complete(page);
 await page.getByLabel('我已安全保存恢复码').check(); await page.getByRole('button',{name:'已保存，返回登录'}).click();
 await expect(page.getByRole('alert')).toContainText('重试');
 await expect(page.getByText('AAAA-BBBB-CCCC-DDDD',{exact:true})).toBeVisible();
 await page.getByRole('button',{name:'已保存，返回登录'}).click();
 await expect(page.getByRole('heading',{name:'登录到工作台'})).toBeVisible();
});

test('wrong TOTP leaves a valid enrollment available for a new verification code', async ({page}) => {
 await open(page,{wrongTotp:true}); await authorize(page); await password(page);
 await page.getByLabel('六位验证码',{exact:true}).fill('000000');
 await page.getByRole('button',{name:'创建管理员',exact:true}).click();
 await expect(page.getByRole('alert')).toContainText('验证码');
 // A failed TOTP does not silently create an account or enter the application.
 await expect(page.getByRole('heading',{name:'保存恢复码'})).toHaveCount(0);
 await expect(page.getByLabel('六位验证码',{exact:true})).toHaveValue('');
 await complete(page);
});

test('duplicate form submits create only one completion request',async({page})=>{
 await open(page,{completeDelay:250});await authorize(page);await password(page);
 await page.getByLabel('六位验证码',{exact:true}).fill('123456');
 await page.locator('.setup-card form').evaluate((form:HTMLFormElement)=>{form.requestSubmit();form.requestSubmit();});
 await expect(page.getByRole('heading',{name:'保存恢复码'})).toBeVisible();
 expect((await calls(page)).filter(x=>x==='POST /api/setup/complete')).toHaveLength(1);
});

test('expired enrollment removes the seed and password before new authorization',async({page})=>{
 await page.clock.install();await open(page,{enrollmentLifetime:10_000});await authorize(page);await password(page);
 await page.clock.fastForward(10_001);
 await expect(page.getByLabel('初始化码',{exact:true})).toBeVisible();
 await expect(page.getByRole('alert')).toContainText('过期');
 await expect(page.getByText('JBSWY3DPEHPK3PXP',{exact:true})).toHaveCount(0);
 await expect(page.getByLabel('设置密码',{exact:true})).toHaveCount(0);
});

test('authorization expiration during completion clears secret and offers a fresh code',async({page})=>{
 await open(page,{expiredDuringComplete:true});await authorize(page);await password(page);
 await page.getByLabel('六位验证码',{exact:true}).fill('123456');await page.getByRole('button',{name:'创建管理员',exact:true}).click();
 await expect(page.getByLabel('初始化码',{exact:true})).toBeVisible();
 await expect(page.getByRole('alert')).toContainText('过期');
 await expect(page.getByText('JBSWY3DPEHPK3PXP',{exact:true})).toHaveCount(0);
});

test('expired completion receipt erases recovery codes and returns to login',async({page})=>{
 await page.clock.install();await open(page,{result:true,resultLifetime:10_000});
 await expect(page.getByText('AAAA-BBBB-CCCC-DDDD',{exact:true})).toBeVisible();
 await page.clock.fastForward(10_001);
 await expect(page.getByRole('heading',{name:'登录到工作台'})).toBeVisible();
 await expect(page.getByText('AAAA-BBBB-CCCC-DDDD',{exact:true})).toHaveCount(0);
});

test('recovery codes can be copied locally and the desktop layout fits its viewport',async({page},info)=>{
 await page.context().grantPermissions(['clipboard-read','clipboard-write']);await open(page,{result:true});
 await page.getByRole('button',{name:'复制恢复码',exact:true}).click();
 await expect(page.getByRole('status')).toContainText('已复制');
 // Windows native clipboard normalizes line endings to CRLF.
 expect((await page.evaluate(()=>navigator.clipboard.readText())).split(/\r?\n/)).toEqual(['AAAA-BBBB-CCCC-DDDD','EEEE-FFFF-GGGG-HHHH']);
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);
 await page.screenshot({path:info.outputPath('setup-desktop-result.png'),fullPage:true});
});

test('a failed enrollment recheck reports network uncertainty instead of claiming expiration',async({page})=>{
 await open(page,{wrongTotp:true,networkEnrollmentAfterComplete:true});await authorize(page);await password(page);
 await page.getByLabel('六位验证码',{exact:true}).fill('000000');await page.getByRole('button',{name:'创建管理员',exact:true}).click();
 await expect(page.getByRole('alert')).toContainText('连接');
 await expect(page.getByLabel('六位验证码',{exact:true})).toBeVisible();
});

test('rate limited authorization stays on the code form and conflict returns to existing login',async({page})=>{
 await open(page,{authorizeStatus:429});await page.getByLabel('初始化码',{exact:true}).fill('local-one-time-code');await page.getByRole('button',{name:'验证初始化码',exact:true}).click();
 await expect(page.getByRole('alert')).toContainText('稍后重试');await expect(page.getByLabel('初始化码',{exact:true})).toBeVisible();
});
test('concurrent administrator creation conflict rechecks status and opens login',async({page})=>{
 await open(page,{authorizeStatus:409});await page.getByLabel('初始化码',{exact:true}).fill('local-one-time-code');await page.getByRole('button',{name:'验证初始化码',exact:true}).click();
 await expect(page.getByRole('heading',{name:'登录到工作台'})).toBeVisible();
});

test('a business session still handles authentication expiry after expected setup result 401',async({page})=>{
 await page.addInitScript(installApiStub,structuredClone(API_FIXTURES));await page.goto('/');await expect(page.locator('.composer textarea')).toBeVisible();
 await page.evaluate(()=>{
  const previous=window.fetch;
  window.fetch=async(input,init)=>String(input)==='/api/auth/session'?new Response(JSON.stringify({authenticated:false,csrfToken:'new-login-csrf'}),{status:200,headers:{'Content-Type':'application/json'}}):previous(input,init);
  window.dispatchEvent(new Event('console-auth-expired'));
 });
 await expect(page.getByRole('heading',{name:'登录到工作台'})).toBeVisible();
 await expect(page.getByRole('alert')).toHaveCount(0);
});

test('unreachable setup service offers retry instead of pretending the instance is initialized', async ({page}) => {
 await open(page,{offline:true});
 await expect(page.getByRole('alert')).toContainText('连接');
 await expect(page.getByRole('button',{name:'重试连接'})).toBeVisible();
 await expect(page.getByRole('heading',{name:'登录到工作台'})).toHaveCount(0);
});

test('StrictMode abandons its first delayed session response without changing screen or CSRF',async({page},info)=>{
 test.skip(!info.config.metadata.developmentStrictMode,'Requires the development React StrictMode build');
 await open(page,{firstSessionDelay:500});
 await expect(page.getByRole('heading',{name:'初始化工作台'})).toBeVisible();
 await expect.poll(()=>page.evaluate(()=>(window as unknown as {__firstSessionReleased?:boolean}).__firstSessionReleased)).toBe(true);
 await expect(page.getByRole('heading',{name:'初始化工作台'})).toBeVisible();
 expect((await calls(page)).filter(x=>x==='GET /api/auth/session')).toHaveLength(2);
 expect((await calls(page)).filter(x=>x==='GET /api/setup/result')).toHaveLength(1);
 await authorize(page); // The discarded authenticated response must not overwrite anonymous CSRF.
});

import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { chromium } from 'playwright';
const origin=process.argv[2]||'http://127.0.0.1:18080/',root=path.resolve('target/workstation-browser');
const actual=path.resolve('outputs/file_columns_20261127/BPS国内接口汇总_文本权限清单已移除仅自动转发.xlsx');
const browser=await chromium.launch({channel:'msedge',headless:true}),page=await browser.newPage({viewport:{width:1440,height:1080},acceptDownloads:true});
page.setDefaultTimeout(120000);const errors=[];page.on('pageerror',error=>errors.push(error.message));page.on('dialog',dialog=>dialog.accept());
async function summary(module='DFILE'){const response=await page.request.get(new URL(`/api/workstation/interfaces/${module}?includeDeleted=true`,origin).href);assert.equal(response.status(),200);return response.json();}
async function nav(name){const selector=(await page.viewportSize()).width<741?'.ws-mobile-nav':'.sidebar';await page.locator(`${selector} a[data-workstation-nav][href="#/${name}"]`).click();await page.waitForFunction(()=>!document.getElementById('refresh-versions').disabled&&!document.getElementById('refresh-interfaces').disabled);}
async function initial(file){
  if(!await page.locator('.ws-import').evaluate(element=>element.open))await page.locator('.ws-import summary').click();
  await page.locator('#interface-baseline').setInputFiles(file);const response=page.waitForResponse(reply=>reply.request().method()==='POST'&&reply.url().includes('/baseline'));
  await page.locator('#import-interface-baseline').click();const reply=await response;assert.equal(reply.status(),200,await reply.text());const data=await reply.json();
  await page.waitForFunction(()=>document.getElementById('workstation-notice').textContent.includes('已导入'));return data;
}
async function pack(code,file,number='B90.1'){
  await nav('pack');await page.locator('#version').fill(`T-BPS_V${code}_${number}`);await page.locator('#version').blur();
  await page.locator('#batchNo').fill('27年1月独立批次');await page.locator('input[name=environment][value=T3]').check();await page.locator('#code-file').setInputFiles(file);
  const preparedReply=page.waitForResponse(reply=>reply.request().method()==='POST'&&reply.url().endsWith('/api/release/prepare'));
  const registeredReply=page.waitForResponse(reply=>reply.request().method()==='POST'&&reply.url().endsWith('/api/workstation/versions'));
  const download=page.waitForEvent('download');await page.locator('#pack-button').click();const prepared=await(await preparedReply).json(),response=await registeredReply;
  assert.equal(response.status(),200,await response.text());const record=await response.json();await(await download).saveAs(path.join(root,`${record.module}-download.zip`));
  await page.waitForFunction(()=>!document.getElementById('pack-button').disabled);assert.equal(record.published,false);assert.match(await page.locator('#register-result').textContent(),/已登记/);
  await page.request.delete(new URL(`/api/release/prepared/${prepared.token}`,origin).href);return record;
}
async function review(record){await nav('versions');await page.getByRole('button',{name:`查看版本 ${record.id}`,exact:true}).click();await page.locator('#version-review').waitFor();await page.waitForFunction(()=>!document.getElementById('refresh-versions').disabled);}
async function mark(record){const event=page.waitForResponse(reply=>reply.request().method()==='POST'&&reply.url().endsWith(`/${record.id}/publish`));await page.locator('#mark-published').click();const response=await event;assert.equal(response.status(),200,await response.text());await page.waitForFunction(()=>!document.getElementById('refresh-versions').disabled&&document.getElementById('review-title').textContent.endsWith('· 已发布'));}
async function revoke(record){const event=page.waitForResponse(reply=>reply.request().method()==='POST'&&reply.url().endsWith(`/${record.id}/revoke`));await page.locator('#revoke-published').click();const response=await event;assert.equal(response.status(),200,await response.text());await page.waitForFunction(()=>!document.getElementById('refresh-versions').disabled&&document.getElementById('review-title').textContent.endsWith('· 未发布'));}
try{
  await page.goto(origin,{waitUntil:'networkidle'});await nav('interfaces');const actualSummary=await initial(actual);
  assert.ok(actualSummary.total>100);assert.ok(actualSummary.deleted>0);assert.equal(await page.locator('#interface-records tr').count(),100);assert.equal(await page.locator('#interface-next').isEnabled(),true);
  const expectedPermissions=JSON.parse(await fs.readFile(path.join(root,'expected-permissions.json'),'utf8'));
  assert.deepEqual(actualSummary.permissions.map(row=>[row.system,row.fileType,row.funcid]).sort(),expectedPermissions.sort(),'Every system/file-type permission must survive import, including shared apsysid records');
  await page.locator('#interface-next').click();assert.match(await page.locator('#interface-count').textContent(),/第 2/);
  const removed=actualSummary.entries.find(entry=>entry.deleted);await page.locator('#interface-search').fill(removed.apsysid);assert.equal(await page.locator('#interface-records tr').count(),0);await page.locator('#include-deleted').check();assert.equal(await page.locator('#interface-records tr.ws-deleted').count(),1);
  await page.locator('#interface-search').fill('');await page.locator('#include-deleted').uncheck();await page.screenshot({path:path.join(root,'actual-inventory.png')});
  await initial(path.join(root,'baseline.xlsx'));const before=await summary();assert.equal(before.active,2);assert.equal(before.permissions[0].funcid,'0738');
  const record=await pack('02.0D',path.join(root,'execution.zip'));await review(record);
  assert.match(await page.locator('#review-errors').textContent(),/需补充/);await page.getByLabel('01NEW 文件名称',{exact:true}).fill('新增文件');await page.getByLabel('01NEW 申请渠道',{exact:true}).selectOption('C.WEB渠道+自动转发渠道');await page.getByLabel('01NEW 文本格式',{exact:true}).fill('TXT');
  await mark(record);let data=await summary();const old=data.entries.find(entry=>entry.apsysid==='01OLD'),added=data.entries.find(entry=>entry.apsysid==='01NEW');
  assert.equal(old.fields['文本正则'],'^changed$');assert.equal(added.fields['文件名称'],'新增文件');assert.equal(data.entries.find(entry=>entry.apsysid==='01FORWARD').deleted,true);assert.deepEqual(data.permissions.map(row=>row.funcid).sort(),['0738','0740']);
  assert.equal(JSON.stringify(data).includes('fixture-private-password'),false);await page.screenshot({path:path.join(root,'published.png')});
  await nav('interfaces');await page.locator('#interface-search').fill('01NEW');assert.equal(await page.locator('#interface-records tr').count(),1);await page.screenshot({path:path.join(root,'interface-change.png')});
  await page.locator('#interface-view').selectOption('permissions');await page.locator('#interface-search').fill('0738');assert.match(await page.locator('#interface-records').textContent(),/0738/);
  await page.setViewportSize({width:390,height:844});assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);await page.screenshot({path:path.join(root,'mobile.png')});await page.setViewportSize({width:1440,height:1080});
  await review(record);await revoke(record);data=await summary();assert.deepEqual(data.entries,before.entries);assert.equal(data.permissions[0].funcid,'0738');
  const modules=JSON.parse(await fs.readFile('target/supplement-browser/modules.json','utf8')),records=[record];
  for(const module of ['OFILE','FILEGD','FILEGO']){
    const record=await pack(modules[module][0],path.join(root,`${module}-jar.zip`));records.push(record);await review(record);assert.equal(await page.locator('#review-changes tr').count(),0);await mark(record);await revoke(record);
  }
  assert.deepEqual(errors,[]);
  const result={actualBaseline:{total:actualSummary.total,active:actualSummary.active,deleted:actualSummary.deleted,permissions:actualSummary.permissions.length},fourModulePackaging:true,reviewedPublication:true,productionSummaryUpdated:true,revokeRestoredBaseline:true,persistentDownload:true,leadingZerosPreserved:true,mobileNoOverflow:true,pageErrors:errors,records};
  await fs.writeFile(path.join(root,'browser-result.json'),JSON.stringify(result,null,2));console.log(JSON.stringify({...result,records:records.map(record=>({id:record.id,module:record.module}))}));
}finally{await browser.close();}

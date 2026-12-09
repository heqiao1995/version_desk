import fs from 'node:fs/promises';import path from 'node:path';import assert from 'node:assert/strict';import {chromium} from 'playwright';
const root=path.resolve('target/import-update-browser'),origin='http://127.0.0.1:18080',mode=process.argv[2]||'run';
const browser=await chromium.launch({channel:'msedge',headless:true}),page=await browser.newPage({viewport:{width:1440,height:1080},acceptDownloads:true}),errors=[];
page.on('pageerror',error=>errors.push(error.message));page.on('dialog',dialog=>dialog.accept());page.setDefaultTimeout(60000);
async function nav(name){await page.locator(`.sidebar a[data-workstation-nav][href="#/${name}"]`).click();await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled&&!document.getElementById('refresh-versions').disabled);}
async function summary(){return(await page.request.get(origin+'/api/workstation/interfaces/DFILE?includeDeleted=true')).json();}
async function preview(file){
  await nav('interfaces');if(!await page.locator('.ws-import').first().evaluate(element=>element.open))await page.locator('.ws-import summary').first().click();
  await page.locator('#interface-baseline').setInputFiles(path.join(root,file));const reply=page.waitForResponse(response=>response.request().method()==='POST'&&response.url().endsWith('/imports/preview'));
  await page.locator('#import-interface-baseline').click();const response=await reply;assert.equal(response.status(),200,await response.text());await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);return response.json();
}
async function confirm(plan){const reply=page.waitForResponse(response=>response.request().method()==='POST'&&response.url().endsWith(`/${plan.token}/confirm`));await page.locator('#confirm-interface-import').click();const response=await reply;assert.equal(response.status(),200,await response.text());await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);return response.json();}
async function review(id){await nav('versions');await page.getByRole('button',{name:`查看版本 ${id}`,exact:true}).click();await page.waitForFunction(()=>!document.getElementById('refresh-versions').disabled);}
try {
 await page.goto(origin+'/#/interfaces',{waitUntil:'networkidle'});
 if(mode==='resume'){
  const previous=JSON.parse(await fs.readFile(path.join(root,'result.json'),'utf8')),data=await summary();assert.equal(data.imports.length,2);assert.equal(data.entries.find(row=>row.apsysid==='01OLD').fields['文本正则'],'^imported$');
  const response=await page.request.get(origin+data.imports[0].downloadUrl);assert.deepEqual(await response.body(),await fs.readFile(path.join(root,'update.xlsx')));
  previous.restartPreservedImports=true;await fs.writeFile(path.join(root,'result.json'),JSON.stringify(previous,null,2));console.log(JSON.stringify(previous));
 } else {
  const initial=await preview('baseline.xlsx');assert.equal(initial.initial,true);assert.equal((await summary()).baseline,null);await confirm(initial);assert.equal((await summary()).active,2);
  await nav('pack');await page.locator('#version').fill('T-BPS_V02.0D_B98');await page.locator('#version').blur();await page.locator('#batchNo').fill('2612');await page.locator('input[name=environment][value=T3]').check();await page.locator('#code-file').setInputFiles(path.join(root,'execution.zip'));
  const reg=page.waitForResponse(response=>response.request().method()==='POST'&&response.url().endsWith('/api/workstation/versions')),download=page.waitForEvent('download');await page.locator('#pack-button').click();const record=await(await reg).json();await(await download).delete();await page.waitForFunction(()=>!document.getElementById('pack-button').disabled);
  await review(record.id);const published=page.waitForResponse(response=>response.request().method()==='POST'&&response.url().endsWith(`/${record.id}/publish`));await page.locator('#mark-published').click();assert.equal((await published).status(),200);await page.waitForFunction(()=>!document.getElementById('refresh-versions').disabled);
  const before=await summary();assert.equal(before.entries.find(row=>row.apsysid==='01OLD').fields['文本正则'],'^version$');
  const plan=await preview('update.xlsx');assert.equal(plan.added,1);assert.equal(plan.updated,1);assert.equal(plan.retained,2);assert.equal((await summary()).revision,before.revision);assert.match(await page.locator('#interface-import-counts').textContent(),/保留未包含的原记录 2 条/);await page.screenshot({path:path.join(root,'preview.png')});
  const applied=await confirm(plan);assert.equal(applied.active,3);assert.equal(applied.imports.length,2);assert.equal(applied.entries.find(row=>row.apsysid==='01OLD').fields['文件名称'],'导入后的中文名');assert.deepEqual(applied.entries.find(row=>row.apsysid==='01OLD').permissionIds,['0741']);assert.equal(applied.entries.find(row=>row.apsysid==='01FORWARD').fields['营业时间'],'10-11');
  await page.locator('.ws-import').nth(1).locator('summary').first().click();assert.match(await page.locator('#interface-import-history').textContent(),/update.xlsx/);await page.screenshot({path:path.join(root,'imported.png')});
  await review(record.id);assert.match(await page.locator('#review-title').textContent(),/已发布$/);const revoked=page.waitForResponse(response=>response.request().method()==='POST'&&response.url().endsWith(`/${record.id}/revoke`));await page.locator('#revoke-published').click();assert.equal((await revoked).status(),200);await page.waitForFunction(()=>!document.getElementById('refresh-versions').disabled);
  const after=await summary();assert.equal(after.entries.find(row=>row.apsysid==='01OLD').fields['文本正则'],'^imported$');assert.equal(after.entries.find(row=>row.apsysid==='01FORWARD').fields['营业时间'],'全天');assert.ok(after.entries.find(row=>row.apsysid==='01NEW'));
  const deletion=await preview('delete.xlsx');assert.equal(deletion.deleted,1);await page.locator('#cancel-interface-import').click();assert.equal((await summary()).entries.find(row=>row.apsysid==='01OLD').deleted,false);assert.equal((await summary()).imports.length,2);
  const response=await page.request.get(origin+after.imports[0].downloadUrl);assert.deepEqual(await response.body(),await fs.readFile(path.join(root,'update.xlsx')));
  await page.setViewportSize({width:390,height:844});assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);await page.screenshot({path:path.join(root,'mobile.png')});assert.deepEqual(errors,[]);
  const result={initialPreviewAndConfirm:true,publishedVersionUpdatedByImport:true,previewDoesNotMutate:true,omittedRowsPreserved:true,permissionsSynced:true,oldVersionRevokeKeepsImportedData:true,uncoveredVersionEffectsReverted:true,cancelDoesNotMutate:true,sourceFileByteIdentical:true,mobileNoOverflow:true,pageErrors:errors,recordId:record.id};await fs.writeFile(path.join(root,'result.json'),JSON.stringify(result,null,2));console.log(JSON.stringify(result));
 }
}finally{await browser.close();}

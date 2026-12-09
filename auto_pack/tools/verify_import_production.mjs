import fs from 'node:fs/promises';import assert from 'node:assert/strict';import {chromium} from 'playwright';
const browser=await chromium.launch({channel:'msedge',headless:true}),page=await browser.newPage({viewport:{width:1440,height:1080}}),errors=[];
page.on('pageerror',error=>errors.push(error.message));
try {
 await page.goto('http://127.0.0.1:8080/#/interfaces',{waitUntil:'networkidle'});await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);
 const endpoint='http://127.0.0.1:8080/api/workstation/interfaces/DFILE',before=await(await page.request.get(endpoint+'?includeDeleted=true')).json();
 assert.equal(before.active,335);assert.equal(before.deleted,183);assert.equal(before.imports.length,0);
 const original=await(await page.request.get(endpoint+'/baseline')).body();
 await page.locator('.ws-import summary').first().click();await page.locator('#interface-baseline').setInputFiles({name:before.baseline.name,mimeType:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',buffer:original});
 const response=page.waitForResponse(reply=>reply.request().method()==='POST'&&reply.url().endsWith('/imports/preview'));await page.locator('#import-interface-baseline').click();const reply=await response;assert.equal(reply.status(),200,await reply.text());const plan=await reply.json();
 assert.equal(plan.incoming,518);assert.equal(plan.initial,false);
 if(plan.changes.length){const differences=(a,b,prefix='')=>[...new Set([...Object.keys(a||{}),...Object.keys(b||{})])].flatMap(key=>{const x=a?.[key],y=b?.[key],name=prefix+key;if(JSON.stringify(x)===JSON.stringify(y))return [];return x&&y&&typeof x==='object'&&typeof y==='object'?differences(x,y,name+'.'):[name];});console.log(JSON.stringify(plan.changes.map(change=>({id:change.apsysid,differences:differences(change.before,change.after)}))));}
 assert.equal(plan.changes.length,0,JSON.stringify(plan.changes.map(change=>({id:change.apsysid,action:change.action}))));assert.equal(plan.unchanged,518);
 await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);await page.screenshot({path:'target/import-update-browser/production-preview.png'});
 await page.locator('#cancel-interface-import').click();const after=await(await page.request.get(endpoint+'?includeDeleted=true')).json();assert.equal(after.revision,before.revision);assert.deepEqual(after.entries,before.entries);assert.equal(after.imports.length,0);assert.deepEqual(errors,[]);
 const result={existingLedgerCompatible:true,active:after.active,deleted:after.deleted,realWorkbookPreviewUnchanged:518,previewAndCancelDidNotWriteLedger:true,pageErrors:errors};await fs.writeFile('target/import-update-production-result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
}finally{await browser.close();}

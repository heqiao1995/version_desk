import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import {chromium} from 'playwright';
const root=path.resolve(process.argv[2]);
const supplementMode=process.argv[4]==='supplement';
const outputRoot=process.argv[5]?path.resolve(process.argv[5]):root;
await fs.mkdir(outputRoot,{recursive:true});
if(outputRoot!==root)await fs.copyFile(path.join(root,'fixture.json'),path.join(outputRoot,'fixture.json'));
const origin=process.argv[3]||'http://127.0.0.1:18080/';
const browser=await chromium.launch({channel:'msedge',headless:true});
const page=await browser.newPage({viewport:{width:1440,height:1080},acceptDownloads:true});
await page.addInitScript(()=>{
  window.__multipartSends=[];
  const urls=new WeakMap(),open=XMLHttpRequest.prototype.open,send=XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open=function(...args){urls.set(this,args[1]);return open.apply(this,args);};
  XMLHttpRequest.prototype.send=function(body){
    if(body instanceof FormData)window.__multipartSends.push({url:urls.get(this),fields:[...body.entries()].map(([name,value])=>({name,bytes:typeof value==='string'?value.length:value.size}))});
    return send.call(this,body);
  };
});
page.setDefaultTimeout(600000);
const errors=[],uploads=[];let supplementBytes=0;
page.on('pageerror',error=>errors.push(error.message));
page.on('request',request=>{if(request.method()==='POST'&&request.url().includes('/api/release/')){
  uploads.push(request.url());
}});
const started=Date.now();
try {
  await page.goto(origin,{waitUntil:'networkidle'});
  await page.locator('#version').fill('T-BPS_V02.0H_B30.1');await page.locator('#version').blur();
  await page.locator('#batchNo').fill('27年1月独立批次');
  await page.locator('input[name=environment][value=T3]').check();
  await page.locator('#code-file').setInputFiles(path.join(root,'execution-500MiB.zip'));
  await page.waitForFunction(()=>!document.getElementById('pack-button').disabled);
  const response=page.waitForResponse(r=>r.url().endsWith('/api/release/prepare'),{timeout:600000});
  await page.locator('#check-flow').click();
  const preparedResponse=await response;assert.equal(preparedResponse.status(),200);
  let prepared=await preparedResponse.json();
  await page.waitForFunction(()=>!document.getElementById('check-flow').disabled);
  assert.match(await page.locator('#flow-report').textContent(),/均不阻止打包/);
  assert.match(await page.locator('#package-tree').textContent(),/version_sql_27_1.zip/);
  console.log('Initial 500 MiB package prepared.');
  if(supplementMode){
    await page.locator('#code-file').setInputFiles({name:'delta.sql',mimeType:'text/plain',buffer:Buffer.from('SELECT :record_id;\n')});
    const patchReply=page.waitForResponse(r=>r.url().endsWith('/supplement'),{timeout:600000});
    await page.locator('#check-flow').click();const patch=await patchReply;assert.equal(patch.status(),200);
    prepared=await patch.json();assert.deepEqual(prepared.changes.added,['delta.sql']);assert.equal(prepared.inputs.length,2);
    await page.waitForFunction(()=>!document.getElementById('check-flow').disabled);
    console.log('Small SQL supplement prepared using cached large JAR.');
  }
  const downloadPromise=page.waitForEvent('download',{timeout:600000});
  await page.locator('#pack-button').click();
  const download=await downloadPromise;const output=path.join(outputRoot,'download.zip');await download.saveAs(output);
  assert.equal(await download.failure(),null);
  assert.equal((await fs.stat(output)).size,prepared.size);
  assert.equal(uploads.length,supplementMode?2:1,'Only initial upload and optional delta upload are allowed');
  if(supplementMode){
    assert.ok(uploads[1].endsWith('/supplement'));
    const sends=await page.evaluate(()=>window.__multipartSends);assert.equal(sends.length,2);
    assert.ok(sends[1].fields.every(field=>field.name==='supplements'));
    supplementBytes=sends[1].fields.reduce((sum,field)=>sum+field.bytes,0);assert.ok(supplementBytes<10000);
  }
  assert.ok(uploads[0].endsWith('/api/release/prepare'));
  assert.equal(await page.locator('#result-card').isVisible(),true);
  assert.deepEqual(errors,[]);
  assert.equal((await page.request.delete(new URL(`/api/release/prepared/${prepared.token}`,origin).href)).status(),204);
  assert.equal((await page.request.get(new URL(prepared.downloadUrl,origin).href)).status(),410);
  const result={singleUpload:!supplementMode,executionArchiveUploads:1,supplementUploads:supplementMode?1:0,supplementBytes,preparedReused:true,outputBytes:prepared.size,elapsedSeconds:(Date.now()-started)/1000,pageErrors:errors,deletedCacheReturns410:true};
  await fs.writeFile(path.join(outputRoot,'browser-result.json'),JSON.stringify(result,null,2));
  console.log(JSON.stringify(result));
} finally {await browser.close();}

import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import {chromium} from 'playwright';
const root=path.resolve(process.argv[2]),origin=process.argv[3]||'http://127.0.0.1:18080/';
const modules=JSON.parse(await fs.readFile(path.join(root,'modules.json'),'utf8'));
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
page.setDefaultTimeout(120000);
const errors=[],posts=[],results=[];
page.on('pageerror',error=>errors.push(error.message));
page.on('request',request=>{
  if(request.method()==='POST'&&request.url().includes('/api/release/')){
    posts.push(request.url());
  }
});
async function check(endpoint,status=200){
  const reply=page.waitForResponse(r=>r.url().endsWith(endpoint));await page.locator('#check-flow').click();
  const response=await reply;assert.equal(response.status(),status);
  const data=await response.json();await page.waitForFunction(()=>!document.getElementById('check-flow').disabled);return data;
}
async function download(target){const event=page.waitForEvent('download');await page.locator('#pack-button').click();await(await event).saveAs(target);await page.waitForFunction(()=>!document.getElementById('pack-button').disabled);}
try{
  for(const[module,[code,jar]]of Object.entries(modules)){
    const directory=path.join(root,module),start=posts.length;
    await page.goto(origin,{waitUntil:'networkidle'});
    await page.locator('#version').fill(`T-BPS_V${code}_B30.1`);await page.locator('#version').blur();
    await page.locator('#batchNo').fill('27年1月独立批次');await page.locator('input[name=environment][value=T3]').check();
    await page.locator('#code-file').setInputFiles(path.join(directory,'base.zip'));
    await page.waitForFunction(()=>!document.getElementById('check-flow').disabled);
    const base=await check('/api/release/prepare');assert.equal(base.inputs.length,2);
    await page.locator('#code-file').setInputFiles([path.join(directory,'patch.zip'),path.join(directory,'pre_install.sh')]);
    const first=await check('/supplement');assert.deepEqual(first.changes.overwritten,['A.SQL']);
    assert.deepEqual(first.changes.added,['b.sql','pre_install.sh']);
    assert.match(await page.locator('#supplement-changes').textContent(),/覆盖 1 项/);
    await page.locator('#code-file').setInputFiles(path.join(directory,jar.toUpperCase()));
    const second=await check('/supplement');assert.deepEqual(second.changes.overwritten,[jar.toUpperCase()]);
    assert.equal(second.inputs.length,4);
    const output=path.join(directory,'download.zip');await download(output);assert.equal(posts.length,start+3);
    await page.locator('#code-file').setInputFiles(path.join(directory,'wrong.jar'));
    const failure=await check('/supplement',400);assert.match(failure.error,/无法匹配/);
    await page.getByRole('button',{name:'移除补充 wrong.jar',exact:true}).click();
    const repeat=path.join(directory,'repeat.zip');await download(repeat);
    assert.deepEqual(await fs.readFile(repeat),await fs.readFile(output));assert.equal(posts.length,start+4);
    const sends=await page.evaluate(()=>window.__multipartSends);
    assert.equal(sends.length,4);
    assert.ok(sends[0].fields.some(field=>field.name==='executionArchive'));
    for(const send of sends.slice(1)){assert.ok(send.url.endsWith('/supplement'));assert.ok(send.fields.every(field=>field.name==='supplements'));}
    await page.locator('#execution-inventory summary').click();
    await page.locator('#code-title').scrollIntoViewIfNeeded();
    await page.screenshot({path:path.join(directory,'supplement.png')});
    assert.equal((await page.request.delete(new URL(`/api/release/prepared/${second.token}`,origin).href)).status(),204);
    results.push({module,initialUploads:1,supplementUploads:2,failedPatchPreservesResult:true,postCount:4});
  }
  await page.setViewportSize({width:390,height:844});await page.locator('#code-title').scrollIntoViewIfNeeded();
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth),true);
  await page.screenshot({path:path.join(root,'mobile.png')});assert.deepEqual(errors,[]);
  await fs.writeFile(path.join(root,'browser-result.json'),JSON.stringify({results,pageErrors:errors,mobileNoOverflow:true},null,2));
  console.log('Verified four-module mixed supplements, case-insensitive overwrite, delta-only requests, rollback, and mobile layout.');
}finally{await browser.close();}


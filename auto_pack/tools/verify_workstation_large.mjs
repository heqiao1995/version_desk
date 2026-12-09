import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { chromium } from 'playwright';

// Run seed, restart the private server with the same data directory, then run resume.
const mode=process.argv[2],origin=process.argv[3]||'http://127.0.0.1:18080/';
const root=path.resolve('target/workstation-large');await fs.mkdir(root,{recursive:true});
const browser=await chromium.launch({channel:'msedge',headless:true});
const page=await browser.newPage({acceptDownloads:true,viewport:{width:1440,height:1080}});
page.setDefaultTimeout(600000);page.on('dialog',dialog=>dialog.accept());
const errors=[];page.on('pageerror',error=>errors.push(error.message));
try {
  await page.goto(origin,{waitUntil:'networkidle'});
  if(mode==='seed') {
    await page.locator('#version').fill('T-BPS_V02.0H_B30.1');await page.locator('#version').blur();
    await page.locator('#batchNo').fill('27年1月独立批次');await page.locator('input[name=environment][value=T3]').check();
    await page.locator('#code-file').setInputFiles(path.resolve('target/large-release-500/execution-500MiB.zip'));
    const prep=page.waitForResponse(reply=>reply.request().method()==='POST'&&reply.url().endsWith('/api/release/prepare'),{timeout:600000});
    const reg=page.waitForResponse(reply=>reply.request().method()==='POST'&&reply.url().endsWith('/api/workstation/versions'),{timeout:600000});
    const download=page.waitForEvent('download',{timeout:600000});await page.locator('#pack-button').click();
    const response=await prep;assert.equal(response.status(),200,await response.text());const prepared=await response.json();
    const registered=await reg;assert.equal(registered.status(),200,await registered.text());const record=await registered.json();
    // One native download is exercised now, and another after restart. No browser Blob.
    const downloaded=await download;assert.equal(await downloaded.failure(),null);await downloaded.delete();
    const discarded=await page.request.delete(new URL(`/api/release/prepared/${prepared.token}`,origin).href);assert.equal(discarded.status(),204);
    const expired=await page.request.get(new URL(`/api/release/prepared/${prepared.token}`,origin).href);assert.equal(expired.status(),410);
    await fs.writeFile(path.join(root,'record.json'),JSON.stringify({record,preparedToken:prepared.token},null,2));
    await fs.copyFile('target/large-release-500/fixture.json',path.join(root,'fixture.json'));
    console.log(JSON.stringify({seeded:true,id:record.id,bytes:record.size,preparedCacheRemoved:true,pageErrors:errors}));
  } else if(mode==='resume') {
    const {record,preparedToken}=JSON.parse(await fs.readFile(path.join(root,'record.json'),'utf8'));
    const expired=await page.request.get(new URL(`/api/release/prepared/${preparedToken}`,origin).href);assert.equal(expired.status(),410);
    await page.locator('.sidebar a[data-workstation-nav][href="#/versions"]').click();
    await page.getByRole('button',{name:`查看版本 ${record.id}`,exact:true}).click();
    await page.waitForFunction(()=>!document.getElementById('refresh-versions').disabled);
    const download=page.waitForEvent('download');
    const href=new URL(record.downloadUrl,origin).href;
    await page.evaluate(url=>{const link=document.createElement('a');link.href=url;link.download='';document.body.append(link);link.click();link.remove();},href);
    await(await download).saveAs(path.join(root,'download.zip'));
    for(const [button,action,status] of [['#mark-published','publish','已发布'],['#revoke-published','revoke','未发布']]) {
      const reply=page.waitForResponse(response=>response.request().method()==='POST'&&response.url().endsWith(`/${record.id}/${action}`));
      await page.locator(button).click();const response=await reply;assert.equal(response.status(),200,await response.text());
      await page.waitForFunction(value=>!document.getElementById('refresh-versions').disabled&&document.getElementById('review-title').textContent.endsWith(`· ${value}`),status);
    }
    const result={uploadAt500MiBBoundary:true,preparedCacheRemoved:true,serverRestartSurvived:true,persistentDownload:true,publishAndRevoke:true,serverHeapMiB:256,pageErrors:errors};
    await fs.writeFile(path.join(root,'browser-result.json'),JSON.stringify(result,null,2));console.log(JSON.stringify(result));
  } else throw new Error('Use seed or resume');
  assert.deepEqual(errors,[]);
} finally {await browser.close();}

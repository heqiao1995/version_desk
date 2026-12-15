// Unified execution upload: loose files only, ZIP plus loose files in one selection, later appends, removing the main ZIP.
import assert from 'node:assert/strict';
import {chromium} from 'playwright';
import fs from 'node:fs';
const origin=process.env.AUTOPACK_ORIGIN||'http://127.0.0.1:18081';
const sql=(name,body)=>({name,mimeType:'application/octet-stream',buffer:Buffer.from(body)});
const browser=await chromium.launch({channel:'msedge',headless:true});
try {
  const page=await browser.newPage({viewport:{width:1440,height:1000}}),errors=[];page.on('pageerror',e=>errors.push(e.message));
  const real=()=>page.waitForFunction(()=>document.getElementById('preview-kind').textContent==='真实目录',null,{timeout:120000});
  const inputs=()=>page.locator('#execution-inventory-files .execution-source').count();
  await page.goto(origin+'/#/pack',{waitUntil:'networkidle'});
  await page.locator('#version').fill('T-BPS_V02.0D_B30.1');await page.locator('#version').blur();await page.locator('#batchNo').fill('2612');
  await page.locator('#pack-environment').selectOption('T1');
  assert.ok((await page.locator('#pack-status').textContent()).includes('请上传执行码或参数配置'));
  // 1. Two SQL files only: no ZIP needed.
  await page.locator('#code-file').setInputFiles([sql('a.sql','SELECT :a_param;\n'),sql('b.sql','SELECT :b_param;\n')]);
  await real();assert.equal(await inputs(),2);assert.equal(await page.locator('#code-files .file-row').count(),0);
  // 2. Appending through the same entry merges only the new file.
  await page.locator('#code-file').setInputFiles(sql('c.sql','SELECT :c_param;\n'));
  await page.locator('#preview-package').click();await real();assert.equal(await inputs(),3);
  // 3. A fresh page: ZIP and a loose file picked together; the ZIP becomes the main archive.
  await page.reload({waitUntil:'networkidle'});
  await page.locator('#version').fill('T-BPS_V02.0D_B30.1');await page.locator('#version').blur();await page.locator('#batchNo').fill('2612');
  await page.locator('#pack-environment').selectOption('T1');
  await page.locator('#code-file').setInputFiles([{name:'input.zip',mimeType:'application/zip',buffer:fs.readFileSync('target/delivery-edit-check/input.zip')},sql('extra.sql','SELECT :extra_param;\n')]);
  await real();assert.equal(await page.locator('#code-files .file-row').count(),1);assert.equal(await page.locator('#supplement-files .file-row').count(),1);
  const withZip=await inputs();assert.ok(withZip>=2);
  // 4. Removing the main ZIP keeps the loose file, which alone can still be previewed.
  await page.locator('#code-files .remove-file').click();assert.equal(await page.locator('#supplement-files .file-row').count(),1);
  await page.locator('#preview-package').click();await real();assert.equal(await inputs(),1);
  assert.deepEqual(errors,[]);console.log(JSON.stringify({looseOnly:true,append:true,zipWithLoose:withZip,removeMainKeepsLoose:true}));
} finally {await browser.close();}

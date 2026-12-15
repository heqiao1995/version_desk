// Merge page: check B versions of a batch, merge them into a registered SP version, then merge the rest of the batch into a second SP version.
import assert from 'node:assert/strict';
import {chromium} from 'playwright';
const origin=process.env.AUTOPACK_ORIGIN||'http://127.0.0.1:18081';
const sql=(name,body)=>({name,mimeType:'application/octet-stream',buffer:Buffer.from(body)});
const browser=await chromium.launch({channel:'msedge',headless:true});
try {
  const page=await browser.newPage({viewport:{width:1440,height:1000},acceptDownloads:true}),errors=[];page.on('pageerror',e=>errors.push(e.message));
  const real=()=>page.waitForFunction(()=>document.getElementById('preview-kind').textContent==='真实目录',null,{timeout:120000});
  async function registerVersion(version,files){
    await page.goto(origin+'/#/pack',{waitUntil:'networkidle'});await page.reload({waitUntil:'networkidle'});
    await page.locator('#version').fill(version);await page.locator('#version').blur();await page.locator('#batchNo').fill('2699');await page.locator('#pack-environment').selectOption('T1');
    await page.locator('#code-file').setInputFiles(files);await real();
    await page.locator('#pack-button').click();
    await page.waitForFunction(()=>document.getElementById('register-result').textContent.includes('已登记'));
  }
  await registerVersion('T-BPS_V02.0D_B61',[sql('a.sql','SELECT :first_param;\n'),sql('b.sql','SELECT :second_param;\n')]);
  await registerVersion('T-BPS_V02.0D_B61.1',[sql('a.sql','SELECT :replaced_param;\n'),sql('c.sql','SELECT :third_param;\n')]);
  await page.goto(origin+'/#/merge',{waitUntil:'networkidle'});await page.waitForTimeout(800);
  await page.locator('.ws-batch-item[data-batch-key="2699"]').click();
  assert.equal(await page.locator('#merge-chain .ws-chain-node').count(),2);
  // a.sql differs between the two versions: the conflict is listed and the merge stays blocked until it is reviewed.
  const pending=page.locator('#merge-chain .ws-chain-node.pending');await pending.waitFor();
  assert.ok((await pending.textContent()).includes('a.sql'),'conflict lists the file');assert.ok((await pending.textContent()).includes('replaced_param'),'conflict shows the SQL');
  await page.locator('#merge-version').fill('T-BPS_V02.0D_SP61');assert.equal(await page.locator('#merge-run').isDisabled(),true);
  await page.locator('#batch-date').fill('2026-12-20');await page.locator('#batch-date-save').click();
  await page.waitForFunction(()=>document.getElementById('workstation-notice').textContent.includes('计划发布日期已保存'));
  await pending.getByRole('button',{name:/标记为增量/}).click();
  await page.waitForFunction(()=>!document.querySelector('#merge-chain .ws-chain-node.pending'));
  // Nothing is checked until versions are picked; then the merge is allowed.
  assert.equal(await page.locator('#merge-chain input[data-version-id]:checked').count(),0);assert.equal(await page.locator('#merge-run').isDisabled(),true);
  await page.getByRole('button',{name:'勾选 DFILE 未合并的版本'}).click();
  assert.equal(await page.locator('#merge-chain input[data-version-id]:checked').count(),2);
  assert.equal(await page.locator('#merge-run').isDisabled(),false);
  await page.screenshot({path:'target/design-review/merge-picked.png',fullPage:false});
  await page.locator('#merge-run').click();
  await page.locator('#merge-result').waitFor({state:'visible',timeout:120000});
  const summary=await page.locator('#merge-summary').textContent();assert.ok(summary.includes('T-BPS_V02.0D_B61、T-BPS_V02.0D_B61.1'),summary);assert.ok(summary.includes('3 个源文件'),summary);
  assert.ok((await page.locator('#merge-overrides').textContent()).includes('a.sql'));
  await page.locator('#merge-register').click();
  await page.waitForFunction(()=>[...document.querySelectorAll('#version-records tr')].some(row=>row.cells[0].textContent==='T-BPS_V02.0D_SP61'));
  assert.equal(await page.locator('#merge-register').isVisible(),false);
  await page.waitForFunction(()=>[...document.querySelectorAll('#merge-chain .ws-chain-node')].every(node=>node.textContent.includes('已合并到 SP61')));
  // Same SP number again is refused with a readable message.
  for(const box of await page.locator('#merge-chain input[data-version-id]').all())await box.check();
  await page.locator('#merge-version').fill('T-BPS_V02.0D_SP61');await page.locator('#merge-run').click();
  await page.waitForFunction(()=>document.getElementById('workstation-notice').textContent.includes('已有'));
  // The batch is split: a later B version of the same batch becomes a second SP release on its own.
  await registerVersion('T-BPS_V02.0D_B62',[sql('d.sql','SELECT :fourth_param;\n')]);
  await page.goto(origin+'/#/merge',{waitUntil:'networkidle'});await page.locator('.ws-batch-item[data-batch-key="2699"]').click();
  await page.waitForFunction(()=>document.querySelectorAll('#merge-chain .ws-chain-node').length===3);
  assert.match(await page.locator('.ws-batch-item[data-batch-key="2699"]').textContent(),/部分合并 SP61/);
  assert.equal(await page.getByRole('button',{name:'勾选 DFILE 未合并的版本'}).textContent(),'勾选 1 个未合并的版本');
  await page.getByRole('button',{name:'勾选 DFILE 未合并的版本'}).click();
  assert.equal(await page.locator('#merge-version').getAttribute('placeholder'),'T-BPS_V02.0D_SP62');
  await page.locator('#merge-version').fill('T-BPS_V02.0D_SP62');await page.locator('#merge-run').click();
  await page.locator('#merge-result').waitFor({state:'visible',timeout:120000});
  assert.ok((await page.locator('#merge-summary').textContent()).includes('已合并 1 个版本（T-BPS_V02.0D_B62）'));
  await page.locator('#merge-register').click();
  await page.waitForFunction(()=>/已合并 SP61、SP62/.test(document.querySelector('.ws-batch-item[data-batch-key="2699"]')?.textContent||''));
  await page.screenshot({path:'target/design-review/merge-split.png',fullPage:false});
  assert.deepEqual(errors,[]);console.log(JSON.stringify({merged:true,registered:true,duplicateRefused:true,split:['T-BPS_V02.0D_SP61','T-BPS_V02.0D_SP62']}));
} finally {await browser.close();}



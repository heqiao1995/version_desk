// Run against an isolated workstation, never against the user's production ledger.
import fs from 'node:fs/promises';
import assert from 'node:assert/strict';
import { chromium } from 'playwright';
const base=process.env.BACKUP_TEST_URL || 'http://127.0.0.1:18081';
assert.equal(new URL(base).port,'18081','Use the isolated test service on port 18081');
const output='target/backup-browser-check';await fs.mkdir(output,{recursive:true});
const browser=await chromium.launch({channel:'msedge',headless:true});
try {
 const page=await browser.newPage({viewport:{width:1440,height:1100},acceptDownloads:true}),errors=[];
 page.on('pageerror',error=>errors.push(error.message));
 await page.goto(base,{waitUntil:'networkidle'});
 assert.equal(await page.locator('.upload-explanation').count(),0);
 await page.locator('#version').fill('T-BPS_V02.0D_B30.1');await page.locator('#batchNo').fill('27年1月独立批次');
 await page.locator('input[name=environment][value=T3]').check({force:true});
 await page.locator('#code-file').setInputFiles('target/backup-browser-input.zip');
 const first=page.waitForEvent('download');await page.locator('#pack-button').click();await (await first).saveAs(`${output}/initial.zip`);
 await page.locator('#result-card').waitFor({state:'visible'});
 assert.ok((await page.locator('#flow-report').textContent()).includes('001_change.sql'));
 assert.ok((await page.locator('#flow-report').textContent()).includes('DDL'));
 assert.ok((await page.locator('#register-result').textContent()).includes('已登记'));
 await page.locator('#flow-report').scrollIntoViewIfNeeded();await page.screenshot({path:`${output}/backup-advice.png`});
 await page.locator('#code-file').setInputFiles({name:'001_change.sql',mimeType:'application/octet-stream',buffer:Buffer.from("INSERT INTO wttfunction (funcid) VALUES ('DEMO_ONLY');\n")});
 const next=page.waitForEvent('download');await page.locator('#pack-button').click();await (await next).saveAs(`${output}/supplement.zip`);
 assert.ok(!(await page.locator('#flow-report').textContent()).includes('DDL'));
 assert.ok((await page.locator('#supplement-changes').textContent()).includes('覆盖 1 项'));
 const versions=await (await page.request.get(`${base}/api/workstation/versions`)).json();assert.equal(versions.length,2);assert.ok(versions.every(v=>!v.published));
 assert.deepEqual(errors,[]);
 await fs.writeFile(`${output}/result.json`,JSON.stringify({downloaded:true,backupAdviceVisible:true,supplementRebuilt:true,unpublishedRecords:versions.length,pageErrors:errors},null,2));
 console.log('Browser backup upload, warning, download and supplement checks passed.');
} finally {await browser.close();}

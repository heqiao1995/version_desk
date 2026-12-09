import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import {chromium} from 'playwright';
const origin='http://127.0.0.1:8080';
const browser=await chromium.launch({channel:'msedge',headless:true});
try {
  const page=await browser.newPage({viewport:{width:1440,height:1080}}),errors=[];
  page.on('pageerror',error=>errors.push(error.message));
  await page.goto(origin+'/#/pack',{waitUntil:'networkidle'});
  assert.equal(await page.locator('#pack-workspace').isVisible(),true);
  await page.locator('.sidebar a[data-workstation-nav][href="#/versions"]').click();
  await page.waitForFunction(()=>!document.getElementById('refresh-versions').disabled);
  assert.deepEqual(await(await page.request.get(origin+'/api/workstation/versions')).json(),[]);
  await page.locator('.sidebar a[data-workstation-nav][href="#/interfaces"]').click();
  await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);
  const summary=await(await page.request.get(origin+'/api/workstation/interfaces/DFILE')).json();
  assert.equal(summary.baseline,null);assert.equal(summary.total,0);
  assert.deepEqual(errors,[]);await page.screenshot({path:'target/workstation-browser/started-service.png'});
  const report={origin,latestService:true,allNavigationVisible:true,productionLedgerContainsNoTestData:true,pageErrors:errors};
  await fs.writeFile('target/workstation-started-result.json',JSON.stringify(report,null,2));console.log(JSON.stringify(report));
} finally {await browser.close();}

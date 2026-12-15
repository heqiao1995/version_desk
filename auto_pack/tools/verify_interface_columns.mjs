import assert from 'node:assert/strict';import fs from 'node:fs/promises';import {chromium} from 'playwright';
const ORIGIN=process.env.AUTOPACK_ORIGIN||'http://127.0.0.1:8080';
const root='target/interface-columns-check';await fs.mkdir(root,{recursive:true});
const browser=await chromium.launch({channel:'msedge',headless:true});
try {
 const page=await browser.newPage({viewport:{width:1440,height:1080}}),errors=[];page.on('pageerror',error=>errors.push(error.message));
 await page.goto(ORIGIN+'/#/interfaces',{waitUntil:'networkidle'});await page.locator('#interface-records tr').first().waitFor();
 const summary=await(await page.request.get(ORIGIN+'/api/workstation/interfaces/DFILE?includeDeleted=true')).json(),results={};
 for(const view of ['entries','forward']) {
  await page.locator(`[data-interface-view="${view}"]`).click();
  const headings=await page.locator('#interface-head th').allTextContents();
  for(const key of ['WEB渠道模式','WEB渠道所属菜单','需求','联系人','索引编号','备注'])assert.ok(headings.includes(key),key);
  for(const key of ['更多信息','接口公共描述','接口文档名称'])assert.ok(!headings.includes(key),key);
  assert.equal(await page.locator('#interface-records details').count(),0);
  const row=summary[view].find(row=>!row.deleted&&row.fields.联系人&&row.variants.length<=1);assert.ok(row);
  await page.locator('#interface-type-filter').fill(row.fileType);
  const target=page.locator(`#interface-records tr[data-apsysid="${row.apsysid}"]`).first();assert.equal(await target.locator('td').count(),headings.length);
  assert.equal(await target.locator('td').nth(headings.indexOf('联系人')).textContent(),row.fields.联系人);
  const scroller=page.locator('#interface-head').locator('..').locator('..');
  await scroller.evaluate(element=>element.scrollLeft=0);const before=await target.locator('td').first().boundingBox();
  await scroller.evaluate(element=>element.scrollLeft=900);const after=await target.locator('td').first().boundingBox();assert.ok(Math.abs(before.x-after.x)<2,'Pinned identity column');
  await page.screenshot({path:`${root}/${view}-columns.png`});
  await scroller.evaluate(element=>element.scrollLeft=0);
  await page.locator('#interface-type-filter').fill('');assert.deepEqual(await page.locator('#interface-head th').allTextContents(),headings);results[view]={columns:headings.length,fieldsShownSeparately:true,removedFieldsHidden:true,pinnedIdentityVerified:true};
 }
 await page.locator(`[data-interface-view="permissions"]`).click();assert.deepEqual(await page.locator('#interface-head th').allTextContents(),['系统','文件类型','权限分组ID','权限ID','权限名称','操作']);assert.equal(await page.locator('#interface-column-hint').isVisible(),false);
 const rightGap = () => page.locator('#interface-table-scroll').evaluate(scroller => {
   const edge = scroller.getBoundingClientRect().left + scroller.clientLeft + scroller.clientWidth;
   return edge - scroller.querySelector('tbody .ws-record-actions').getBoundingClientRect().right;
 });
 await page.waitForFunction(() => document.querySelector('#interface-records .ws-record-actions'));
 assert.ok(Math.abs(await rightGap()) <= 3, 'Permission records fill the table viewport');
 await page.locator(`[data-interface-view="entries"]`).click();await page.locator('#interface-type-filter').fill('QEMP');
 const headings=await page.locator('#interface-head th').allTextContents(),shared=summary.entries.find(row=>row.apsysid==='01QEMP');assert.ok(shared.variants.length>1);
 const sharedRows=page.locator('#interface-records tr[data-apsysid="01QEMP"]');assert.equal(await sharedRows.count(),shared.variants.length,'Shared interface is split into one row per source sheet');const shownSystems=(await sharedRows.evaluateAll((rows,index)=>rows.map(row=>row.cells[index].textContent),headings.indexOf('系统'))).sort();assert.equal(new Set(shownSystems).size,shared.variants.length);results.sharedSourceRows=shownSystems;
 await page.setViewportSize({width:390,height:844});assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);await page.screenshot({path:`${root}/mobile.png`});results.mobileNoOverflow=true;
 assert.deepEqual(errors,[]);results.pageErrors=errors;await fs.writeFile(`${root}/result.json`,JSON.stringify(results,null,2));console.log(JSON.stringify(results));
}finally{await browser.close();}

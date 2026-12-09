import fs from 'node:fs/promises';
const ORIGIN=process.env.AUTOPACK_ORIGIN||'http://127.0.0.1:8080';
import path from 'node:path';
import assert from 'node:assert/strict';
import {chromium} from 'playwright';
const output=path.resolve('target/interface-filter-check');await fs.mkdir(output,{recursive:true});
const browser=await chromium.launch({channel:'msedge',headless:true});
try {
  const page=await browser.newPage({viewport:{width:1440,height:1080}}),errors=[];
  page.on('pageerror',error=>errors.push(error.message));
  await page.goto(ORIGIN+'/#/interfaces',{waitUntil:'networkidle'});
  await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);
  const summary=await(await page.request.get(ORIGIN+'/api/workstation/interfaces/DFILE?includeDeleted=true')).json();
  assert.equal(summary.active,335);assert.equal(summary.deleted,183);
  // Expected rows come from the independent per-source-row extract also used by verify_linked_interface_filters.mjs.
  const data=JSON.parse(await fs.readFile('target/source-row-check/expected.json','utf8'));
  const source=row=>({system:row.englishSystem,code:row.fields['系统标识']||'',type:row.fields['文件类型']||'',name:row.fields['文件名称']||''});
  // "匹配 N 项" counts distinct interfaces for entries/forward (one interface may span several source rows) and rows for permissions.
  async function count(rows,view) {
    const items=view==='permissions'?rows.length:new Set(rows.map(row=>row.apsysid)).size;
    await page.waitForFunction(n=>new RegExp(`^匹配 ${n} 项`).test(document.getElementById('interface-count').textContent),items);
    assert.equal(await page.locator('#interface-records tr').count(),Math.min(rows.length,Number(await page.locator('#interface-page-size').inputValue())));
  }
  const result={detail:false,forward:false,permissions:false,clearFilters:false,mobileNoOverflow:false,pageErrors:errors};
  for(const view of ['entries','forward']) {
    await page.locator(`[data-interface-view="${view}"]`).click();
    const rows=data[view].filter(row=>!row.deleted);
    const selected=rows.map(source).find(row=>row.system&&row.code&&row.type&&/[\u4e00-\u9fff]{2}/.test(row.name));
    assert.ok(selected,`${view} needs a representative Chinese name`);
    const keyword=selected.name.match(/[\u4e00-\u9fff]{2}/)[0];
    await page.locator('#interface-system-filter').selectOption(selected.system);
    await page.locator('#interface-code-filter').selectOption(selected.code);
    await page.locator('#interface-type-filter').fill(selected.type);
    await page.locator('#interface-type-suggestions [role=option]').filter({hasText:new RegExp(`^${selected.type.replace(/[.*+?^${}()|[\]\\]/g,'\\$&')}$`)}).click();
    await page.locator('#interface-name-filter').fill(` ${keyword} `);
    const expected=rows.filter(row=>{const s=source(row);return s.system===selected.system&&s.code===selected.code&&s.type===selected.type&&s.name.includes(keyword);});
    await count(expected,view);assert.ok(expected.length>0);
    assert.deepEqual(await page.locator('#interface-records tr').evaluateAll(rows=>rows.map(row=>row.dataset.apsysid)),expected.map(row=>row.apsysid));
    await page.screenshot({path:path.join(output,`${view}-filters.png`)});
    await page.locator('#interface-name-filter').fill('不存在的文件中文名_验证');await count([],view);
    await page.locator('#reset-interface-filters').click();await count(rows,view);
    result[view==='entries'?'detail':'forward']=true;
  }
  await page.locator(`[data-interface-view="permissions"]`).click();
  assert.equal(await page.locator('#interface-code-filter').isVisible(),false);
  assert.equal(await page.locator('#interface-name-filter').isVisible(),false);
  assert.equal(await page.locator('#interface-permission-group-filter').isVisible(),true);
  const permission=data.permissions.find(row=>row.englishSystem&&row.fileType&&row.funcgrpid);
  assert.ok(permission);await page.locator('#interface-system-filter').selectOption(permission.englishSystem);
  await page.locator('#interface-type-filter').fill(permission.fileType);
  await page.locator('#interface-type-suggestions [role=option]').filter({hasText:new RegExp(`^${permission.fileType.replace(/[.*+?^${}()|[\]\\]/g,'\\$&')}$`)}).click();
  await page.locator('#interface-permission-group-filter').selectOption(permission.funcgrpid);
  const expected=data.permissions.filter(row=>row.englishSystem===permission.englishSystem&&row.fileType===permission.fileType&&row.funcgrpid===permission.funcgrpid);
  await count(expected,'permissions');await page.screenshot({path:path.join(output,'permission-filters.png')});result.permissions=true;
  await page.locator('#reset-interface-filters').click();await count(data.permissions,'permissions');result.clearFilters=true;
  await page.locator(`[data-interface-view="entries"]`).click();
  await page.setViewportSize({width:390,height:844});
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
  assert.equal(await page.locator('#interface-permission-group-filter').isVisible(),false);
  await page.screenshot({path:path.join(output,'mobile-filters.png')});result.mobileNoOverflow=true;
  await page.locator('#interface-system-filter').selectOption(data.entries.find(row=>!row.deleted).englishSystem);
  await page.locator('#interface-module').selectOption('OFILE');
  await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);
  assert.equal(await page.locator('#interface-system-filter').inputValue(),'');await count([],'entries');
  assert.deepEqual(errors,[]);await fs.writeFile(path.join(output,'result.json'),JSON.stringify(result,null,2));console.log(JSON.stringify(result));
} finally {await browser.close();}

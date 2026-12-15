import assert from 'node:assert/strict';import fs from 'node:fs/promises';import {chromium} from 'playwright';
const root='target/source-row-check',expected=JSON.parse(await fs.readFile(`${root}/expected.json`,'utf8'));
const browser=await chromium.launch({channel:'msedge',headless:true});
try {
 const page=await browser.newPage({viewport:{width:1440,height:1080}}),errors=[];page.on('pageerror',error=>errors.push(error.message));
 await page.goto('http://127.0.0.1:8080/#/interfaces',{waitUntil:'networkidle'});await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);
 await page.locator('#interface-page-size').selectOption('100');
 const report={};
 for(const view of ['entries','forward','permissions']) {
  await page.locator(`[data-interface-view="${view}"]`).click();assert.equal(await page.locator('#include-deleted').count(),0);assert.equal(await page.locator('#interface-records .ws-deleted').count(),0);
  const headings=await page.locator('#interface-head th').allTextContents(),seen=new Set();let checked=0;
  const expectedRows=expected[view].filter(row=>!row.deleted),lookup=new Map(expectedRows.map(row=>[view==='permissions'?JSON.stringify([row.englishSystem,row.fileType,row.funcid]):JSON.stringify([row.sheet,row.row]),row]));
  const systemOptions=await page.locator('#interface-system-filter option').evaluateAll(options=>options.map(option=>option.value).filter(Boolean));
  assert.ok(systemOptions.every(value=>value===value.toUpperCase()&&!/[\u3400-\u9fff]/.test(value)));assert.equal(new Set(systemOptions).size,systemOptions.length);
  if(view!=='permissions') {
   const sourceFields=new Set(expectedRows.flatMap(row=>Object.keys(row.fields)).filter(key=>!['接口公共描述','接口文档名称'].includes(key)));
   for(const field of sourceFields)assert.ok(headings.includes(field),`Missing source column ${view} ${field}`);
   for(const field of ['更多信息','接口公共描述','接口文档名称'])assert.ok(!headings.includes(field),`Hidden column ${field}`);
  }
  const widthsBefore=await page.locator('#interface-head').locator('..').locator('colgroup col').evaluateAll(columns=>columns.map(column=>parseFloat(column.style.width)));
  while(true) {
   const rows=await page.locator('#interface-records tr').evaluateAll(rows=>rows.map(row=>({id:row.dataset.apsysid,sheet:row.dataset.sourceSheet,row:row.dataset.sourceRow,deleted:row.classList.contains('ws-deleted'),cells:[...row.cells].map(cell=>cell.textContent)})));
   for(const row of rows) {
    assert.equal(row.cells.length,headings.length,`${view} cell count`);
    const key=view==='permissions'?JSON.stringify([row.cells[0],row.cells[1],row.cells[3]]):JSON.stringify([row.sheet,row.row]);
    const source=lookup.get(key);assert.ok(source,`Unexpected row ${key}`);assert.ok(!seen.has(key),`Duplicate row ${key}`);seen.add(key);
    for(const [index,heading] of headings.entries()) {
     if(heading==='操作')continue;
     const value=view==='permissions'?({系统:source.englishSystem,文件类型:source.fileType,权限分组ID:source.funcgrpid,权限ID:source.funcid,权限名称:source.entry})[heading]:({系统:source.englishSystem,系统标识:source.fields['系统标识'],文件类型:source.fields['文件类型'],状态:'有效',最近更新来源:source.lastSource})[heading]??source.fields[heading]??'';
     assert.equal(row.cells[index],String(value??''),`${view} ${key} ${heading}`);
    }
    if(view!=='permissions'){assert.equal(row.id,source.apsysid);assert.equal(row.deleted,source.deleted);}checked++;
    assert.ok(row.cells[0]===row.cells[0].toUpperCase()&&!/[\u3400-\u9fff]/.test(row.cells[0]));
   }
   if(await page.locator('#interface-next').isDisabled())break;await page.locator('#interface-next').click();
   assert.deepEqual(await page.locator('#interface-head th').allTextContents(),headings);
  }
  assert.equal(checked,expectedRows.length);const widths=Object.fromEntries(headings.map((heading,index)=>[heading,widthsBefore[index]]));
  if(view!=='permissions'){assert.ok(widths['系统标识']<=84);assert.ok(widths['状态']<=78);assert.ok(widths['联系人']<=140);assert.ok(widths['文本正则']>widths['系统标识']);}
  else {assert.ok(widths['权限ID']<=96);assert.ok(widths['权限分组ID']<=110);}
  report[view]={rowsVerified:checked,allFieldsMatchedOriginal:true,englishUppercaseSystems:true,deletedRowsHidden:true,compactWidths:widths};
 }
 await page.locator('[data-interface-view="entries"]').click();await page.locator('#interface-type-filter').fill('QEMP');await page.getByRole('option',{name:'QEMP',exact:true}).click();
 assert.equal(await page.locator('#interface-records tr').count(),2);
 const headings=await page.locator('#interface-head th').allTextContents(),table=page.locator('#interface-head').locator('..'),scroller=table.locator('..');
 const widths=await table.locator('colgroup col').evaluateAll(columns=>columns.map(column=>parseFloat(column.style.width))),identity=await page.locator('#interface-records tr').first().locator('td').nth(0).boundingBox();
 for(const scroll of [0,500,1300,2500]) {
  await scroller.evaluate((element,x)=>element.scrollLeft=x,scroll);
  const positions=await page.locator('#interface-records tr').first().locator('td').evaluateAll(cells=>cells.map(cell=>{const box=cell.getBoundingClientRect();return {x:box.x,width:box.width};}));
  assert.ok(Math.abs(positions[0].x-identity.x)<2);assert.ok(Math.abs(positions[1].x-positions[0].x-widths[0])<2);assert.ok(Math.abs(positions[2].x-positions[1].x-widths[1])<2);
  const headers=await page.locator('#interface-head th').evaluateAll(cells=>cells.map(cell=>cell.getBoundingClientRect().x));for(let index=0;index<headers.length;index++)assert.ok(Math.abs(headers[index]-positions[index].x)<2,`Header/cell alignment ${headings[index]}`);
 }
 await scroller.evaluate(element=>element.scrollLeft=0);await page.screenshot({path:`${root}/qemp.png`});
 await scroller.evaluate(element=>element.scrollLeft=1700);await page.screenshot({path:`${root}/qemp-fields.png`});report.qempSourceRowsAligned=true;report.stickyOffsetsAndHeadersAligned=true;
 await page.setViewportSize({width:390,height:844});assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);report.mobileNoOverflow=true;
 assert.deepEqual(errors,[]);report.pageErrors=errors;await fs.writeFile(`${root}/browser-result.json`,JSON.stringify(report,null,2));console.log(JSON.stringify({entries:report.entries.rowsVerified,forward:report.forward.rowsVerified,permissions:report.permissions.rowsVerified,qempSourceRowsAligned:true,stickyOffsetsAndHeadersAligned:true,pageErrors:errors}));
}finally{await browser.close();}

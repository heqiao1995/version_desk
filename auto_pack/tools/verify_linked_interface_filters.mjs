import fs from 'node:fs/promises';import assert from 'node:assert/strict';import {chromium} from 'playwright';
const root='target/source-row-check',data=JSON.parse(await fs.readFile(`${root}/expected.json`,'utf8'));
const browser=await chromium.launch({channel:'msedge',headless:true});
try {
 const page=await browser.newPage({viewport:{width:1440,height:1080}}),errors=[];page.on('pageerror',error=>errors.push(error.message));
 await page.goto('http://127.0.0.1:8080/#/interfaces',{waitUntil:'networkidle'});await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);
 const unique=values=>[...new Set(values)].sort(),system=page.locator('#interface-system-filter'),code=page.locator('#interface-code-filter'),type=page.locator('#interface-type-filter'),list=page.locator('#interface-type-suggestions'),report={};
 async function choices(){await type.click();return list.getByRole('option').evaluateAll(options=>options.map(option=>option.dataset.value).filter(Boolean));}
 for(const view of ['entries','forward','permissions']) {
  await page.locator(`[data-interface-view="${view}"]`).click();const rows=data[view].filter(row=>!row.deleted),systems=unique(rows.map(row=>row.englishSystem));
  assert.deepEqual((await system.locator('option').evaluateAll(options=>options.map(option=>option.value).filter(Boolean))).sort(),systems);assert.ok(systems.includes('BOCS-D')||view==='forward');assert.ok(!systems.some(value=>value.includes('TRICKLE')));
  for(const name of systems) {
   await system.selectOption(name);const selected=rows.filter(row=>row.englishSystem===name);
   if(view!=='permissions') {
    const codes=unique(selected.map(row=>row.fields['系统标识']));assert.deepEqual((await code.locator('option').evaluateAll(options=>options.map(option=>option.value).filter(Boolean))).sort(),codes);
    await code.selectOption('');assert.deepEqual((await choices()).sort(),unique(selected.map(row=>row.fields['文件类型'])));await type.press('Escape');
    for(const value of codes){await code.selectOption(value);assert.deepEqual((await choices()).sort(),unique(selected.filter(row=>row.fields['系统标识']===value).map(row=>row.fields['文件类型'])));await type.press('Escape');}
   } else {assert.deepEqual((await choices()).sort(),unique(selected.map(row=>row.fileType)));await type.press('Escape');}
  }
  await page.locator('#reset-interface-filters').click();report[view]={systemsVerified:systems.length,allLinkedCandidatesMatchSource:true};
  const width=await page.locator('#interface-head').locator('..').locator('col').first().evaluate(column=>parseFloat(column.style.width));assert.ok(width<=110,`Compact system width ${view}: ${width}`);report[view].systemWidth=width;
 }
 await page.locator('[data-interface-view="entries"]').click();await system.selectOption('BOCS-D');await code.selectOption('PE');await type.fill('qem');await list.getByRole('option',{name:'QEMP',exact:true}).click();
 assert.equal(await page.locator('#interface-records tr').count(),1);assert.equal(await page.locator('#interface-records tr td').first().textContent(),'BOCS-D');await page.screenshot({path:`${root}/linked-bocs-d.png`});
 await system.selectOption('UCIF');assert.equal(await code.inputValue(),'');assert.equal(await type.inputValue(),'');assert.ok((await choices()).includes('CAEC'));assert.ok(!(await choices()).includes('QEMP'));await type.press('Escape');
 await code.selectOption('UC');await type.fill('ae');assert.deepEqual((await list.getByRole('option').evaluateAll(options=>options.map(option=>option.dataset.value))).sort(),unique(data.entries.filter(row=>!row.deleted&&row.englishSystem==='UCIF'&&row.fields['系统标识']==='UC'&&row.fields['文件类型'].toLowerCase().includes('ae')).map(row=>row.fields['文件类型'])));
 await list.getByRole('option',{name:'CAEC',exact:true}).click();await page.screenshot({path:`${root}/linked-ucif.png`});assert.equal(await page.locator('#interface-records tr').count(),1);
 report.upstreamSwitchClearsIncompatibleValues=true;report.sharedInterfaceOnlyShowsSelectedSystem=true;assert.deepEqual(errors,[]);report.pageErrors=errors;await fs.writeFile(`${root}/linked-result.json`,JSON.stringify(report,null,2));console.log(JSON.stringify(report));
}finally{await browser.close();}

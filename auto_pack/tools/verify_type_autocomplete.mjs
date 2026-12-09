import fs from 'node:fs/promises';
const ORIGIN=process.env.AUTOPACK_ORIGIN||'http://127.0.0.1:8080';
import assert from 'node:assert/strict';
import {chromium} from 'playwright';
const output='target/type-autocomplete-check';await fs.mkdir(output,{recursive:true});
const browser=await chromium.launch({channel:'msedge',headless:true});
try {
  const page=await browser.newPage({viewport:{width:1440,height:1080},hasTouch:true}),errors=[];
  page.on('pageerror',error=>errors.push(error.message));
  await page.goto(ORIGIN+'/#/interfaces',{waitUntil:'networkidle'});
  await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);
  const data=await(await page.request.get(ORIGIN+'/api/workstation/interfaces/DFILE?includeDeleted=true')).json();
  const input=page.locator('#interface-type-filter'),list=page.locator('#interface-type-suggestions');
  const report={};
  for(const view of ['entries','forward','permissions']) {
    await page.locator(`[data-interface-view="${view}"]`).click();const rows=data[view].filter(row=>view!=='entries'||!row.deleted);
    const types=[...new Set(rows.map(row=>row.fileType))].sort((a,b)=>a.localeCompare(b,'zh-CN',{numeric:true}));
    const choice=types.find(value=>value.length>2);assert.ok(choice);
    const fragment=choice.slice(1).toLowerCase();await input.fill(fragment);
    const expected=types.filter(value=>value.toLowerCase().includes(fragment));
    assert.deepEqual(await list.getByRole('option').evaluateAll(options=>options.map(option=>option.dataset.value)),expected);
    assert.equal(await input.getAttribute('aria-expanded'),'true');
    await page.screenshot({path:`${output}/${view}-suggestions.png`});
    const target=list.getByRole('option',{name:choice,exact:true});await target.click();
    assert.equal(await input.inputValue(),choice);assert.equal(await list.isVisible(),false);
    const expectedRows=rows.filter(row=>row.fileType===choice);
    assert.match(await page.locator('#interface-count').textContent(),new RegExp(`^匹配 ${expectedRows.length} 项`));
    const typesShown=await page.locator('#interface-records tr').evaluateAll((rows,view)=>rows.map(row=>row.cells[view==='permissions'?1:2].textContent),view);
    assert.ok(typesShown.every(type=>type===choice));
    await input.fill(fragment);await input.press('ArrowDown');await input.press('Enter');
    assert.equal(await input.inputValue(),expected[0]);assert.equal(await list.isVisible(),false);
    await input.fill('__NO_SUCH_TYPE__');assert.match(await list.textContent(),/没有匹配/);
    assert.match(await page.locator('#interface-count').textContent(),/^匹配 0 项/);await input.press('Escape');assert.equal(await list.isVisible(),false);
    await page.locator('#reset-interface-filters').click();assert.equal(await input.inputValue(),'');
    report[view]={substringSuggestions:true,clickSelection:true,keyboardSelection:true,noMatches:true,clearRestoresAll:true};
  }
  await page.locator(`[data-interface-view="entries"]`).click();
  await page.locator('#interface-system-filter').selectOption('UCIF');await page.locator('#interface-code-filter').selectOption('UC');
  await input.fill('aec');await list.getByRole('option',{name:'CAEC',exact:true}).click();
  assert.equal(await page.locator('#interface-records tr').count(),1);assert.equal(await page.locator('#interface-records tr').getAttribute('data-apsysid'),'UCCAEC');report.combinedFilters=true;
  await page.setViewportSize({width:390,height:844});await input.fill('ae');
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
  await list.getByRole('option',{name:'CAEC',exact:true}).tap();assert.equal(await input.inputValue(),'CAEC');assert.equal(await list.isVisible(),false);
  await input.fill('ae');await page.screenshot({path:`${output}/mobile-suggestions.png`});report.mobileNoOverflow=true;
  assert.deepEqual(errors,[]);report.pageErrors=errors;await fs.writeFile(`${output}/result.json`,JSON.stringify(report,null,2));console.log(JSON.stringify(report));
}finally{await browser.close();}

// Run only against the disposable local verification service.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { chromium } from 'playwright';
import JSZip from 'jszip';

const origin = 'http://127.0.0.1:18081';
const versions = '/api/workstation/versions';
const api = '/api/workstation/comparisons';
const stamp = String(Date.now()).slice(-9);
const prefix = 'T-BPS_V02.0D_';
const baseName = prefix + 'B' + stamp, supplementName = baseName + '.1', spName = prefix + 'SP' + stamp;
const batch = '比对回归-' + stamp;
const sql = 'compare_probe.sql', changedShell = 'compare_keep.sh', removedShell = 'compare_removed.sh';
const extraSql = 'compare_increment.sql', newFile = 'reldoc/merge-check-manual.txt';
const generated = zip => zip.generateAsync({type:'nodebuffer', compression:'DEFLATE'});
const loadZip = data => JSZip.loadAsync(data,{checkCRC32:true});
function member(zip, criterion) {
  const entries = Object.values(zip.files).filter(entry => !entry.dir && criterion(entry.name));
  assert.equal(entries.length, 1, entries.map(entry => entry.name).join(', '));
  return entries[0];
}
const named = (zip,name) => member(zip,path => path.split('/').pop() === name);
async function execution(files) {
  const zip = new JSZip();
  for (const [name,value] of Object.entries(files)) zip.file(name,value);
  return generated(zip);
}

// Edit the nested SQL ZIP and a generated workbook, and add a loose file to the delivery.
async function makeManual(system) {
  const outer = await loadZip(system);
  const sqlEntry = member(outer,name => /(?:^|\/)version_sql_[^/]+\.zip$/i.test(name));
  const inner = await loadZip(await sqlEntry.async('nodebuffer'));
  inner.file(named(inner,sql).name,"SELECT 'manual' AS compare_value;\n");
  inner.file(named(inner,changedShell).name, "#!/bin/sh\n: 'manual shell'\n");
  inner.remove(named(inner,removedShell).name);
  outer.file(sqlEntry.name,await generated(inner));
  outer.file(newFile,'manual delivery notes\n');

  const workbookEntry = member(outer,name => name.includes('环境参数') && name.endsWith('.xlsx'));
  const book = await loadZip(await workbookEntry.async('nodebuffer'));
  const sheet = book.file('xl/worksheets/sheet1.xml');
  const xml = await sheet.async('string');
  const modified = xml.replace(/<\/([\w.-]+:)?sheetData>/, (end,namespace) => {
    const p = namespace || '';
    return '<'+p+'row r="4000"><'+p+'c r="A4000" t="inlineStr"><'+p+'is><'+p+'t>merge-check-xl</'+p+'t></'+p+'is></'+p+'c></'+p+'row>'+end;
  });
  assert.notEqual(modified,xml);
  book.file(sheet.name,modified);
  outer.file(workbookEntry.name,await generated(book));
  return {bytes:await generated(outer), sqlPath:sqlEntry.name, workbookPath:workbookEntry.name};
}

const browser = await chromium.launch({channel:'msedge'});
const context = await browser.newContext({baseURL:origin,viewport:{width:1440,height:950},acceptDownloads:true});
const request = context.request, created = [];
async function json(response) {
  assert.ok(response.ok(),response.status()+' '+(await response.text()).slice(0,700));
  return response.json();
}
async function register(prepared) {
  try {
    const record = await json(await request.post(versions,{data:{token:prepared.token}}));
    created.push(record.id);
    return record;
  } finally {
    await request.delete('/api/release/prepared/'+prepared.token);
  }
}
async function feature(version,batchNo,files) {
  const prepared = await json(await request.post('/api/release/prepare',{multipart:{
    version,batchNo,environment:'T2',executionArchive:{name:'source.zip',mimeType:'application/zip',buffer:await execution(files)},
  }}));
  return register(prepared);
}
try {
  const base = await feature(baseName,batch,{
    [sql]:"SELECT 'system' AS compare_value;\n",
    [changedShell]:"#!/bin/sh\n: 'system shell'\n",
    [removedShell]:"#!/bin/sh\n: 'retired script'\n",
  });
  const increment = await feature(supplementName,batch,{[extraSql]:'SELECT 2;\n'});
  const orphan = await feature(baseName+'.2',batch+'-独立',{[extraSql]:'SELECT 3;\n'});
  const sp = await register(await json(await request.post('/api/release/merge',{data:{version:spName,versionIds:[base.id,increment.id]}})));
  const original = await (await request.get(base.downloadUrl)).body();
  const manual = await makeManual(original);
  const initialIds = (await json(await request.get(versions))).map(v=>v.id).sort();

  const page = await context.newPage(), errors=[];
  page.on('pageerror', error => errors.push(error.message));
  await page.goto('/#/versions',{waitUntil:'networkidle'});
  await page.locator('.sidebar').getByRole('link',{name:'版本比对',exact:true}).click();
  await page.getByRole('heading',{name:'版本比对',exact:true}).waitFor();
  await page.getByRole('tab',{name:'补充版本比对',exact:true}).click();
  assert.equal(await page.locator('#compare-manual-panel').isVisible(),false);
  await page.locator('#compare-supplement').selectOption(orphan.id);
  assert.equal(await page.locator('#compare-previous').isDisabled(),true);
  assert.equal(await page.locator('#compare-run').isDisabled(),true);
  assert.match(await page.locator('#compare-hint').innerText(),/没有更早的版本/);
  await page.locator('#compare-supplement').selectOption(increment.id);
  assert.equal(await page.locator('#compare-previous').inputValue(),base.id);

  async function compare(mode) {
    const [response] = await Promise.all([
      page.waitForResponse(r => r.url().endsWith(api+'/'+mode) && r.request().method()==='POST'),
      page.getByRole('button',{name:'开始比对',exact:true}).click(),
    ]);
    const result = await json(response);
    await page.locator('#compare-result').waitFor();
    return result;
  }
  const pair = await compare('supplement');
  assert.equal(await page.locator('#compare-left-label').innerText(),baseName);
  assert.equal(await page.locator('#compare-right-label').innerText(),supplementName);
  assert.ok(pair.rows.some(r => r.path.endsWith('/'+sql) && r.status==='removed'));
  assert.ok(pair.rows.some(r => r.path.endsWith('/'+extraSql) && r.status==='added'));
  assert.equal(await page.locator('#compare-build').isVisible(),false);

  await page.getByRole('tab',{name:'上传版本包比对',exact:true}).click();
  assert.equal(await page.locator('#compare-supplement-panel').isVisible(),false);
  const baseline = page.locator('#compare-baseline');
  await baseline.selectOption(sp.id);
  await page.locator('#compare-file').setInputFiles({name:baseName+'.zip',mimeType:'application/zip',buffer:original});
  const spComparison = await compare('manual');
  assert.ok(spComparison.rows.some(row=>row.path.endsWith('/'+extraSql) && row.status==='removed'));
  await baseline.selectOption(base.id);
  await page.locator('#compare-file').setInputFiles({name:baseName+'.zip',mimeType:'application/zip',buffer:manual.bytes});
  const result = await compare('manual');
  const changed = result.rows.filter(r=>r.status!=='unchanged');
  function rowFor(ending, status) {
    const row = changed.find(r=>r.path.endsWith(ending));
    assert.ok(row,ending);assert.equal(row.status,status);
    return row;
  }
  const sqlRow = rowFor('/'+sql,'changed'), shellRow = rowFor('/'+changedShell,'changed');
  const removed = rowFor('/'+removedShell,'removed'), added = rowFor(newFile,'added');
  const xlsx = rowFor(manual.workbookPath,'changed');
  assert.ok(xlsx.addedLines.some(line=>line.includes('A4000') && line.includes('merge-check-xl')),JSON.stringify(xlsx));
  const xlsxRow = page.locator('.ws-compare-row').filter({has:page.getByLabel('选择交付内容 '+xlsx.path,{exact:true})});
  await xlsxRow.locator('summary').click();
  assert.match(await xlsxRow.innerText(),/A4000.*merge-check-xl/);
  assert.equal(await page.locator('#compare-build').isDisabled(),true);

  await page.locator('#compare-use-left').click();
  // Keep the system Shell, adopt the manual SQL/workbook/extra document, and omit the retired script.
  for (const row of [sqlRow,removed,added,xlsx]) {
    await page.getByLabel('选择交付内容 '+row.path,{exact:true}).selectOption('right');
  }
  assert.equal(await page.getByLabel('选择交付内容 '+shellRow.path,{exact:true}).inputValue(),'left');
  const [built] = await Promise.all([
    page.waitForResponse(r=>r.url().endsWith('/build') && r.request().method()==='POST'),
    page.getByRole('button',{name:'生成交付包',exact:true}).click(),
  ]);
  await json(built);
  const [download] = await Promise.all([
    page.waitForEvent('download'),
    page.getByRole('link',{name:'下载交付包',exact:true}).click(),
  ]);
  assert.equal(download.suggestedFilename(),baseName+'.zip');
  const output = await loadZip(await readFile(await download.path()));
  const scripts = await loadZip(await output.file(manual.sqlPath).async('nodebuffer'));
  assert.match(await named(scripts,sql).async('string'),/SELECT 'manual'/);
  assert.match(await named(scripts,changedShell).async('string'),/system shell/);
  assert.ok(!Object.keys(scripts.files).some(name=>name.endsWith('/'+removedShell)||name===removedShell));
  assert.equal(await output.file(newFile).async('string'),'manual delivery notes\n');
  const workbook = await loadZip(await output.file(manual.workbookPath).async('nodebuffer'));
  assert.match(await workbook.file('xl/worksheets/sheet1.xml').async('string'),/merge-check-xl/);
  await page.locator('.sidebar').getByRole('link',{name:'版本发布清单',exact:true}).click();
  const finalBytes = await (await request.get(base.downloadUrl)).body();
  assert.deepEqual(finalBytes,original);
  assert.deepEqual((await json(await request.get(versions))).map(v=>v.id).sort(),initialIds);
  assert.deepEqual(errors,[]);
  console.log('Verified B and merged SP baselines, supplement comparison, nested SQL/Shell and workbook details, mixed choices, B ZIP download, and source record integrity.');
} finally {
  try {
    if (created.length) {
      const all = await json(await request.get(versions));
      const reply = await request.post(versions+'/delete',{data:{ids:created,revision:all[0].revision}});
      assert.ok(reply.ok(),await reply.text());
    }
  } finally { await browser.close(); }
}

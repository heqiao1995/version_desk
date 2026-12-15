// Browser regression for the two DFILE lists. Run against an isolated test workstation on port 18081.
// Usage: node tools/verify_dfile_bulk.mjs <DFILE baseline.xlsx containing a shared permission ID>
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import { chromium } from 'playwright';

const origin = 'http://127.0.0.1:18081';
const api = '/api/workstation/interfaces/DFILE';
const browser = await chromium.launch({channel:'msedge'});
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 930 } });
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  page.on('dialog', dialog => dialog.accept());
  const post = (path, options) => page.request.post(origin + path, options);
  const summary = async () => (await page.request.get(origin + api)).json();
  const xlsx = buffer => ({ name:'核对.xlsx', mimeType:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer });
  if (!(await summary()).baseline) {
    const response = await post(api + '/baseline', { multipart: { file: xlsx(await fs.readFile(process.argv[2])) } });
    assert.ok(response.ok(), 'Cannot seed test workstation');
  }
  const bar = page.locator('#interface-bulk');
  const tab = view => page.locator(`[data-interface-view="${view}"]`).click();
  const rows = page.locator('#interface-records tr');
  const editPanel = bar.locator('form[aria-label="批量修改接口"]');
  const importPanel = bar.locator('div[aria-label="导入更新接口"]');
  async function apply(button) {
    const pending = page.waitForResponse(response => response.url().endsWith(api + '/edits') && response.request().method() === 'POST');
    await button.click();
    const response = await pending;
    if (!response.ok()) throw new Error(await response.text());
    await page.waitForFunction(() => !document.querySelector('#interface-bulk button[aria-label="批量修改接口"]').disabled);
    return response.json();
  }
  async function bulk(field, value, scope) {
    await bar.getByRole('button', {name:'批量修改接口',exact:true}).click();
    assert.ok(await editPanel.locator(`input[type=radio][value="${scope}"]`).isChecked());
    await editPanel.getByRole('checkbox', {name:'修改' + field,exact:true}).check();
    await editPanel.getByLabel(field + '的新值', {exact:true}).fill(value);
    return apply(editPanel.locator('button[type=submit]'));
  }
  async function exported(button, key) {
    const pending = page.waitForEvent('download');
    await bar.getByRole('button', {name:button,exact:true}).click();
    const download = await pending;
    const reply = await post('/api/workstation/sheet?key=' + encodeURIComponent(key), {
      multipart: {file: xlsx(await fs.readFile(await download.path()))},
    });
    assert.ok(reply.ok());
    return reply.json();
  }
  async function preview(table, values) {
    const response = await post('/api/workstation/export', {data: {sheet:table.sheet, headers:table.headers, rows:values}});
    assert.ok(response.ok());
    if (!(await importPanel.isVisible())) await bar.getByRole('button',{name:'导入更新接口',exact:true}).click();
    await importPanel.locator('input[type=file]').setInputFiles(xlsx(await response.body()));
    await importPanel.getByRole('button',{name:'预览导入的接口变更'}).click();
    await importPanel.locator('.ws-bulk-summary').waitFor();
  }
  const confirm = importPanel.getByRole('button',{name:'确认导入更新接口'});
  const stamp = String(Date.now());
  await page.goto(origin + '/#/interfaces', {waitUntil:'networkidle'});
  await tab('forward');
  const first = rows.first();
  await first.getByRole('checkbox').check();
  const key = await first.evaluate(row => ({...row.dataset}));
  const forward = await exported('导出接口勾选记录', 'apsysid');
  assert.equal(forward.rows.length,1);
  assert.ok(['来源表','来源行','文件名称'].every(header => forward.headers.includes(header)));
  function source(catalog) {
    const entry = catalog.entries.find(item => item.apsysid === key.apsysid);
    return entry.variants.find(row => row._sheet === key.sourceSheet && row._row === key.sourceRow);
  }
  assert.equal(source(await bulk('文件名称', '批量-' + stamp, 'selected'))['文件名称'], '批量-' + stamp);
  const forwardValues = forward.rows[0].values.slice();
  forwardValues[forward.headers.indexOf('文件名称')] = '导入-' + stamp;
  await preview(forward, [forwardValues]);
  assert.equal(source(await summary())['文件名称'],'批量-' + stamp);
  assert.equal(source(await apply(confirm))['文件名称'],'导入-' + stamp);

  await tab('permissions');
  const permission = await exported('导出接口筛选结果', '权限ID');
  const index = name => permission.headers.indexOf(name);
  const groups = new Map();
  for (const {values} of permission.rows) {
    const key = values[index('权限ID')];
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(values);
  }
  const shared = [...groups.values()].find(group => group.length > 1);
  assert.ok(shared, 'Baseline must include a shared permission');
  const field = index('权限名称'), id = shared[0][index('权限ID')];
  const firstEdit = shared[0].slice(), secondEdit = shared[1].slice();
  firstEdit[field] = '共享权限-' + stamp;
  secondEdit[field] = '冲突-' + stamp;
  await preview(permission, [firstEdit, secondEdit]);
  assert.equal(await confirm.isEnabled(), false);
  await preview(permission, [firstEdit, shared[1]]);
  const affected = (await apply(confirm)).permissions.filter(row => row.funcid === id);
  assert.equal(affected.length,shared.length);
  assert.ok(affected.every(row => row.entry === firstEdit[field]));
  const type = shared[0][index('文件类型')];
  await page.locator('#interface-type-filter').fill(type);
  await page.getByRole('option',{name:type,exact:true}).click();
  const before = (await summary()).permissions;
  const filteredIds = new Set(before.filter(row => row.fileType === type).map(row => row.funcid));
  const after = (await bulk('权限分组ID', '000017', 'filtered')).permissions;
  assert.deepEqual(after.filter(row => !filteredIds.has(row.funcid)), before.filter(row => !filteredIds.has(row.funcid)));
  assert.ok(after.filter(row => filteredIds.has(row.funcid)).every(row => row.funcgrpid === '000017'));
  await page.reload({waitUntil:'networkidle'});
  assert.ok((await summary()).permissions.filter(row => row.funcid === id).every(row => row.entry === firstEdit[field] && row.funcgrpid === '000017'));
  assert.deepEqual(errors, []);
  console.log('DFILE forward and permission imports and bulk edits verified on the isolated workstation.');
} finally { await browser.close(); }

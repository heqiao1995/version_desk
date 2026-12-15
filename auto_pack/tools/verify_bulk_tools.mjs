// List tools end to end, run after verify_task_maintenance.mjs on the same service (it leaves tasks and versions):
// batch edit and export on the production tasks page, a sheet import on the version list (with the preview),
// and batch edit, export and import on the interface summary detail view (kept in the system only).
// Usage: node tools/verify_bulk_tools.mjs <interface baseline .xlsx>
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { chromium } from 'playwright';
const origin = process.env.AUTOPACK_ORIGIN || 'http://127.0.0.1:18081';
const [baseline] = process.argv.slice(2);assert.ok(baseline, 'arguments');
const out = path.resolve('target/bulk-tools');await fs.mkdir(out, { recursive: true });
const browser = await chromium.launch({ channel: 'msedge', headless: true });
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 }, acceptDownloads: true }), errors = [], dialogs = [];
  page.on('pageerror', e => errors.push(e.message));page.on('dialog', dialog => { dialogs.push(dialog.message());dialog.accept(); });
  const notice = text => page.waitForFunction(t => document.getElementById('workstation-notice').textContent.includes(t), text, { timeout: 60000 });
  const json = async url => (await page.request.get(origin + url)).json();
  // A sheet with the given rows, made by the export endpoint, to upload as an edited file.
  async function sheet(name, headers, rows) {
    const response = await page.request.post(origin + '/api/workstation/export', { data: { fileName: name, sheet: 'Sheet1', headers, rows } });
    assert.equal(response.status(), 200);const file = path.join(out, name);await fs.writeFile(file, await response.body());return file;
  }
  async function download(button) { const [file] = await Promise.all([page.waitForEvent('download'), button.click()]);const target = path.join(out, file.suggestedFilename());await file.saveAs(target);return target; }

  // 1. Production tasks: check two rows on the page and edit the SP date of both.
  await page.goto(origin + '/#/tasks', { waitUntil: 'networkidle' });await page.waitForFunction(() => document.querySelectorAll('#task-records tr').length > 3);
  const rows = page.locator('#task-records tr'), before = await json('/api/workstation/tasks');
  const ids = [await rows.nth(0).getAttribute('data-task-id'), await rows.nth(1).getAttribute('data-task-id')];
  const picked = ids.map(id => before.tasks.find(task => task.id === id).taskNo);
  await rows.nth(0).locator('td').first().locator('input[type=checkbox]').check();await rows.nth(1).locator('td').first().locator('input[type=checkbox]').check();
  assert.equal(await page.locator('#task-bulk .ws-bulk-info').textContent(), '已勾选 2 条');
  await page.getByRole('button', { name: '批量修改生产任务' }).click();
  const taskPanel = page.locator('#task-bulk form.ws-bulk-panel');
  await taskPanel.getByRole('checkbox', { name: '修改SP包时间' }).check();await taskPanel.getByLabel('SP包时间的新值').fill('2027-03-01');
  await page.screenshot({ path: 'target/design-review/bulk-task-edit.png', fullPage: false });
  await taskPanel.getByRole('button', { name: '应用到 2 条' }).click();await notice('已修改 2 个任务');
  const ledger = await json('/api/workstation/tasks');
  for (const no of picked) assert.equal(ledger.tasks.find(task => task.taskNo === no).spDate, '2027-03-01');
  // Export the filtered list, then import it back unchanged: nothing to update.
  await page.locator('#task-batch-filter').fill('2609');await page.locator('#task-batch-filter').dispatchEvent('input');
  const exported = await download(page.getByRole('button', { name: '导出生产任务筛选结果' }));
  assert.match(path.basename(exported), /^生产任务_\d{4}-\d{2}-\d{2}\.xlsx$/);
  // Export only a checked row: the file holds that task alone.
  const filteredNos = await page.locator('#task-records tr').evaluateAll(trs => trs.map(tr => tr.dataset.taskId));
  await page.locator('#task-records tr').first().locator('td').first().locator('input[type=checkbox]').check();
  const checkedFile = await download(page.getByRole('button', { name: '导出生产任务勾选记录' }));
  const parsed = await (await page.request.post(origin + '/api/workstation/sheet?key=' + encodeURIComponent('任务编号'), { multipart: { file: { name: 'c.xlsx', mimeType: 'application/octet-stream', buffer: await fs.readFile(checkedFile) } } })).json();
  const firstNo = (await json('/api/workstation/tasks')).tasks.find(task => task.id === filteredNos[0]).taskNo;
  assert.equal(parsed.rows.length, 1);assert.equal(parsed.rows[0].values[parsed.headers.indexOf('任务编号')], firstNo);
  assert.ok(filteredNos.length > 1, 'filter keeps several rows');
  await page.screenshot({ path: 'target/design-review/bulk-task-export-checked.png', fullPage: false });
  await page.locator('#task-bulk').getByRole('button', { name: '清除勾选' }).click();
  await page.getByRole('button', { name: '导入更新生产任务' }).click();
  const taskImport = page.locator('#task-bulk div.ws-bulk-panel');
  await taskImport.locator('input[type=file]').setInputFiles(exported);await taskImport.getByRole('button', { name: '预览导入的生产任务变更' }).click();
  await taskImport.locator('.ws-bulk-summary').waitFor();assert.match(await taskImport.locator('.ws-bulk-summary').textContent(), /0 条有变更/);
  // An edited sheet: the name of one task and a date typed as 2027/4/1.
  const edited = await sheet('任务修改.xlsx', ['任务编号', '任务名称', 'B包时间', '状态'], [[picked[0], '导入改名', '2027/4/1', '忽略']]);
  await taskImport.locator('input[type=file]').setInputFiles(edited);await taskImport.getByRole('button', { name: '预览导入的生产任务变更' }).click();
  await page.waitForFunction(() => /1 条有变更（共 2 处）/.test(document.querySelector('#task-bulk .ws-bulk-summary')?.textContent || ''));
  assert.match(await taskImport.textContent(), /已忽略：状态/);
  await page.screenshot({ path: 'target/design-review/bulk-task-import.png', fullPage: false });
  await taskImport.getByRole('button', { name: '确认导入更新生产任务' }).click();await notice('已修改 1 个任务');
  const imported = (await json('/api/workstation/tasks')).tasks.find(task => task.taskNo === picked[0]);
  assert.equal(imported.name, '导入改名');assert.equal(imported.featureDate, '2027-04-01');

  // 2. Version list: a sheet sets the note and test environment of two versions.
  await page.goto(origin + '/#/versions', { waitUntil: 'networkidle' });
  const versions = await json('/api/workstation/versions'), names = versions.filter(item => /_B71/.test(item.version)).map(item => item.version);assert.equal(names.length, 2);
  const versionFile = await sheet('版本修改.xlsx', ['版本号', '测试环境', '备注', '模块'], names.map((name, index) => [name, 'T3', `批量备注${index + 1}`, 'DFILE']));
  await page.getByRole('button', { name: '导入更新版本' }).click();
  const versionImport = page.locator('#version-bulk div.ws-bulk-panel');
  await versionImport.locator('input[type=file]').setInputFiles(versionFile);await versionImport.getByRole('button', { name: '预览导入的版本变更' }).click();
  await page.waitForFunction(() => /2 条有变更（共 4 处）/.test(document.querySelector('#version-bulk .ws-bulk-summary')?.textContent || ''));
  await page.screenshot({ path: 'target/design-review/bulk-version-import.png', fullPage: false });
  await versionImport.getByRole('button', { name: '确认导入更新版本' }).click();await notice('已修改 2 个版本');
  for (const [index, name] of names.entries()) {
    const version = (await json('/api/workstation/versions')).find(item => item.version === name);assert.equal(version.environment, 'T3');assert.equal(version.note, `批量备注${index + 1}`);
    assert.match(await page.locator('#version-records tr').filter({ has: page.locator('td:first-child', { hasText: new RegExp(`^${name.replace(/\./g, '\\.')}$`) }) }).textContent(), new RegExp(`批量备注${index + 1}`));
  }
  const versionExport = await download(page.getByRole('button', { name: '导出版本筛选结果' }));assert.match(path.basename(versionExport), /^版本发布清单_/);
  // Download and delete moved from the rows to the tools bar: two checked versions download as one ZIP holding both packages.
  assert.equal(await page.locator('#version-records .ws-row-actions').filter({ hasText: /下载|删除记录/ }).count(), 0);
  for (const name of names) await page.locator('#version-records tr').filter({ has: page.locator('td:first-child', { hasText: new RegExp(`^${name.replace(/\./g, '\\.')}$`) }) }).locator('td').first().locator('input[type=checkbox]').check();
  assert.equal(await page.getByRole('button', { name: '下载勾选的版本包' }).textContent(), '下载 2 个');
  assert.equal(await page.getByRole('button', { name: '删除勾选的版本记录' }).textContent(), '删除记录 2 条');
  await page.screenshot({ path: 'target/design-review/bulk-version-actions.png', fullPage: false });
  const bundle = await download(page.getByRole('button', { name: '下载勾选的版本包' }));assert.match(path.basename(bundle), /^版本包_\d{4}-\d{2}-\d{2}\.zip$/);
  const zipped = await fs.readFile(bundle);for (const version of versions.filter(item => names.includes(item.version))) assert.ok(zipped.includes(Buffer.from(version.fileName)), version.fileName);
  await page.locator('#version-bulk').getByRole('button', { name: '清除勾选' }).click();

  // 3. Interface summary: import the baseline, then edit one row's file name and the channel of the filtered rows.
  const upload = await page.request.post(origin + '/api/workstation/interfaces/DFILE/baseline', { multipart: { file: { name: 'baseline.xlsx', mimeType: 'application/octet-stream', buffer: await fs.readFile(baseline) } } });
  assert.equal(upload.status(), 200, await upload.text());
  await page.goto(origin + '/#/interfaces', { waitUntil: 'networkidle' });await page.waitForFunction(() => document.querySelectorAll('#interface-records tr').length > 0);
  const first = page.locator('#interface-records tr').first(), apsysid = await first.getAttribute('data-apsysid');
  await first.locator('td').first().locator('input[type=checkbox]').check();
  await page.getByRole('button', { name: '批量修改接口' }).click();
  const interfacePanel = page.locator('#interface-bulk form.ws-bulk-panel');
  await interfacePanel.getByRole('checkbox', { name: '修改文件名称' }).check();await interfacePanel.getByRole('textbox', { name: '文件名称的新值' }).fill('页面批量改名');
  await page.screenshot({ path: 'target/design-review/bulk-interface-edit.png', fullPage: false });
  await interfacePanel.getByRole('button', { name: '应用到 1 条' }).click();await notice('只保存在系统里');
  assert.ok(dialogs.some(message => message.includes('只保存在系统里')), 'interface edits confirm first');
  const after = (await json('/api/workstation/interfaces/DFILE?includeDeleted=true')).entries.find(entry => entry.apsysid === apsysid);
  assert.equal(after.fields['文件名称'], '页面批量改名');assert.ok(after.lastEditedAt);
  assert.match(await page.locator('#interface-records tr').first().textContent(), /页面批量改名.*页面修改/);
  const interfaceExport = await download(page.getByRole('button', { name: '导出接口筛选结果' }));
  // Add an interface with the form and delete it again.
  await page.getByRole('button', { name: '新增接口', exact: true }).click();
  const addForm = page.locator('#interface-bulk form[aria-label="新增接口"]');
  await addForm.getByLabel('新增的系统', { exact: true }).fill(after.systemName);await addForm.getByLabel('新增的系统标识').fill('88');await addForm.getByLabel('新增的文件类型').fill('PAGETYPE');
  await page.screenshot({ path: 'target/design-review/interface-add.png', fullPage: false });
  await addForm.getByRole('button', { name: '新增接口' }).click();await notice('已新增接口');
  const created = (await json('/api/workstation/interfaces/DFILE?includeDeleted=true')).entries.find(entry => entry.apsysid === '88PAGETYPE');
  assert.ok(created && !created.deleted && created.lastEditedAt);
  await page.locator('#interface-type-filter').fill('PAGETYPE');await page.waitForFunction(() => document.querySelectorAll('#interface-records tr').length === 1);
  await page.locator('#interface-records tr').first().locator('td').first().locator('input[type=checkbox]').check();
  await page.getByRole('button', { name: '删除勾选的接口' }).click();await notice('已删除 1 个接口');
  assert.equal((await json('/api/workstation/interfaces/DFILE?includeDeleted=true')).entries.find(entry => entry.apsysid === '88PAGETYPE').deleted, true);
  await page.locator('#reset-interface-filters').click();
  for (const view of ['forward', 'permissions']) {
    await page.locator(`[data-interface-view="${view}"]`).click();
    assert.ok(await page.getByRole('button', { name: '批量修改接口' }).isEnabled());
    assert.ok(await page.getByRole('button', { name: '导入更新接口' }).isEnabled());
  }
  await page.screenshot({ path: 'target/design-review/bulk-interface-permissions.png', fullPage: false });
  assert.deepEqual(errors, []);
  console.log(JSON.stringify({ tasksEdited: picked, taskImport: imported.name, versions: names, interface: apsysid, exports: [exported, versionExport, interfaceExport].map(file => path.basename(file)) }));
} finally { await browser.close(); }

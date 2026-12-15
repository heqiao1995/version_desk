// File gateway interface lists end to end on a fresh service: on the interface summary page, FILEGD and FILEGO each sync the
// workbook from the file set on the document paths page (preview, confirm), page and filter 申请明细 / 涉及系统, batch edit a row (kept in the system only), export checked
// rows, re-import and download the source.
// Usage: node tools/verify_gateway.mjs <BPS文件网关文件清单-汇总.xlsx>
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { chromium } from 'playwright';
const origin = process.env.AUTOPACK_ORIGIN || 'http://127.0.0.1:18081';
const [workbook] = process.argv.slice(2);assert.ok(workbook, 'arguments');
const out = path.resolve('target/gateway-browser');await fs.mkdir(out, { recursive: true });await fs.mkdir('target/design-review', { recursive: true });
const browser = await chromium.launch({ channel: 'msedge', headless: true });
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 }, acceptDownloads: true }), errors = [], dialogs = [];
  page.on('pageerror', e => errors.push(e.message));page.on('dialog', dialog => { dialogs.push(dialog.message());dialog.accept(); });
  const notice = text => page.waitForFunction(t => document.getElementById('workstation-notice').textContent.includes(t), text, { timeout: 60000 });
  const json = async url => (await page.request.get(origin + url)).json();
  const sheetOf = async (module, key) => (await json('/api/workstation/gateway/' + module)).sheets.find(item => item.key === key);
  async function download(trigger) { const [file] = await Promise.all([page.waitForEvent('download'), trigger.click()]);const target = path.join(out, file.suggestedFilename());await file.saveAs(target);return target; }
  const count = async () => Number(/共 (\d+) 条/.exec(await page.locator('#gateway-count').textContent())[1]);
  async function openModule(module) { await page.locator('#interface-module').selectOption(module);await page.waitForFunction(() => !document.getElementById('interface-gateway').hidden); }

  // 0. The standalone page is gone; file gateway modules live on the interface summary page.
  await page.goto(origin + '/#/interfaces', { waitUntil: 'networkidle' });
  assert.equal(await page.locator('a[href="#/gateway"]').count(), 0);
  await page.locator('#interface-module').selectOption('DFILE');assert.equal(await page.locator('#interface-gateway').isVisible(), false);

  // 1. FILEGD: empty list, then the first sync from the file set on the document paths page. The import controls of
  // the old layout (refresh, download, file import, history, summary cards) are gone from every module.
  for (const id of ['refresh-interfaces', 'download-interface-baseline', 'interface-baseline', 'import-interface-baseline', 'interface-import-history', 'gateway-file', 'gateway-import-history', 'gateway-summary', 'gateway-source']) assert.equal(await page.locator('#' + id).count(), 0, id + ' is removed');
  await page.request.put(origin + '/api/settings/documents/interfaces-FILEGD', { data: { type: 'file', file: path.resolve(workbook) } });
  await openModule('FILEGD');assert.equal(await page.locator('#gateway-empty').isVisible(), true);
  await page.locator('#gateway-sync-empty').click();await notice('同步预览已生成');
  assert.match(await page.locator('#gateway-import-counts').textContent(), /批转联订阅清单 312 条（已删除 0）；申请明细 152 条（已删除 41）；涉及系统 41 条（已删除 5）/);
  await page.screenshot({ path: 'target/design-review/gateway-import-preview.png', fullPage: false });
  await page.locator('#gateway-confirm').click();await notice('FILEGD 文件网关接口清单已导入');

  // 1b. 批转联订阅清单 is the first tab: no counts in the titles, its own filters, an export without record id or row number.
  assert.equal(await page.locator('#gateway-views').textContent(), '批转联订阅清单申请明细涉及系统');
  assert.equal(await page.locator('#gateway-view-subscription').getAttribute('aria-selected'), 'true');
  const rows = page.locator('#gateway-records tr');
  assert.equal(await count(), 312);
  assert.deepEqual(await page.locator('#gateway-filter-fields label').allTextContents().then(list => list.map(text => text.slice(0, text.indexOf('全部')))), ['订阅系统', '发布系统', '订阅批次', '发布批次', '是否当天回盘']);
  const publisher = (await page.locator('#gateway-filter-1 option').allTextContents())[1];
  await page.locator('#gateway-filter-1').selectOption({ index: 1 });const filteredCount = await count();assert.ok(filteredCount > 0 && filteredCount < 312, 'the 发布系统 filter narrows the list');
  await page.screenshot({ path: 'target/design-review/gateway-subscription.png', fullPage: false });
  const subscriptionExport = await download(page.getByRole('button', { name: '导出记录筛选结果' }));
  const exported = await (await page.request.post(origin + '/api/workstation/sheet?key=' + encodeURIComponent('批转联接口id'), { multipart: { file: { name: 's.xlsx', mimeType: 'application/octet-stream', buffer: await fs.readFile(subscriptionExport) } } })).json();
  assert.equal(exported.rows.length, filteredCount);assert.ok(!exported.headers.includes('记录ID') && !exported.headers.includes('行号'), 'no record id or row number in the export');
  assert.equal(exported.headers[0], '批转联接口id');assert.equal(exported.headers.at(-1), '已删除');
  const idCell = exported.rows[0].values[0];assert.ok(idCell, 'the first column is the interface id');
  assert.ok(!(await page.locator('#gateway-head').textContent()).includes('行号'));
  await page.locator('#reset-gateway-filters').click();assert.equal(await count(), 312);

  // 2. 申请明细: 20 rows a page, struck rows marked, filters.
  await page.locator('#gateway-view-apply').click();
  assert.equal(await rows.count(), 20);assert.equal(await count(), 111);
  assert.equal(await page.locator('#gateway-records tr.ws-gateway-deleted').count(), 0, 'struck rows are hidden by default');assert.equal(await count(), 111);
  assert.ok(!(await page.locator('#gateway-head').textContent()).includes('标记'), 'no marks column');assert.ok(!(await page.locator('#gateway-head').textContent()).includes('行号'), 'no row number column');
  assert.ok((await page.locator('#gateway-filter-0 option').allTextContents()).includes('T-BPS'), 'system filter lists 批转联接口订阅系统 values');
  await page.screenshot({ path: 'target/design-review/gateway-list.png', fullPage: false });
  await page.locator('#gateway-deleted-filter').check();assert.equal(await count(), 152);assert.ok(await page.locator('#gateway-records tr.ws-gateway-deleted').count() > 0, 'struck rows show when asked');
  await page.locator('#gateway-deleted-filter').uncheck();assert.equal(await count(), 111);
  await page.locator('#gateway-keyword').fill('SWFA');const swfa = await rows.count();assert.ok(swfa >= 1, 'keyword finds SWFA');
  await page.locator('#reset-gateway-filters').click();assert.equal(await count(), 111);
  await page.locator('#gateway-page-size').selectOption('50');assert.equal(await rows.count(), 50);
  await page.locator('#gateway-next').click();assert.match(await page.locator('#gateway-count').textContent(), /第 2 \/ 3 页/);

  // 3. 涉及系统, and the formula columns.
  await page.locator('#gateway-view-systems').click();assert.equal(await count(), 36);await page.locator('#gateway-deleted-filter').check();assert.equal(await count(), 41);await page.locator('#gateway-deleted-filter').uncheck();
  assert.ok((await sheetOf('FILEGD', 'systems')).columns.some(column => column.name === '用户名' && column.formula), '用户名 is a formula column');

  // 4. Batch edit the first active 申请明细 row: 状态 and 已删除.
  await page.locator('#gateway-view-apply').click();
  const id = await rows.first().getAttribute('data-record-id');
  await rows.first().locator('td').first().locator('input[type=checkbox]').check();
  await page.getByRole('button', { name: '批量修改记录' }).click();
  const panel = page.locator('#gateway-bulk form.ws-bulk-panel');
  const columns = (await sheetOf('FILEGD', 'apply')).columns;
  assert.equal(await panel.locator('.ws-bulk-field').count(), columns.filter(column => !column.formula).length + 1, 'formula columns are read-only');
  await panel.getByRole('checkbox', { name: '修改状态' }).check();await panel.getByLabel('状态的新值').fill('失效');
  await panel.getByRole('checkbox', { name: '修改已删除' }).check();await panel.getByLabel('已删除的新值').selectOption('是');
  await page.screenshot({ path: 'target/design-review/gateway-edit.png', fullPage: false });
  await panel.getByRole('button', { name: '应用到 1 条' }).click();await notice('只保存在系统里');
  const edited = (await sheetOf('FILEGD', 'apply')).rows.find(row => row.id === id);
  assert.equal(edited.values['状态'], '失效');assert.equal(edited.deleted, true);assert.ok(edited.editedAt);
  assert.equal(await count(), 110);

  // 5. Export checked rows and the filtered list.
  await page.locator('#gateway-deleted-filter').check();
  await rows.nth(0).locator('td').first().locator('input[type=checkbox]').check();await rows.nth(1).locator('td').first().locator('input[type=checkbox]').check();
  const checked = await download(page.getByRole('button', { name: '导出记录勾选记录' }));
  const parsed = await (await page.request.post(origin + '/api/workstation/sheet?key=' + encodeURIComponent('批转联接口英文名称'), { multipart: { file: { name: 'c.xlsx', mimeType: 'application/octet-stream', buffer: await fs.readFile(checked) } } })).json();
  assert.equal(parsed.rows.length, 2);assert.equal(parsed.rows[0].values[parsed.headers.indexOf('已删除')], '是');assert.ok(!parsed.headers.includes('记录ID') && !parsed.headers.includes('行号'));
  const all = await download(page.getByRole('button', { name: '导出记录筛选结果' }));assert.match(path.basename(all), /^FILEGD_申请明细_\d{4}-\d{2}-\d{2}\.xlsx$/);

  // 6. Re-import: the page edit is reported and overwritten, ids stay.
  await page.getByRole('button', { name: '从文档路径同步文件网关清单' }).click();await notice('同步预览已生成');
  assert.match(await page.locator('#gateway-import-warnings').textContent(), /页面上修改过/);
  await page.locator('#gateway-confirm').click();await notice('FILEGD 文件网关接口清单已导入');
  const restored = (await sheetOf('FILEGD', 'apply')).rows.find(row => row.id === id);
  assert.equal(restored.deleted, false);assert.equal(restored.editedAt, null);
  assert.ok(dialogs.some(message => message.includes('页面修改会被新表覆盖')), 'the re-import warns about page edits');

  // 6b. Add a record with the form, then delete it again (it is marked deleted and hidden).
  assert.equal(await count(), 111);
  await page.getByRole('button', { name: '新增记录', exact: true }).click();
  const form = page.locator('#gateway-bulk form[aria-label="新增记录"]');
  await form.getByLabel('新增的批转联接口英文名称').fill('PAGEADD');await form.getByLabel('新增的申请批次').fill('2612');
  await page.screenshot({ path: 'target/design-review/gateway-add.png', fullPage: false });
  await form.getByRole('button', { name: '新增记录' }).click();await notice('已新增 1 条记录');
  const added = (await sheetOf('FILEGD', 'apply')).rows.find(row => row.values['批转联接口英文名称'] === 'PAGEADD');
  assert.ok(added && !added.deleted && added.editedAt);assert.equal(await count(), 112);
  await page.locator('#gateway-keyword').fill('PAGEADD');assert.equal(await rows.count(), 1);
  await rows.first().locator('td').first().locator('input[type=checkbox]').check();
  await page.getByRole('button', { name: '删除勾选的记录' }).click();await notice('已删除 1 条记录');
  assert.equal((await sheetOf('FILEGD', 'apply')).rows.find(row => row.id === added.id).deleted, true);
  assert.equal(await page.locator('#gateway-records tr[data-record-id]').count(), 0);await page.locator('#reset-gateway-filters').click();assert.equal(await count(), 111);

  // 7. FILEGO is separate and comes from the file configured on the document paths page.
  await page.request.put(origin + '/api/settings/documents/interfaces-FILEGO', { data: { type: 'file', file: path.resolve(workbook) } });
  await openModule('FILEGO');assert.equal(await page.locator('#gateway-empty').isVisible(), true);
  await page.locator('#gateway-sync-empty').click();await notice('同步预览已生成');
  assert.match(await page.locator('#gateway-import-counts').textContent(), /申请明细 97 条（已删除 3）；涉及系统 29 条（已删除 0）/);
  await page.locator('#gateway-confirm').click();await notice('FILEGO 文件网关接口清单已导入');
  assert.equal(await page.locator('#gateway-views').textContent(), '申请明细涉及系统', 'FILEGO has no 批转联订阅清单');
  assert.equal(await count(), 94);await page.locator('#gateway-deleted-filter').check();assert.equal(await count(), 97);
  await page.locator('#gateway-view-systems').click();assert.equal(await count(), 29);
  await page.screenshot({ path: 'target/design-review/gateway-overseas.png', fullPage: false });
  assert.equal((await sheetOf('FILEGD', 'apply')).rows.length, 153, 'FILEGD is untouched by the FILEGO import');
  assert.deepEqual(errors, []);
  console.log(JSON.stringify({ keyword: swfa, edited: id, exports: [subscriptionExport, checked, all].map(file => path.basename(file)) }));
} finally { await browser.close(); }

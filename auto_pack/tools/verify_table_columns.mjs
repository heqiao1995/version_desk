// List table layout in Edge on a service with data: every row is one line high, key columns (编号, 批次, 版本, 标识, ...)
// show their whole content, other columns are capped, and a dragged column width survives a reload.
// Usage: node tools/verify_table_columns.mjs   (service at AUTOPACK_ORIGIN, default http://127.0.0.1:18081)
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import { chromium } from 'playwright';
const origin = process.env.AUTOPACK_ORIGIN || 'http://127.0.0.1:18081';
const KEY = /编号|单号|批次|版本|^生产任务$|标识|接口id|apsysid|英文名称/i;
await fs.mkdir('target/design-review', { recursive: true });
const browser = await chromium.launch({ channel: 'msedge', headless: true });
const report = {};
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } }), errors = [];
  page.on('pageerror', e => errors.push(e.message));
  /** Row heights, cut-off key cells and column widths of the table whose body has the id. */
  const inspect = body => page.evaluate(({ body, key }) => {
    const table = document.getElementById(body).closest('table'), heads = [...table.tHead.rows[0].cells], rows = [...table.tBodies[0].rows].filter(row => row.cells.length === heads.length);
    const titles = heads.map(th => th.textContent.trim()), pattern = new RegExp(key, 'i');
    const cut = [];
    rows.forEach(row => titles.forEach((title, i) => { const td = row.cells[i];if (pattern.test(title) && td.scrollWidth > td.clientWidth + 1) cut.push(`${title}: ${td.textContent.trim()}`); }));
    return { fixed: table.classList.contains('ws-columns'), rows: rows.length, heights: [...new Set(rows.map(row => Math.round(row.getBoundingClientRect().height)))],
      cut, handles: table.querySelectorAll('th .ws-col-resize').length, columns: heads.length, widths: Object.fromEntries(titles.map((title, i) => [title, Math.round(heads[i].getBoundingClientRect().width)])) };
  }, { body, key: KEY.source });
  async function check(name, body) {
    await page.waitForFunction(id => document.getElementById(id)?.closest('table').classList.contains('ws-columns') && document.getElementById(id).rows.length > 0, body, { timeout: 30000 });
    const result = await inspect(body);report[name] = { rows: result.rows, heights: result.heights };
    assert.ok(result.fixed, `${name}: fixed layout`);assert.equal(result.handles, result.columns, `${name}: a drag handle on every column`);
    assert.equal(result.heights.length, 1, `${name}: every row has the same height ${JSON.stringify(result.heights)}`);assert.ok(result.heights[0] <= 52, `${name}: one line per row (${result.heights[0]}px)`);
    assert.deepEqual(result.cut, [], `${name}: key columns show their whole content`);
    await page.screenshot({ path: `target/design-review/columns-${name}.png` });
    return result;
  }
  await page.goto(origin + '/#/versions', { waitUntil: 'networkidle' });await check('versions', 'version-records');
  await page.goto(origin + '/#/tasks', { waitUntil: 'networkidle' });const tasks = await check('tasks', 'task-records');
  assert.ok(await page.evaluate(() => [...document.querySelectorAll('#task-records .ws-task-content')].some(cell => cell.scrollWidth > cell.clientWidth)), 'a long 改造内容 is cut off with an ellipsis');
  assert.ok(Math.abs(Object.values(tasks.widths).reduce((a, b) => a + b, 0) - await page.locator('#task-records').evaluate(body => body.closest('.ws-table-scroll').clientWidth)) <= 4, 'a narrow table fills its box');
  await page.goto(origin + '/#/interfaces', { waitUntil: 'networkidle' });
  await page.locator('#interface-module').selectOption('DFILE');await check('interfaces-DFILE', 'interface-records');
  for (const module of ['FILEGD', 'FILEGO']) {
    await page.locator('#interface-module').selectOption(module);await page.waitForFunction(() => !document.getElementById('interface-gateway').hidden);
    await page.waitForFunction(count => document.querySelectorAll('#gateway-views [role=tab]').length === count, module === 'FILEGD' ? 3 : 2);
    for (const tab of await page.locator('#gateway-views [role=tab]').all()) { await tab.click();await check(`${module}-${(await tab.textContent()).trim()}`, 'gateway-records'); }
  }

  // Drag the 备注 column of the version list 80px wider; the width is back after a reload; a double click restores it.
  await page.goto(origin + '/#/versions', { waitUntil: 'networkidle' });await page.waitForFunction(() => document.getElementById('version-records').closest('table').classList.contains('ws-columns'));
  await page.waitForTimeout(500);
  const th = page.locator('.ws-version-table th', { hasText: '备注' }), before = (await th.boundingBox()).width, grip = (await th.locator('.ws-col-resize').boundingBox());
  await page.mouse.move(grip.x + 3, grip.y + grip.height / 2);await page.mouse.down();await page.mouse.move(grip.x + 43, grip.y + 10, { steps: 4 });await page.mouse.move(grip.x + 83, grip.y + 10, { steps: 4 });await page.mouse.up();
  const dragged = (await th.boundingBox()).width;assert.ok(Math.abs(dragged - before - 80) <= 2, `dragged ${before} → ${dragged}`);
  await page.reload({ waitUntil: 'networkidle' });await page.waitForFunction(() => document.getElementById('version-records').closest('table').classList.contains('ws-columns'));await page.waitForTimeout(500);
  assert.ok(Math.abs((await th.boundingBox()).width - dragged) <= 2, 'the dragged width is kept after a reload');
  await th.locator('.ws-col-resize').dblclick();assert.ok(Math.abs((await th.boundingBox()).width - before) <= 2, 'a double click restores the automatic width');
  report.drag = { before: Math.round(before), dragged: Math.round(dragged) };
  assert.deepEqual(errors, []);
  console.log(JSON.stringify(report));
} finally { await browser.close(); }

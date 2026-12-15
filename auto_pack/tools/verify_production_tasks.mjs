// Production tasks page: sync a configured server workbook, then filter by text fields and date ranges.
// Usage: node tools/verify_production_tasks.mjs <workbook.xlsx>   (run on a fresh data directory)
import assert from 'node:assert/strict';
import { chromium } from 'playwright';
const origin = process.env.AUTOPACK_ORIGIN || 'http://127.0.0.1:18081';
const workbook = process.argv[2];
assert.ok(workbook, 'pass the workbook path');
const browser = await chromium.launch({ channel: 'msedge', headless: true });
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } }), errors = [];page.on('pageerror', e => errors.push(e.message));
  page.on('dialog', dialog => dialog.accept());
  await page.goto(origin + '/#/settings', { waitUntil: 'networkidle' });
  const source = page.locator('.ws-doc-card[data-document-id="tasks"]');
  await source.locator('[data-type="file"]').click();
  await source.locator('.ws-doc-pane:not([hidden]) input').first().fill(workbook);
  await source.getByRole('button', { name: '保存 产品管理表 配置' }).click();
  await page.waitForFunction(() => document.getElementById('workstation-notice').textContent.includes('获取方式已保存'));
  await page.goto(origin + '/#/tasks', { waitUntil: 'networkidle' });
  assert.equal(await page.locator('#task-ledger-file').count(), 0);
  await page.locator('#task-sync-run').click();
  await page.waitForFunction(() => document.getElementById('workstation-notice').textContent.includes('已按文档同步'));
  await page.locator('#task-page-size').selectOption('100');
  const rows = () => page.locator('#task-records tr').count();
  const total = await rows();assert.ok(total > 0, 'tasks imported');
  const dates = '#task-records tr td:nth-child(4)';
  const firstDate = (await page.locator(dates).allTextContents()).find(text => /^\d{4}-\d{2}-\d{2}$/.test(text));
  assert.ok(firstDate, 'at least one task has a B date');
  await page.locator('#task-b-range .dr-trigger').click();
  for (let i = 0; i < 60; i++) {
    if (await page.locator(`#task-b-range [data-date="${firstDate}"]`).count()) break;
    const shown = await page.locator('#task-b-range .dr-title').textContent(), [y, m] = shown.match(/\d+/g).map(Number), [ty, tm] = firstDate.split('-').map(Number);
    await page.locator(`#task-b-range [aria-label="${ty * 12 + tm < y * 12 + m ? '上个月' : '下个月'}"]`).click();
  }
  await page.locator(`#task-b-range [data-date="${firstDate}"]`).click();await page.locator(`#task-b-range [data-date="${firstDate}"]`).click();
  const sameDay = await rows();assert.ok(sameDay >= 1 && sameDay < total, `date range narrows the list (${sameDay}/${total})`);
  for (const text of await page.locator(dates).allTextContents()) assert.equal(text, firstDate);
  await page.locator('#reset-task-filters').click();assert.equal(await rows(), total);
  await page.locator('#task-batch-filter').click();
  const batches = await page.locator('#task-batch-filter-options .cb-option').allTextContents();assert.ok(batches.length > 1, 'batch list');
  const batch = batches[0];await page.locator('#task-batch-filter-options .cb-option').first().click();
  for (const text of await page.locator('#task-records tr td:nth-child(1)').allTextContents()) assert.equal(text, batch);
  // After a choice the list still offers every batch, so another one can be picked.
  await page.locator('#task-no-filter').click();await page.locator('#task-batch-filter').click();
  assert.equal(await page.locator('#task-batch-filter-options .cb-option').count(), batches.length);
  await page.locator('#task-batch-filter-options .cb-option').nth(1).click();assert.equal(await page.locator('#task-batch-filter').inputValue(), batches[1]);
  await page.locator('#reset-task-filters').click();
  await page.locator('#task-no-filter').fill('M-2026');const numbered = await rows();assert.ok(numbered > 0 && numbered <= total);
  await page.locator('#reset-task-filters').click();
  await page.screenshot({ path: 'target/design-review/tasks.png', fullPage: true });
  // Reload keeps the synchronized list.
  await page.reload({ waitUntil: 'networkidle' });await page.waitForFunction(() => document.querySelectorAll('#task-records tr').length > 0);
  await page.locator('#task-page-size').selectOption('100');
  assert.equal(await rows(), total);
  const bulk = page.locator('#task-bulk');
  const [download] = await Promise.all([
    page.waitForEvent('download'),
    bulk.getByRole('button', { name: '导出生产任务筛选结果' }).click()
  ]);
  assert.match(download.suggestedFilename(), /^生产任务_\d{4}-\d{2}-\d{2}\.xlsx$/);
  await bulk.getByRole('button', { name: '导入更新生产任务' }).click();
  const update = await page.request.post(origin + '/api/workstation/export', {
    data: { fileName: '更新任务.xlsx', sheet: '生产任务', headers: ['任务编号', '任务名称'], rows: [[(await page.locator('#task-records tr').first().locator('td').nth(1).textContent()).trim(), '浏览器验证更新']] }
  });
  assert.ok(update.ok());
  await bulk.getByLabel('选择要导入的生产任务表').setInputFiles({ name: '更新任务.xlsx', mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer: await update.body() });
  await bulk.getByRole('button', { name: '预览导入的生产任务变更' }).click();
  await bulk.getByRole('button', { name: '确认导入更新生产任务' }).click();
  await page.locator('#task-records tr').first().getByText('浏览器验证更新', { exact: true }).waitFor();
  assert.deepEqual(errors, []);
  console.log(JSON.stringify({ synchronized: total, sameDay, batch, numbered }));
} finally { await browser.close(); }

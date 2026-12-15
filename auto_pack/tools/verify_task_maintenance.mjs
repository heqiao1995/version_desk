// Production task maintenance end to end on a fresh data directory:
// the workbook comes from a server file; tasks are added, edited and deleted on the page and written back;
// the pack page links tasks when registering, the version list edits the links, and the merged SP version keeps them all.
// Usage: node tools/verify_task_maintenance.mjs <writable copy of the product management workbook>
import assert from 'node:assert/strict';
import { chromium } from 'playwright';
const origin = process.env.AUTOPACK_ORIGIN || 'http://127.0.0.1:18081';
const [workbook] = process.argv.slice(2);
assert.ok(workbook, 'arguments');
const sql = (name, body) => ({ name, mimeType: 'application/octet-stream', buffer: Buffer.from(body) });
const browser = await chromium.launch({ channel: 'msedge', headless: true });
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 }, acceptDownloads: true }), errors = [];page.on('pageerror', e => errors.push(e.message));
  page.on('dialog', dialog => dialog.accept());
  const notice = text => page.waitForFunction(t => document.getElementById('workstation-notice').textContent.includes(t), text, { timeout: 120000 });
  const card = page.locator('.ws-doc-card[data-document-id="tasks"]');

  // 1. The workbook comes from a server file.
  await page.goto(origin + '/#/settings', { waitUntil: 'networkidle' });
  await card.locator('[data-type="wps"]').click();
  assert.equal(await card.locator('.ws-doc-pane:not([hidden]) input').count(), 6, 'WPS pane: address, APPID, APPKEY, drive, file, signing');
  await card.locator('[data-type="file"]').click();await card.locator('.ws-doc-pane:not([hidden]) input').first().fill(workbook);
  await card.getByRole('button', { name: '保存 产品管理表 配置' }).click();await notice('获取方式已保存');
  await card.getByRole('button', { name: '对比 产品管理表' }).click();await notice('有差异');
  await card.getByRole('button', { name: '按文档更新 产品管理表' }).click();await notice('已按文档更新');

  // 2. Maintain tasks on the page and write them back.
  await page.goto(origin + '/#/tasks', { waitUntil: 'networkidle' });await page.waitForFunction(() => document.querySelectorAll('#task-records tr').length > 3);
  // Paged 20 to a page; the rest of the script works on one page of 100.
  assert.equal(await page.locator('#task-records tr').count(), 20, 'first page has 20 tasks');
  assert.match(await page.locator('#task-count').textContent(), /当前 1-20 条 · 共 \d+ 条 · 第 1 \/ 2 页/);
  await page.screenshot({ path: 'target/design-review/task-pages.png', fullPage: true });
  await page.locator('#task-page-size').selectOption('100');
  const total = await page.locator('#task-records tr').count();assert.ok(total > 20, `tasks loaded: ${total}`);
  await page.locator('#task-add').click();
  await page.locator('#task-edit-batch').fill('2609');await page.locator('#task-edit-no').fill('M-202612-90001');await page.locator('#task-edit-name').fill('浏览器新增任务');
  await page.locator('#task-edit-b').fill('2027-01-15');await page.locator('#task-edit-content').fill('第一行\n第二行');
  await page.locator('#task-edit-save').click();await notice('任务已新增');
  const first = page.locator('#task-records tr').first(), firstNo = (await first.locator('td').nth(1).textContent()).trim();
  await first.getByRole('button', { name: /^编辑任务/ }).click();await page.locator('#task-edit-name').fill('浏览器改名');await page.locator('#task-edit-save').click();await notice('任务已修改');
  const last = page.locator('#task-records tr').nth(total - 1), lastNo = (await last.locator('td').nth(1).textContent()).trim();
  assert.equal(await last.getByRole('button', { name: /^删除任务/ }).count(), 0);
  await last.getByRole('checkbox').check();
  await page.locator('#task-bulk').getByRole('button', { name: '删除勾选的任务' }).click();await notice('已删除 1 条任务');
  assert.match(await page.locator('#task-pending-title').textContent(), /有 3 处修改尚未写回.*新增 1、修改 1、删除 1/);
  assert.match(await page.locator(`#task-records tr:has-text("M-202612-90001")`).textContent(), /新增/);
  await page.screenshot({ path: 'target/design-review/task-maintenance.png', fullPage: true });
  await page.locator('#task-write-back').click();await notice('已写回 3 处修改');
  assert.equal(await page.locator('#task-pending').isHidden(), true);
  assert.equal(await page.locator('#task-records tr').count(), total);
  await page.goto(origin + '/#/settings', { waitUntil: 'networkidle' });
  await card.getByRole('button', { name: '对比 产品管理表' }).click();await notice('一致');

  // 3. Pack page: link tasks when registering.
  async function registerVersion(version, files, pick) {
    await page.goto(origin + '/#/pack', { waitUntil: 'networkidle' });await page.reload({ waitUntil: 'networkidle' });
    await page.locator('#version').fill(version);await page.locator('#version').blur();
    // Batch from the dropdown: fuzzy "269" matches 2609; the option shows its task count.
    await page.locator('#batchNo').click();await page.locator('#batchNo-options .cb-option').first().waitFor();
    await page.locator('#batchNo').pressSequentially('269');
    const batchOption = page.locator('#batchNo-options .cb-option', { hasText: '2609' });assert.match(await batchOption.first().textContent(), /2609\d+ 个任务/);
    if (pick === 'M-202612-90001') await page.screenshot({ path: 'target/design-review/pack-batch-combobox.png', fullPage: false });
    await batchOption.first().click();assert.equal(await page.locator('#batchNo').inputValue(), '2609');
    const search = page.locator('#pack-tasks .tp-search input');await search.click();await page.locator('#pack-tasks .tp-option').first().waitFor();
    const batches = await page.locator('#pack-tasks .tp-option small').allTextContents();
    assert.ok(batches.length > 0 && batches.every(text => text === '2609'), `only batch 2609 listed: ${batches}`);
    assert.match(await page.locator('#pack-tasks .tp-scope').textContent(), /只显示批次 2609/);
    if (pick === 'M-202612-90001') await page.screenshot({ path: 'target/design-review/pack-task-picker.png', fullPage: false });
    await search.fill(pick);await page.locator('#pack-tasks .tp-option').first().click();await search.blur();
    assert.match(await page.locator('#pack-tasks .tp-tags').textContent(), new RegExp(pick));
    await page.locator('#pack-environment').selectOption('T1');
    await page.locator('#code-file').setInputFiles(files);
    await page.waitForFunction(() => document.getElementById('preview-kind').textContent === '真实目录', null, { timeout: 120000 });
    await page.locator('#pack-button').click();await page.waitForFunction(() => document.getElementById('register-result').textContent.includes('已登记'));
  }
  await registerVersion('T-BPS_V02.0D_B71', [sql('a.sql', 'SELECT :first_param;\n')], 'M-202612-90001');
  await registerVersion('T-BPS_V02.0D_B71.1', [sql('c.sql', 'SELECT :third_param;\n')], firstNo);
  if (await page.locator('#pack-tasks .tp-tags .task-tag').count()) throw new Error('the pack picker resets after registering');

  // 4. Version list: names are shown, links are edited with the picker.
  await page.goto(origin + '/#/versions', { waitUntil: 'networkidle' });
  const row = page.locator('#version-records tr', { hasText: 'T-BPS_V02.0D_B71.1' });
  assert.match(await row.textContent(), new RegExp(`${firstNo} 浏览器改名`));
  await row.getByRole('button', { name: '编辑 T-BPS_V02.0D_B71.1 的生产任务' }).click();
  const search = row.locator('.tp-search input');await search.fill('浏览器新增');await row.locator('.tp-option').first().click();await search.blur();
  await page.screenshot({ path: 'target/design-review/version-task-edit.png', fullPage: false });
  await row.getByRole('button', { name: '保存 T-BPS_V02.0D_B71.1 的生产任务' }).click();await notice('已更新关联的生产任务');
  assert.match(await row.textContent(), /M-202612-90001 浏览器新增任务/);

  // 5. Merge page: check the versions first, they bring their linked tasks, and the SP version keeps them all.
  await page.goto(origin + '/#/merge', { waitUntil: 'networkidle' });await page.waitForTimeout(800);
  await page.locator('.ws-batch-item[data-batch-key="2609"]').click();
  assert.match(await page.locator('#merge-tasks').textContent(), /先在上方勾选要合并的功能测试版本/);
  await page.getByRole('button', { name: '勾选 DFILE 未合并的版本' }).click();
  await page.screenshot({ path: 'target/design-review/merge-layout.png', fullPage: true });
  assert.match(await page.locator('#merge-tasks').textContent(), /M-202612-90001浏览器新增任务/);
  assert.equal(await page.locator('#merge-tasks .ws-batch-task').count(), 2, 'tasks of the checked versions');
  assert.match(await page.locator('#merge-rest').textContent(), /本批次另有 \d+ 个任务不在所选版本中/);
  await page.locator('[aria-label="修改 T-BPS_V02.0D_B71 的关联任务"]').click();await page.locator('.ws-chain-picker:not([hidden]) .tp-search input').waitFor();
  await page.screenshot({ path: 'target/design-review/merge-chain-picker.png', fullPage: true });
  await page.keyboard.press('Escape');await page.locator('.ws-chain-picker:not([hidden]) .tp-search input').blur();
  await page.locator('.ws-chain-picker:not([hidden])').getByRole('button', { name: '取消', exact: true }).click();
  assert.equal(await page.locator('.ws-chain-picker:not([hidden])').count(), 0, 'picker closes on cancel');
  await page.locator('#merge-version').fill('T-BPS_V02.0D_SP71');await page.locator('#merge-run').click();
  await page.locator('#merge-result').waitFor({ state: 'visible', timeout: 120000 });
  await page.locator('#merge-register').click();
  await page.waitForFunction(() => [...document.querySelectorAll('#version-records tr')].some(item => item.cells[0].textContent === 'T-BPS_V02.0D_SP71'));
  const sp = (await (await page.request.get(origin + '/api/workstation/versions')).json()).find(item => item.version === 'T-BPS_V02.0D_SP71');
  assert.deepEqual([...sp.taskNos].sort(), ['M-202612-90001', firstNo].sort());
  await page.screenshot({ path: 'target/design-review/merge-batch-tasks.png', fullPage: true });
  assert.deepEqual(errors, []);
  console.log(JSON.stringify({ tasks: total, written: 3, deleted: lastNo, packLinked: true, listEdited: true, spTasks: sp.taskNos }));
} finally { await browser.close(); }

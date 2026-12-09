// Settings › document sources, end to end on a fresh data directory:
// tasks from a git clone (compare → apply), DFILE from a server file (initial import, then "same"),
// tasks from a download link with a token (saved, never shown again, compare is "same").
// Usage: node tools/verify_document_sources.mjs <git clone dir> <path in repo> <DFILE xlsx> <tasks xlsx>
import assert from 'node:assert/strict';
import fs from 'node:fs';
import http from 'node:http';
import { chromium } from 'playwright';
const origin = process.env.AUTOPACK_ORIGIN || 'http://127.0.0.1:18081';
const [clone, repoPath, dfile, tasksFile] = process.argv.slice(2);
assert.ok(clone && repoPath && dfile && tasksFile, 'arguments');
const workbook = fs.readFileSync(tasksFile);
const server = http.createServer((req, res) => {
  if (req.headers['x-doc-token'] !== 'tok-42') { res.writeHead(403);res.end();return; }
  res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Disposition': "attachment; filename*=UTF-8''T-BPS%E4%BA%A7%E5%93%81%E7%AE%A1%E7%90%86.xlsx" });res.end(workbook);
});
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
const link = `http://127.0.0.1:${server.address().port}/export`;
const browser = await chromium.launch({ channel: 'msedge', headless: true });
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } }), errors = [];page.on('pageerror', e => errors.push(e.message));
  page.on('dialog', dialog => dialog.accept());
  const card = id => page.locator(`.ws-doc-card[data-document-id="${id}"]`);
  const notice = text => page.waitForFunction(t => document.getElementById('workstation-notice').textContent.includes(t), text, { timeout: 120000 });
  await page.goto(origin + '/#/settings', { waitUntil: 'networkidle' });
  assert.equal(await page.locator('.ws-doc-card').count(), 5);

  // 1. Product management workbook from git.
  await card('tasks').locator('[data-type="git"]').click();
  const gitInputs = card('tasks').locator('.ws-doc-pane:not([hidden]) input[type=text]');
  await gitInputs.nth(0).fill(clone);await gitInputs.nth(1).fill(repoPath);
  await card('tasks').locator('.ws-doc-check input').last().check();
  await card('tasks').getByRole('button', { name: '保存 产品管理表 配置' }).click();await notice('获取方式已保存');
  await card('tasks').getByRole('button', { name: '对比 产品管理表' }).click();await notice('有差异');
  const firstCompare = await card('tasks').locator('.ws-doc-compare').textContent();
  assert.match(firstCompare, /新增 27、删除 0、修改 0/);assert.match(firstCompare, /提交 /);
  await card('tasks').getByRole('button', { name: '按文档更新 产品管理表' }).click();await notice('已按文档更新');
  await card('tasks').getByRole('button', { name: '对比 产品管理表' }).click();await notice('一致');
  await page.goto(origin + '/#/tasks', { waitUntil: 'networkidle' });await page.waitForFunction(() => document.querySelectorAll('#task-records tr').length === 27);
  assert.match(await page.locator('#task-sync-status').textContent(), /git 仓库，每天 10:00、16:00 自动更新/);
  await page.locator('#task-sync-run').click();await notice('已按文档同步 27');

  // 2. DFILE interface summary from a server file: first comparison builds the initial version.
  await page.goto(origin + '/#/settings', { waitUntil: 'networkidle' });
  await card('interfaces-DFILE').locator('[data-type="file"]').click();
  await card('interfaces-DFILE').locator('.ws-doc-pane:not([hidden]) input').first().fill(dfile);
  await card('interfaces-DFILE').getByRole('button', { name: '保存 接口汇总 · DFILE 配置' }).click();await notice('获取方式已保存');
  await card('interfaces-DFILE').getByRole('button', { name: '对比 接口汇总 · DFILE' }).click();await notice('有差异');
  assert.match(await card('interfaces-DFILE').locator('.ws-doc-compare').textContent(), /尚无 DFILE 初版/);
  await card('interfaces-DFILE').getByRole('button', { name: '确认导入 接口汇总 · DFILE' }).click();await notice('接口汇总已导入');
  await card('interfaces-DFILE').getByRole('button', { name: '对比 接口汇总 · DFILE' }).click();await notice('一致');
  assert.match(await card('interfaces-DFILE').locator('.ws-doc-status').textContent(), /导入于/);

  // 3. Product management workbook from a download link with a token; the token is never shown again.
  await card('tasks').locator('[data-type="url"]').click();
  const urlInputs = card('tasks').locator('.ws-doc-pane:not([hidden]) input');
  await urlInputs.nth(0).fill(link);await urlInputs.nth(1).fill('X-Doc-Token');await urlInputs.nth(2).fill('tok-42');
  await card('tasks').getByRole('button', { name: '保存 产品管理表 配置' }).click();await notice('获取方式已保存');
  const token = card('tasks').locator('input[type=password]');
  assert.equal(await token.inputValue(), '');assert.match(await token.getAttribute('placeholder'), /已设置/);
  const listing = await (await page.request.get(origin + '/api/settings/documents')).text();assert.ok(!listing.includes('tok-42'), 'token must not be returned');
  await card('tasks').getByRole('button', { name: '对比 产品管理表' }).click();await notice('一致');
  await page.screenshot({ path: 'target/design-review/settings-documents.png', fullPage: true });
  assert.deepEqual(errors, []);
  console.log(JSON.stringify({ gitImported: 27, dfileInitial: true, linkSame: true, tokenHidden: true }));
} finally { await browser.close();server.close(); }

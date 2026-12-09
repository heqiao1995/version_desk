import fs from 'fs';
import path from 'path';
import { createWorkstationUi } from '../workstation-ui.js';
import { planImport, normalizeDate, splitTaskNos } from '../bulk.js';

if (!Element.prototype.replaceChildren) Element.prototype.replaceChildren = function (...children) { this.textContent = '';this.append(...children); };
AbortSignal.timeout ||= () => undefined;
let ui;
beforeEach(() => { location.hash = '#/pack';document.body.innerHTML = fs.readFileSync(path.resolve(__dirname, '../index.html'), 'utf8'); });
afterEach(() => { ui?.destroy();jest.restoreAllMocks(); });
const tick = () => new Promise(resolve => setTimeout(resolve, 10));
const open = async hash => { location.hash = hash;window.dispatchEvent(new HashChangeEvent('hashchange'));await tick(); };
const json = data => ({ ok: true, status: 200, json: async () => data, blob: async () => new Blob(['x']) });
const ledger = tasks => ({ fileName: 'T-BPS产品管理.xlsx', sheet: '已排期', importedAt: '2026-12-09T02:00:00Z', source: 'wps', editedAt: null, writable: true, tasks, pending: { added: [], removed: [], changed: [], total: 0 }, sync: { type: 'wps', autoSync: false, writable: true } });
const calls = path => fetch.mock.calls.filter(([url]) => String(url).startsWith(path));
const body = call => JSON.parse(call[1].body);
function setValue(element, value) { element.value = value;element.dispatchEvent(new Event('input', { bubbles: true }));element.dispatchEvent(new Event('change', { bubbles: true })); }
function fieldBox(panel, label) { return [...panel.querySelectorAll('.ws-bulk-field')].find(box => box.querySelector('.ws-bulk-field-title').textContent === label); }

test('import plans match by key, normalize dates and task lists, and report unmatched, repeated and ignored rows', () => {
  expect(normalizeDate('46395')).toBe('2027-01-08');expect(normalizeDate('2027/1/8')).toBe('2027-01-08');expect(normalizeDate('待定')).toBe('待定');
  expect(splitTaskNos('M-1，M-2 M-1;M-3')).toEqual(['M-1', 'M-2', 'M-3']);
  const records = [{ id: 'a', no: 'M-1', spDate: '2026-12-01', name: '旧名' }, { id: 'b', no: 'M-2', spDate: null, name: '名称' }];
  const fields = [{ key: 'spDate', label: 'SP包时间', type: 'date' }, { key: 'name', label: '任务名称' }];
  const table = { headers: ['任务编号', 'SP包时间', '任务名称', '备注'], rows: [
    { row: 2, values: ['M-1', '46395', '', 'x'] }, { row: 3, values: ['M-2', '', '名称', ''] }, { row: 4, values: ['M-9', '2027-01-01', '', ''] }, { row: 5, values: ['M-1', '2027-02-01', '', ''] }] };
  const options = { keyHeader: '任务编号', fields, find: key => records.filter(item => item.no === key), read: (item, field) => item[field.key] };
  const plan = planImport(table, options);
  expect(plan.changes).toHaveLength(1);expect(plan.changes[0].target.id).toBe('a');
  expect(plan.changes[0].diffs.map(diff => [diff.field.key, diff.before, diff.after])).toEqual([['spDate', '2026-12-01', '2027-01-08']]);
  expect(plan.unchanged).toBe(1);expect(plan.unmatched).toEqual([{ row: 4, key: 'M-9' }]);expect(plan.duplicates).toEqual([{ row: 5, key: 'M-1' }]);expect(plan.ignored).toEqual(['备注']);
  // Empty cells clear the field only when asked.
  const clearing = planImport(table, { ...options, clearEmpty: true });
  expect(clearing.changes.find(change => change.target.id === 'a').diffs.map(diff => [diff.field.key, diff.after])).toEqual([['spDate', '2027-01-08'], ['name', '']]);
  expect(() => planImport({ headers: ['编号'], rows: [] }, options)).toThrow('任务编号');
});

test('production tasks: check rows, edit fields of the checked rows at once, and export the filtered list', async () => {
  let data = ledger([{ id: 't1', batchNo: '2611', taskNo: 'M-1', name: '一' }, { id: 't2', batchNo: '2611', taskNo: 'M-2', name: '二' }, { id: 't3', batchNo: '2612', taskNo: 'M-3', name: '三' }]);
  global.fetch = jest.fn(async (url, options = {}) => {
    const text = String(url);
    if (text.endsWith('/tasks/batch')) { data = ledger(data.tasks.map(task => (['t1', 't2'].includes(task.id) ? { ...task, batchNo: '2701', spDate: '2027-01-08' } : task)));return json(data); }
    if (text.endsWith('/export')) return json({});
    return json(text.endsWith('/api/workstation/tasks') ? data : []);
  });ui = createWorkstationUi();await open('#/tasks');
  const boxes = () => [...document.querySelectorAll('#task-records tr td:first-child input[type=checkbox]')];
  expect(boxes()).toHaveLength(3);expect(document.querySelector('#task-bulk .ws-bulk-info').textContent).toBe('筛选结果 3 条');
  boxes()[0].click();boxes()[1].click();
  expect(document.querySelector('#task-bulk .ws-bulk-info').textContent).toBe('已勾选 2 条');expect(document.querySelectorAll('#task-records tr.ws-selected')).toHaveLength(2);
  document.querySelector('[aria-label="批量修改生产任务"]').click();
  const panel = document.querySelector('#task-bulk form.ws-bulk-panel');expect(panel.hidden).toBe(false);
  expect(panel.querySelector('.ws-bulk-apply').textContent).toBe('应用到 2 条');
  for (const [label, value] of [['批次', '2701'], ['SP包时间', '2027-01-08']]) { const box = fieldBox(panel, label);box.querySelector('input[type=checkbox]').click();setValue(box.querySelector('input:not([type=checkbox])'), value); }
  panel.dispatchEvent(new Event('submit', { cancelable: true }));await tick();
  expect(body(calls('/api/workstation/tasks/batch')[0])).toEqual({ updates: [{ id: 't1', fields: { batchNo: '2701', spDate: '2027-01-08' } }, { id: 't2', fields: { batchNo: '2701', spDate: '2027-01-08' } }] });
  expect(document.getElementById('workstation-notice').textContent).toContain('已修改 2 个任务，尚未写回文档');
  expect(boxes().filter(box => box.checked)).toHaveLength(0);
  // Export sends the filtered rows only.
  const batch = document.getElementById('task-batch-filter');batch.value = '2612';batch.dispatchEvent(new Event('input'));
  document.querySelector('[aria-label="导出生产任务筛选结果"]').click();await tick();
  const exported = body(calls('/api/workstation/export')[0]);
  expect(exported.headers).toEqual(['批次', '任务编号', '任务名称', 'B包时间', 'SP包时间', '改造内容']);expect(exported.rows).toEqual([['2612', 'M-3', '三', '', '', '']]);
  expect(document.querySelector('[aria-label="导出生产任务筛选结果"]').textContent).toBe('导出全部 1 条');
  // Checked rows export on their own; the button shows only while rows are checked.
  const checked = document.querySelector('[aria-label="导出生产任务勾选记录"]');expect(checked.hidden).toBe(true);
  batch.value = '';batch.dispatchEvent(new Event('input'));boxes()[0].click();boxes()[2].click();
  expect(checked.hidden).toBe(false);expect(checked.textContent).toBe('导出勾选 2 条');checked.click();await tick();
  expect(body(calls('/api/workstation/export')[1]).rows.map(row => row[1])).toEqual(['M-1', 'M-3']);
});

test('versions: a sheet import previews changes by version number, and editing a published version asks first with advice', async () => {
  const versions = [
    { id: 'v1', version: 'T-BPS_V02.0D_B30', module: 'DFILE', batchNo: '2611', environment: 'T1', taskNos: [], published: true, status: 'published', revision: 7, createdAt: '2026-12-01T00:00:00Z' },
    { id: 'v2', version: 'T-BPS_V02.0D_B31', module: 'DFILE', batchNo: '2611', environment: 'T5', taskNos: ['M-1'], published: false, status: 'unpublished', revision: 7, createdAt: '2026-12-02T00:00:00Z' }];
  global.fetch = jest.fn(async (url, options = {}) => {
    const text = String(url);
    if (text.startsWith('/api/workstation/sheet')) return json({ sheet: '版本发布清单', headerRow: 1, headers: ['版本号', '投产批次', '生产任务', '备注', '版本状态'], rows: [
      { row: 2, values: ['T-BPS_V02.0D_B30', '2612', '', '', '已发布'] }, { row: 3, values: ['T-BPS_V02.0D_B31', '2611', 'M-1, M-2', '补充说明', '未发布'] }, { row: 4, values: ['T-BPS_V02.0D_B99', '2612', '', '', ''] }] });
    if (text.endsWith('/versions/batch')) return json([]);
    if (text.endsWith('/api/workstation/tasks')) return json(ledger([{ id: 't1', taskNo: 'M-1' }, { id: 't2', taskNo: 'M-2' }]));
    return json(text.endsWith('/api/workstation/versions') ? versions : []);
  });ui = createWorkstationUi();await open('#/versions');
  document.querySelector('[aria-label="导入更新版本"]').click();
  const panel = document.querySelector('#version-bulk div.ws-bulk-panel');expect(panel.hidden).toBe(false);
  const file = panel.querySelector('input[type=file]');Object.defineProperty(file, 'files', { value: [new File(['x'], '版本.xlsx')] });file.dispatchEvent(new Event('change'));
  panel.querySelector('[aria-label="预览导入的版本变更"]').click();await tick();
  expect(calls('/api/workstation/sheet')[0][0]).toBe('/api/workstation/sheet?key=%E7%89%88%E6%9C%AC%E5%8F%B7');
  expect(panel.querySelector('.ws-bulk-summary').textContent).toContain('匹配 2 条：2 条有变更（共 3 处）');
  expect(panel.textContent).toContain('第 4 行 T-BPS_V02.0D_B99');expect(panel.textContent).toContain('不能导入修改，已忽略：版本状态');
  const confirm = jest.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValueOnce(true);
  panel.querySelector('[aria-label="确认导入更新版本"]').click();await tick();
  expect(confirm.mock.calls[0][0]).toContain('其中 1 个版本已发布：T-BPS_V02.0D_B30');expect(confirm.mock.calls[0][0]).toContain('建议先撤销发布');expect(confirm.mock.calls[0][0]).toContain('版本包里的文件名');
  expect(calls('/api/workstation/versions/batch')).toHaveLength(0);
  panel.querySelector('[aria-label="确认导入更新版本"]').click();await tick();
  expect(body(calls('/api/workstation/versions/batch')[0])).toEqual({ revision: 7, updates: [{ id: 'v1', batchNo: '2612' }, { id: 'v2', taskNos: ['M-1', 'M-2'], note: '补充说明' }] });
});

test('interfaces: only the detail view edits fields, rows of one source system are told apart, and edits post with the revision', async () => {
  const summary = { module: 'DFILE', revision: 12, active: 2, deleted: 0, baseline: { name: '初版.xlsx', importedAt: '2026-12-01T00:00:00Z' }, imports: [], forward: [], permissions: [], entries: [
    { apsysid: '01OLD', systemCode: 'PE', systemName: 'BOCS-D', systemGroup: 'BOCS-D', fileType: 'OLD', deleted: false, fields: { 文件名称: '原文件', 申请渠道: 'A.WEB渠道', _sheet: 'BOCS-D' }, variants: [{ 文件名称: '原文件', 申请渠道: 'A.WEB渠道', _sheet: 'BOCS-D' }, { 文件名称: '共享文件', 申请渠道: 'A.WEB渠道', _sheet: 'IBAS' }] },
    { apsysid: '01NEW', systemCode: 'PE', systemName: 'BOCS-D', systemGroup: 'BOCS-D', fileType: 'NEW', deleted: false, fields: { 文件名称: '新文件', _sheet: 'BOCS-D' }, variants: [], lastEditedAt: '2026-12-09T03:00:00Z' }] };
  global.fetch = jest.fn(async url => {
    const text = String(url);
    if (text.endsWith('/interfaces/DFILE/edits')) return json({ ...summary, revision: 13 });
    if (text.endsWith('/export')) return json({});
    return json(text.includes('/api/workstation/interfaces/') ? summary : []);
  });ui = createWorkstationUi();await open('#/interfaces');
  const rows = [...document.querySelectorAll('#interface-records tr')];expect(rows).toHaveLength(3);
  expect(rows[2].textContent).toContain('页面修改');
  rows[1].querySelector('input[type=checkbox]').click();
  document.querySelector('[aria-label="批量修改接口"]').click();
  const panel = document.querySelector('#interface-bulk form.ws-bulk-panel');
  expect([...panel.querySelectorAll('.ws-bulk-field-title')].map(title => title.textContent)).toEqual(expect.arrayContaining(['文件名称', '申请渠道']));
  expect([...panel.querySelectorAll('.ws-bulk-field-title')].map(title => title.textContent)).not.toContain('文件类型');
  const box = fieldBox(panel, '文件名称');box.querySelector('input[type=checkbox]').click();setValue(box.querySelector('input:not([type=checkbox])'), '共享文件改名');
  const confirm = jest.spyOn(window, 'confirm').mockReturnValue(true);
  panel.dispatchEvent(new Event('submit', { cancelable: true }));await tick();
  expect(confirm.mock.calls[0][0]).toContain('只保存在系统里');
  expect(body(calls('/api/workstation/interfaces/DFILE/edits')[0])).toEqual({ revision: 12, edits: [{ apsysid: '01OLD', sheet: 'IBAS', fields: { 文件名称: '共享文件改名' } }] });
  // Export includes apsysid for re-import.
  document.querySelector('[aria-label="导出接口筛选结果"]').click();await tick();
  const exported = body(calls('/api/workstation/export')[0]);expect(exported.headers.slice(0, 4)).toEqual(['apsysid', '系统', '系统标识', '文件类型']);expect(exported.rows).toHaveLength(3);
  // Other views export but do not edit.
  document.getElementById('interface-view-forward').click();
  expect(document.querySelector('[aria-label="批量修改接口"]').disabled).toBe(true);expect(document.querySelector('[aria-label="导入更新接口"]').disabled).toBe(true);
});

test('the version list is paged like the task and interface lists, below the table', async () => {
  const versions = Array.from({ length: 25 }, (_, index) => ({ id: `v${index}`, version: `T-BPS_V02.0D_B${index + 10}`, module: 'DFILE', batchNo: index < 22 ? '2611' : '2612', environment: 'T1', taskNos: [], published: false, status: 'unpublished', revision: 3, createdAt: '2026-12-01T00:00:00Z' }));
  global.fetch = jest.fn(async url => json(String(url).endsWith('/api/workstation/versions') ? versions : []));ui = createWorkstationUi();await open('#/versions');
  const rows = () => document.querySelectorAll('#version-records tr');
  expect(rows()).toHaveLength(20);expect(document.getElementById('version-count').textContent).toBe('当前 1-20 条 · 共 25 条 · 第 1 / 2 页');
  const pager = document.querySelector('[aria-label="版本清单分页"]');expect(pager.compareDocumentPosition(document.getElementById('version-records')) & Node.DOCUMENT_POSITION_PRECEDING).toBeTruthy();
  document.getElementById('version-next').click();expect(rows()).toHaveLength(5);
  // The header box selects only the rows on the page.
  document.querySelector('#version-records').closest('table').tHead.rows[0].cells[0].querySelector('input').click();
  expect(document.querySelector('#version-bulk .ws-bulk-info').textContent).toBe('已勾选 5 条');
  const batch = document.getElementById('version-batch-filter');batch.value = '2612';batch.dispatchEvent(new Event('input'));
  expect(rows()).toHaveLength(3);expect(document.getElementById('version-count').textContent).toBe('当前 1-3 条 · 共 3 条 · 第 1 / 1 页');
});

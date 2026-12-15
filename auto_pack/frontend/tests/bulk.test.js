import fs from 'fs';
import path from 'path';
import { createWorkstationUi } from '../workstation-ui.js';
import { attachBulkTools, planImport, normalizeDate, splitTaskNos } from '../bulk.js';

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

test('derived imports combine only changed fields of shared IDs and identify conflicting input rows', () => {
  const table = { headers: ['权限ID', '系统', '权限分组ID', '权限名称'], rows: [
    { row: 2, values: ['0017', 'A', '08', '上传'] },
    { row: 3, values: ['0017', 'B', '007', '上传'] },
    { row: 4, values: ['0017', 'C', '08', '授权上传'] },
    { row: 5, values: ['0017', 'D', '007', '授权上传'] },
    { row: 6, values: ['17', 'A', '008', '其他'] },
  ] };
  const options = { keyHeader: '权限ID', fields: [{ key: 'group', label: '权限分组ID' }, { key: 'name', label: '权限名称' }],
    find: (key, cell) => key === '0017' ? [{ id: cell('系统'), funcid: key, group: '08', name: '上传' }] : [],
    read: (target, field) => target[field.key], recordKey: target => target.funcid };
  const result = planImport(table, options);
  expect(result.matched).toBe(1);
  expect(result.changes[0].diffs.map(({ field, after }) => [field.key, after])).toEqual([['group', '007'], ['name', '授权上传']]);
  expect(result.conflicts).toEqual([]);
  expect(result.unmatched).toEqual([{ row: 6, key: '17' }]);
  table.rows.push({ row: 7, values: ['0017', 'A', '009', '上传'] });
  expect(planImport(table, options).conflicts).toEqual([{ row: 7, previousRow: 3, key: '0017', field: '权限分组ID' }]);
});

test('forward imports skip ambiguous legacy rows and never fan an edit out to several sources', () => {
  const table = { headers: ['apsysid', '备注'], rows: [{ row: 2, values: ['01SHARED', '新备注'] }] };
  const options = { keyHeader: 'apsysid', fields: [{key:'备注', label:'备注'}], read: () => '', recordKey: t => t.id,
    find: () => [{ id: '系统 A 行 3' }, { id: '系统 A 行 4' }] };
  const result = planImport(table, options);
  expect(result.ambiguous).toEqual([{ row: 2, key: '01SHARED' }]);
  expect(result.changes).toHaveLength(0);
  expect(() => planImport({ ...table, headers: ['apsysid', '备注', '备注'] }, options)).toThrow('重复');
});

test('import rejects shared-field conflicts and stale previews and clears results on file replacement', async () => {
  const host = document.createElement('div');document.body.append(host);
  let rows = [{row:2, values:['01','A']}, {row:3, values:['01','B']}], revision = 1;
  global.fetch = jest.fn(async () => json({ headers: ['权限ID', '名称'], rows }));
  const apply = jest.fn(), error = jest.fn();
  const config = { label: '测试', keyHeader: '权限ID', fields: () => [{key:'name', label:'名称'}], filtered: () => [], selected: () => [],
    read: () => '初始', find: key => [{id:key}], importOptions: () => ({recordKey:t=>t.id}), revision: () => revision,
    clearSelection() {}, apply, run: async action => { try { await action(); } catch (err) { error(err.message); } } };
  const panel = attachBulkTools(host, config).panels.import;
  host.querySelector('[aria-label="导入更新测试"]').click();
  const file = panel.querySelector('input[type=file]');
  const replace = name => { Object.defineProperty(file,'files',{configurable:true,value:[new File(['x'],name)]});file.dispatchEvent(new Event('change')); };
  const preview = () => panel.querySelector('[aria-label="预览导入的测试变更"]').click();
  const confirm = () => panel.querySelector('[aria-label="确认导入更新测试"]');
  replace('conflict.xlsx');preview();await tick();
  expect(confirm().disabled).toBe(true);
  expect(panel.textContent).toContain('第 2、3 行');
  rows = rows.slice(1);
  replace('valid.xlsx');
  panel.querySelector('input[type=checkbox]').click();await tick();
  expect(confirm()).toBeNull();
  preview();await tick();
  expect(confirm().disabled).toBe(false);
  revision++;confirm().click();await tick();
  expect(error).toHaveBeenCalledWith(expect.stringContaining('重新预览'));
  expect(apply).not.toHaveBeenCalled();
  preview();await tick();confirm().click();await tick();
  expect(apply).toHaveBeenCalledWith([{target:{id:'01'},values:{name:'B'}}]);
});

test('production tasks: check rows, edit fields of the checked rows at once, and push the filtered list to the cloud document after a dry run', async () => {
  let data = ledger([{ id: 't1', batchNo: '2611', taskNo: 'M-1', name: '一' }, { id: 't2', batchNo: '2611', taskNo: 'M-2', name: '二' }, { id: 't3', batchNo: '2612', taskNo: 'M-3', name: '三' }]);
  global.fetch = jest.fn(async (url, options = {}) => {
    const text = String(url);
    if (text.endsWith('/tasks/batch')) { data = ledger(data.tasks.map(task => (['t1', 't2'].includes(task.id) ? { ...task, batchNo: '2701', spDate: '2027-01-08' } : task)));return json(data); }
    if (text.endsWith('/tasks/push')) {
      const request = JSON.parse(options.body);
      return json({ dryRun: request.dryRun, sheet: '己排期', headerRow: 1, updatedRows: 1, updatedCells: 1, appendedRows: request.ids.length - 1, unchanged: 0,
        updated: [{ key: 'M-1', row: 2, changes: [{ column: '任务名称', before: '旧', after: '一' }] }], appended: [], missing: ['改造内容'], skipped: [], duplicates: [], withoutKey: [] });
    }
    return json(text.endsWith('/api/workstation/tasks') ? data : []);
  });ui = createWorkstationUi();await open('#/tasks');
  const boxes = () => [...document.querySelectorAll('#task-records tr td:first-child input[type=checkbox]')];
  expect(boxes()).toHaveLength(3);expect(document.querySelector('#task-bulk .ws-bulk-info').textContent).toBe('筛选结果 3 条');
  boxes()[0].click();boxes()[1].click();
  expect(document.querySelector('#task-bulk .ws-bulk-info').textContent).toBe('已勾选 2 条');expect(document.querySelectorAll('#task-records tr.ws-selected')).toHaveLength(2);
  document.querySelector('[aria-label="批量修改生产任务"]').click();
  const panel = document.querySelector('#task-bulk form.ws-bulk-panel');expect(panel.hidden).toBe(false);
  expect(panel.querySelector('.ws-bulk-apply').textContent).toBe('应用到 2 条');
  const spInput = fieldBox(panel, 'SP包时间').querySelector('input[type=date]');
  expect(spInput.classList.contains('date-empty')).toBe(true);
  for (const [label, value] of [['批次', '2701'], ['SP包时间', '2027-01-08']]) { const box = fieldBox(panel, label);box.querySelector('input[type=checkbox]').click();setValue(box.querySelector('input:not([type=checkbox])'), value); }
  expect(spInput.classList.contains('date-empty')).toBe(false);
  panel.dispatchEvent(new Event('submit', { cancelable: true }));await tick();
  expect(body(calls('/api/workstation/tasks/batch')[0])).toEqual({ updates: [{ id: 't1', fields: { batchNo: '2701', spDate: '2027-01-08' } }, { id: 't2', fields: { batchNo: '2701', spDate: '2027-01-08' } }] });
  expect(document.getElementById('workstation-notice').textContent).toContain('已修改 2 个任务，尚未写回文档');
  expect(boxes().filter(box => box.checked)).toHaveLength(0);
  // Push sends the filtered rows only: a dry run first, then the write once confirmed.
  const batch = document.getElementById('task-batch-filter');batch.value = '2612';batch.dispatchEvent(new Event('input'));
  expect(document.querySelector('[aria-label="导出生产任务筛选结果"]')).toBeNull();
  const confirm = jest.spyOn(window, 'confirm').mockReturnValueOnce(false);
  document.querySelector('[aria-label="推送生产任务筛选结果到云文档"]').click();await tick();
  expect(calls('/api/workstation/tasks/push').map(body)).toEqual([{ ids: ['t3'], dryRun: true }]);
  expect(confirm.mock.calls[0][0]).toContain('任务名称「旧」→「一」');expect(confirm.mock.calls[0][0]).toContain('文档表头中没有这些列，不会写入：改造内容');
  expect(document.querySelector('[aria-label="推送生产任务筛选结果到云文档"]').textContent).toBe('推送全部 1 条到云文档');
  // Checked rows push on their own; the button shows only while rows are checked.
  const checked = document.querySelector('[aria-label="推送生产任务勾选记录到云文档"]');expect(checked.hidden).toBe(true);
  batch.value = '';batch.dispatchEvent(new Event('input'));boxes()[0].click();boxes()[2].click();
  expect(checked.hidden).toBe(false);expect(checked.textContent).toBe('推送勾选 2 条到云文档');
  confirm.mockReturnValueOnce(true);checked.click();await tick();
  expect(calls('/api/workstation/tasks/push').slice(1).map(body)).toEqual([{ ids: ['t1', 't3'], dryRun: true }, { ids: ['t1', 't3'], dryRun: false }]);
  expect(document.getElementById('workstation-notice').textContent).toBe('已推送到云文档“己排期”：更新 1 行（1 个单元格），追加 1 行。');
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
  // The forwarding view has its own import and bulk operations.
  document.getElementById('interface-view-forward').click();
  expect(document.querySelector('[aria-label="批量修改接口"]').disabled).toBe(false);expect(document.querySelector('[aria-label="导入更新接口"]').disabled).toBe(false);
});

test('adding a text interface can use the exact historical variant without copying its file type or editing it', async () => {
  const variant = { 系统标识: 'HK', 文件名称: '参考文件', 文本正则: '^HK', 营业时间: '09:00', _sheet: 'BOCS-H', _row: '16', _deleted: 'true' };
  const summary = { module: 'OFILE', revision: 3, active: 0, deleted: 1, baseline: {}, imports: [], forward: [], permissions: [], entries: [
    { apsysid: 'HKOLD', systemCode: 'HK', systemName: 'BOCS-H', systemGroup: 'BOCS-H', fileType: 'OLD', deleted: true, fields: variant,
      variants: [{ ...variant, 文件名称: '其他记录', 文本正则: '^OTHER', _row: '10' }, variant] },
  ] };
  global.fetch = jest.fn(async url => json(String(url).includes('/interfaces/OFILE') ? summary : []));
  ui = createWorkstationUi();document.getElementById('interface-module').value = 'OFILE';await open('#/interfaces');
  document.querySelector('#interface-bulk button[aria-label="新增接口"]').click();
  const form = document.querySelector('#interface-bulk form[aria-label="新增接口"]'), field = name => form.querySelector(`[aria-label="新增的${name}"]`);
  const search = form.querySelector('input[role=combobox]');search.focus();setValue(search, '参考文件');
  const results = form.querySelectorAll('[role=option]');expect(results).toHaveLength(1);expect(results[0].textContent).toContain('第 16 行 · 已删除');results[0].click();
  [...form.querySelectorAll('button')].find(button => button.textContent === '带入字段').click();
  expect(field('系统').value).toBe('BOCS-H');expect(field('系统标识').value).toBe('HK');expect(field('文本正则').value).toBe('^HK');
  expect(field('文件类型').value).toBe('');expect(field('营业时间')).toBeNull();expect(calls('/api/workstation/interfaces/OFILE/edits')).toHaveLength(0);
  field('文件类型').value = 'NEW';field('文件名称').value = '新文件';form.dispatchEvent(new Event('submit', { cancelable: true }));await tick();
  expect(body(calls('/api/workstation/interfaces/OFILE/edits')[0])).toEqual({ revision: 3, edits: [{ create: true, fields: { 系统: 'BOCS-H', 系统标识: 'HK', 文件类型: 'NEW', 文件名称: '新文件', 文本正则: '^HK' } }] });
  expect(variant.文件名称).toBe('参考文件');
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

test('versions: checked rows download together and unpublished records delete together from the tools bar', async () => {
  const versions = [
    { id: 'v1', version: 'T-BPS_V02.0D_B30', module: 'DFILE', batchNo: '2611', environment: 'T1', taskNos: [], published: true, publishedAt: '2026-12-03T00:00:00Z', status: 'published', revision: 4, fileName: 'B30.zip', createdAt: '2026-12-01T00:00:00Z' },
    { id: 'v2', version: 'T-BPS_V02.0D_B31', module: 'DFILE', batchNo: '2611', environment: 'T1', taskNos: [], published: false, status: 'unpublished', revision: 4, fileName: 'B31.zip', createdAt: '2026-12-02T00:00:00Z' },
    { id: 'v3', version: 'T-BPS_V02.0D_B32', module: 'DFILE', batchNo: '2611', environment: 'T1', taskNos: [], published: false, status: 'unpublished', revision: 4, fileName: 'B32.zip', createdAt: '2026-12-03T00:00:00Z' }];
  global.fetch = jest.fn(async url => {
    const text = String(url);
    if (text.endsWith('/versions/download')) return { ...json({}), headers: { get: () => "attachment; filename*=UTF-8''%E7%89%88%E6%9C%AC%E5%8C%85.zip" } };
    if (text.endsWith('/versions/delete')) return { ok: true, status: 204, json: async () => ({}) };
    return json(text.endsWith('/api/workstation/versions') ? versions : []);
  });ui = createWorkstationUi();await open('#/versions');
  const rowActions = [...document.querySelectorAll('#version-records .ws-row-actions')].map(box => box.textContent);
  expect(rowActions.every(text => !text.includes('下载') && !text.includes('删除记录'))).toBe(true);
  const download = document.querySelector('[aria-label="下载勾选的版本包"]'), remove = document.querySelector('[aria-label="删除勾选的版本记录"]');
  expect(download.hidden).toBe(true);expect(remove.hidden).toBe(true);
  const boxes = () => [...document.querySelectorAll('#version-records tr td:first-child input[type=checkbox]')];
  boxes()[1].click();boxes()[2].click();
  expect(download.hidden).toBe(false);expect(download.textContent).toBe('下载 2 个');expect(remove.textContent).toBe('删除记录 2 条');
  download.click();await tick();
  expect(body(calls('/api/workstation/versions/download')[0])).toEqual({ ids: ['v2', 'v3'] });
  // A published version blocks the delete before anything is sent.
  boxes()[0].click();remove.click();await tick();
  expect(document.getElementById('workstation-notice').textContent).toContain('有发布历史的版本需要保留追溯');expect(calls('/api/workstation/versions/delete')).toHaveLength(0);
  boxes()[0].click();
  const confirm = jest.spyOn(window, 'confirm').mockReturnValue(true);remove.click();await tick();
  expect(confirm.mock.calls[0][0]).toContain('删除 2 条未发布记录');
  expect(body(calls('/api/workstation/versions/delete')[0])).toEqual({ revision: 4, ids: ['v2', 'v3'] });
});

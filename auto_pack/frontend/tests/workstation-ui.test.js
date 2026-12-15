import fs from 'fs';
import path from 'path';
import { createWorkstationUi } from '../workstation-ui.js';
import { fuzzyScore } from '../pickers.js';

if (!Element.prototype.replaceChildren) Element.prototype.replaceChildren = function (...children) { this.textContent = '';this.append(...children); };
AbortSignal.timeout ||= () => undefined;
let ui;
beforeEach(() => { location.hash = '#/pack';document.body.innerHTML = fs.readFileSync(path.resolve(__dirname, '../index.html'), 'utf8'); });
afterEach(() => ui?.destroy());
const tick = () => new Promise(resolve => setTimeout(resolve, 10));
test('registering a completed package sends its prepared token with the chosen tasks and surfaces server errors', async () => {
  const record = { id: 'version-1', published: false, downloadUrl: '/api/workstation/versions/version-1/download' };
  global.fetch = jest.fn(async () => ({ ok: true, json: async () => record }));ui = createWorkstationUi();
  expect(await ui.register({ token: 'prepared-token', size: 500 * 1024 * 1024 })).toEqual(record);
  expect(fetch.mock.calls[0][0]).toBe('/api/workstation/versions');expect(JSON.parse(fetch.mock.calls[0][1].body)).toEqual({ token: 'prepared-token', taskNos: [] });
  fetch.mockImplementation(async () => ({ ok: false, json: async () => ({ error: '准备结果已过期' }) }));
  await expect(ui.register({ token: 'expired' })).rejects.toThrow('准备结果已过期');
});
test('interface paging and field filtering preserve literal cell text and never display deleted rows', async () => {
  const entries = Array.from({ length: 101 }, (_, i) => ({ apsysid: `01ITEM${i}`, systemCode: 'PE', systemName: 'TEST_SYS', fileType: `ITEM${i}`, deleted: false, fields: { 文件名称: i === 0 ? '<img src=x onerror=alert(1)>' : `文件${i}` }, variants: [] }));
  entries.push({ apsysid: '01DELETED', systemCode: 'PE', systemName: 'TEST_SYS', fileType: 'DELETED', deleted: true, fields: {}, variants: [] });
  global.fetch = jest.fn(async () => ({ ok: true, json: async () => ({ module: 'DFILE', active: 101, deleted: 1, entries, forward: [], permissions: [], baseline: null }) }));ui = createWorkstationUi();
  location.hash = '#/interfaces';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  change('interface-page-size', '100');
  const table = document.getElementById('interface-records');expect(table.rows.length).toBe(100);expect(table.querySelector('img')).toBeNull();expect(table.textContent).toContain('<img src=x onerror=alert(1)>');
  document.getElementById('interface-next').click();expect(table.rows.length).toBe(1);expect(table.rows[0].dataset.apsysid).toBe('01ITEM100');
  change('interface-type-filter', 'DELETED');expect(table.rows.length).toBe(0);
  expect(document.getElementById('interface-search')).toBeNull();
  expect(document.getElementById('include-deleted')).toBeNull();expect(table.querySelector('.ws-deleted')).toBeNull();
});

function change(id, value, event = 'change') {
  if (id === 'interface-view') { document.querySelector(`[data-interface-view="${value}"]`).click();return; }
  if (id === 'interface-type-filter') event = 'input';
  const control = document.getElementById(id);control.value = value;control.dispatchEvent(new Event(event));
  // The file name filter is debounced; change (blur/Enter) applies it immediately.
  if (id === 'interface-name-filter' && event === 'input') control.dispatchEvent(new Event('change'));
}
async function showSummary(summary) {
  global.fetch = jest.fn(async url => ({
    ok: true, blob: async () => new Blob(),
    json: async () => ({ module: /\/interfaces\/(OFILE|DFILE)/.exec(url)?.[1] || 'DFILE', active: summary.entries.length, deleted: 0, baseline: null, ...summary })
  }));
  ui = createWorkstationUi();location.hash = '#/interfaces';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  return document.getElementById('interface-records');
}
function entry(apsysid, systemName, systemCode, fileType, name, variants = []) {
  return { apsysid, systemName, systemCode, fileType, deleted: false, fields: { 文件名称: name }, variants };
}
test('OFILE keeps only the detail tab and can reveal deleted source rows without making them editable', async () => {
  const active = { _sheet: 'BANCS', _group: 'BANCS', _row: '2', _deleted: 'false', 文件名称: '有效来源', 营业时间: '0700-1800' };
  const deleted = { _sheet: 'BPS', _group: 'BPS', _row: '3', _deleted: 'true', 文件名称: '删除来源' };
  const table = await showSummary({ entries: [entry('14TYPE', 'BANCS', '14', 'TYPE', '有效来源', [active, deleted])], forward: [], permissions: [], baseline: { name: '初版.xlsx' } });
  const tabs = [...document.querySelectorAll('#interface-views [role="tab"]')];
  const toggle = document.getElementById('interface-deleted-filter');
  expect(table.rows).toHaveLength(1);
  toggle.click();
  expect(table.rows).toHaveLength(2);
  expect(table.querySelector('.ws-deleted').textContent).toContain('删除来源');
  expect(table.querySelector('.ws-deleted input[type=checkbox]')).toBeNull();
  tabs[2].click();
  expect(document.getElementById('interface-deleted-field').hidden).toBe(true);
  change('interface-module', 'OFILE');await tick();
  expect(tabs.filter(tab => !tab.hidden).map(tab => tab.dataset.interfaceView)).toEqual(['entries']);
  expect(tabs[0].getAttribute('aria-selected')).toBe('true');
  const headings = () => [...document.querySelectorAll('#interface-head th')].map(th => th.textContent);
  expect(headings()).not.toContain('营业时间');
  expect(table.textContent).not.toContain('0700-1800');
  document.querySelector('#interface-bulk [aria-label="导出接口筛选结果"]').click();await tick();
  const [, { body }] = fetch.mock.calls.find(([url]) => url === '/api/workstation/export');
  expect(JSON.parse(body).headers).not.toContain('营业时间');
  document.querySelector('#interface-bulk [aria-label="批量修改接口"]').click();
  expect(document.querySelector('#interface-bulk .ws-bulk-panel:not([hidden])').textContent).not.toContain('营业时间');
  expect(toggle.checked).toBe(false);
  toggle.click();
  expect(table.querySelectorAll('.ws-deleted')).toHaveLength(1);
  document.getElementById('reset-interface-filters').click();
  expect(table.querySelector('.ws-deleted')).toBeNull();
  change('interface-module', 'DFILE');await tick();
  expect(tabs.filter(tab => !tab.hidden)).toHaveLength(3);
  expect(headings()).toContain('营业时间');
  expect(document.querySelector('#interface-bulk .ws-bulk-panel:not([hidden])')).toBeNull();
});
test('single interface editing sends the clicked source row and only the changed fields', async () => {
  const first = { _sheet: 'BANCS', _group: 'BANCS', _row: '2', 文件名称: '第一行', 备注: '原备注' };
  const second = { ...first, _row: '3', 文件名称: '第二行' };
  document.getElementById('interface-module').value = 'OFILE';
  const table = await showSummary({ module: 'OFILE', revision: 19, entries: [entry('14SAME', 'BANCS', '14', 'SAME', '第一行', [first, second])], forward: [], permissions: [], baseline: { name: '初版.xlsx' } });
  expect(document.querySelector('#interface-head th:last-child').textContent).toBe('操作');
  table.querySelector('[data-source-row="3"] .ws-record-actions button').click();
  const form = document.querySelector('#interface-bulk .ws-single-edit');
  expect(form.hidden).toBe(false);
  expect(form.querySelector('[aria-label="文件名称"]').value).toBe('第二行');
  expect(form.querySelector('[aria-label="营业时间"]')).toBeNull();
  form.querySelector('[aria-label="备注"]').value = '';
  form.querySelector('button[type=submit]').click();await tick();
  const call = fetch.mock.calls.find(([url]) => url === '/api/workstation/interfaces/OFILE/edits');
  expect(JSON.parse(call[1].body)).toEqual({ revision: 19, edits: [{ apsysid: '14SAME', sheet: 'BANCS', sourceRow: '3', fields: { 备注: '' } }] });
  expect(form.hidden).toBe(true);
});
test('list tabs share one filter area, support keyboard navigation, and clear incompatible filters', async () => {
  const table = await showSummary({ entries: [entry('01TYPE', 'SYS_A', '01', 'TYPE', '客户资料')], forward: [], permissions: [{ system: 'SYS_A', fileType: 'TYPE', funcgrpid: '01', funcid: '0738', entry: '权限名称' }] });
  const tabs = [...document.querySelectorAll('#interface-views [role="tab"]')], panel = document.getElementById('interface-results');
  expect(document.getElementById('interface-search')).toBeNull();expect(document.getElementById('interface-view')).toBeNull();
  expect(document.querySelector('.ws-interface-controls').contains(document.querySelector('.ws-interface-filters'))).toBe(true);
  change('interface-name-filter', '客户', 'input');tabs[0].click();expect(document.getElementById('interface-name-filter').value).toBe('客户');
  tabs[0].dispatchEvent(new KeyboardEvent('keydown', { key: 'End', bubbles: true, cancelable: true }));
  expect(document.activeElement).toBe(tabs[2]);expect(tabs.map(tab => tab.getAttribute('aria-selected'))).toEqual(['false','false','true']);
  expect(tabs.map(tab => tab.tabIndex)).toEqual([-1,-1,0]);expect(panel.getAttribute('aria-labelledby')).toBe(tabs[2].id);
  expect(document.getElementById('interface-name-filter').value).toBe('');expect(document.getElementById('interface-permission-group-field').hidden).toBe(false);
  expect([...document.querySelectorAll('#interface-head th')].map(cell=>cell.textContent)).toContain('权限名称');expect(table.rows.length).toBe(1);
  tabs[2].dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', bubbles: true, cancelable: true }));expect(document.activeElement).toBe(tabs[0]);
  tabs[0].dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowLeft', bubbles: true, cancelable: true }));expect(document.activeElement).toBe(tabs[2]);
  tabs[2].dispatchEvent(new KeyboardEvent('keydown', { key: 'Home', bubbles: true, cancelable: true }));expect(document.activeElement).toBe(tabs[0]);
  tabs[1].click();expect(table.rows.length).toBe(0);expect(document.getElementById('interface-count').textContent).toContain('匹配 0 项');
});
test('editing a forwarding row saves its original source coordinates and refreshes membership', async () => {
  const source = { _sheet: '中文来源表', _group: 'SYS_A', _row: '9', 文件名称: '自动处理', 申请渠道: 'C.兼容转发' };
  const other = { ...source, _row: '3', 文件名称: '另一来源', 申请渠道: 'A.人工' };
  const detail = entry('05TYPE', 'SYS_A', '05', 'TYPE', '自动处理', [other, source]);
  const forward = { ...detail, fields: source };
  const summary = { module: 'DFILE', revision: 11, baseline: { name: '初版.xlsx' }, entries: [detail], forward: [forward], permissions: [] };
  const table = await showSummary(summary);
  change('interface-view', 'forward');
  expect(document.querySelector('#interface-head th:last-child').textContent).toBe('操作');
  table.querySelector('.ws-record-actions button').click();
  const form = document.querySelector('#interface-bulk .ws-single-edit');
  expect(form.querySelector('[aria-label="文件名称"]').value).toBe('自动处理');
  form.querySelector('[aria-label="申请渠道"]').value = 'A.人工';
  const changed = { ...source, 申请渠道: 'A.人工' };
  fetch.mockResolvedValueOnce({ ok: true, json: async () => ({ ...summary, revision: 12, forward: [], entries: [{ ...detail, variants: [other, changed] }] }) });
  form.querySelector('button[type=submit]').click();await tick();
  const call = fetch.mock.calls.find(([url]) => url.endsWith('/DFILE/edits'));
  expect(JSON.parse(call[1].body)).toEqual({ revision: 11, edits: [{ apsysid: '05TYPE', sheet: '中文来源表', sourceRow: '9', fields: { 申请渠道: 'A.人工' } }] });
  expect(table.rows.length).toBe(0);
  change('interface-view', 'entries');
  expect(table.querySelector('[data-source-row="9"]').textContent).toContain('A.人工');
  expect(table.querySelector('[data-source-row="3"]').textContent).toContain('另一来源');
});
test('permission editor identifies the clicked shared permission, preserves codes and keeps input on failure', async () => {
  const first = { apsysid: '01A', system: 'SYS_A', fileType: 'A', funcid: '0105', funcgrpid: '016', entry: '上传' };
  const second = { ...first, apsysid: '02B', system: 'SYS_B', fileType: 'B' };
  const summary = { module: 'DFILE', revision: 9, baseline: { name: '初版.xlsx' }, entries: [], forward: [], permissions: [first, second] };
  const table = await showSummary(summary);
  change('interface-view', 'permissions');
  table.rows[1].querySelector('.ws-record-actions button').click();
  const form = document.querySelector('#interface-bulk .ws-single-edit');
  expect(form.textContent).toContain('系统 SYS_B · 文件类型 B · 权限 ID 0105');
  expect(form.textContent).toContain('引用此权限 ID 的所有记录');
  expect([...form.querySelectorAll('input')].map(input => input.getAttribute('aria-label'))).toEqual(['权限分组ID','权限名称']);
  const group = form.querySelector('[aria-label="权限分组ID"]');
  expect(group.value).toBe('016');
  group.value = '001';
  fetch.mockResolvedValueOnce({ ok: false, json: async () => ({ error: '汇总已更新' }) });
  form.querySelector('button[type=submit]').click();await tick();
  expect(form.hidden).toBe(false);expect(group.value).toBe('001');
  expect(document.getElementById('workstation-notice').textContent).toContain('汇总已更新');
  fetch.mockResolvedValueOnce({ ok: true, json: async () => ({ ...summary, revision: 10, permissions: [first, second].map(row => ({ ...row, funcgrpid: '001' })) }) });
  form.querySelector('button[type=submit]').click();await tick();
  const call = fetch.mock.calls.filter(([url]) => url.endsWith('/DFILE/edits')).pop();
  expect(JSON.parse(call[1].body)).toEqual({ revision: 9, edits: [{ apsysid: '02B', funcid: '0105', fields: { 权限分组ID: '001' } }] });
  expect(form.hidden).toBe(true);
  expect([...table.rows].map(row => row.cells[2].textContent)).toEqual(['001','001']);
});
test('detail filters combine exact fields and fuzzy Chinese names, reset paging, and clear together', async () => {
  const entries = Array.from({ length: 101 }, (_, i) => entry(`01T${i}`, 'SYS_A', '01', `T${i}`, `批量客户文件${i}`));
  entries.push(entry('02T0', 'SYS_B', '02', 'T0', '批量客户文件0'));
  const table = await showSummary({ entries, forward: [], permissions: [] });
  change('interface-page-size', '100');
  document.getElementById('interface-next').click();expect(table.rows.length).toBe(2);
  change('interface-system-filter', 'SYS_A');expect(table.rows.length).toBe(100);expect(document.getElementById('interface-count').textContent).toContain('第 1 /');
  change('interface-code-filter', '01');change('interface-type-filter', 'T0');change('interface-name-filter', '  客户文件  ', 'input');
  expect(table.rows.length).toBe(1);expect(table.rows[0].dataset.apsysid).toBe('01T0');
  expect([...document.getElementById('interface-code-filter').options].map(option=>option.value)).toEqual(['','01']);change('interface-system-filter', 'SYS_B');expect(document.getElementById('interface-code-filter').value).toBe('');expect(table.rows.length).toBe(1);expect(table.rows[0].dataset.apsysid).toBe('02T0');
  document.getElementById('reset-interface-filters').click();expect(table.rows.length).toBe(100);
  for (const id of ['interface-system-filter', 'interface-code-filter', 'interface-type-filter', 'interface-name-filter']) expect(document.getElementById(id).value).toBe('');
});

test('pagination defaults to twenty rows and supports page numbers, bounds, and Enter to jump', async () => {
  const entries = Array.from({ length: 123 }, (_, i) => entry(`01T${i}`, 'SYS_A', '01', `T${i}`, `客户文件${i}`));
  const table = await showSummary({ entries, forward: [], permissions: [] }), count = document.getElementById('interface-count'), jump = document.getElementById('interface-page-input');
  expect(table.rows.length).toBe(20);expect(table.rows[0].dataset.apsysid).toBe('01T0');expect(count.textContent).toContain('当前 1-20 行 · 第 1 / 7 页');
  expect(document.getElementById('interface-prev').disabled).toBe(true);
  const paging = document.querySelector('[aria-label="接口清单分页"]');expect(paging.compareDocumentPosition(table) & Node.DOCUMENT_POSITION_PRECEDING).toBeTruthy();
  jump.value = '3';jump.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true }));
  expect(table.rows[0].dataset.apsysid).toBe('01T40');expect(document.querySelector('#interface-page-numbers [aria-current="page"]').textContent).toBe('3');
  document.querySelector('#interface-page-numbers [aria-label="第 7 页"]').click();expect(table.rows.length).toBe(3);expect(table.rows[0].dataset.apsysid).toBe('01T120');expect(document.getElementById('interface-next').disabled).toBe(true);
  jump.value = '999';document.getElementById('interface-page-go').click();expect(jump.value).toBe('7');expect(count.textContent).toContain('当前 121-123 行');
  jump.value = '0';document.getElementById('interface-page-go').click();expect(jump.value).toBe('1');
  for (const value of ['', '2.5']) { jump.value = value;document.getElementById('interface-page-go').click();expect(jump.value).toBe('1');expect(table.rows.length).toBe(20); }
});

test('page sizes and filters reset to the first page and empty lists disable navigation', async () => {
  const entries = Array.from({ length: 123 }, (_, i) => entry(`01T${i}`, i < 5 ? 'SYS_SMALL' : 'SYS_LARGE', '01', `T${i}`, `客户文件${i}`));
  const table = await showSummary({ entries, forward: [], permissions: [] });
  document.getElementById('interface-next').click();change('interface-page-size', '50');expect(table.rows.length).toBe(50);expect(table.rows[0].dataset.apsysid).toBe('01T0');
  document.getElementById('interface-next').click();expect(table.rows[0].dataset.apsysid).toBe('01T50');
  change('interface-system-filter', 'SYS_SMALL');expect(table.rows.length).toBe(5);expect(document.getElementById('interface-page-input').value).toBe('1');expect(document.getElementById('interface-page-input').max).toBe('1');
  document.getElementById('reset-interface-filters').click();change('interface-page-size', '100');expect(table.rows.length).toBe(100);document.getElementById('interface-next').click();expect(table.rows.length).toBe(23);
  change('interface-view', 'forward');expect(table.rows.length).toBe(0);expect(document.getElementById('interface-count').textContent).toBe('匹配 0 项 · 暂无记录');
  for (const id of ['interface-prev','interface-next','interface-page-go','interface-page-input']) expect(document.getElementById(id).disabled).toBe(true);
  expect(document.getElementById('interface-page-numbers').children.length).toBe(0);
  change('interface-view', 'entries');expect(table.rows.length).toBe(100);expect(table.rows[0].dataset.apsysid).toBe('01T0');
});

test('all list types paginate display rows without losing shared-source rows or permissions', async () => {
  const variants = Array.from({ length: 22 }, (_, i) => ({ _sheet: `SYS_${i}`, _row: `${i}`, 文件名称: `来源${i}` }));
  const shared = entry('01SHARED','SYS_0','01','SHARED','来源0',variants);
  const forward = Array.from({ length: 21 }, (_, i) => entry(`01F${i}`, 'SYS_A','01',`F${i}`,'转发文件'));
  const permissions = Array.from({ length: 21 }, (_, i) => ({ system:'SYS_A',fileType:'SHARED',funcgrpid:'01',funcid:String(i),entry:`权限${i}` }));
  const table = await showSummary({ entries:[shared],forward,permissions });
  expect(table.rows.length).toBe(20);expect(document.getElementById('interface-count').textContent).toContain('匹配 1 项 · 显示 22 行');
  document.getElementById('interface-next').click();expect(table.rows.length).toBe(2);expect(table.rows[0].dataset.sourceSheet).toBe('SYS_20');
  for (const view of ['forward','permissions']) { change('interface-view',view);expect(table.rows.length).toBe(20);document.getElementById('interface-next').click();expect(table.rows.length).toBe(1); }
});
test('shared identifiers match system and name on the same source, and forwarding uses its own system', async () => {
  const variants = [{ _sheet: 'SYS_A', 系统标识: '01', 文件类型: 'SHARED', 文件名称: '国内客户资料' }, { _sheet: 'SYS_B', 系统标识: '01', 文件类型: 'SHARED', 文件名称: '海外交易清单' }];
  const shared = { ...entry('01SHARED', 'SYS_A', '01', 'SHARED', '国内客户资料', variants), systemNames: ['SYS_A', 'SYS_B'] };
  const forwarded = { ...shared, systemName: 'SYS_B', systemNames: ['SYS_B'], fields: { 文件名称: '海外交易清单' } };
  const table = await showSummary({ entries: [shared], forward: [forwarded], permissions: [] });
  change('interface-system-filter', 'SYS_B');change('interface-name-filter', '海外交易', 'input');expect(table.rows.length).toBe(1);
  change('interface-name-filter', '国内客户', 'input');expect(table.rows.length).toBe(0);
  change('interface-view', 'forward');expect(document.getElementById('interface-name-filter').value).toBe('');
  expect([...document.getElementById('interface-system-filter').options].map(option => option.value)).toEqual(['', 'SYS_B']);
  change('interface-name-filter', '海外', 'input');expect(table.rows.length).toBe(1);
  change('interface-name-filter', '国内', 'input');expect(table.rows.length).toBe(0);
});
test('permission filters preserve leading zeros, combine fields, and show only the relevant controls', async () => {
  const permissions = [{ system: 'SYS_A', fileType: 'TYPE', funcgrpid: '01', funcid: '0738', entry: '上传' }, { system: 'SYS_A', fileType: 'TYPE', funcgrpid: '010', funcid: '0739', entry: '下载' }, { system: 'SYS_B', fileType: 'OTHER', funcgrpid: '01', funcid: '0740', entry: '查询' }];
  const table = await showSummary({ entries: [entry('01TYPE', 'SYS_A', '01', 'TYPE', '客户文件')], forward: [], permissions });
  change('interface-name-filter', '不存在', 'input');expect(table.rows.length).toBe(0);
  change('interface-view', 'permissions');expect(table.rows.length).toBe(3);
  expect(document.getElementById('interface-code-field').hidden).toBe(true);expect(document.getElementById('interface-name-field').hidden).toBe(true);
  expect(document.getElementById('interface-permission-group-field').hidden).toBe(false);expect(document.getElementById('include-deleted')).toBeNull();
  change('interface-system-filter', 'SYS_A');change('interface-type-filter', 'TYPE');change('interface-permission-group-filter', '01');
  expect(table.rows.length).toBe(1);expect(table.textContent).toContain('0738');expect(table.textContent).not.toContain('0739');
  document.getElementById('reset-interface-filters').click();expect(table.rows.length).toBe(3);
  change('interface-view', 'entries');expect(document.getElementById('interface-code-field').hidden).toBe(false);expect(document.getElementById('interface-name-field').hidden).toBe(false);expect(document.getElementById('interface-permission-group-field').hidden).toBe(true);
});

test('file type input suggests case-insensitive substrings and selecting one keeps similar types separate', async () => {
  const entries = ['T1', 'T10', 'ABC_T1', '<TYPE>'].map(type => entry(`01${type}`, 'SYS_A', '01', type, '客户文件'));
  const table = await showSummary({ entries, forward: entries, permissions: [] });
  const input = document.getElementById('interface-type-filter'), list = document.getElementById('interface-type-suggestions');
  input.focus();expect(input.getAttribute('aria-expanded')).toBe('true');expect(list.querySelectorAll('[role=option]').length).toBe(5);
  change('interface-type-filter', ' t1 ');expect(table.rows.length).toBe(3);
  expect([...list.querySelectorAll('[role=option]')].map(option => option.dataset.value)).toEqual(['ABC_T1', 'T1', 'T10']);
  [...list.querySelectorAll('[role=option]')].find(option => option.dataset.value === 'T1').click();
  expect(input.value).toBe('T1');expect(table.rows.length).toBe(1);expect(table.rows[0].dataset.apsysid).toBe('01T1');expect(list.hidden).toBe(true);
  change('interface-type-filter', '找不到');expect(table.rows.length).toBe(0);expect(list.textContent).toContain('没有匹配');
  change('interface-type-filter', '<');expect(list.querySelector('type')).toBeNull();expect(list.textContent).toContain('<TYPE>');
  input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));expect(list.hidden).toBe(true);
  input.click();expect(list.hidden).toBe(false);expect(input.getAttribute('aria-expanded')).toBe('true');
  document.getElementById('reset-interface-filters').click();expect(input.value).toBe('');expect(table.rows.length).toBe(4);
});
test('file type suggestions support keyboard selection and work in forwarding and permission views', async () => {
  const entries = ['CAEC', 'CAEI'].map(type => entry(`01${type}`, 'SYS_A', '01', type, '客户文件'));
  const permissions = entries.map((row, index) => ({ system: 'SYS_A', fileType: row.fileType, funcgrpid: '01', funcid: `073${index}`, entry: '权限' }));
  const table = await showSummary({ entries, forward: entries, permissions });
  const input = document.getElementById('interface-type-filter'), list = document.getElementById('interface-type-suggestions');
  for (const view of ['forward', 'permissions']) {
    change('interface-view', view);change('interface-type-filter', 'ae');expect(table.rows.length).toBe(2);
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true }));
    expect(input.getAttribute('aria-activedescendant')).toBe('interface-type-option-0');
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true }));
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true }));
    expect(input.value).toBe('CAEI');expect(table.rows.length).toBe(1);expect(list.hidden).toBe(true);
  }
  change('interface-type-filter', 'ae');input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true }));
  expect(input.value).toBe('CAEC');expect(table.rows.length).toBe(1);
});

const syncDocument = () => [...document.getElementById('interface-bulk').querySelectorAll('button')].find(button => button.textContent === '同步文档').click();
test('import previews do not change the table until confirmation and use the reviewed revision', async () => {
  const original = entry('01OLD', 'SYS_A', '01', 'OLD', '原中文名'), updated = entry('01OLD', 'SYS_A', '01', 'OLD', '<更新后的名称>');
  const summary = { module: 'DFILE', active: 1, deleted: 0, baseline: { name: '初版.xlsx' }, entries: [original], forward: [], permissions: [], imports: [] };
  const table = await showSummary(summary), confirm = jest.spyOn(window, 'confirm').mockReturnValue(false);
  const plan = { module: 'DFILE', name: '更新.xlsx', token: 'import-token', revision: 7, initial: false, incoming: 1, retained: 0, added: 0, updated: 1, deleted: 0, unchanged: 0, warnings: [], changes: [{ action: '修改', apsysid: '01OLD', before: original, after: updated }] };
  fetch.mockImplementation(async (url, options) => ({ ok: true, json: async () => url.endsWith('/compare') ? { same: false, plan } : options?.method === 'POST' ? { ...summary, entries: [{ ...updated, lastImportId: 'import-token', lastImportName: '更新.xlsx' }], imports: [{ id: 'import-token', name: '更新.xlsx', importedAt: '2026-12-04T01:00:00Z', added: 0, updated: 1, deleted: 0, unchanged: 0, downloadUrl: '/source.xlsx' }] } : summary }));
  syncDocument();await tick();
  expect(fetch.mock.calls.some(([url, options]) => url === '/api/settings/documents/interfaces-DFILE/compare' && options.method === 'POST')).toBe(true);
  expect(document.getElementById('interface-import-preview').hidden).toBe(false);expect(document.getElementById('interface-import-counts').textContent).toContain('修改 1');expect(table.textContent).toContain('原中文名');
  expect(document.getElementById('interface-import-changes').querySelector('更新后的名称')).toBeNull();
  document.getElementById('confirm-interface-import').click();await tick();expect(fetch.mock.calls.some(([url]) => url.endsWith('/confirm'))).toBe(false);
  confirm.mockReturnValue(true);document.getElementById('confirm-interface-import').click();await tick();
  const call = fetch.mock.calls.find(([url]) => url.endsWith('/confirm'));expect(call[0]).toBe('/api/workstation/interfaces/DFILE/imports/import-token/confirm');expect(JSON.parse(call[1].body)).toEqual({ revision: 7 });
  expect(table.textContent).toContain('<更新后的名称>');expect(table.textContent).toContain('导入：更新.xlsx');expect(document.getElementById('interface-import-preview').hidden).toBe(true);confirm.mockRestore();
});
test('a rejected stale import leaves the displayed inventory and review intact and can be cancelled', async () => {
  const original = entry('01OLD', 'SYS_A', '01', 'OLD', '现有记录');await showSummary({ entries: [original], forward: [], permissions: [] });
  const plan = { module: 'DFILE', name: '更新.xlsx', token: 'stale', revision: 7, initial: false, incoming: 1, retained: 0, added: 0, updated: 0, deleted: 0, unchanged: 1, changes: [], warnings: [] };
  const confirm = jest.spyOn(window, 'confirm').mockReturnValue(true);
  fetch.mockImplementation(async url => ({ ok: !url.endsWith('/confirm'), json: async () => url.endsWith('/compare') ? { same: false, plan } : { error: '台账已更新，请重新同步预览' } }));
  syncDocument();await tick();
  document.getElementById('confirm-interface-import').click();await tick();expect(document.getElementById('workstation-notice').textContent).toContain('台账已更新');expect(document.getElementById('interface-records').textContent).toContain('现有记录');expect(document.getElementById('interface-import-preview').hidden).toBe(false);
  document.getElementById('cancel-interface-import').click();expect(document.getElementById('interface-import-preview').hidden).toBe(true);confirm.mockRestore();
});

test('detail and forwarding tables show separate fields without the removed document fields or nested details', async () => {
  const first = entry('01ONE', 'SYS_A', '01', 'ONE', '文件一');
  first.fields = { ...first.fields, WEB渠道模式: '上传复核下载', WEB渠道所属菜单: '文件管理', 需求: 'FR-01', 联系人: '维护人', 索引编号: 'IDX-01', 备注: '业务备注', 接口公共描述: '不展示的描述', 接口文档名称: '不展示的文档.docx' };
  const second = entry('01TWO', 'SYS_A', '01', 'TWO', '文件二');second.fields.对接系统 = '另一个系统';
  const table = await showSummary({ entries: [first, second], forward: [first], permissions: [] });
  const headings = () => [...document.querySelectorAll('#interface-head th')].map(cell => cell.textContent);
  for (const view of ['entries', 'forward']) {
    change('interface-view', view);
    for (const key of ['WEB渠道模式', 'WEB渠道所属菜单', '需求', '联系人', '索引编号', '备注']) expect(headings()).toContain(key);
    for (const key of ['更多信息', '接口公共描述', '接口文档名称']) expect(headings()).not.toContain(key);
    expect(table.querySelector('details')).toBeNull();expect(table.textContent).not.toContain('不展示的');
    expect(table.rows[0].cells[headings().indexOf('联系人')].textContent).toBe('维护人');expect(table.rows[0].cells.length).toBe(headings().length);
    const before = headings();change('interface-name-filter', '文件一', 'input');expect(headings()).toEqual(before);
  }
  change('interface-view', 'permissions');expect(document.getElementById('interface-head').closest('table').querySelectorAll('colgroup col').length).toBe(6);expect(headings()).toEqual(['系统', '文件类型', '权限分组ID', '权限ID', '权限名称', '操作']);
});
test('separate field columns keep shared identifiers associated with each source system', async () => {
  const variants = [{ _sheet: 'SYS_A', 文件名称: '共同文件', 备注: '甲的备注', 联系人: '甲联系人' }, { _sheet: 'SYS_B', 文件名称: '共同文件', 备注: '乙的备注', 联系人: '' }];
  const shared = { ...entry('01SHARED', 'SYS_A', '01', 'SHARED', '共同文件', variants), systemNames: ['SYS_A', 'SYS_B'] };
  const forward = { ...shared, systemNames: ['SYS_B'], systemName: 'SYS_B', fields: { 文件名称: '共同文件', 备注: '乙的备注', 联系人: '' } };
  const table = await showSummary({ entries: [shared], forward: [forward], permissions: [] });
  const value = (heading, row = 0) => { const index = [...document.querySelectorAll('#interface-head th')].findIndex(cell => cell.textContent === heading);return table.rows[row].cells[index].textContent; };
  expect(table.rows.length).toBe(2);expect(value('系统')).toBe('SYS_A');expect(value('备注')).toBe('甲的备注');expect(value('联系人')).toBe('甲联系人');expect(value('系统', 1)).toBe('SYS_B');expect(value('备注', 1)).toBe('乙的备注');expect(value('联系人', 1)).toBe('');
  change('interface-system-filter', 'SYS_B');expect(table.rows.length).toBe(1);expect(value('备注')).toBe('乙的备注');
  change('interface-view', 'forward');expect(value('备注')).toBe('乙的备注');expect(value('联系人')).toBe('');expect(table.textContent).not.toContain('甲的备注');
});

test('source rows normalize equivalent headings, preserve separate values, and keep deleted variants out of active rows', async () => {
  const variants = [{ _sheet: 'BOCS-D', _row: '57', _deleted: 'false', 系统标识: 'PE', 文件类型: 'QEMP', 文件名称: '牌价文本', 文本格式: 'PE.QEMP.DAT', WEB渠道模式: '模式1', 联系人: '核心联系人' }, { _sheet: 'CCSS', _row: '15', _deleted: 'false', 系统标识: 'PE', 文件类型: 'QEMP', 文件名称: '牌价文本', 文件名格式: 'PE.QEMP.DAT', 渠道模式: '模式2', 联系人: 'CCSS联系人' }, { _sheet: 'OLD_SYS', _row: '2', _deleted: 'true', 系统标识: 'PE', 文件类型: 'QEMP', 文件名称: '历史记录', 文件名格式: 'OLD.DAT' }];
  const source = { ...entry('01QEMP', 'BOCS-D', 'PE', 'QEMP', '牌价文本', variants), systemNames: ['BOCS-D', 'CCSS', 'OLD_SYS'] };
  const table = await showSummary({ entries: [source], forward: [], permissions: [] });
  const headings = [...document.querySelectorAll('#interface-head th')].map(cell => cell.textContent), index = name => headings.indexOf(name);
  expect(headings).not.toContain('文件名格式');expect(headings).not.toContain('渠道模式');expect(table.rows.length).toBe(2);
  expect(table.rows[1].cells[index('系统')].textContent).toBe('CCSS');expect(table.rows[1].cells[index('文本格式')].textContent).toBe('PE.QEMP.DAT');expect(table.rows[1].cells[index('WEB渠道模式')].textContent).toBe('模式2');expect(table.rows[1].cells[index('联系人')].textContent).toBe('CCSS联系人');
  expect(document.getElementById('interface-count').textContent).toContain('匹配 1 项 · 显示 2 行');
  expect(document.getElementById('include-deleted')).toBeNull();expect(table.querySelector('.ws-deleted')).toBeNull();expect([...table.rows].some(row=>row.dataset.sourceRow==='2')).toBe(false);
  expect(source.variants[1].文本格式).toBeUndefined();expect(source.systemNames.length).toBe(3);
});

test('all lists and the system selector use uppercase English groups and exclude deleted records', async () => {
  const variants = [{ _sheet: '国内核心系统', _group: 'BoCs-D(Trickle Feed)', _row: '1', 系统标识: 'PE', 文件类型: 'QEMP', 文件名称: '牌价文本' }, { _sheet: '已删除来源', _group: 'deleted_group', _row: '2', _deleted: 'true', 系统标识: 'PE', 文件类型: 'QEMP', 文件名称: '删除文本' }];
  const active = { ...entry('01QEMP', '国内核心系统', 'PE', 'QEMP', '牌价文本', variants), systemGroup: 'BoCs-D(Trickle Feed)' };
  const removed = { ...entry('01OLD', '旧来源', 'PE', 'OLD', '删除主记录'), deleted: true, systemGroup: 'REMOVED' };
  const forward = { ...active, fields: variants[0], systemName: '国内核心系统' };
  const permissions = [{ system: 'BoCs-D(Trickle Feed)', systemName: '国内核心系统', fileType: 'QEMP', funcid: '0738', funcgrpid: '01', entry: '权限' }, { system: 'REMOVED', fileType: 'OLD', funcid: '0739', funcgrpid: '01', entry: '删除权限', deleted: true }];
  const table = await showSummary({ entries: [active, removed], forward: [forward, removed], permissions });
  for (const view of ['entries', 'forward', 'permissions']) {
    change('interface-view', view);expect(table.rows.length).toBe(1);expect(table.rows[0].cells[0].textContent).toBe('BOCS-D');
    expect([...document.getElementById('interface-system-filter').options].map(option=>option.value)).toEqual(['', 'BOCS-D']);expect(table.textContent).not.toContain('删除');expect(table.querySelector('.ws-deleted')).toBeNull();
  }
  change('interface-view', 'entries');change('interface-system-filter', 'BOCS-D');expect(table.rows.length).toBe(1);expect(table.rows[0].dataset.sourceSheet).toBe('国内核心系统');expect(active.variants.length).toBe(2);expect(active.systemName).toBe('国内核心系统');
});
test('English system options are trimmed and deduplicated without mixing source rows', async () => {
  const variants = [{ _sheet: '集中作业平台', _group: 'cos', _row: '1', 文件名称: '第一来源' }, { _sheet: '集中作业平台 ', _group: ' COS ', _row: '2', 文件名称: '第二来源' }];
  const row = { ...entry('36FCUS', '集中作业平台', '36', 'FCUS', '第一来源', variants), systemGroup: 'COS' };
  const table = await showSummary({ entries: [row], forward: [], permissions: [] });
  expect(table.rows.length).toBe(2);expect([...document.getElementById('interface-system-filter').options].map(option=>option.value)).toEqual(['', 'COS']);change('interface-system-filter', 'COS');expect(table.rows.length).toBe(2);
  const nameColumn = [...document.querySelectorAll('#interface-head th')].findIndex(heading => heading.textContent === '文件名称');
  expect([...table.rows].map(row => row.cells[nameColumn].textContent)).toEqual(['第一来源','第二来源']);
});
test('short columns have compact content-based widths that stay stable during filtering', async () => {
  const row = entry('01TYPE', 'SYS_A', '01', 'TYPE', '客户文件');row.fields = { ...row.fields, 营业时间: '0500-2110', 联系人: '张三', 文本正则: '^long[a-z0-9]{20}regex$', 文本格式: 'FILE.TYPE.DAT' };
  await showSummary({ entries: [row], forward: [], permissions: [{ system: 'SYS_A', fileType: 'TYPE', funcgrpid: '01', funcid: '0738', entry: '权限名称' }] });
  const table = document.getElementById('interface-head').closest('table');
  const widths = () => Object.fromEntries([...document.querySelectorAll('#interface-head th')].map((cell, index) => [cell.textContent, parseInt(table.querySelectorAll('col')[index].style.width, 10)]));
  const before = widths();expect(before.系统标识).toBeLessThanOrEqual(84);expect(before.文件类型).toBeLessThanOrEqual(128);expect(before.联系人).toBeLessThanOrEqual(140);expect(before.状态).toBeLessThanOrEqual(78);expect(before.文本正则).toBeGreaterThan(before.文件类型);
  change('interface-name-filter', '不存在', 'input');expect(widths()).toEqual(before);
  change('interface-view', 'permissions');expect(widths().权限ID).toBeLessThanOrEqual(96);expect(widths().权限分组ID).toBeLessThanOrEqual(110);
});

test('system and code selections constrain type suggestions and clear incompatible downstream values', async () => {
  const entries = [entry('01A1','SYS_A','01','A_ONE','文件一'),entry('02A2','SYS_A','02','A_TWO','文件二'),entry('03B1','SYS_B','03','B_ONLY','文件三'),{...entry('99GHOST','SYS_A','99','GHOST','已删除'),deleted:true}];
  const table = await showSummary({ entries, forward: entries, permissions: [] });
  const values = id => [...document.getElementById(id).options].map(option=>option.value), suggestions = () => { document.getElementById('interface-type-filter').focus();return [...document.querySelectorAll('#interface-type-suggestions [role=option]')].map(option=>option.dataset.value); };
  for(const view of ['entries','forward']) {
    change('interface-view',view);change('interface-system-filter','SYS_A');expect(values('interface-code-filter')).toEqual(['','01','02']);expect(suggestions()).toEqual(['','A_ONE','A_TWO']);
    change('interface-code-filter','01');expect(suggestions()).toEqual(['','A_ONE']);change('interface-type-filter','A_ONE');document.getElementById('interface-type-filter').dispatchEvent(new KeyboardEvent('keydown',{key:'Enter'}));expect(table.rows.length).toBe(1);
    change('interface-code-filter','02');expect(document.getElementById('interface-type-filter').value).toBe('');expect(suggestions()).toEqual(['','A_TWO']);
    change('interface-type-filter','a_');change('interface-system-filter','SYS_B');expect(document.getElementById('interface-code-filter').value).toBe('');expect(document.getElementById('interface-type-filter').value).toBe('');expect(values('interface-code-filter')).toEqual(['','03']);expect(suggestions()).toEqual(['','B_ONLY']);expect(table.rows.length).toBe(1);
    document.getElementById('reset-interface-filters').click();expect(values('interface-code-filter')).toEqual(['','01','02','03']);expect(suggestions()).toEqual(['','A_ONE','A_TWO','B_ONLY']);
  }
});
test('permission type suggestions follow the shortened BOCS-D system and its width is compact', async () => {
  const permissions=[{system:'BOCS-D(Trickle Feed)',fileType:'QEMP',funcgrpid:'91',funcid:'0738',entry:'上传'},{system:'CCSS',fileType:'QEMP',funcgrpid:'95',funcid:'0739',entry:'上传'},{system:'UCIF',fileType:'CAEC',funcgrpid:'16',funcid:'0740',entry:'上传'}];
  const table=await showSummary({entries:[],forward:[],permissions});change('interface-view','permissions');change('interface-system-filter','BOCS-D');
  const input=document.getElementById('interface-type-filter');input.focus();expect([...document.querySelectorAll('#interface-type-suggestions [role=option]')].map(option=>option.dataset.value)).toEqual(['','QEMP']);expect(table.rows.length).toBe(1);expect(table.rows[0].cells[0].textContent).toBe('BOCS-D');
  expect(parseInt(document.getElementById('interface-head').closest('table').querySelector('col').style.width,10)).toBeLessThanOrEqual(110);
  change('interface-type-filter','qem');change('interface-system-filter','UCIF');expect(input.value).toBe('');input.focus();expect([...document.querySelectorAll('#interface-type-suggestions [role=option]')].map(option=>option.dataset.value)).toEqual(['','CAEC']);
});

test('file name filter waits for a pause in typing and reuses the column widths', async () => {
  const entries = ['客户文件', '交易文件', '客户明细'].map((name, i) => entry(`01T${i}`, 'SYS_A', '01', `T${i}`, name));
  const table = await showSummary({ entries, forward: [], permissions: [] }), input = document.getElementById('interface-name-filter');
  const colgroup = document.querySelector('#interface-head').closest('table').querySelector('colgroup');
  input.value = '客户';input.dispatchEvent(new Event('input'));expect(table.rows.length).toBe(3);
  await new Promise(resolve => setTimeout(resolve, 200));expect(table.rows.length).toBe(2);
  expect(document.querySelector('#interface-head').closest('table').querySelector('colgroup')).toBe(colgroup);
  input.value = '交易';input.dispatchEvent(new Event('input'));document.getElementById('reset-interface-filters').click();
  await new Promise(resolve => setTimeout(resolve, 200));expect(input.value).toBe('');expect(table.rows.length).toBe(3);
});
test('a failed interface load keeps paging disabled instead of enabling every control', async () => {
  global.fetch = jest.fn(async () => ({ ok: false, json: async () => ({ error: '台账读取失败' }) }));ui = createWorkstationUi();
  location.hash = '#/interfaces';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  expect(document.getElementById('workstation-notice').textContent).toContain('台账读取失败');
  for (const id of ['interface-prev', 'interface-next', 'interface-page-go', 'interface-page-input']) expect(document.getElementById(id).disabled).toBe(true);
  expect(document.getElementById('interface-system-filter').disabled).toBe(false);
});
test('path segments are encoded and download links outside /api/ get no href', async () => {
  const versions = [{ id: 'v 1/x', version: 'T-BPS_V02.0D_B30.1', module: 'DFILE', batchNo: '2612', environment: 'T1', published: false, revision: 3, downloadUrl: 'javascript:alert(1)' },
    { id: 'v2', version: 'T-BPS_V02.0D_B30.2', module: 'DFILE', batchNo: '2612', environment: 'T1', published: true, revision: 1, downloadUrl: '/api/workstation/versions/v2/download' }];
  global.fetch = jest.fn(async () => ({ ok: true, json: async () => versions }));ui = createWorkstationUi();
  location.hash = '#/versions';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  // Rows have no download links: checked rows download from the tools bar.
  expect(document.querySelectorAll('#version-records a')).toHaveLength(0);
  fetch.mockImplementation(async () => ({ ok: false, json: async () => ({ error: '不存在' }) }));
  document.querySelector('[aria-label="查看版本 v 1/x"]').click();await tick();
  expect(fetch.mock.calls.pop()[0]).toBe('/api/workstation/versions/v%201%2Fx/changes');
});

test('publish review shows blocking locations inline, distinguishes editable metadata, and shows DFILE SQL values', async () => {
  const version = { id: 'DF-A', version: 'T-BPS_V02.0D_B39', module: 'DFILE', sqlFiles: 1, published: false };
  const plan = { version, blocked: true, baselineRequired: false, errors: ['SQL 校验未通过'], warnings: [], changes: [], operations: [],
    issues: [{ file: '新文本.sql', line: 12, message: '权限号重复' }] };
  global.fetch = jest.fn(async url => ({ ok: true, status: 200, json: async () => url.endsWith('/changes') ? plan : url.endsWith('/versions') ? [version] : [] }));
  ui = createWorkstationUi();location.hash = '#/versions';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  const review = document.querySelector('[aria-label="查看版本 DF-A"]'), control = document.getElementById('mark-published');
  review.click();await tick();
  expect(control.disabled).toBe(true);
  expect(document.querySelector('#review-problems #review-sql-issues').textContent).toContain('新文本.sql · 第 12 行');
  expect(document.getElementById('review-problems').hidden).toBe(false);
  plan.issues = [];plan.errors = ['接口已存在'];
  review.click();await tick();expect(control.disabled).toBe(true);
  plan.blocked = false;plan.errors = ['请补充文件名称'];plan.warnings = ['请核对远程服务'];
  plan.changes = [{ apsysid: 'UCNEW', action: '新增', after: { systemName: 'UCIF', fileType: 'NEW', permissionIds: [],
    fields: { 申请渠道: 'B.自动转发' }, sql: { isforauto: '1', ftpsrvcde: '00000_A_B_SEND_UCNEW' } } }];
  review.click();await tick();
  expect(control.disabled).toBe(false);
  expect(document.getElementById('review-problems-title').textContent).toBe('发布前需补充');
  expect(document.getElementById('review-advisories').textContent).toContain('请核对远程服务');
  expect([...document.querySelector('#review-changes tr').cells].slice(-2).map(cell => cell.textContent)).toEqual(['是', '00000_A_B_SEND_UCNEW']);
});

test.each(['SP39.1', 'PTF39'])('%s can record and revoke release status without interface editing or ledger prompts', async suffix => {
  const record = { id: suffix, version: 'T-BPS_V02.0D_' + suffix, module: 'DFILE', batchNo: '2701', sqlFiles: 2, published: false, updatesInterfaces: false };
  const plan = { version: record, revision: 9, blocked: false, errors: [], warnings: [], issues: [], changes: [], operations: [] };
  global.fetch = jest.fn(async url => {
    if (url.endsWith('/publish')) record.published = true;
    if (url.endsWith('/revoke')) record.published = false;
    return { ok: true, json: async () => url.endsWith('/changes') ? plan : url.endsWith('/versions') ? [record] : [] };
  });
  const confirm = jest.spyOn(window, 'confirm').mockReturnValue(true);
  try {
    ui = createWorkstationUi();location.hash = '#/versions';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
    const mark = document.querySelector('#version-records select');
    mark.value = 'published';mark.dispatchEvent(new Event('change'));await tick();
    expect(document.querySelector('#version-records .ws-row-actions').textContent).toBe('查看发布记录');
    expect(document.getElementById('review-description').textContent).toContain('仅记录发布状态');
    expect(document.getElementById('review-interface-changes').hidden).toBe(true);
    expect(document.getElementById('review-interface-sql').hidden).toBe(true);
    const publish = document.getElementById('mark-published');
    expect(publish.textContent).toBe('标记已发布');
    expect(publish.disabled).toBe(false);
    publish.click();await tick();
    const save = fetch.mock.calls.find(([url]) => url.endsWith('/publish'));
    expect(JSON.parse(save[1].body)).toEqual({ revision: 9 });
    expect(publish.hidden).toBe(true);
    expect(document.getElementById('workstation-notice').textContent).toBe('已记录为已发布。');
    const revoke = document.getElementById('revoke-published');
    expect(revoke.hidden).toBe(false);
    revoke.click();await tick();
    expect(fetch.mock.calls.some(([url]) => url.endsWith('/revoke'))).toBe(true);
    expect(confirm.mock.calls.map(call => call[0])).toEqual([
      `确认 ${record.version} 已在外部发布成功？本次仅记录发布状态。`,
      `撤销 ${record.version} 的发布标记？本次仅记录发布状态。`
    ]);
    expect(document.getElementById('workstation-notice').textContent).toBe('发布标记已撤销。');
  } finally { confirm.mockRestore(); }
});

test('an SP published under the earlier ledger policy shows its recorded changes before revocation', async () => {
  const version = { id: 'legacy', version: 'T-BPS_V02.0D_SP12', module: 'DFILE', published: true, updatesInterfaces: true };
  const plan = { version, revision: 8, errors: [], warnings: [], issues: [], changes: [], operations: [] };
  global.fetch = jest.fn(async url => ({ ok: true, json: async () => url.endsWith('/changes') ? plan : url.endsWith('/versions') ? [version] : [] }));
  ui = createWorkstationUi();location.hash = '#/versions';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  const review = document.querySelector('[aria-label="查看版本 legacy"]');
  expect(review.textContent).toBe('查看变更');
  review.click();await tick();
  expect(document.getElementById('review-interface-changes').hidden).toBe(false);
  const confirm = jest.spyOn(window, 'confirm').mockReturnValue(false);
  try {
    document.getElementById('revoke-published').click();await tick();
    expect(confirm.mock.calls[0][0]).toContain('还原接口汇总');
  } finally { confirm.mockRestore(); }
});

test('voiding a selected B supplement invalidates the prepared merge and restoring it makes it available again', async () => {
  const version = 'T-BPS_V02.0D_B47.1';
  const node = { id: 'b47', version, module: 'DFILE', published: false, skipped: false, relation: 'first', taskNos: ['M-47'], conflicts: [] };
  const record = { id: node.id, version, module: 'DFILE', batchNo: '2701', status: 'unpublished', revision: 5, taskNos: node.taskNos };
  const published = { ...node, id: 'b46', version: 'T-BPS_V02.0D_B46', published: true, taskNos: [] };
  const batch = { batchNo: '2701', module: 'DFILE', versions: [published, node], voidedVersions: [], tasks: [{ no: 'M-47', name: '补充任务' }] };
  const merged = { token: 'prepared', fileName: 'SP47.zip', downloadUrl: '/api/release/prepared/prepared/download',
    merge: { from: [version], fileCount: 1, overrides: [] } };
  global.fetch = jest.fn(async url => {
    if (url.endsWith('/void')) { batch.versions = [published];batch.voidedVersions = [node];record.status = 'voided';record.revision++; }
    if (url.endsWith('/restore')) { batch.versions = [published, node];batch.voidedVersions = [];record.status = 'unpublished';record.revision++; }
    return { ok: true, json: async () => url.endsWith('/versions') ? [record] : url.endsWith('/batches') ? [batch] : url.endsWith('/merge') ? merged : [] };
  });
  const confirm = jest.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValue(true);
  const retire = () => document.querySelector(`[aria-label="标记作废 ${version}"]`);
  const pick = () => document.querySelector('#merge-chain input[data-version-id="b47"]');
  try {
    ui = createWorkstationUi();location.hash = '#/merge';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
    const publishedRow = document.querySelector('.ws-chain-node[data-version-id="b46"]');
    expect(publishedRow.textContent).toContain('已发布');expect(publishedRow.textContent).not.toContain('标记作废');
    pick().click();change('merge-version', 'T-BPS_V02.0D_SP47', 'input');
    document.getElementById('merge-run').click();await tick();expect(document.getElementById('merge-result').hidden).toBe(false);
    retire().click();await tick();expect(pick().checked).toBe(true);expect(document.getElementById('merge-result').hidden).toBe(false);
    retire().click();await tick();
    const voidCall = fetch.mock.calls.find(([url]) => url.endsWith('/b47/void'));
    expect(JSON.parse(voidCall[1].body)).toEqual({ revision: 5 });
    expect(document.getElementById('merge-result').hidden).toBe(true);
    expect(fetch.mock.calls.some(([url, options]) => url.endsWith('/prepared/prepared') && options.method === 'DELETE')).toBe(true);
    expect(pick()).toBeNull();expect(document.getElementById('merge-task-count').textContent).toBe('');
    const section = document.querySelector('section[aria-label="DFILE 已作废的功能测试版本"]');
    expect(section.textContent).toContain(version);expect(section.querySelector('input')).toBeNull();
    expect(document.getElementById('merge-run').disabled).toBe(true);
    section.querySelector(`[aria-label="恢复为未发布 ${version}"]`).click();await tick();
    const restoreCall = fetch.mock.calls.find(([url]) => url.endsWith('/b47/restore'));
    expect(JSON.parse(restoreCall[1].body)).toEqual({ revision: 6 });
    expect(pick().checked).toBe(false);
    expect(document.querySelector('section[aria-label="DFILE 已作废的功能测试版本"]')).toBeNull();
  } finally { confirm.mockRestore(); }
});

test('merge page: versions are checked first and bring their tasks, conflicts are reviewed, and only the checked versions merge', async () => {
  const node = (id, version, extra) => ({ id, version, createdAt: '2026-12-01T00:00:00Z', published: false, taskNos: [], skipped: false, conflicts: [], error: null, relation: 'increment', relationSource: 'auto', predecessor: null, ...extra });
  const diff = { name: 'a.sql', kind: 'sql', summary: '删除 1 条语句，新增 1 条语句', removed: ["UPDATE t SET v='a'"], added: ["UPDATE t SET v='b'"], removedCount: 1, addedCount: 1, truncated: false };
  const batches = [
    { module: 'DFILE', batchNo: '2612', plannedDate: '2026-12-20', tasks: [{ no: 'TASK-1', name: '国内上传' }, { no: 'TASK-2', name: '' }], merged: null, pendingCount: 1, versions: [
      node('b1', 'T-BPS_V02.0D_B30', { relation: 'first', relationSource: null, taskNos: ['TASK-1'], skipped: true, skippedBy: 'T-BPS_V02.0D_B30.1' }),
      node('b2', 'T-BPS_V02.0D_B30.1', { relation: 'override', relationSource: 'manual', overrides: 'T-BPS_V02.0D_B30', predecessor: 'T-BPS_V02.0D_B30', taskNos: ['TASK-1'] }),
      node('b3', 'T-BPS_V02.0D_B30.2', { predecessor: 'T-BPS_V02.0D_B30.1', taskNos: ['TASK-2'] }),
      node('b4', 'T-BPS_V02.0D_B30.3', { relation: 'pending', relationSource: null, predecessor: 'T-BPS_V02.0D_B30.2', conflicts: [diff] })] },
    { module: 'DFILE', batchNo: '2701', plannedDate: null, tasks: [], merged: 'T-BPS_V02.0D_SP40', mergedVersions: ['T-BPS_V02.0D_SP40'], pendingCount: 0, versions: [node('o1', 'T-BPS_V02.0D_B40', { relation: 'first', relationSource: null, mergedInto: ['T-BPS_V02.0D_SP40'] })] }];
  const records = batches.flatMap(batch => batch.versions.map(item => ({ id: item.id, version: item.version, module: 'DFILE', batchNo: batch.batchNo, environment: 'T1', createdAt: item.createdAt, published: false, taskNos: item.taskNos, revision: 1, downloadUrl: `/api/workstation/versions/${item.id}/download` })));
  const merged = { token: 'merge-token', fileName: 'T-BPS_V02.0D_SP30.zip', downloadUrl: '/api/release/prepared/merge-token/download', merge: { version: 'T-BPS_V02.0D_SP30', from: ['T-BPS_V02.0D_B30.1', 'T-BPS_V02.0D_B30.2'], fileCount: 3, overrides: [{ file: 'a.sql', from: 'T-BPS_V02.0D_B30.1', by: 'T-BPS_V02.0D_B30.2' }] } };
  global.fetch = jest.fn(async url => ({ ok: true, status: 200, json: async () => { const text = String(url);return text.endsWith('/api/release/merge') ? merged : text.endsWith('/batches') ? batches : text.includes('/relation') ? {} : records; } }));ui = createWorkstationUi();
  location.hash = '#/merge';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  const items = [...document.querySelectorAll('#merge-batches .ws-batch-item')];
  expect(items.map(item => item.dataset.batchKey)).toEqual(['2612', '2701']);
  expect(items[0].textContent).toContain('1 个待复核');expect(items[0].textContent).toContain('2026-12-20');expect(items[1].textContent).toContain('已合并');expect(items[1].textContent).toContain('待定');
  expect(document.getElementById('batch-date').value).toBe('2026-12-20');
  // Nothing is checked at first, so no tasks are brought yet.
  const boxes = () => [...document.querySelectorAll('#merge-chain input[type=checkbox][data-version-id]')];
  expect(boxes().map(box => [box.dataset.versionId, box.checked, box.disabled])).toEqual([['b1', false, true], ['b2', false, false], ['b3', false, false], ['b4', false, true]]);
  expect(document.getElementById('merge-tasks').textContent).toContain('先在上方勾选要合并的功能测试版本');
  boxes()[2].click();
  expect([...document.querySelectorAll('#merge-tasks .ws-batch-task')].map(row => row.textContent)).toEqual(['TASK-2—B30.2']);
  document.querySelector('[aria-label="勾选 DFILE 未合并的版本"]').click();
  expect([...document.querySelectorAll('#merge-tasks .ws-batch-task')].map(row => row.textContent)).toEqual(['TASK-1国内上传B30.1', 'TASK-2—B30.2']);
  expect(document.getElementById('merge-version').placeholder).toBe('T-BPS_V02.0D_SP30');
  const nodes = [...document.querySelectorAll('#merge-chain .ws-chain-node')];
  expect(nodes[0].textContent).toContain('被 B30.1 覆盖，不参与合并');expect(nodes[1].textContent).toContain('覆盖 B30');
  expect(nodes[3].textContent).toContain('待复核');expect(nodes[3].textContent).toContain("UPDATE t SET v='a'");expect(nodes[3].textContent).toContain('标记为覆盖');
  const input = document.getElementById('merge-version');input.value = 'T-BPS_V02.0D_SP30';input.dispatchEvent(new Event('input'));
  // A version waiting for review cannot be checked; the others still merge.
  expect(document.getElementById('merge-run').disabled).toBe(false);expect(document.getElementById('merge-note').textContent).toContain('B30.3 待复核，复核前不能勾选');
  document.querySelector('[aria-label="T-BPS_V02.0D_B30.3 标记为增量"]').click();await tick();
  const relation = fetch.mock.calls.find(([url]) => String(url).includes('/versions/b4/relation'));expect(relation[1].method).toBe('PUT');expect(JSON.parse(relation[1].body)).toEqual({ relation: 'increment' });
  batches[0].versions[3] = node('b4', 'T-BPS_V02.0D_B30.3', { relationSource: 'manual', predecessor: 'T-BPS_V02.0D_B30.2', conflicts: [diff] });batches[0].pendingCount = 0;
  location.hash = '#/versions';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();location.hash = '#/merge';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  // The checked versions stay checked after the review; the reviewed one is not added by itself.
  expect(boxes().map(box => [box.dataset.versionId, box.checked, box.disabled])).toEqual([['b1', false, true], ['b2', true, false], ['b3', true, false], ['b4', false, false]]);
  expect(document.getElementById('merge-note').textContent).toContain('将合并 2 个版本');
  const first = 'B30.1 / A.sql 第 2 行：重复权限号', second = 'B30.2 / B.sql 第 9 行：重复权限号';
  fetch.mockResolvedValueOnce({ ok: false, status: 400, json: async () => ({ error: first + '\n' + second }) });
  document.getElementById('merge-run').click();await tick();
  expect(document.getElementById('merge-result').hidden).toBe(true);
  expect(document.getElementById('merge-problems').hidden).toBe(false);
  expect([...document.querySelectorAll('#merge-errors li')].map(item => item.textContent)).toEqual([first, second]);
  merged.merge.warnings = ['请核对引用的 FTP 服务'];
  document.getElementById('merge-run').click();await tick();
  const call = fetch.mock.calls.find(([url]) => String(url).endsWith('/api/release/merge'));
  expect(JSON.parse(call[1].body)).toEqual({ version: 'T-BPS_V02.0D_SP30', versionIds: ['b2', 'b3'] });
  expect(document.getElementById('merge-result').hidden).toBe(false);expect(document.getElementById('merge-overrides').textContent).toContain('a.sql');
  expect(document.getElementById('merge-download').getAttribute('href')).toBe('/api/release/prepared/merge-token/download');
  expect(document.getElementById('merge-problems').hidden).toBe(true);
  expect(document.getElementById('merge-advisories').hidden).toBe(false);
  expect(document.getElementById('merge-warnings').textContent).toContain('请核对引用的 FTP 服务');
  // A merged version shows the SP release it went into.
  document.querySelector('#merge-batches [data-batch-key="2701"]').click();
  expect(document.querySelector('#merge-chain .ws-chain-node').textContent).toContain('已合并到 SP40');expect(document.querySelector('[aria-label="勾选 DFILE 未合并的版本"]')).toBeNull();
});

test('merge page: one batch shows every module, can be merged in parts, and checking versions of two modules warns and blocks the merge', async () => {
  const node = (id, version, extra) => ({ id, version, createdAt: '2026-12-01T00:00:00Z', published: false, taskNos: [], skipped: false, conflicts: [], error: null, relation: 'increment', relationSource: 'auto', predecessor: null, mergedInto: [], ...extra });
  const tasks = [{ no: 'M-1', name: '上传', batchNo: '2612', inBatch: true, deleted: false }, { no: 'M-2', name: '下载', batchNo: '2612', inBatch: true, deleted: false }, { no: 'M-3', name: '报表', batchNo: '2612', inBatch: true, deleted: false }];
  const batches = [
    { module: 'DFILE', batchNo: '2612', plannedDate: '2026-12-20', tasks, merged: 'T-BPS_V02.0D_SP30', mergedVersions: ['T-BPS_V02.0D_SP30'], pendingCount: 0, versions: [
      node('d1', 'T-BPS_V02.0D_B30', { relation: 'first', relationSource: null, taskNos: ['M-1'], mergedInto: ['T-BPS_V02.0D_SP30'] }), node('d2', 'T-BPS_V02.0D_B31', { predecessor: 'T-BPS_V02.0D_B30', taskNos: ['M-2'] })] },
    { module: 'OFILE', batchNo: '2612', plannedDate: null, tasks, merged: null, mergedVersions: [], pendingCount: 0, versions: [node('o1', 'T-BPS_V02.0H_B12', { relation: 'first', relationSource: null, taskNos: ['M-3'] })] }];
  const records = [{ id: 'sp1', version: 'T-BPS_V02.0D_SP29', module: 'DFILE', batchNo: '2611', createdAt: '2026-11-20T00:00:00Z', status: 'published' }, { id: 'sp2', version: 'T-BPS_V02.0D_SP30', module: 'DFILE', batchNo: '2612', createdAt: '2026-12-05T00:00:00Z', status: 'unpublished' },
    { id: 'sp3', version: 'T-BPS_V02.0D_SP31', module: 'DFILE', batchNo: '2612', createdAt: '2026-12-06T00:00:00Z', status: 'voided', voidedAt: '2026-12-07T00:00:00Z' }];
  global.fetch = jest.fn(async url => ({ ok: true, status: 200, json: async () => { const text = String(url);return text.endsWith('/batches') ? batches : text.includes('/api/workstation/batches/') ? {} : text.endsWith('/api/workstation/versions') ? records : []; } }));ui = createWorkstationUi();
  location.hash = '#/merge';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  const items = [...document.querySelectorAll('#merge-batches .ws-batch-item')];expect(items).toHaveLength(1);
  expect(items[0].textContent).toContain('DFILE');expect(items[0].textContent).toContain('OFILE');expect(items[0].textContent).toContain('部分合并 SP30');expect(items[0].textContent).toContain('3 个版本 · 3 个任务');
  expect([...document.querySelectorAll('#merge-chain .ws-chain-module b')].map(b => b.textContent)).toEqual(['DFILE', 'OFILE']);
  // The last SP release of each module (voided ones skipped) is shown next to the SP number; once versions are checked, only their module.
  const last = () => [...document.querySelectorAll('#merge-last .ws-merge-last-line')].map(line => line.textContent);
  expect(last()[0]).toMatch(/^DFILE 上一次合并的正式版本：T-BPS_V02\.0D_SP30（批次 2612，/);expect(last()[1]).toBe('OFILE 还没有合并过正式版本');
  expect(document.querySelector('.ws-chain-node[data-version-id="d1"]').textContent).toContain('已合并到 SP30');
  // The rest of DFILE: B31 alone, leaving the batch's other tasks for another SP release.
  expect(document.querySelector('[aria-label="勾选 DFILE 未合并的版本"]').textContent).toBe('勾选 1 个未合并的版本');
  document.querySelector('[aria-label="勾选 DFILE 未合并的版本"]').click();
  expect(document.getElementById('merge-rest').textContent).toContain('另有 2 个任务不在所选版本中：M-1、M-3');
  expect(last()).toHaveLength(1);expect(last()[0]).toContain('SP30');
  // Two modules: a warning, and the merge stays disabled.
  document.querySelector('input[data-version-id="o1"]').click();
  const warning = document.getElementById('merge-warning');expect(warning.hidden).toBe(false);
  expect(warning.textContent).toContain('不同产品模块（DFILE：B31；OFILE：B12）');expect(warning.textContent).toContain('按模块分开打包');
  const input = document.getElementById('merge-version');input.value = 'T-BPS_V02.0D_SP31';input.dispatchEvent(new Event('input'));
  expect(document.getElementById('merge-run').disabled).toBe(true);
  document.querySelector('input[data-version-id="o1"]').click();
  expect(warning.hidden).toBe(true);expect(document.getElementById('merge-run').disabled).toBe(false);
  // The planned date belongs to the batch: it is saved for every module.
  document.getElementById('batch-date').value = '2026-12-28';document.getElementById('batch-date-save').click();await tick();
  expect(fetch.mock.calls.filter(([url, options]) => String(url).includes('/api/workstation/batches/') && options?.method === 'PUT').map(([url]) => url)).toEqual(['/api/workstation/batches/DFILE/2612', '/api/workstation/batches/OFILE/2612']);
});

const ledgerTasks = (tasks, extra = {}) => ({ fileName: 'T-BPS产品管理.xlsx', sheet: '己排期', importedAt: '2026-12-09T02:00:00Z', source: 'wps', commit: '金山文档第 3 版', editedAt: null, writable: true, tasks, pending: { added: [], removed: [], changed: [], total: 0 }, sync: { type: 'wps', autoSync: false, writable: true, lastCheck: null }, ...extra });
const taskWarning = { taskNo: 'M-1', previousBatchNo: '2612', newBatchNo: '2701', versionId: 'v-sp', version: 'T-BPS_V02.0D_SP42', versionBatchNo: '2611' };

test.each(['单条编辑', '批量修改', '导入更新', '立即同步'])('%s 后提示任务改批涉及的已发布版本，可定位记录并在批次对齐后清除提醒', async mode => {
  const task = { id: 't1', taskNo: 'M-1', name: '参数改造', batchNo: '2612' };
  const second = { ...taskWarning, versionId: 'v-b', version: 'T-BPS_V02.0D_B42', versionBatchNo: '2612' };
  const versions = [second, taskWarning].map(item => ({
    id: item.versionId, version: item.version, batchNo: item.versionBatchNo, module: 'DFILE',
    published: true, taskNos: ['M-1'], revision: 1,
  }));
  let ledger = ledgerTasks([task]);
  global.fetch = jest.fn(async (url, options = {}) => {
    let result = [];
    if (url.includes('/sheet?')) result = { headers: ['任务编号', '批次'], rows: [{ row: 2, values: ['M-1', '2701'] }] };
    else if (url === '/api/workstation/versions') result = versions;
    else if (url.startsWith('/api/workstation/tasks')) {
      if (options.method === 'PUT' || options.method === 'POST') {
        ledger = ledgerTasks([{ ...task, batchNo: '2701' }], { taskBatchWarnings: [taskWarning, second] });
      }
      result = ledger;
    }
    return { ok: true, status: 200, json: async () => result };
  });
  ui = createWorkstationUi();
  location.hash = '#/tasks';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  const panel = document.getElementById('task-batch-warnings');
  expect(panel.hidden).toBe(true);
  if (mode === '单条编辑') {
    document.querySelector('[aria-label="编辑任务 M-1"]').click();
    document.getElementById('task-edit-batch').value = '2701';
    document.getElementById('task-editor').dispatchEvent(new Event('submit', { cancelable: true }));
  } else if (mode === '批量修改') {
    document.querySelector('[aria-label="选择任务 M-1"]').click();
    document.querySelector('#task-bulk button[aria-label="批量修改生产任务"]').click();
    const form = document.querySelector('#task-bulk form[aria-label="批量修改生产任务"]');
    form.querySelector('[aria-label="修改批次"]').click();
    form.querySelector('[aria-label="批次的新值"]').value = '2701';
    form.dispatchEvent(new Event('submit', { cancelable: true }));
  } else if (mode === '导入更新') {
    document.querySelector('#task-bulk button[aria-label="导入更新生产任务"]').click();
    const file = document.querySelector('[aria-label="选择要导入的生产任务表"]');
    Object.defineProperty(file, 'files', { value: [new File(['example'], '生产任务.xlsx')] });file.dispatchEvent(new Event('change'));
    document.querySelector('[aria-label="预览导入的生产任务变更"]').click();await tick();
    expect(panel.hidden).toBe(true);
    document.querySelector('[aria-label="确认导入更新生产任务"]').click();
  } else {
    document.getElementById('task-sync-run').click();
  }
  await tick();
  expect(document.getElementById('workstation-notice').textContent).toMatch(/已/);
  expect(panel.hidden).toBe(false);
  expect(panel.querySelectorAll('li')).toHaveLength(2);
  expect(panel.textContent).toContain('任务 M-1 的批次由 2612 改为 2701');
  expect(panel.textContent).toContain('T-BPS_V02.0D_SP42 当前批次为 2611');
  expect(panel.textContent).toContain('T-BPS_V02.0D_B42 当前批次为 2612');
  const anchor = panel.querySelector('[aria-label="在版本发布清单中查看 T-BPS_V02.0D_SP42"]');
  document.getElementById('version-batch-filter').value = '历史筛选';
  location.hash = anchor.hash;window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  expect(document.querySelector('#version-records tr[aria-current="location"]').dataset.versionId).toBe('v-sp');
  expect(document.getElementById('version-name-filter').value).toBe(taskWarning.version);
  expect(document.querySelector('#version-records input:checked')).toBeNull();
  expect(fetch.mock.calls.some(([url, opts]) => url.includes('/versions') && ['POST', 'PUT'].includes(opts?.method))).toBe(false);
  ledger = { ...ledger, taskBatchWarnings: [] };
  location.hash = '#/tasks';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  expect(panel.hidden).toBe(true);
  expect(panel.textContent).toBe('');
});
test('versions link production tasks: filter by number, edit in the list and on the merge page', async () => {
  const batches = [{ module: 'DFILE', batchNo: '2612', plannedDate: null, tasks: [{ no: 'M-1', name: '国内上传', batchNo: '2612', inBatch: true, deleted: false }, { no: 'M-OLD', name: null, batchNo: null, inBatch: false, deleted: true }], merged: null, pendingCount: 0, versions: [{ id: 'b1', version: 'T-BPS_V02.0D_B30', createdAt: '2026-12-01T00:00:00Z', published: false, taskNos: ['M-1', 'M-OLD'], skipped: false, conflicts: [], relation: 'first', relationSource: null }] }];
  const records = [{ id: 'b1', version: 'T-BPS_V02.0D_B30', module: 'DFILE', batchNo: '2612', environment: 'T1', createdAt: '2026-12-01T00:00:00Z', published: false, taskNos: ['M-1', 'M-OLD'], revision: 1, downloadUrl: '/api/workstation/versions/b1/download' },
    { id: 'x1', version: 'T-BPS_V02.0D_B31', module: 'DFILE', batchNo: '2613', environment: 'T1', createdAt: '2026-12-02T00:00:00Z', published: false, taskNos: [], revision: 1, downloadUrl: '/api/workstation/versions/x1/download' }];
  const ledger = ledgerTasks([{ id: 't1', batchNo: '2612', taskNo: 'M-1', name: '国内上传' }, { id: 't2', batchNo: '2613', taskNo: 'M-2', name: '网关路由' }, { id: 't3', batchNo: '2612', taskNo: 'M-3', name: '报表' }]);
  global.fetch = jest.fn(async url => ({ ok: true, status: 200, json: async () => { const text = String(url);return text.endsWith('/batches') ? batches : text.endsWith('/api/workstation/tasks') ? ledger : text.endsWith('/tasks') ? records[1] : records; } }));ui = createWorkstationUi();
  location.hash = '#/versions';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  const rows = () => [...document.querySelectorAll('#version-records tr')];
  expect(rows().length).toBe(2);expect(rows()[0].textContent).toContain('M-1 国内上传');expect(rows()[0].textContent).toContain('M-OLD（已删除）');
  const filter = document.getElementById('version-task-filter');filter.value = 'm-1';filter.dispatchEvent(new Event('input'));
  expect(rows().map(row => row.dataset.versionId)).toEqual(['b1']);filter.value = '';filter.dispatchEvent(new Event('input'));
  // Edit the second version's tasks in the list: the picker lists the version's batch first.
  rows()[1].querySelector('[aria-label="编辑 T-BPS_V02.0D_B31 的生产任务"]').click();
  const input = rows()[1].querySelector('.tp-search input');input.dispatchEvent(new Event('focus'));
  expect([...rows()[1].querySelectorAll('.tp-option b')].map(node => node.textContent)).toEqual(['M-2', 'M-1', 'M-3']);
  input.value = '网关';input.dispatchEvent(new Event('input'));
  const options = rows()[1].querySelectorAll('.tp-option');expect(options.length).toBe(1);options[0].click();
  rows()[1].querySelector('[aria-label="保存 T-BPS_V02.0D_B31 的生产任务"]').click();await tick();
  const put = fetch.mock.calls.find(([url, options]) => String(url).endsWith('/versions/x1/tasks') && options.method === 'PUT');expect(JSON.parse(put[1].body)).toEqual({ taskNos: ['M-2'] });
  // The merge page brings the checked version's tasks and edits a version's link with the same picker.
  location.hash = '#/merge';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  document.querySelector('#merge-chain input[data-version-id="b1"]').click();
  const listed = [...document.querySelectorAll('#merge-tasks .ws-batch-task')].map(row => row.textContent);
  expect(listed).toEqual(['M-1国内上传B30', 'M-OLD已从生产任务中删除B30']);expect(document.getElementById('merge-task-count').textContent).toBe('2 个');
  document.querySelector('[aria-label="修改 T-BPS_V02.0D_B30 的关联任务"]').click();
  const picker = document.querySelector('#merge-chain .ws-chain-picker');expect(picker.hidden).toBe(false);
  picker.querySelector('.tp-search input').dispatchEvent(new Event('focus'));
  [...picker.querySelectorAll('.tp-option')].find(option => option.textContent.includes('M-3')).click();
  picker.querySelector('[aria-label="保存 T-BPS_V02.0D_B30 的关联任务"]').click();await tick();
  const merged = fetch.mock.calls.filter(([url, options]) => String(url).endsWith('/versions/b1/tasks') && options.method === 'PUT');expect(JSON.parse(merged[0][1].body)).toEqual({ taskNos: ['M-1', 'M-OLD', 'M-3'] });
});
test('production tasks are added, edited and deleted on the page, then written back or discarded', async () => {
  let ledger = ledgerTasks([{ id: 't1', batchNo: '2612', taskNo: 'M-1', name: '国内上传', featureDate: '2026-12-01', spDate: null, content: '改造' }, { id: 't2', batchNo: '待明确批次', taskNo: '待确认任务', name: '组件收敛', featureDate: '待定', spDate: null, content: '' }]);
  const pendingLedger = ledgerTasks([...ledger.tasks, { id: 't9', batchNo: '2701', taskNo: 'M-9', name: '新任务', featureDate: '2027-01-15' }], { editedAt: '2026-12-09T03:00:00Z', pending: { added: [{ id: 't9', batchNo: '2701', taskNo: 'M-9', name: '新任务' }], changed: [{ id: 't1', taskNo: 'M-1', name: '国内上传', fields: [{ field: 'B包时间', before: '2026-12-01', after: '2026-12-04' }] }], removed: [], total: 2 } });
  global.fetch = jest.fn(async (url, options = {}) => ({ ok: true, status: 200, json: async () => {
    const text = String(url);
    if (text.endsWith('/tasks/write-back')) { ledger = ledgerTasks(ledger.tasks, { sync: { ...ledger.sync, message: '已写回 2 处修改' } });return ledger; }
    if (text.endsWith('/tasks/discard')) { ledger = ledgerTasks(ledger.tasks.slice(0, 2));return ledger; }
    if (text.endsWith('/tasks/delete')) {
      const ids = JSON.parse(options.body).ids;
      const removed = ledger.tasks.filter(task => ids.includes(task.id));
      ledger = ledgerTasks(ledger.tasks.filter(task => !ids.includes(task.id)), { pending: { ...ledger.pending, changed: [], removed, total: 2 } });
      return ledger;
    }
    if (options.method === 'POST' || options.method === 'PUT' || options.method === 'DELETE') { ledger = pendingLedger;return ledger; }
    return text.endsWith('/api/workstation/tasks') ? ledger : [];
  } }));ui = createWorkstationUi();
  location.hash = '#/tasks';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  expect(document.getElementById('task-pending').hidden).toBe(true);
  document.getElementById('task-add').click();expect(document.getElementById('task-editor').hidden).toBe(false);
  document.getElementById('task-edit-no').value = 'M-9';document.getElementById('task-edit-name').value = '新任务';document.getElementById('task-edit-b').value = '2027-01-15';
  document.getElementById('task-editor').dispatchEvent(new Event('submit', { cancelable: true }));await tick();
  const added = fetch.mock.calls.find(([url, options]) => String(url).endsWith('/api/workstation/tasks') && options && options.method === 'POST');
  expect(JSON.parse(added[1].body)).toMatchObject({ taskNo: 'M-9', name: '新任务', featureDate: '2027-01-15' });
  expect(document.getElementById('task-editor').hidden).toBe(true);
  expect(document.getElementById('task-pending').hidden).toBe(false);expect(document.getElementById('task-pending-title').textContent).toContain('新增 1、修改 1、删除 0');
  expect(document.getElementById('task-pending-list').textContent).toContain('B包时间 2026-12-01 → 2026-12-04');
  const row = id => document.querySelector(`#task-records tr[data-task-id="${id}"]`);
  expect(row('t9').textContent).toContain('新增');expect(row('t1').textContent).toContain('已修改');
  // A date kept as text (待定) is edited as text, not as a date input.
  row('t2').querySelector('[aria-label="编辑任务 待确认任务"]').click();expect(document.getElementById('task-edit-b').type).toBe('text');expect(document.getElementById('task-edit-b').value).toBe('待定');
  document.getElementById('task-edit-cancel').click();
  const remove = document.querySelector('#task-bulk [aria-label="删除勾选的任务"]');
  expect(remove.hidden).toBe(true);
  expect([...row('t1').querySelectorAll('.ws-record-actions button')].map(button => button.textContent)).toEqual(['编辑']);
  row('t1').querySelector('[aria-label="选择任务 M-1"]').click();
  expect(remove.hidden).toBe(false);
  window.confirm = jest.fn().mockReturnValueOnce(false).mockReturnValue(true);
  remove.click();await tick();
  expect(fetch.mock.calls.some(([url]) => String(url).endsWith('/tasks/delete'))).toBe(false);
  expect(row('t1')).not.toBeNull();
  remove.click();await tick();
  const deleted = fetch.mock.calls.find(([url]) => String(url).endsWith('/api/workstation/tasks/delete'));
  expect(deleted[1].method).toBe('POST');expect(JSON.parse(deleted[1].body)).toEqual({ ids: ['t1'] });
  expect(row('t1')).toBeNull();expect(row('t2')).not.toBeNull();expect(remove.hidden).toBe(true);
  expect(document.getElementById('task-write-back').disabled).toBe(false);
  document.getElementById('task-write-back').click();await tick();
  expect(window.confirm.mock.calls.slice(-1)[0][0]).toContain('只改“已排期”工作表中对应的行');
  expect(document.getElementById('workstation-notice').textContent).toContain('已写回 2 处修改');expect(document.getElementById('task-pending').hidden).toBe(true);
  // A source that cannot be written back keeps the button disabled and says why.
  ledger = ledgerTasks(ledger.tasks, { pending: pendingLedger.pending, sync: { type: 'url', writable: false, autoSync: false } });
  location.hash = '#/versions';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  location.hash = '#/tasks';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  expect(document.getElementById('task-write-back').disabled).toBe(true);expect(document.getElementById('task-pending-hint').textContent).toContain('不能写回');
  document.getElementById('task-discard').click();await tick();
  expect(fetch.mock.calls.some(([url]) => String(url).endsWith('/tasks/discard'))).toBe(true);
});

test('production tasks use a configured document source and keep filters and task table import/export', async () => {
  const ledger = { fileName: 'T-BPS产品管理.xlsx', sheet: '己排期', importedAt: '2026-12-09T02:00:00Z', tasks: [
    { batchNo: '2609', taskNo: 'M-202604-01351', name: '信创改造', featureDate: '2026-07-16', spDate: null, content: '修改FTP参数\n批转联' },
    { batchNo: '2609', taskNo: 'M-202606-09292', name: '分布式核心迭代', featureDate: '2026-06-17', spDate: null, content: 'OTHB' },
    { batchNo: '2701', taskNo: 'M-202610-14408', name: '个人客户号优化', featureDate: '2026-11-27', spDate: '2027-01-08', content: '新增订阅' },
    { batchNo: '待明确批次', taskNo: '待确认任务', name: 'web前端组件收敛', featureDate: null, spDate: null, content: '' }] };
  global.fetch = jest.fn(async url => ({ ok: true, status: 200, json: async () => (String(url).endsWith('/api/workstation/tasks') ? ledger : []) }));ui = createWorkstationUi();
  location.hash = '#/tasks';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  const rows = () => [...document.querySelectorAll('#task-records tr')].map(row => row.cells[1].textContent);
  expect(document.getElementById('workspace-title').textContent).toBe('生产任务');
  expect(rows()).toEqual(['M-202604-01351', 'M-202606-09292', 'M-202610-14408', '待确认任务']);
  const batchInput = document.getElementById('task-batch-filter');batchInput.focus();batchInput.dispatchEvent(new Event('focus'));
  expect([...document.querySelectorAll('#task-batch-filter-options .cb-option')].map(option => option.textContent)).toEqual(['待明确批次', '2701', '2609']);batchInput.blur();
  expect(document.querySelector('#task-records tr').cells[5].textContent).toBe('修改FTP参数\n批转联');
  const set = (id, value) => { const input = document.getElementById(id);input.value = value;input.dispatchEvent(new Event('input')); };
  set('task-batch-filter', '2609');expect(rows()).toEqual(['M-202604-01351', 'M-202606-09292']);
  set('task-b-from', '2026-07-01');expect(rows()).toEqual(['M-202604-01351']);
  set('task-batch-filter', '');set('task-b-from', '');set('task-sp-from', '2027-01-01');set('task-sp-to', '2027-01-31');expect(rows()).toEqual(['M-202610-14408']);
  expect(document.getElementById('task-count').textContent).toContain('共 1 条');
  document.getElementById('reset-task-filters').click();set('task-name-filter', '前端');expect(rows()).toEqual(['待确认任务']);
  set('task-name-filter', '');set('task-no-filter', '09292');expect(rows()).toEqual(['M-202606-09292']);
  expect(document.querySelector('#task-sync-bar a').getAttribute('href')).toBe('#/settings');
  expect(document.getElementById('task-sync-run').hidden).toBe(true);
  expect(document.getElementById('task-ledger-file')).toBeNull();
  const buttons = [...document.querySelectorAll('#task-bulk button')].map(button => button.textContent);
  expect(buttons.some(text => text.startsWith('推送全部'))).toBe(true);
  expect(buttons.some(text => text.startsWith('导出'))).toBe(false);
  expect(buttons).toContain('导入更新');
});

test('production tasks are paged twenty to a page, filters return to page one, and a new task shows on the last page', async () => {
  let ledger = ledgerTasks(Array.from({ length: 45 }, (_, index) => ({ id: `t${index + 1}`, batchNo: index < 30 ? '2612' : '2701', taskNo: `M-${index + 1}`, name: `任务${index + 1}` })));
  global.fetch = jest.fn(async (url, options = {}) => {
    const text = String(url);
    if (text.endsWith('/api/workstation/tasks') && options.method === 'POST') { ledger = ledgerTasks([...ledger.tasks, { id: 'new', batchNo: '2701', taskNo: 'M-NEW', name: '新任务' }]);return { ok: true, status: 200, json: async () => ledger }; }
    return { ok: true, status: 200, json: async () => (text.endsWith('/api/workstation/tasks') ? ledger : []) };
  });ui = createWorkstationUi();
  location.hash = '#/tasks';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  const rows = () => [...document.querySelectorAll('#task-records tr')].map(row => row.cells[1].textContent);
  const count = () => document.getElementById('task-count').textContent;
  expect(rows()).toHaveLength(20);expect(rows()[0]).toBe('M-1');expect(count()).toBe('当前 1-20 条 · 共 45 条 · 第 1 / 3 页');
  expect(document.getElementById('task-prev').disabled).toBe(true);
  document.getElementById('task-next').click();expect(rows()[0]).toBe('M-21');
  document.querySelector('#task-page-numbers [aria-label="任务第 3 页"]').click();expect(rows()).toEqual(['M-41', 'M-42', 'M-43', 'M-44', 'M-45']);expect(document.getElementById('task-next').disabled).toBe(true);
  const jump = document.getElementById('task-page-input');jump.value = '2';jump.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter' }));expect(count()).toContain('第 2 / 3 页');
  const size = document.getElementById('task-page-size');size.value = '50';size.dispatchEvent(new Event('change'));expect(rows()).toHaveLength(45);expect(count()).toBe('当前 1-45 条 · 共 45 条 · 第 1 / 1 页');
  size.value = '20';size.dispatchEvent(new Event('change'));document.getElementById('task-next').click();
  const batch = document.getElementById('task-batch-filter');batch.value = '2701';batch.dispatchEvent(new Event('input'));
  expect(rows()[0]).toBe('M-31');expect(count()).toBe('当前 1-15 条 · 共 15 条 · 第 1 / 1 页');
  batch.value = '';batch.dispatchEvent(new Event('input'));
  document.getElementById('task-add').click();document.getElementById('task-edit-no').value = 'M-NEW';
  document.getElementById('task-editor').dispatchEvent(new Event('submit', { cancelable: true }));await tick();
  expect(count()).toBe('当前 41-46 条 · 共 46 条 · 第 3 / 3 页');expect(rows()).toContain('M-NEW');
});

test('date range picker takes a start then an end on one calendar, and the batch list still offers every batch after a choice', async () => {
  const ledger = { fileName: 'a.xlsx', sheet: '己排期', importedAt: '2026-12-09T02:00:00Z', sync: { type: 'git', autoSync: true, lastCheck: { ok: true, at: '2026-12-09T02:00:00Z', message: '与页面记录一致' } }, source: 'git', commit: '提交 abc123 2026-12-08', tasks: [
    { batchNo: '2609', taskNo: 'A', name: 'a', featureDate: '2026-07-10', spDate: null, content: '' },
    { batchNo: '2609', taskNo: 'B', name: 'b', featureDate: '2026-07-16', spDate: null, content: '' },
    { batchNo: '2701', taskNo: 'C', name: 'c', featureDate: '2026-07-28', spDate: null, content: '' }] };
  global.fetch = jest.fn(async url => ({ ok: true, status: 200, json: async () => (String(url).endsWith('/tasks/sync') ? { ...ledger, warnings: [] } : String(url).endsWith('/api/workstation/tasks') ? ledger : []) }));ui = createWorkstationUi();
  location.hash = '#/tasks';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  const rows = () => [...document.querySelectorAll('#task-records tr')].map(row => row.cells[1].textContent);
  expect(document.getElementById('task-sync-bar').hidden).toBe(false);expect(document.getElementById('task-sync-status').textContent).toContain('abc123');
  const host = document.getElementById('task-b-range'), trigger = host.querySelector('.dr-trigger');
  expect(trigger.textContent).toBe('');
  expect(trigger.getAttribute('aria-label')).toBe('选择B包时间范围');
  trigger.click();expect(host.querySelector('.dr-panel').hidden).toBe(false);
  // Move to July 2026 from the current month.
  const title = () => host.querySelector('.dr-title').textContent;
  const now = new Date(), steps = (now.getFullYear() - 2026) * 12 + now.getMonth() - 6;
  for (let i = 0; i < Math.abs(steps); i++) host.querySelector(steps > 0 ? '[aria-label="上个月"]' : '[aria-label="下个月"]').click();
  expect(title()).toBe('2026 年 7 月');
  host.querySelector('[data-date="2026-07-12"]').click();
  expect(host.querySelector('.dr-panel').hidden).toBe(false);expect(rows()).toEqual(['A', 'B', 'C']);
  host.querySelector('[data-date="2026-07-20"]').click();
  expect(host.querySelector('.dr-panel').hidden).toBe(true);expect(trigger.textContent).toBe('2026-07-12 至 2026-07-20');expect(rows()).toEqual(['B']);
  // An earlier second click restarts the range; the same day twice selects one day.
  trigger.click();host.querySelector('[data-date="2026-07-28"]').click();host.querySelector('[data-date="2026-07-10"]').click();host.querySelector('[data-date="2026-07-10"]').click();
  expect(trigger.textContent).toBe('2026-07-10');expect(rows()).toEqual(['A']);
  host.querySelector('.dr-clear').click();expect(rows()).toEqual(['A', 'B', 'C']);expect(trigger.textContent).toBe('');

  const input = document.getElementById('task-batch-filter'), options = () => [...document.querySelectorAll('#task-batch-filter-options .cb-option')].map(option => option.textContent);
  input.focus();expect(options()).toEqual(['2701', '2609']);
  document.querySelectorAll('#task-batch-filter-options .cb-option')[1].click();
  expect(input.value).toBe('2609');expect(rows()).toEqual(['A', 'B']);expect(document.getElementById('task-batch-filter-options').hidden).toBe(true);
  input.blur();input.focus();expect(options()).toEqual(['2701', '2609']);
  input.value = '27';input.dispatchEvent(new Event('input'));expect(options()).toEqual(['2701']);
  input.blur();
  document.getElementById('task-sync-run').click();await tick();
  expect(fetch.mock.calls.some(([url, options]) => String(url).endsWith('/api/workstation/tasks/sync') && options.method === 'POST')).toBe(true);
});

test('document settings page saves a source without echoing the token, compares, and applies the comparison', async () => {
  const doc = (id, name, kind, extra) => ({ id, name, description: '', kind, module: kind === 'interfaces' ? 'DFILE' : null, type: 'none', repository: null, path: null, pull: true, url: null, headerName: null, tokenSet: false, file: null, autoSync: false, autoSyncAvailable: kind === 'tasks', updatedAt: null, lastCheck: null, current: null, ...extra });
  let documents = [doc('tasks', '产品管理表', 'tasks', { type: 'url', url: 'https://docs.example.com/x.xlsx', tokenSet: true, autoSync: true, current: { name: 'T-BPS产品管理.xlsx', at: '2026-12-09T02:00:00Z', size: '27 条任务' } }), doc('interfaces-DFILE', '接口汇总 · DFILE', 'interfaces')];
  const compared = { document: 'tasks', kind: 'tasks', fileName: 'T-BPS产品管理.xlsx', revision: '服务器修改时间 x', fetchedAt: '2026-12-09T03:00:00Z', token: 'cmp-1', same: false, currentCount: 2, documentCount: 2, addedCount: 1, removedCount: 1, changedCount: 1, warnings: [],
    added: [{ batchNo: '2701', taskNo: 'M-NEW', name: '新任务' }], removed: [{ batchNo: '2609', taskNo: 'M-OLD', name: '旧任务' }], changed: [{ batchNo: '2611', taskNo: 'M-1', name: '改', fields: [{ field: 'B包时间', before: '2026-07-01', after: '2026-07-08' }] }] };
  global.fetch = jest.fn(async (url, options = {}) => ({ ok: true, status: 200, json: async () => {
    const text = String(url);
    if (text.endsWith('/compare')) return compared;
    if (text.endsWith('/apply')) return { ...documents[0], taskBatchWarnings: [taskWarning] };
    if (options.method === 'PUT') { const body = JSON.parse(options.body);documents = documents.map(item => (text.endsWith(`/${item.id}`) ? { ...item, ...body, token: undefined, tokenSet: item.tokenSet && !body.clearToken } : item));return documents.find(item => text.endsWith(`/${item.id}`)); }
    if (text.endsWith('/api/settings/documents')) return documents;
    return [];
  } }));ui = createWorkstationUi();
  location.hash = '#/settings';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  expect(document.getElementById('workspace-title').textContent).toBe('文档路径');
  const cards = () => [...document.querySelectorAll('#document-list .ws-doc-card')];
  expect(cards().map(card => card.dataset.documentId)).toEqual(['tasks', 'interfaces-DFILE']);
  const tasks = cards()[0];
  expect(tasks.querySelector('.ws-doc-type.active').dataset.type).toBe('url');
  const token = tasks.querySelector('.ws-doc-pane:not([hidden]) input[type=password]');expect(token.value).toBe('');expect(token.placeholder).toContain('已设置');
  expect(tasks.textContent).toContain('27 条任务');
  // The interface card has no automatic update and cannot compare before a source is chosen.
  expect(cards()[1].textContent).not.toContain('每天 10:00、16:00');expect(cards()[1].querySelector('[aria-label="对比 接口汇总 · DFILE"]').disabled).toBe(true);
  cards()[1].querySelector('[data-type="file"]').click();
  const fileInput = [...cards()[1].querySelectorAll('.ws-doc-pane:not([hidden]) input')][0];fileInput.value = 'D:\\share\\dfile.xlsx';
  cards()[1].querySelector('[aria-label="保存 接口汇总 · DFILE 配置"]').click();await tick();
  const put = fetch.mock.calls.find(([url, options]) => String(url).endsWith('/api/settings/documents/interfaces-DFILE') && options && options.method === 'PUT');
  expect(JSON.parse(put[1].body)).toMatchObject({ type: 'file', file: 'D:\\share\\dfile.xlsx', token: null, autoSync: false });
  cards()[0].querySelector('[aria-label="对比 产品管理表"]').click();await tick();
  const result = cards()[0].querySelector('.ws-doc-compare');
  expect(result.textContent).toContain('新增 1、删除 1、修改 1');expect(result.textContent).toContain('M-NEW');expect(result.textContent).toContain('2026-07-01\n→ 2026-07-08');
  window.confirm = jest.fn(() => true);
  cards()[0].querySelector('[aria-label="按文档更新 产品管理表"]').click();await tick();
  const apply = fetch.mock.calls.find(([url]) => String(url).endsWith('/api/settings/documents/tasks/apply'));expect(JSON.parse(apply[1].body)).toEqual({ token: 'cmp-1' });
  expect(cards()[0].querySelector('.ws-doc-compare')).toBeNull();
  const warning = document.getElementById('document-task-batch-warnings');
  expect(warning.hidden).toBe(false);
  expect(warning.textContent).toContain('任务 M-1 的批次由 2612 改为 2701');
  expect(warning.querySelector('a').hash).toBe('#/versions?record=v-sp');
});
test('the product management card sets up pushing to the cloud document and tests it without writing', async () => {
  const doc = { id: 'tasks', name: '产品管理表', description: '', kind: 'tasks', type: 'none', autoSyncAvailable: true, writeBackAvailable: true };
  let push = { id: 'tasks', link: null, webhook: null, tokenSet: false, configured: false, lastPush: null };
  global.fetch = jest.fn(async (url, options = {}) => {
    const text = String(url);
    if (text === '/api/settings/cloud-push-script') return { ok: true, status: 200, text: async () => '// VersionDesk 云文档推送脚本' };
    const reply = value => ({ ok: true, status: 200, json: async () => value });
    if (text === '/api/settings/cloud-push/tasks' && options.method === 'PUT') { const body = JSON.parse(options.body);push = { ...push, link: body.link.split('?')[0], webhook: body.webhook, tokenSet: true, configured: true };return reply(push); }
    if (text === '/api/settings/cloud-push/tasks/test') return reply({ sheet: '己排期', headerRow: 1, records: 27, missing: [] });
    if (text === '/api/settings/cloud-push') return reply([push]);
    if (text === '/api/settings/documents') return reply([doc]);
    return reply([]);
  });ui = createWorkstationUi();
  location.hash = '#/settings';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
  const section = () => document.querySelector('[aria-label="产品管理表推送到云文档"]');
  expect(section().textContent).toContain('未配置');expect(section().querySelector('a')).toBeNull();
  const [link, webhook, token] = section().querySelectorAll('input');
  link.value = 'https://www.kdocs.cn/l/ccHMXiTALY3Z?kmonFrom=k_Mine_FileList';webhook.value = 'https://www.kdocs.cn/api/v3/ide/file/f1/script/V2-s1/sync_task';token.value = 'secret-token';
  section().querySelector('[aria-label="保存 产品管理表 推送配置"]').click();await tick();
  const put = fetch.mock.calls.find(([url, options]) => url === '/api/settings/cloud-push/tasks' && options.method === 'PUT');
  expect(JSON.parse(put[1].body)).toEqual({ link: 'https://www.kdocs.cn/l/ccHMXiTALY3Z?kmonFrom=k_Mine_FileList', webhook: 'https://www.kdocs.cn/api/v3/ide/file/f1/script/V2-s1/sync_task', token: 'secret-token' });
  expect(section().querySelectorAll('input')[2].value).toBe('');expect(section().querySelectorAll('input')[2].placeholder).toContain('已设置');
  expect(section().querySelector('a').href).toBe('https://www.kdocs.cn/l/ccHMXiTALY3Z');
  section().querySelector('[aria-label="测试 产品管理表 云文档连接"]').click();await tick();
  expect(document.getElementById('workstation-notice').textContent).toBe('连接正常：找到“己排期”工作表，表头在第 1 行，现有 27 条记录。测试不写入文档。');
  // Without clipboard access the script is shown for copying by hand.
  section().querySelector('[aria-label="复制推送脚本"]').click();await tick();
  expect(section().querySelector('textarea').value).toBe('// VersionDesk 云文档推送脚本');expect(section().querySelector('.ws-doc-script').hidden).toBe(false);
});
test('the pack page task picker lists only the entered batch, with a switch to all batches', async () => {
  const ledger = ledgerTasks([{ id: 't1', batchNo: '2612', taskNo: 'M-1', name: '国内上传' }, { id: 't2', batchNo: '2701', taskNo: 'M-2', name: '网关路由' }, { id: 't3', batchNo: '2612', taskNo: 'M-3', name: '报表' }]);
  global.fetch = jest.fn(async () => ({ ok: true, status: 200, json: async () => ledger }));ui = createWorkstationUi();
  const batch = document.getElementById('batchNo'), input = document.querySelector('#pack-tasks .tp-search input');
  const listed = () => [...document.querySelectorAll('#pack-tasks .tp-option b')].map(node => node.textContent);
  input.dispatchEvent(new Event('focus'));await tick();
  expect(listed()).toEqual(['M-1', 'M-2', 'M-3']);expect(document.querySelector('#pack-tasks .tp-scope')).toBeNull();
  batch.value = '2612';batch.dispatchEvent(new Event('input'));
  expect(listed()).toEqual(['M-1', 'M-3']);expect(document.querySelector('#pack-tasks .tp-scope').textContent).toContain('只显示批次 2612 的 2 个任务');
  input.value = '报表';input.dispatchEvent(new Event('input'));expect(listed()).toEqual(['M-3']);
  input.value = '';input.dispatchEvent(new Event('input'));
  document.querySelector('#pack-tasks .tp-scope').click();expect(listed()).toEqual(['M-1', 'M-3', 'M-2']);
  // Another batch filters again; a batch without tasks says so.
  batch.value = '2701';batch.dispatchEvent(new Event('input'));expect(listed()).toEqual(['M-2']);
  batch.value = '2799';batch.dispatchEvent(new Event('input'));expect(listed()).toEqual([]);expect(document.querySelector('#pack-tasks .tp-list').textContent).toContain('批次 2799 下没有生产任务');
});
test('the pack page batch field suggests task batches with fuzzy search and accepts a new batch', async () => {
  const ledger = ledgerTasks([{ id: 't1', batchNo: '2612', taskNo: 'M-1', name: '国内上传' }, { id: 't2', batchNo: '26年12月独立', taskNo: 'M-2', name: '网关路由' }, { id: 't3', batchNo: '2612', taskNo: 'M-3', name: '报表' }, { id: 't4', batchNo: '2701', taskNo: 'M-4', name: '个人客户号' }]);
  global.fetch = jest.fn(async () => ({ ok: true, status: 200, json: async () => ledger }));ui = createWorkstationUi();
  const batch = document.getElementById('batchNo');
  const options = () => [...document.querySelectorAll('#batchNo-options .cb-option')].map(node => node.firstChild.textContent);
  batch.focus();await tick();batch.dispatchEvent(new Event('focus'));
  expect(options()).toEqual(['2701', '2612', '26年12月独立']);
  expect(document.querySelector('#batchNo-options .cb-option .cb-detail').textContent).toBe('1 个任务');
  const type = value => { batch.value = value;batch.dispatchEvent(new Event('input', { bubbles: true })); };
  type('12');expect(options()).toEqual(['2612', '26年12月独立']);
  type('26独');expect(options()).toEqual(['26年12月独立']);
  type('27');expect(options()).toEqual(['2701']);
  document.querySelector('#batchNo-options .cb-option').dispatchEvent(new MouseEvent('click', { bubbles: true }));
  expect(batch.value).toBe('2701');
  // The task list follows the chosen batch.
  const input = document.querySelector('#pack-tasks .tp-search input');input.dispatchEvent(new Event('focus'));
  expect([...document.querySelectorAll('#pack-tasks .tp-option b')].map(node => node.textContent)).toEqual(['M-4']);
  type('2799');expect(batch.value).toBe('2799');expect(document.getElementById('pack-batch-hint')).toBeNull();
});
test('fuzzy matching ranks prefix, then substring, then characters in order', () => {
  expect(fuzzyScore('2612', '26')).toBe(3);expect(fuzzyScore('2612', '12')).toBe(2);expect(fuzzyScore('26年12月独立', '26独')).toBe(1);
  expect(fuzzyScore('M-202604-01351', 'm 2026')).toBe(1);expect(fuzzyScore('M-202604-01351', 'M-2026')).toBe(3);expect(fuzzyScore('2612', '2701')).toBe(0);
});

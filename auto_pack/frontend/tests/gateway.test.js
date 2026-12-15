import fs from 'fs';
import path from 'path';
import { createWorkstationUi } from '../workstation-ui.js';

if (!Element.prototype.replaceChildren) Element.prototype.replaceChildren = function (...children) { this.textContent = '';this.append(...children); };
AbortSignal.timeout ||= () => undefined;
let ui;
beforeEach(() => { location.hash = '#/pack';document.body.innerHTML = fs.readFileSync(path.resolve(__dirname, '../index.html'), 'utf8'); });
afterEach(() => ui?.destroy());
const tick = () => new Promise(resolve => setTimeout(resolve, 10));
const $ = id => document.getElementById(id);

function gatewayState() {
  const columns = [{ name: '批转联接口订阅系统', letter: 'B' }, { name: '批转联接口英文名称', letter: 'D' }, { name: '申请批次', letter: 'G' }, { name: '状态', letter: 'I' }, { name: '订阅系统&接口英文名', letter: 'J', formula: true }];
  const rows = Array.from({ length: 25 }, (_, i) => ({ id: `r${i}`, row: i + 2, deleted: i === 1, editedAt: i === 3 ? '2026-12-10T08:00:00Z' : null,
    values: { 批转联接口订阅系统: i % 2 ? 'CIMS-CIMS' : 'T-BPS', 批转联接口英文名称: i === 0 ? '<img src=x onerror=alert(1)>' : `FILE${i}`, 申请批次: i < 20 ? '2507' : '2511', 状态: i === 1 ? '删除' : '生效', '订阅系统&接口英文名': `T-BPSFILE${i}` } }));
  const sheet = (key, title, list) => ({ key, title, sheetName: key === 'apply' ? '申请明细-国内' : '涉及系统-国内', headerRow: 1, columns, keyColumns: ['批转联接口英文名称', '申请批次'], systemColumn: '批转联接口订阅系统', batchColumn: '申请批次', statusColumn: '状态', rows: list });
  return { revision: 3, source: { id: 's1', name: '网关.xlsx', importedAt: '2026-12-10T08:00:00Z' },
    sheets: [sheet('apply', '申请明细', rows), sheet('systems', '涉及系统', rows.slice(0, 2))],
    imports: [{ id: 's1', name: '网关.xlsx', importedAt: '2026-12-10T08:00:00Z', total: 27, deleted: 2, added: 27, changed: 0, removed: 0, unchanged: 0 }] };
}
async function open(state, module = 'FILEGD') {
  global.fetch = jest.fn(async () => ({ ok: true, json: async () => state }));ui = createWorkstationUi();
  $('interface-module').value = module;location.hash = '#/interfaces';window.dispatchEvent(new HashChangeEvent('hashchange'));await tick();
}

test('a file gateway module on the interface summary page lists 申请明细 with paging, marks struck rows deleted and keeps cell text literal', async () => {
  await open(gatewayState());
  expect($('interfaces-workspace').hidden).toBe(false);expect($('workspace-title').textContent).toBe('接口汇总');
  expect($('interface-gateway').hidden).toBe(false);expect($('interface-text').hidden).toBe(true);
  expect(fetch.mock.calls.map(([url]) => url)).toContain('/api/workstation/gateway/FILEGD');
  expect([...$('gateway-views').querySelectorAll('[role=tab]')].map(tab => tab.firstChild.textContent)).toEqual(['申请明细', '涉及系统']);
  const table = $('gateway-records');
  expect(table.rows.length).toBe(20);expect(table.querySelector('img')).toBeNull();expect(table.textContent).toContain('<img src=x onerror=alert(1)>');
  expect([...table.rows].some(row => row.classList.contains('ws-gateway-deleted'))).toBe(false);expect(table.rows[1].dataset.recordId).toBe('r2');
  expect(table.rows[0].cells.length).toBe(6);expect($('gateway-head').rows[0].lastElementChild.textContent).toBe('操作');expect($('gateway-head').rows[0].textContent).not.toContain('行号');
  expect($('gateway-summary')).toBeNull();expect($('gateway-source')).toBeNull();expect($('gateway-import')).toBeNull();expect($('interface-baseline')).toBeNull();expect($('refresh-interfaces')).toBeNull();
  expect($('gateway-views').textContent).toBe('申请明细涉及系统');
  $('gateway-deleted-filter').checked = true;$('gateway-deleted-filter').dispatchEvent(new Event('change'));
  expect(table.rows[1].classList.contains('ws-gateway-deleted')).toBe(true);expect(table.rows[3].title).toContain('页面修改');
  $('gateway-deleted-filter').checked = false;$('gateway-deleted-filter').dispatchEvent(new Event('change'));
  $('gateway-next').click();expect(table.rows.length).toBe(4);
  expect([...$('gateway-head').querySelectorAll('th')].find(th => th.textContent === '订阅系统&接口英文名').title).toContain('公式列，只读');
});

test('filters narrow the rows: system, batch, deleted and a keyword across columns; tabs switch sheets', async () => {
  await open(gatewayState());
  const table = $('gateway-records'), set = (id, value, event = 'change') => { $(id).value = value;$(id).dispatchEvent(new Event(event)); };
  set('gateway-filter-1', '2511');expect(table.rows.length).toBe(5);
  set('gateway-filter-0', 'CIMS-CIMS');expect(table.rows.length).toBe(2);
  $('reset-gateway-filters').click();expect($('gateway-count').textContent).toContain('共 24 条');
  $('gateway-deleted-filter').checked = true;$('gateway-deleted-filter').dispatchEvent(new Event('change'));expect($('gateway-count').textContent).toContain('共 25 条');
  $('reset-gateway-filters').click();expect($('gateway-deleted-filter').checked).toBe(false);set('gateway-keyword', 'file1', 'input');expect([...table.rows].map(row => row.dataset.recordId)).toEqual(['r10', 'r11', 'r12', 'r13', 'r14', 'r15', 'r16', 'r17', 'r18', 'r19']);
  $('gateway-view-systems').click();expect(table.rows.length).toBe(1);expect($('gateway-keyword').value).toBe('');
  expect($('gateway-view-systems').getAttribute('aria-selected')).toBe('true');
});

test('batch edit posts only the chosen fields, maps 已删除 to the deleted flag and leaves formula columns out', async () => {
  const state = gatewayState();await open(state);
  const first = $('gateway-records').rows[0].querySelector('input[type=checkbox]');first.checked = true;first.dispatchEvent(new Event('change'));
  const second = $('gateway-records').rows[1].querySelector('input[type=checkbox]');second.checked = true;second.dispatchEvent(new Event('change'));
  const bulk = $('gateway-bulk'), editButton = [...bulk.querySelectorAll('button')].find(button => button.textContent === '批量修改');editButton.click();
  expect(bulk.querySelector('[aria-label="修改订阅系统&接口英文名"]')).toBeNull();
  for (const name of ['状态', '已删除']) { const check = bulk.querySelector(`[aria-label="修改${name}"]`);check.checked = true;check.dispatchEvent(new Event('change')); }
  bulk.querySelector('[aria-label="状态的新值"]').value = '失效';
  const select = bulk.querySelector('select[aria-label="已删除的新值"]');select.value = '是';
  window.confirm = jest.fn(() => true);
  fetch.mockImplementation(async () => ({ ok: true, json: async () => state }));
  [...bulk.querySelectorAll('button')].find(button => /应用到 2 条/.test(button.textContent)).click();await tick();
  const call = fetch.mock.calls.find(([url]) => url === '/api/workstation/gateway/FILEGD/edits');
  expect(JSON.parse(call[1].body)).toEqual({ revision: 3, edits: [{ sheet: 'apply', id: 'r0', fields: { 状态: '失效' }, deleted: true }, { sheet: 'apply', id: 'r2', fields: { 状态: '失效' }, deleted: true }] });
});

test('single gateway editing prefills a row and submits only its changed fields', async () => {
  await open(gatewayState(), 'FILEGO');
  $('gateway-records').querySelector('[data-record-id="r0"] input[type=checkbox]').click();
  $('gateway-records').querySelector('[data-record-id="r2"] .ws-record-actions button').click();
  const form = $('gateway-bulk').querySelector('.ws-single-edit');
  expect(form.hidden).toBe(false);
  expect(form.querySelector('[aria-label="批转联接口英文名称"]').value).toBe('FILE2');
  expect(form.querySelector('[aria-label="订阅系统&接口英文名"]')).toBeNull();
  form.querySelector('[aria-label="状态"]').value = '更新';
  form.querySelector('button[type=submit]').click();await tick();
  const call = fetch.mock.calls.find(([url]) => url === '/api/workstation/gateway/FILEGO/edits');
  expect(JSON.parse(call[1].body)).toEqual({ revision: 3, edits: [{ sheet: 'apply', id: 'r2', fields: { 状态: '更新' } }] });
  expect(form.hidden).toBe(true);
});

test('without an import the page asks for one and editing is unavailable', async () => {
  await open({ revision: 0, source: null, sheets: [], imports: [] }, 'FILEGO');
  expect($('gateway-empty').hidden).toBe(false);expect($('gateway-content').hidden).toBe(true);expect($('gateway-sync-empty')).not.toBeNull();
  expect(fetch.mock.calls.map(([url]) => url)).toContain('/api/workstation/gateway/FILEGO');
});

test('the sync button fetches the module file from the document path and shows its import preview', async () => {
  await open({ revision: 0, source: null, sheets: [], imports: [] }, 'FILEGO');
  const plan = { token: 't1', name: '网关.xlsx', revision: 0, initial: true, added: 3, changed: 0, removed: 0, unchanged: 0, edited: 0, changeCount: 3, warnings: [], sheets: [{ key: 'apply', title: '接口明细', total: 2, deleted: 0 }, { key: 'systems', title: '涉及系统', total: 1, deleted: 0 }], changes: [] };
  fetch.mockImplementation(async url => ({ ok: true, json: async () => (url.includes('/compare') ? { same: false, plan } : { revision: 0, source: null, sheets: [], imports: [] }) }));
  $('gateway-sync-empty').click();await tick();
  expect(fetch.mock.calls.some(([url, options]) => url === '/api/settings/documents/interfaces-FILEGO/compare' && options.method === 'POST')).toBe(true);
  expect($('gateway-import-preview').hidden).toBe(false);expect($('gateway-import-counts').textContent).toContain('接口明细 2 条');
});

test('records are added with a form and deleted (marked deleted) from the checked rows', async () => {
  const state = gatewayState();await open(state);
  const bulk = $('gateway-bulk'), button = text => [...bulk.querySelectorAll('button')].find(item => item.textContent.includes(text));
  expect(button('同步文档')).toBeDefined();
  button('新增').click();
  const form = bulk.querySelector('form[aria-label="新增记录"]');form.querySelector('[aria-label="新增的批转联接口英文名称"]').value = 'NEWFILE';form.querySelector('[aria-label="新增的申请批次"]').value = '2612';
  expect(form.querySelector('[aria-label="新增的订阅系统&接口英文名"]')).toBeNull();
  form.dispatchEvent(new Event('submit', { cancelable: true }));await tick();
  const add = fetch.mock.calls.find(([url]) => url === '/api/workstation/gateway/FILEGD/edits');
  expect(JSON.parse(add[1].body)).toEqual({ revision: 3, edits: [{ sheet: 'apply', create: true, fields: { 批转联接口英文名称: 'NEWFILE', 申请批次: '2612' } }] });
  const first = $('gateway-records').rows[0].querySelector('input[type=checkbox]');first.checked = true;first.dispatchEvent(new Event('change'));
  window.confirm = jest.fn(() => true);fetch.mockClear();
  button('删除 1 条').click();await tick();
  const remove = fetch.mock.calls.find(([url]) => url === '/api/workstation/gateway/FILEGD/edits');
  expect(JSON.parse(remove[1].body)).toEqual({ revision: 3, edits: [{ sheet: 'apply', id: 'r0', deleted: true }] });
});

test('gateway reference records belong to the current sheet and only fill reusable fields', async () => {
  await open(gatewayState(), 'FILEGO');
  const add = document.querySelector('#gateway-bulk button[aria-label="新增记录"]');add.click();
  const form = document.querySelector('#gateway-bulk form[aria-label="新增记录"]'), search = form.querySelector('input[role=combobox]');
  const field = name => form.querySelector(`[aria-label="新增的${name}"]`);
  field('批转联接口英文名称').value = 'NEWFILE';search.focus();search.value = 'FILE1 · CIMS';search.dispatchEvent(new Event('input'));
  const result = [...form.querySelectorAll('[role=option]')].find(option => option.textContent.includes('已删除'));
  expect(result.textContent).toContain('FILE1');result.click();
  [...form.querySelectorAll('button')].find(button => button.textContent === '带入字段').click();
  expect(field('批转联接口英文名称').value).toBe('NEWFILE');expect(field('批转联接口订阅系统').value).toBe('CIMS-CIMS');expect(field('申请批次').value).toBe('2507');
  expect(field('状态').value).toBe('');expect(field('订阅系统&接口英文名')).toBeNull();
  expect(fetch.mock.calls.some(([url]) => url.endsWith('/edits'))).toBe(false);
  $('gateway-view-systems').click();expect(form.hidden).toBe(true);add.click();search.focus();
  expect(search.value).toBe('');expect(form.querySelectorAll('[role=option]')).toHaveLength(2);
});

function subscriptionState() {
  const columns = ['批转联接口id', '批转联接口订阅系统', '批转联接口发布系统', '订阅批次名称', '发布批次名称', '是否当天回盘'].map((name, i) => ({ name, letter: String.fromCharCode(65 + i) }));
  const rows = Array.from({ length: 6 }, (_, i) => ({ id: `s${i}`, row: i + 2, deleted: false, editedAt: null,
    values: { 批转联接口id: `bind_${i}`, 批转联接口订阅系统: i % 2 ? 'CIMS-CIMS' : 'T-BPS', 批转联接口发布系统: i < 4 ? '核心银行系统' : '信用卡发卡', 订阅批次名称: '2512', 发布批次名称: '2603', 是否当天回盘: i % 3 ? '否' : '是' } }));
  const filters = [['订阅系统', '批转联接口订阅系统'], ['发布系统', '批转联接口发布系统'], ['订阅批次', '订阅批次名称'], ['发布批次', '发布批次名称'], ['是否当天回盘', '是否当天回盘']].map(([label, column]) => ({ label, column }));
  const sheet = { key: 'subscription', title: '批转联订阅清单', sheetName: '批转联订阅清单-国内', headerRow: 1, columns, keyColumns: ['批转联接口id'], matchColumn: '批转联接口id', systemColumn: '批转联接口订阅系统', batchColumn: '订阅批次名称', statusColumn: null, filters, rows };
  return { revision: 5, source: { id: 's1', name: '网关.xlsx', importedAt: '2026-12-10T08:00:00Z' }, sheets: [sheet, { ...gatewayState().sheets[0] }], imports: [] };
}

test('the 批转联订阅清单 tab comes first, has its own filters and exports without a record id or row number', async () => {
  const state = subscriptionState();await open(state);
  expect([...$('gateway-views').querySelectorAll('[role=tab]')].map(tab => tab.textContent)).toEqual(['批转联订阅清单', '申请明细']);
  expect($('gateway-view-subscription').getAttribute('aria-selected')).toBe('true');
  const selects = [...$('gateway-filter-fields').querySelectorAll('select')];
  expect(selects.map(select => select.getAttribute('aria-label'))).toEqual(['订阅系统', '发布系统', '订阅批次', '发布批次', '是否当天回盘']);
  expect([...selects[1].options].map(option => option.textContent).sort()).toEqual(['全部发布系统', '信用卡发卡', '核心银行系统'].sort());
  const table = $('gateway-records');expect(table.rows.length).toBe(6);
  selects[1].value = '信用卡发卡';selects[1].dispatchEvent(new Event('change'));expect(table.rows.length).toBe(2);
  selects[0].value = 'T-BPS';selects[0].dispatchEvent(new Event('change'));expect(table.rows.length).toBe(1);
  fetch.mockImplementation(async () => ({ ok: true, json: async () => state, blob: async () => new Blob(['x']) }));
  [...$('gateway-bulk').querySelectorAll('button')].find(button => button.textContent.startsWith('导出全部')).click();await tick();
  const call = fetch.mock.calls.find(([url]) => url === '/api/workstation/export'), body = JSON.parse(call[1].body);
  expect(body.sheet).toBe('批转联订阅清单');expect(body.headers).toEqual(['批转联接口id', '批转联接口订阅系统', '批转联接口发布系统', '订阅批次名称', '发布批次名称', '是否当天回盘', '已删除']);
  expect(body.rows).toEqual([['bind_4', 'T-BPS', '信用卡发卡', '2512', '2603', '否', '否']]);
  $('gateway-view-apply').click();expect($('gateway-filter-fields').querySelectorAll('select').length).toBe(3);
});

test('an update sheet is matched by the interface name and the other key columns, same-keyed rows in order', async () => {
  const state = gatewayState(), rows = state.sheets[0].rows;
  for (const i of [5, 6]) rows[i].values['批转联接口英文名称'] = 'DUP';
  await open(state);
  const bulk = $('gateway-bulk'), button = text => [...bulk.querySelectorAll('button')].find(item => item.textContent === text);
  button('导入更新').click();
  const file = bulk.querySelector('input[type=file]');Object.defineProperty(file, 'files', { configurable: true, value: [new File(['x'], 'x.xlsx')] });file.dispatchEvent(new Event('change'));
  const sheet = { headers: ['批转联接口英文名称', '申请批次', '状态'], rows: [{ row: 2, values: ['DUP', '2507', '甲'] }, { row: 3, values: ['dup ', '2507', '乙'] }, { row: 4, values: ['DUP', '2507', '丙'] }, { row: 5, values: ['NOPE', '2507', '丁'] }] };
  fetch.mockImplementation(async url => ({ ok: true, json: async () => (url.startsWith('/api/workstation/sheet') ? sheet : state) }));
  button('预览变更').click();await tick();
  expect(fetch.mock.calls.some(([url]) => url === `/api/workstation/sheet?key=${encodeURIComponent('批转联接口英文名称')}`)).toBe(true);
  expect(bulk.textContent).toContain('匹配 2 条');expect(bulk.textContent).toContain('2 行没有找到对应的记录');
  window.confirm = jest.fn(() => true);button('确认更新 2 条').click();await tick();
  const call = fetch.mock.calls.find(([url]) => url === '/api/workstation/gateway/FILEGD/edits');
  expect(JSON.parse(call[1].body).edits).toEqual([{ sheet: 'apply', id: 'r5', fields: { 状态: '甲' } }, { sheet: 'apply', id: 'r6', fields: { 状态: '乙' } }]);
});

test('the standalone gateway page is gone; only the interface summary page shows the file gateway lists', () => {
  document.body.innerHTML = fs.readFileSync(path.resolve(__dirname, '../index.html'), 'utf8');
  expect(document.getElementById('gateway-workspace')).toBeNull();expect(document.querySelector('a[href="#/gateway"]')).toBeNull();
  expect(document.getElementById('interface-gateway').closest('#interfaces-workspace')).not.toBeNull();
});

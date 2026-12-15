import fs from 'fs';
import path from 'path';
import { createWorkstationUi } from '../workstation-ui.js';

if (!Element.prototype.replaceChildren) Element.prototype.replaceChildren = function (...children) {
  this.textContent = '';this.append(...children);
};
AbortSignal.timeout ||= () => undefined;
const tick = () => new Promise(resolve => setTimeout(resolve, 10));
const get = selector => document.querySelector(selector);
const button = label => get('#interface-bulk button[aria-label="' + label + '"]');
const body = call => JSON.parse(call[1].body);
const edits = () => fetch.mock.calls.filter(([url]) => url.endsWith('/DFILE/edits')).map(body);
const json = value => ({ ok: true, json: async () => value, blob: async () => new Blob() });
let ui;

async function open(view, data) {
  const summary = { module: 'DFILE', revision: 17, baseline: {}, entries: [], forward: [], permissions: [], ...data };
  location.hash = '#/pack';
  document.body.innerHTML = fs.readFileSync(path.resolve(__dirname, '../index.html'), 'utf8');
  global.fetch = jest.fn(async url => json(url.includes('/interfaces/DFILE') ? summary : []));
  jest.spyOn(window, 'confirm').mockReturnValue(true);
  ui = createWorkstationUi();
  location.hash = '#/interfaces';window.dispatchEvent(new Event('hashchange'));await tick();
  get('#interface-view-' + view).click();
}
afterEach(() => { ui?.destroy();jest.restoreAllMocks(); });

async function preview(table) {
  if (get('#interface-bulk div[aria-label="导入更新接口"]').hidden) button('导入更新接口').click();
  const file = get('#interface-bulk input[type="file"]');
  Object.defineProperty(file, 'files', { configurable: true, value: [new File(['x'], '清单.xlsx')] });
  file.dispatchEvent(new Event('change'));
  fetch.mockResolvedValueOnce(json(table));
  button('预览导入的接口变更').click();await tick();
}

test('detail export can be re-imported unchanged, then edit a single source row within the same sheet', async () => {
  const variants = ['2', '3'].map(n => ({ _sheet: 'S1', _row: n, 文件名称: '文档' + n }));
  await open('entries', { entries: [{ apsysid: '01DOC', systemCode: '01', fileType: 'DOC', fields: variants[0], variants }] });
  button('导出接口筛选结果').click();await tick();
  const exported = body(fetch.mock.calls.find(([url]) => url.endsWith('/export')));
  expect(exported.headers.slice(-2)).toEqual(['来源表', '来源行']);
  expect(exported.rows.map(row => row.slice(-2))).toEqual([['S1', '2'], ['S1', '3']]);
  const table = { headers: exported.headers, rows: exported.rows.map((values, index) => ({ row: index + 2, values })) };
  await preview(table);
  expect(get('#interface-bulk .ws-bulk-summary').textContent).toContain('0 条有变更');
  expect(button('确认导入更新接口').disabled).toBe(true);
  table.rows[1].values[table.headers.indexOf('文件名称')] = '第二个文档';
  await preview(table);
  button('确认导入更新接口').click();await tick();
  expect(edits()[0].edits).toEqual([{ apsysid: '01DOC', sheet: 'S1', sourceRow: '3', fields: { 文件名称: '第二个文档' } }]);
});

test('legacy detail import skips ambiguous source rows and accepts unique system or apsysid matches', async () => {
  const variants = [['S1', '2'], ['S1', '3'], ['S2', '2']].map(([_sheet, _row]) => ({ _sheet, _row, 文件名称: '旧值' }));
  await open('entries', { entries: [
    { apsysid: '01DOC', fileType: 'DOC', fields: variants[0], variants },
    { apsysid: '02ONE', fileType: 'ONE', fields: { 文件名称: '旧值' }, variants: [] },
  ] });
  await preview({ headers: ['apsysid', '系统', '文件名称'], rows: [
    { row: 2, values: ['01DOC', 'S1', '歧义'] },
    { row: 3, values: ['01DOC', 'S2', '系统定位'] },
    { row: 4, values: ['02ONE', '', '主键定位'] },
  ] });
  expect(get('#interface-bulk .ws-bulk-preview').textContent).toContain('1 行匹配多条记录，将跳过');
  button('确认导入更新接口').click();await tick();
  expect(edits()[0].edits).toEqual([
    { apsysid: '01DOC', sheet: 'S2', sourceRow: '2', fields: { 文件名称: '系统定位' } },
    { apsysid: '02ONE', sheet: null, fields: { 文件名称: '主键定位' } },
  ]);
});

test('forward imports use the exported source coordinates and only match forwarding records', async () => {
  const forward = ['1', '2'].map(n => ({ apsysid: '01DOC', fileType: 'DOC', systemName: 'SYS' + n, systemCode: '01',
    fields: { _sheet: '来源' + n, _row: n, _group: 'SYS' + n, 文件名称: '文件' + n }, variants: [] }));
  await open('forward', { forward, entries: forward.concat({ apsysid: '01OTHER', fields: {}, variants: [] }) });
  button('导出接口筛选结果').click();await tick();
  const exported = body(fetch.mock.calls.find(([url]) => url.endsWith('/export')));
  expect(exported.headers.slice(-2)).toEqual(['来源表', '来源行']);
  expect(exported.rows.map(row => row.slice(-2))).toEqual([['来源1','1'], ['来源2','2']]);
  await preview({ headers: ['apsysid','来源表','来源行','文件名称'], rows: [
    { row: 2, values: ['01DOC','来源2','2','新名称'] },
    { row: 3, values: ['01DOC','','','模糊记录'] },
    { row: 4, values: ['01OTHER','','','非转发记录'] },
  ] });
  expect(edits()).toHaveLength(0);
  button('确认导入更新接口').click();await tick();
  expect(edits()).toEqual([{revision: 17, edits: [{apsysid: '01DOC', sheet: '来源2', sourceRow: '2', fields: {文件名称:'新名称'}}]}]);
});

test('permission selection and filtered edits use distinct references while sharing the definition', async () => {
  const permissions = [
    { apsysid:'01A', system:'S1', fileType:'A', funcid:'0105', funcgrpid:'08', entry:'权限甲' },
    { apsysid:'02B', system:'S2', fileType:'B', funcid:'0105', funcgrpid:'08', entry:'权限甲' },
    { apsysid:'02B', system:'S2', fileType:'B', funcid:'0106', funcgrpid:'08', entry:'权限乙' },
  ];
  await open('permissions', {permissions});
  get('#interface-records tr:nth-child(2) input[type=checkbox]').click();
  expect(document.querySelectorAll('#interface-records input:checked')).toHaveLength(1);
  expect(button('删除勾选的接口').hidden).toBe(true);
  expect(button('新增接口').hidden).toBe(true);
  button('批量修改接口').click();
  const panel = get('form[aria-label="批量修改接口"]');
  expect(panel.querySelector('input[value="selected"]').checked).toBe(true);
  panel.querySelector('[aria-label="修改权限分组ID"]').click();
  panel.querySelector('[aria-label="权限分组ID的新值"]').value = '007';
  panel.querySelector('button[type=submit]').click();await tick();
  expect(edits()[0].edits).toEqual([{apsysid:'02B',funcid:'0105',fields:{权限分组ID:'007'}}]);
  expect(window.confirm.mock.calls[0][0]).toContain('引用相同权限 ID');
  get('#interface-system-filter').value = 'S2';
  get('#interface-system-filter').dispatchEvent(new Event('change'));
  button('批量修改接口').click();
  expect(panel.querySelector('input[value="filtered"]').checked).toBe(true);
  panel.querySelector('[aria-label="修改权限名称"]').click();
  panel.querySelector('[aria-label="权限名称的新值"]').value='同批';
  panel.querySelector('button[type=submit]').click();await tick();
  expect(edits()[1].edits.map(item => [item.apsysid,item.funcid])).toEqual([['02B','0105'],['02B','0106']]);
});

test('permission import checks associated rows and groups changes under the exact textual permission ID', async () => {
  const permission = {funcid:'0031',funcgrpid:'09',entry:'旧名称'};
  await open('permissions', {permissions:[
    {...permission,apsysid:'01A',system:'S1',fileType:'A'},
    {...permission,apsysid:'02B',system:'S2',fileType:'B'}
  ]});
  await preview({headers:['权限ID','apsysid','系统','文件类型','权限分组ID','权限名称'], rows:[
    {row:2,values:['0031','01A','S1','A','09','新名称']},
    {row:3,values:['0031','02B','S2','B','007','旧名称']},
    {row:4,values:['31','01A','S1','A','003','错误类别']},
    {row:5,values:['0031','01A','S2','A','005','错误系统']},
  ]});
  expect(fetch.mock.calls.find(([url])=>url.includes('/sheet?key='))[0]).toContain(encodeURIComponent('权限ID'));
  button('确认导入更新接口').click();await tick();
  expect(edits()[0].edits).toEqual([{apsysid:'01A',funcid:'0031',fields:{权限分组ID:'007',权限名称:'新名称'}}]);
});

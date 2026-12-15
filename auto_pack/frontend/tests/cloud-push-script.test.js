// The AirScript pasted into the 金山文档, run against a small in-memory model of the JS macro objects it uses
// (Worksheets, UsedRange, Cells.Item, Value2, MergeCells / MergeArea, Copy, ClearContents, Rows.Item().Insert()).
import fs from 'fs';
import path from 'path';

const source = fs.readFileSync(path.resolve(__dirname, '../../src/main/resources/cloud-push/versiondesk-push.js'), 'utf8');

class FakeSheet {
  constructor(name, rows, merges = []) {
    this.Name = name;this.values = new Map();this.formats = new Map();this.merges = merges;this.writes = [];
    rows.forEach((row, r) => row.forEach((value, c) => { if (value !== '' && value !== undefined) this.values.set(`${r + 1},${c + 1}`, value); }));
    const sheet = this;
    this.Cells = { Item: (r, c) => sheet.cell(r, c) };
    this.Rows = { Item: r => ({ Insert: () => sheet.insert(r) }) };
  }
  get UsedRange() {
    let rows = 0, columns = 0;
    for (const key of [...this.values.keys(), ...this.formats.keys()]) { const [r, c] = key.split(',').map(Number);rows = Math.max(rows, r);columns = Math.max(columns, c); }
    return { Row: 1, Column: 1, Rows: { Count: rows }, Columns: { Count: columns } };
  }
  merge(r, c) { return this.merges.find(m => r >= m.r1 && r <= m.r2 && c >= m.c1 && c <= m.c2); }
  cell(r, c) {
    const sheet = this, key = `${r},${c}`;
    return {
      get Value2() { return sheet.values.has(key) ? sheet.values.get(key) : undefined; },
      set Value2(value) {
        sheet.writes.push(key);
        // Like a spreadsheet: a leading apostrophe keeps text, other numeric-looking text becomes a number.
        if (typeof value === 'string' && value.startsWith("'")) sheet.values.set(key, value.slice(1));
        else if (typeof value === 'string' && value.trim() !== '' && !isNaN(Number(value))) sheet.values.set(key, Number(value));
        else sheet.values.set(key, value);
      },
      get MergeCells() { return Boolean(sheet.merge(r, c)); },
      get MergeArea() { const m = sheet.merge(r, c);return m ? { Row: m.r1, Column: m.c1 } : { Row: r, Column: c }; },
      Copy(target) { const [tr, tc] = [target.row, target.column], to = `${tr},${tc}`;if (sheet.values.has(key)) sheet.values.set(to, sheet.values.get(key));if (sheet.formats.has(key)) sheet.formats.set(to, sheet.formats.get(key)); },
      ClearContents() { sheet.values.delete(key); },
      row: r, column: c,
    };
  }
  insert(row) {
    const shift = map => new Map([...map.entries()].map(([key, value]) => { const [r, c] = key.split(',').map(Number);return [`${r >= row ? r + 1 : r},${c}`, value]; }));
    this.values = shift(this.values);this.formats = shift(this.formats);
    for (const m of this.merges) { if (m.r1 >= row) m.r1++;if (m.r2 >= row) m.r2++; }
    this.inserted = (this.inserted || 0) + 1;
  }
  row(r, width = 8) { return Array.from({ length: width }, (_, c) => this.values.get(`${r},${c + 1}`) ?? ''); }
}

function run(sheets, argv) {
  const Application = { Worksheets: { get Count() { return sheets.length; }, Item: i => sheets[i - 1] } };
  return new Function('Context', 'Application', source)({ argv }, Application);
}
const TASK_ARGV = { protocol: 'versiondesk-push/2', action: 'push', sheets: ['己排期', '已排期'], required: ['任务编号', '任务名称'], key: '任务编号',
  columns: ['批次', '任务编号', '任务名称', 'B包时间', 'SP包时间', '改造内容'] };
function scheduled() {
  const sheet = new FakeSheet('己排期', [
    ['批次', 'FILE/文件网关', '任务编号', '任务 名称', 'B包时间', 'SP包时间', '工作量合计', '改造内容'],
    [2609, '国内', 'M-1', '浏览器改名', 46219, '', 242, '修改参数'],
    [2609, '国内', 'M-2', '核心迭代', 46190, '', '', '旧内容'],
    ['', '', '', '', '', '', '合计', ''],
  ], [{ r1: 2, r2: 3, c1: 7, c2: 7 }]);
  sheet.formats.set('3,8', 'wrap');sheet.formats.set('3,5', 'yyyy-mm-dd');
  return sheet;
}

test('updates only the cells that differ and leaves empty values, other columns and the summary row alone', () => {
  const sheet = scheduled(), other = new FakeSheet('导栏', [['序号']]);
  const result = run([other, sheet], { ...TASK_ARGV, rows: [
    { 批次: 2609, 任务编号: 'M-1', 任务名称: '浏览器改名', B包时间: 46219, 改造内容: '修改参数' },
    { 批次: 2609, 任务编号: ' m-2 ', 任务名称: '核心迭代（二期）', B包时间: 46200, SP包时间: '', 改造内容: '新内容\n第二行' },
  ] });
  expect(result).toMatchObject({ protocol: 'versiondesk-push/2', sheet: '己排期', headerRow: 1, updatedRows: 1, updatedCells: 3, appendedRows: 0, unchanged: 1, missing: [] });
  expect(result.updated[0]).toMatchObject({ key: ' m-2 ', row: 3 });
  expect(result.updated[0].changes.map(change => change.column)).toEqual(['任务名称', 'B包时间', '改造内容']);
  expect(sheet.row(3)).toEqual([2609, '国内', 'M-2', '核心迭代（二期）', 46200, '', '', '新内容\n第二行']);
  expect(sheet.row(4)[6]).toBe('合计');
  expect(sheet.writes.sort()).toEqual(['3,4', '3,5', '3,8']);
  expect(other.writes).toEqual([]);
});

test('appends unknown tasks below the last task with its formats, moving the summary row down', () => {
  const sheet = scheduled();
  const result = run([sheet], { ...TASK_ARGV, rows: [
    { 批次: 2702, 任务编号: 'M-3', 任务名称: '新增任务', B包时间: 46400, 改造内容: '0012' },
    { 批次: 2702, 任务编号: 'M-4', 任务名称: '=1+1' },
  ] });
  expect(result).toMatchObject({ appendedRows: 2, updatedRows: 0, appended: [{ key: 'M-3', row: 4 }, { key: 'M-4', row: 5 }] });
  expect(sheet.inserted).toBe(2);
  expect(sheet.row(4)).toEqual([2702, '', 'M-3', '新增任务', 46400, '', '', '0012']);
  expect(sheet.row(5)[3]).toBe('=1+1');
  expect(sheet.row(6)[6]).toBe('合计');
  expect(sheet.formats.get('4,8')).toBe('wrap');expect(sheet.formats.get('4,5')).toBe('yyyy-mm-dd');
  // The merged 工作量合计 cell of the template row is not copied.
  expect(sheet.values.get('4,7')).toBeUndefined();
});

test('a dry run reports the same changes and writes nothing', () => {
  const sheet = scheduled();
  const result = run([sheet], { ...TASK_ARGV, dryRun: true, rows: [{ 任务编号: 'M-1', 任务名称: '改名' }, { 任务编号: 'M-9', 任务名称: '新' }] });
  expect(result).toMatchObject({ dryRun: true, updatedRows: 1, updatedCells: 1, appendedRows: 1 });
  expect(sheet.writes).toEqual([]);expect(sheet.inserted).toBeUndefined();
});

test('finds the header below a title, reports missing columns and pairs repeated keys in order', () => {
  const sheet = new FakeSheet('已排期', [
    ['2609 批次任务'],
    ['任务编号', '任务名称', '批次'],
    ['M-1', '甲', ''],
    ['M-1', '乙', ''],
  ]);
  const result = run([sheet], { ...TASK_ARGV, rows: [{ 任务编号: 'M-1', 任务名称: '甲', 批次: 1 }, { 任务编号: 'M-1', 任务名称: '乙', 批次: 2 }] });
  expect(result).toMatchObject({ headerRow: 2, missing: ['B包时间', 'SP包时间', '改造内容'], updatedRows: 2, duplicates: [{ key: 'M-1', rows: [3, 4] }] });
  expect([sheet.row(3)[2], sheet.row(4)[2]]).toEqual([1, 2]);
});

test('does not write into the lower cells of a merged region', () => {
  const sheet = new FakeSheet('己排期', [['任务编号', '任务名称', '改造内容'], ['M-1', '甲', '共用'], ['M-2', '乙', '']], [{ r1: 2, r2: 3, c1: 3, c2: 3 }]);
  const result = run([sheet], { ...TASK_ARGV, rows: [{ 任务编号: 'M-2', 任务名称: '乙', 改造内容: '单独' }] });
  expect(result.skipped).toEqual([{ key: 'M-2', row: 3, column: '改造内容', reason: '合并单元格' }]);
  expect(sheet.writes).toEqual([]);
});

test('an older header name finds the column and is renamed once, only on a real push', () => {
  const sheet = new FakeSheet('己排期', [['批次', '任务编号', '版本号，改造内容', '任务名称'], [2609, 'M-1', '国内FILE，sql更新P6参数\nT-BPS_V02.0D_B44', '甲'], [2609, 'M-2', '旧说明', '乙']]);
  const argv = { ...TASK_ARGV, columns: [...TASK_ARGV.columns, '版本号'], aliases: { 版本号: ['版本号，改造内容', '版本号,改造内容'] }, renameHeaders: true,
    rows: [{ 任务编号: 'M-1', 任务名称: '甲', 版本号: '国内FILE：\nT-BPS_V02.0D_B44\nT-BPS_V02.0D_B44.2' }, { 任务编号: 'M-2', 任务名称: '乙' }] };
  expect(run([sheet], { ...argv, action: 'ping' }).renamed).toEqual([{ from: '版本号，改造内容', to: '版本号', column: 3 }]);
  const plan = run([sheet], { ...argv, dryRun: true });
  expect(plan).toMatchObject({ updatedRows: 1, updatedCells: 1, unchanged: 1, renamed: [{ from: '版本号，改造内容', to: '版本号' }] });
  expect(sheet.writes).toEqual([]);
  expect(run([sheet], argv)).toMatchObject({ updatedRows: 1, renamed: [{ to: '版本号' }] });
  expect(sheet.row(1, 4)).toEqual(['批次', '任务编号', '版本号', '任务名称']);
  expect(sheet.row(2, 4)[2]).toBe('国内FILE：\nT-BPS_V02.0D_B44\nT-BPS_V02.0D_B44.2');expect(sheet.row(3, 4)[2]).toBe('旧说明');
  // Afterwards the new header is found directly and nothing is renamed again.
  expect(run([sheet], { ...argv, dryRun: true })).toMatchObject({ updatedRows: 0, unchanged: 2, renamed: [] });
});

test('ping checks the sheet and header without writing', () => {
  const sheet = scheduled();
  expect(run([sheet], { ...TASK_ARGV, action: 'ping' })).toMatchObject({ sheet: '己排期', headerRow: 1, records: 2, missing: [] });
  expect(sheet.writes).toEqual([]);
});

test('explains a wrong protocol, a missing sheet and a missing header', () => {
  expect(run([scheduled()], { ...TASK_ARGV, protocol: 'old' }).error).toMatch('协议版本不一致');
  expect(run([new FakeSheet('导栏', [['序号']])], TASK_ARGV)).toMatchObject({ error: '文档中没有“己排期”或“已排期”工作表', sheets: ['导栏'] });
  expect(run([new FakeSheet('己排期', [['批次', '任务名称']])], TASK_ARGV).error).toMatch('找不到同时包含“任务编号”“任务名称”的表头');
});

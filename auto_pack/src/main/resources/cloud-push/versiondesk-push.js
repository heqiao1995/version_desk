// VersionDesk 云文档推送脚本（AirScript 2.0，文档共享脚本）
// 由 VersionDesk 通过脚本令牌调用，把系统里的记录写进本文档已有的表格：
// - 不新建工作表、不加列、不改表头；表头按名称识别，只写表头里已有的列。
// - 按关键列找到行，只改值不同的单元格；空值不清空单元格。
// - 文档里找不到的记录追加到数据区末尾，格式照抄最后一条记录所在行（合并单元格除外）。
// - dryRun 为 true 时只返回将要做的改动，不写入。
// - aliases 里列出的旧表头也能认出对应列；renameHeaders 为 true 时把旧表头改成新名称（只改这一个表头单元格）。
// 请不要修改本脚本；VersionDesk 升级时会提示重新粘贴。
const PROTOCOL = 'versiondesk-push/2';
const HEADER_ROWS = 10;
const DETAIL_LIMIT = 200;

function text(value) {
  if (value === null || value === undefined) return '';
  return String(value).replace(/\r\n/g, '\n').trim();
}
function keyOf(value) { return text(value).replace(/\s+/g, '').toUpperCase(); }
function headerOf(value) { return text(value).replace(/\s+/g, ''); }

function findSheet(names) {
  const sheets = Application.Worksheets, all = [];
  for (let i = 1; i <= sheets.Count; i++) all.push(sheets.Item(i));
  for (const name of names || []) {
    const wanted = text(name);
    const sheet = all.find(item => text(item.Name) === wanted);
    if (sheet) return { sheet, all };
  }
  return { sheet: null, all };
}

function bounds(sheet) {
  const used = sheet.UsedRange;
  return { lastRow: used.Row + used.Rows.Count - 1, lastColumn: used.Column + used.Columns.Count - 1 };
}

function cell(sheet, row, column) { return sheet.Cells.Item(row, column); }

/** The first row (within the top rows) holding every required header; header text is compared without spaces. */
function findHeader(sheet, required, lastColumn, aliases) {
  for (let row = 1; row <= HEADER_ROWS; row++) {
    const found = {};
    for (let column = 1; column <= lastColumn; column++) {
      const name = headerOf(cell(sheet, row, column).Value2);
      if (name && !(name in found)) found[name] = column;
    }
    // A column is found by its name or, failing that, by one of its older names.
    const columns = {}, via = {};
    for (const [name, column] of Object.entries(found)) columns[name] = column;
    for (const [name, older] of Object.entries(aliases || {})) {
      if (headerOf(name) in found) continue;
      const alias = (older || []).find(item => headerOf(item) in found);
      if (alias) { columns[headerOf(name)] = found[headerOf(alias)];via[headerOf(name)] = { from: text(alias), to: text(name), column: found[headerOf(alias)] }; }
    }
    if (required.every(name => headerOf(name) in columns)) return { row, columns, via };
  }
  return null;
}

function same(before, after) {
  if (typeof after === 'number') return text(before) !== '' && Number(before) === after;
  return text(before) === text(after);
}

/** Text that the sheet would turn into a number, date or formula is written with a leading apostrophe, which keeps it text. */
function written(value) {
  if (typeof value === 'number') return value;
  const value2 = String(value);
  const trimmed = value2.trim();
  if (/^[=+\-@']/.test(trimmed) || (trimmed !== '' && !isNaN(Number(trimmed))) || /^\d{1,4}[-/.年]\d{1,2}([-/.月]\d{1,2})?日?$/.test(trimmed)) return "'" + value2;
  return value2;
}

function rowIsEmpty(sheet, row, lastColumn) {
  for (let column = 1; column <= lastColumn; column++) if (text(cell(sheet, row, column).Value2) !== '') return false;
  return true;
}

function main() {
  const argv = (typeof Context !== 'undefined' && Context.argv) || {};
  if (argv.protocol !== PROTOCOL) return { protocol: PROTOCOL, error: '推送协议版本不一致，请在 VersionDesk 中复制最新的脚本并重新粘贴' };
  const found = findSheet(argv.sheets);
  const sheetNames = found.all.slice(0, 50).map(item => text(item.Name));
  if (!found.sheet) return { protocol: PROTOCOL, error: `文档中没有“${(argv.sheets || []).join('”或“')}”工作表`, sheets: sheetNames };
  const sheet = found.sheet, range = bounds(sheet);
  const required = argv.required || [], header = findHeader(sheet, required, range.lastColumn, argv.aliases);
  if (!header) return { protocol: PROTOCOL, error: `“${sheet.Name}”工作表前 ${HEADER_ROWS} 行中找不到同时包含“${required.join('”“')}”的表头`, sheets: sheetNames };
  const keyColumn = header.columns[headerOf(argv.key)];
  if (!keyColumn) return { protocol: PROTOCOL, error: `“${sheet.Name}”工作表的表头中没有关键列“${argv.key}”` };
  const columns = (argv.columns || []).filter(name => headerOf(name) in header.columns);
  const missing = (argv.columns || []).filter(name => !(headerOf(name) in header.columns));

  // Data rows: below the header, down to the last row that has a value in any required column.
  let lastData = header.row;
  const index = new Map();
  for (let row = header.row + 1; row <= range.lastRow; row++) {
    if (!required.some(name => text(cell(sheet, row, header.columns[headerOf(name)]).Value2) !== '')) continue;
    lastData = row;
    const key = keyOf(cell(sheet, row, keyColumn).Value2);
    if (!key) continue;
    if (!index.has(key)) index.set(key, []);
    index.get(key).push(row);
  }
  const renamed = argv.renameHeaders ? columns.map(name => header.via[headerOf(name)]).filter(Boolean) : [];
  const base = { protocol: PROTOCOL, sheet: text(sheet.Name), headerRow: header.row, missing, renamed, dryRun: Boolean(argv.dryRun) };
  if (argv.action === 'ping') return { ...base, records: [...index.values()].reduce((sum, rows) => sum + rows.length, 0), sheets: sheetNames };
  if (argv.action !== 'push') return { protocol: PROTOCOL, error: `不支持的操作：${argv.action}` };

  const dryRun = Boolean(argv.dryRun);
  if (!dryRun) for (const item of renamed) cell(sheet, header.row, item.column).Value2 = item.to;
  const template = lastData > header.row ? lastData : 0, seen = new Map();
  const updated = [], appended = [], skipped = [];
  let unchanged = 0, updatedCells = 0, updatedRows = 0, appendedRows = 0, next = lastData;
  for (const record of argv.rows || []) {
    const key = keyOf(record[argv.key]);
    if (!key) continue;
    const occurrence = seen.get(key) || 0;seen.set(key, occurrence + 1);
    const existing = (index.get(key) || [])[occurrence];
    if (existing) {
      const changes = [];
      for (const name of columns) {
        const value = record[name];
        if (value === null || value === undefined || text(value) === '') continue;
        const target = cell(sheet, existing, header.columns[headerOf(name)]);
        if (target.MergeCells && (target.MergeArea.Row !== existing || target.MergeArea.Column !== header.columns[headerOf(name)])) { skipped.push({ key: record[argv.key], row: existing, column: name, reason: '合并单元格' });continue; }
        // The key matched without spaces or case, so the key cell is already right.
        if (same(target.Value2, value) || headerOf(name) === headerOf(argv.key)) continue;
        changes.push({ column: name, before: text(target.Value2), after: text(value) });
        if (!dryRun) target.Value2 = written(value);
      }
      if (changes.length) { updatedRows++;updatedCells += changes.length;if (updated.length < DETAIL_LIMIT) updated.push({ key: record[argv.key], row: existing, changes }); }
      else unchanged++;
      continue;
    }
    const row = next + 1;
    if (!dryRun) {
      // A summary row (or anything else) right below the data moves down instead of being overwritten.
      if (row <= range.lastRow && !rowIsEmpty(sheet, row, range.lastColumn)) { sheet.Rows.Item(row).Insert();range.lastRow++; }
      if (template) {
        for (let column = 1; column <= range.lastColumn; column++) {
          const source = cell(sheet, template, column);
          if (source.MergeCells) continue;
          const target = cell(sheet, row, column);
          source.Copy(target);target.ClearContents();
        }
      }
      for (const name of columns) {
        const value = record[name];
        if (value === null || value === undefined || text(value) === '') continue;
        cell(sheet, row, header.columns[headerOf(name)]).Value2 = written(value);
      }
    }
    next = row;
    appendedRows++;if (appended.length < DETAIL_LIMIT) appended.push({ key: record[argv.key], row });
  }
  const duplicates = [...index.entries()].filter(([, rows]) => rows.length > 1).slice(0, 20).map(([key, rows]) => ({ key, rows }));
  return { ...base, updated, updatedRows, updatedCells, appendedRows, appended, unchanged, skipped: skipped.slice(0, DETAIL_LIMIT), duplicates };
}

return main();

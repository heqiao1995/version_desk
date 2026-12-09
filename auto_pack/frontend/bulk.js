// Shared list tools for the version, production task and interface lists: export the filtered rows, update fields
// from an edited sheet (matched by a key column, previewed first), and edit fields of many rows at once.
import { element } from './app-core.js?v=@frontend.asset.version@';
import { attachTaskPicker } from './pickers.js?v=@frontend.asset.version@';

const TASK_SPLIT = /[\s,，、;；]+/;
export function splitTaskNos(value) { return [...new Set(String(value ?? '').split(TASK_SPLIT).map(no => no.trim()).filter(Boolean))]; }

/** Excel stores typed dates as serial numbers and users type 2027/1/8: both become yyyy-MM-dd; other text is kept. */
export function normalizeDate(value) {
  const text = String(value ?? '').trim();
  if (/^\d{5}(\.\d+)?$/.test(text)) {
    const date = new Date(Date.UTC(1899, 11, 30) + Math.floor(Number(text)) * 86400000);
    return date.toISOString().slice(0, 10);
  }
  const match = text.match(/^(\d{4})[/.\-年](\d{1,2})[/.\-月](\d{1,2})日?$/);
  return match ? `${match[1]}-${match[2].padStart(2, '0')}-${match[3].padStart(2, '0')}` : text;
}
function normalize(field, value) {
  const text = String(value ?? '').replace(/\r\n/g, '\n').trim();
  if (field.type === 'date') return normalizeDate(text);
  if (field.type === 'tasks') return splitTaskNos(text).join(', ');
  return text;
}

/**
 * Compares an uploaded table with the list. {@code find(key, cell)} returns the rows a key matches ({@code cell(header)}
 * reads another column of the same sheet row); {@code read(target, field)} is the current text of a field.
 * Empty cells leave a field as it is unless {@code clearEmpty}.
 */
export function planImport(table, { keyHeader, fields, find, read, clearEmpty = false }) {
  const index = new Map();table.headers.forEach((header, at) => { const name = String(header || '').trim();if (name && !index.has(name)) index.set(name, at); });
  if (!index.has(keyHeader)) throw new Error(`表中没有“${keyHeader}”列，无法匹配`);
  const used = fields.filter(field => index.has(field.label));
  const ignored = [...index.keys()].filter(name => name !== keyHeader && !used.some(field => field.label === name));
  const changes = [], unmatched = [], duplicates = [], seen = new Set();let matched = 0;
  for (const { row, values } of table.rows) {
    const cell = header => (index.has(header) ? values[index.get(header)] ?? '' : null);
    const key = String(cell(keyHeader) || '').trim();if (!key) continue;
    const targets = find(key, cell);
    if (!targets.length) { unmatched.push({ row, key });continue; }
    for (const target of targets) {
      if (seen.has(target.id)) { duplicates.push({ row, key });continue; }
      seen.add(target.id);matched++;
      const diffs = [];
      for (const field of used) {
        const after = normalize(field, cell(field.label));if (!after && !clearEmpty) continue;
        const before = normalize(field, read(target, field));if (before !== after) diffs.push({ field, before, after });
      }
      if (diffs.length) changes.push({ target, key, row, diffs });
    }
  }
  return { changes, unmatched, duplicates, ignored, fields: used, matched, unchanged: matched - changes.length };
}

async function postForFile(url, body) {
  const response = await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  if (!response.ok) { let message = '导出失败，请稍后重试';try { const data = await response.json();message = data.message || data.error || message; } catch { /* keep the default */ }throw new Error(message); }
  return response.blob();
}
function save(blob, name) {
  if (typeof URL.createObjectURL !== 'function') return;
  const url = URL.createObjectURL(blob), a = element('a');a.href = url;a.download = name;document.body.append(a);a.click();a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
export async function exportXlsx({ fileName, sheet, headers, rows }) {
  save(await postForFile('/api/workstation/export', { fileName, sheet, headers, rows }), fileName);
}
export async function readSheet(file, key) {
  const body = new FormData();body.append('file', file);
  const response = await fetch(`/api/workstation/sheet?key=${encodeURIComponent(key)}`, { method: 'POST', body });
  let data;try { data = await response.json(); } catch { throw new Error('服务返回异常，请检查服务状态后重试'); }
  if (!response.ok) throw new Error(data.message || data.error || '读取文件失败');
  return data;
}

function make(tag, className, text) { return element(tag, className, text); }
function textButton(text, onClick, name) { const control = make('button', 'secondary-button', text);control.type = 'button';if (name) control.setAttribute('aria-label', name);control.addEventListener('click', onClick);return control; }

/**
 * The tools bar of a list. {@code config}:
 * label, keyHeader, fields: [{key, label, type: text|date|textarea|tasks, merge?(target, mode, list)}],
 * selected() / filtered(): the targets ({id, ...}) checked / matching the filters, exportTable(records): {fileName, sheet, headers, rows} of the given targets,
 * find / read: see planImport, apply(items: [{target, values}]): saves, confirm?(targets): may cancel,
 * run(action): runs an async action with the page's busy state and error notice, clearSelection(), editable(): '' or why not.
 */
export function attachBulkTools(host, config) {
  host.classList.add('ws-bulk');host.replaceChildren();
  const info = make('span', 'ws-bulk-info'), clear = make('button', 'text-button', '清除勾选');clear.type = 'button';
  clear.addEventListener('click', () => { config.clearSelection();refresh(); });
  const exportRecords = records => config.run(async () => { if (!records.length) throw new Error('没有可导出的记录');await exportXlsx(config.exportTable(records)); });
  const exportButton = textButton('导出全部', () => exportRecords(config.filtered()), `导出${config.label}筛选结果`);
  const exportChecked = textButton('导出勾选', () => exportRecords(config.selected()), `导出${config.label}勾选记录`);
  const importButton = textButton('导入更新', () => toggle(importPanel), `导入更新${config.label}`);
  const editButton = textButton('批量修改', () => toggle(editPanel), `批量修改${config.label}`);
  const bar = make('div', 'ws-bulk-bar'), selection = make('span', 'ws-bulk-selection');selection.append(info, clear);
  const actions = make('span', 'ws-bulk-actions');actions.append(exportChecked, exportButton, importButton, editButton);bar.append(selection, actions);

  // ---- batch edit
  const editPanel = make('form', 'ws-bulk-panel');editPanel.hidden = true;editPanel.noValidate = true;editPanel.setAttribute('aria-label', `批量修改${config.label}`);
  const scopeBox = make('div', 'ws-bulk-scope'), scopes = {};
  for (const [value, text] of [['selected', '已勾选'], ['filtered', '筛选结果全部']]) {
    const label = make('label', 'ws-bulk-radio'), radio = document.createElement('input');radio.type = 'radio';radio.name = `${host.id}-scope`;radio.value = value;
    const count = make('span');label.append(radio, make('span', '', text), count);scopes[value] = { radio, count, label };scopeBox.append(label);
    radio.addEventListener('change', refresh);
  }
  const grid = make('div', 'ws-bulk-fields');let controls = [];
  function buildFields() {
    grid.replaceChildren();controls = [];
    for (const field of config.fields()) {
      const box = make('div', 'ws-bulk-field'), check = document.createElement('input');check.type = 'checkbox';check.setAttribute('aria-label', `修改${field.label}`);
      const title = make('label', 'ws-bulk-field-title');title.append(check, make('span', '', field.label));box.append(title);
      let input, picker = null, mode = null;
      if (field.type === 'tasks') {
        mode = document.createElement('select');mode.setAttribute('aria-label', `${field.label}修改方式`);
        for (const [value, text] of [['add', '追加'], ['replace', '替换为'], ['remove', '移除']]) mode.append(new Option(text, value));
        const host = make('div');picker = attachTaskPicker(host, { getTasks: field.getTasks, label: `批量修改的${field.label}` });box.append(mode, host);input = picker.input;
      } else {
        input = document.createElement(field.type === 'textarea' ? 'textarea' : 'input');if (field.type !== 'textarea') input.type = field.type === 'date' ? 'date' : 'text';
        if (field.type === 'textarea') input.rows = 2;input.setAttribute('aria-label', `${field.label}的新值`);input.maxLength = field.maxLength || 500;box.append(input);
      }
      const enable = () => { box.classList.toggle('active', check.checked);input.disabled = !check.checked;if (mode) mode.disabled = !check.checked; };
      check.addEventListener('change', () => { enable();if (check.checked) input.focus(); });enable();
      controls.push({ field, check, input, picker, mode });grid.append(box);
    }
  }
  const editHint = make('p', 'field-hint', '勾选要修改的字段；勾选后留空表示清空该字段。');
  const apply = make('button', 'secondary-button ws-bulk-apply', '应用');apply.type = 'submit';
  const cancelEdit = textButton('取消', () => { editPanel.hidden = true;refresh(); });
  const editActions = make('div', 'ws-actions');editActions.append(apply, cancelEdit);
  editPanel.append(make('h3', '', `批量修改${config.label}`), scopeBox, grid, editHint, editActions);
  editPanel.addEventListener('submit', event => {
    event.preventDefault();
    config.run(async () => {
      const targets = scope() === 'selected' ? config.selected() : config.filtered(), chosen = controls.filter(item => item.check.checked);
      if (!targets.length) throw new Error('没有要修改的记录');if (!chosen.length) throw new Error('请勾选要修改的字段');
      const items = targets.map(target => {
        const values = {};
        for (const { field, input, picker, mode } of chosen) values[field.key] = field.type === 'tasks' ? field.merge(target, mode.value, picker.get()) : normalize(field, input.value);
        return { target, values };
      });
      if (config.confirm && !config.confirm(targets, chosen.map(item => item.field))) return;
      await config.apply(items);editPanel.hidden = true;refresh();
    });
  });

  // ---- import
  const importPanel = make('div', 'ws-bulk-panel');importPanel.hidden = true;importPanel.setAttribute('aria-label', `导入更新${config.label}`);
  const file = document.createElement('input');file.type = 'file';file.accept = '.xlsx';file.setAttribute('aria-label', `选择要导入的${config.label}表`);
  const clearEmpty = document.createElement('input');clearEmpty.type = 'checkbox';const clearLabel = make('label', 'ws-bulk-check');clearLabel.append(clearEmpty, make('span', '', '空单元格清空字段（默认保留原值）'));
  const previewButton = textButton('预览变更', () => config.run(preview), `预览导入的${config.label}变更`);previewButton.disabled = true;
  file.addEventListener('change', () => { previewButton.disabled = !file.files.length;plan = null;renderPlan(); });
  clearEmpty.addEventListener('change', () => { if (table) config.run(async () => { plan = makePlan();renderPlan(); }); });
  const importHint = make('p', 'field-hint');
  const result = make('div', 'ws-bulk-preview');
  const importRow = make('div', 'ws-bulk-import-row');importRow.append(file, clearLabel, previewButton);
  importPanel.append(make('h3', '', `导入更新${config.label}`), importHint, importRow, result);
  let table = null, plan = null;
  function makePlan() { return planImport(table, { keyHeader: config.keyHeader, fields: config.fields(), find: config.find, read: config.read, clearEmpty: clearEmpty.checked }); }
  async function preview() { table = await readSheet(file.files[0], config.keyHeader);plan = makePlan();renderPlan(); }
  function renderPlan() {
    result.replaceChildren();if (!plan) return;
    const fieldCount = plan.changes.reduce((sum, change) => sum + change.diffs.length, 0);
    result.append(make('p', 'ws-bulk-summary', `匹配 ${plan.matched} 条：${plan.changes.length} 条有变更（共 ${fieldCount} 处），${plan.unchanged} 条无变化。更新的列：${plan.fields.map(field => field.label).join('、') || '无'}。`));
    const issues = make('ul', 'ws-issues');
    if (plan.unmatched.length) issues.append(make('li', '', `${plan.unmatched.length} 行没有找到对应的记录，将被忽略：${plan.unmatched.slice(0, 8).map(item => `第 ${item.row} 行 ${item.key}`).join('、')}${plan.unmatched.length > 8 ? ' 等' : ''}`));
    if (plan.duplicates.length) issues.append(make('li', '', `${plan.duplicates.length} 行与前面的行重复，只按第一次出现的行更新：${plan.duplicates.slice(0, 8).map(item => `第 ${item.row} 行 ${item.key}`).join('、')}`));
    if (plan.ignored.length) issues.append(make('li', '', `这些列不能导入修改，已忽略：${plan.ignored.join('、')}`));
    if (issues.children.length) result.append(issues);
    if (plan.changes.length) {
      const scroll = make('div', 'ws-table-scroll ws-bulk-diff'), diff = make('table', 'ws-table'), head = make('tr'), body = make('tbody');
      for (const text of [config.keyHeader, '字段', '原值', '新值']) head.append(make('th', '', text));
      const thead = make('thead');thead.append(head);diff.append(thead, body);
      let shown = 0;
      for (const change of plan.changes) for (const item of change.diffs) {
        if (shown++ >= 200) break;
        const row = make('tr');for (const [value, className] of [[change.target.label || change.key, ''], [item.field.label, ''], [item.before || '（空）', item.before ? 'ws-bulk-before' : 'ws-bulk-before empty'], [item.after || '（清空）', 'ws-bulk-after']]) { const td = make('td', className, value);td.title = value;row.append(td); }
        body.append(row);
      }
      scroll.append(diff);result.append(scroll);
      if (fieldCount > 200) result.append(make('p', 'field-hint', `只列出前 200 处，另有 ${fieldCount - 200} 处。`));
    }
    const confirm = textButton(`确认更新 ${plan.changes.length} 条`, () => config.run(async () => {
      const items = plan.changes.map(change => ({ target: change.target, values: Object.fromEntries(change.diffs.map(item => [item.field.key, item.field.type === 'tasks' ? splitTaskNos(item.after) : item.after])) }));
      if (config.confirm && !config.confirm(items.map(item => item.target), plan.fields)) return;
      await config.apply(items);file.value = '';table = null;plan = null;previewButton.disabled = true;importPanel.hidden = true;renderPlan();refresh();
    }), `确认导入更新${config.label}`);
    confirm.disabled = !plan.changes.length;
    const cancel = textButton('取消', () => { plan = null;table = null;file.value = '';previewButton.disabled = true;renderPlan(); });
    const buttons = make('div', 'ws-actions');buttons.append(confirm, cancel);result.append(buttons);
  }

  function scope() { return scopes.selected.radio.checked ? 'selected' : 'filtered'; }
  function toggle(panel) {
    const open = panel.hidden;editPanel.hidden = true;importPanel.hidden = true;panel.hidden = !open;
    if (open && panel === editPanel) { buildFields();(config.selected().length ? scopes.selected : scopes.filtered).radio.checked = true; }
    refresh();
  }
  function refresh() {
    const selected = config.selected().length, filtered = config.filtered().length, reason = config.editable ? config.editable() : '';
    info.textContent = selected ? `已勾选 ${selected} 条` : `筛选结果 ${filtered} 条`;clear.hidden = !selected;
    exportButton.textContent = `导出全部 ${filtered} 条`;exportChecked.textContent = `导出勾选 ${selected} 条`;exportChecked.hidden = !selected;
    for (const control of [importButton, editButton]) { control.disabled = Boolean(reason);control.title = reason; }
    if (reason) { editPanel.hidden = true;importPanel.hidden = true; }
    scopes.selected.count.textContent = ` ${selected} 条`;scopes.filtered.count.textContent = ` ${filtered} 条`;
    scopes.selected.radio.disabled = !selected;if (!selected && scopes.selected.radio.checked) scopes.filtered.radio.checked = true;
    const targets = scope() === 'selected' ? selected : filtered;apply.textContent = `应用到 ${targets} 条`;
    importHint.textContent = `按“${config.keyHeader}”列匹配，只更新表中有的列：${config.fields().map(field => field.label).join('、')}。可以先导出筛选结果，修改后再导入。`;
  }
  host.append(bar, editPanel, importPanel);refresh();
  return { refresh, panels: { edit: editPanel, import: importPanel } };
}

/** A header checkbox for the rows on the current page, and one per row. {@code ids} are the page's row ids. */
export function selectAllBox(selected, ids, onChange, label) {
  const box = document.createElement('input');box.type = 'checkbox';box.setAttribute('aria-label', label);
  const chosen = ids.filter(id => selected.has(id)).length;box.checked = ids.length > 0 && chosen === ids.length;box.indeterminate = chosen > 0 && chosen < ids.length;box.disabled = !ids.length;
  box.addEventListener('change', () => { for (const id of ids) if (box.checked) selected.add(id);else selected.delete(id);onChange(); });
  return box;
}
export function rowBox(selected, id, onChange, label) {
  const box = document.createElement('input');box.type = 'checkbox';box.checked = selected.has(id);box.setAttribute('aria-label', label);
  box.addEventListener('change', () => { if (box.checked) selected.add(id);else selected.delete(id);onChange(); });
  return box;
}

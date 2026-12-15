// Shared list tools for the version, production task and interface lists: export the filtered rows, update fields
// from an edited sheet (matched by a key column, previewed first), and edit fields of many rows at once.
import { $, element } from './app-core.js?v=@frontend.asset.version@';
import { attachCombobox, attachDateInput, attachTaskPicker } from './pickers.js?v=@frontend.asset.version@';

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
 * Empty cells leave a field as it is unless {@code clearEmpty}. With recordKey, each sheet row must resolve to one
 * target. Rows referencing the same record may update different fields or agree on the same new value.
 */
export function planImport(table, { keyHeader, fields, find, read, clearEmpty = false, begin, recordKey }) {
  begin?.();
  const index = new Map();
  table.headers.forEach((header, at) => {
    const name = String(header || '').trim();
    if (recordKey && name && index.has(name)) throw new Error(`表中有重复的“${name}”列，请核对表头`);
    if (name && !index.has(name)) index.set(name, at);
  });
  if (!index.has(keyHeader)) throw new Error(`表中没有“${keyHeader}”列，无法匹配`);
  // The key column only finds the row (compared without case or spaces); it is not a field to update.
  const used = fields.filter(field => index.has(field.label) && field.label !== keyHeader);
  const ignored = [...index.keys()].filter(name => name !== keyHeader && !used.some(field => field.label === name));
  const records = new Map(), unmatched = [], duplicates = [], ambiguous = [], conflicts = [];
  for (const { row, values } of table.rows) {
    const cell = header => (index.has(header) ? values[index.get(header)] ?? '' : null);
    const key = String(cell(keyHeader) ?? '').trim();
    if (!key) {
      if (recordKey) unmatched.push({ row, key: `缺少${keyHeader}` });
      continue;
    }
    const targets = find(key, cell);
    if (!targets.length) { unmatched.push({ row, key });continue; }
    if (recordKey && targets.length > 1) { ambiguous.push({ row, key });continue; }
    for (const target of targets) {
      const id = recordKey ? recordKey(target) : target.id;
      if (!recordKey && records.has(id)) { duplicates.push({ row, key });continue; }
      if (!records.has(id)) records.set(id, { target, key, row, diffs: [] });
      const change = records.get(id);
      for (const field of used) {
        const after = normalize(field, cell(field.label));if (!after && !clearEmpty) continue;
        const before = normalize(field, read(target, field));
        if (before === after) continue;
        const prior = recordKey && change.diffs.find(diff => diff.field.key === field.key);
        if (!prior) {
          // Use the first edited association as the representative, even if earlier rows referenced the same ID.
          if (!change.diffs.length) Object.assign(change, { target, key, row });
          change.diffs.push({ field, before, after, row });
        }
        else if (prior.after !== after) conflicts.push({ row, previousRow: prior.row, key, field: field.label });
      }
    }
  }
  const changes = [...records.values()].filter(change => change.diffs.length);
  return { changes, unmatched, duplicates, ambiguous, conflicts, ignored, fields: used, matched: records.size, unchanged: records.size - changes.length };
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
/** Posts {@code body} and saves the file the service returns, named as the service names it. */
export async function downloadFile(url, body, fallbackName) {
  const response = await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  if (!response.ok) { let message = '下载失败，请稍后重试';try { const data = await response.json();message = data.message || data.error || message; } catch { /* keep the default */ }throw new Error(message); }
  const header = response.headers?.get?.('Content-Disposition') || '', encoded = /filename\*=UTF-8''([^;]+)/i.exec(header), plain = /filename="?([^";]+)"?/i.exec(header);
  let name = fallbackName;try { name = encoded ? decodeURIComponent(encoded[1]) : plain ? plain[1] : fallbackName; } catch { /* keep the fallback */ }
  save(await response.blob(), name);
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
 * label, keyHeader, fields: [{key, label, type: text|date|textarea|tasks|select, options?: [[value, text]], merge?(target, mode, list)}],
 * selected() / filtered(): the targets ({id, ...}) checked / matching the filters, exportTable(records): {fileName, sheet, headers, rows} of the given targets,
 * push?(records): replaces the export buttons with 推送到云文档 for the filtered or checked targets,
 * find / read: see planImport (begin?(): called before each comparison, e.g. to forget which rows a list has matched), apply(items: [{target, values}]): saves, confirm?(targets): may cancel,
 * run(action): runs an async action with the page's busy state and error notice, clearSelection(), editable(): '' or why not,
 * actions?: [{text(count), name, run(targets), always?}]: more buttons for the checked rows, shown while rows are checked (always: shown all the time),
 * create?: {fields(): [{key, label, type: text|textarea|select, options?, required?, list?: [text]}], apply(values)}: a form that adds a record.
 * create.reference?: {options(): [{label, row}], read(row, field), hint}: copy fields to the draft (undefined leaves a field alone).
 * single?: {apply(target, values), canEdit?(target), hint?(target)}: edit one record, with optional eligibility and contextual help.
 */
export function attachBulkTools(host, config) {
  host.classList.add('ws-bulk');host.replaceChildren();
  const info = make('span', 'ws-bulk-info'), clear = make('button', 'text-button', '清除勾选');clear.type = 'button';
  clear.addEventListener('click', () => { config.clearSelection();refresh(); });
  // Lists whose original document takes pushes do not export: the cloud document is the shared copy.
  const pushing = typeof config.push === 'function', verb = pushing ? '推送' : '导出';
  const exportRecords = records => config.run(async () => {
    if (!records.length) throw new Error(`没有可${verb}的记录`);
    if (pushing) await config.push(records);else await exportXlsx(config.exportTable(records));
  });
  const exportButton = textButton(`${verb}全部`, () => exportRecords(config.filtered()), pushing ? `推送${config.label}筛选结果到云文档` : `导出${config.label}筛选结果`);
  const exportChecked = textButton(`${verb}勾选`, () => exportRecords(config.selected()), pushing ? `推送${config.label}勾选记录到云文档` : `导出${config.label}勾选记录`);
  const importButton = textButton('导入更新', () => toggle(importPanel), `导入更新${config.label}`);
  const editButton = textButton('批量修改', () => toggle(editPanel), `批量修改${config.label}`);
  const bar = make('div', 'ws-bulk-bar'), selection = make('span', 'ws-bulk-selection');selection.append(info, clear);
  const extra = (config.actions || []).map(action => ({ action, control: textButton('', () => {
    if (action.available?.() !== false) config.run(() => action.run(config.selected()));
  }, action.name) }));
  const createButton = config.create ? textButton('新增', () => toggle(createPanel), `新增${config.label}`) : null;
  const actions = make('span', 'ws-bulk-actions');
  actions.append(...extra.filter(item => item.action.always).map(item => item.control), ...(createButton ? [createButton] : []), ...extra.filter(item => !item.action.always).map(item => item.control), exportChecked, exportButton, importButton, editButton);bar.append(selection, actions);

  // ---- add a record
  const createPanel = make('form', 'ws-bulk-panel');createPanel.hidden = true;createPanel.noValidate = true;createPanel.setAttribute('aria-label', `新增${config.label}`);
  const createGrid = make('div', 'ws-bulk-fields');let createControls = [];
  function buildRecordFields(grid, fields, target) {
    grid.replaceChildren();
    return fields.map((field, index) => {
      const box = make('div', 'ws-bulk-field active'), title = make('label', 'ws-bulk-field-title');title.append(make('span', '', field.required ? `${field.label} *` : field.label));box.append(title);
      let input;
      if (field.type === 'select') { input = document.createElement('select');for (const [value, text] of field.options) input.append(new Option(text, value)); }
      else { input = document.createElement(field.type === 'textarea' ? 'textarea' : 'input');if (field.type === 'textarea') input.rows = 2;else input.type = 'text';input.maxLength = field.maxLength || 500; }
      input.id = `${host.id}-${target ? 'single' : 'new'}-${index}`;title.htmlFor = input.id;
      input.setAttribute('aria-label', target ? field.label : `新增的${field.label}`);
      if (field.list) { const list = document.createElement('datalist');list.id = `${input.id}-options`;for (const text of field.list) list.append(new Option(text));input.setAttribute('list', list.id);box.append(list); }
      if (target) input.value = config.read(target, field);
      box.append(input);grid.append(box);
      return { field, input, original: normalize(field, input.value) };
    });
  }
  const createApply = make('button', 'secondary-button ws-bulk-apply', `新增${config.label}`);createApply.type = 'submit';
  const createCancel = textButton('取消', () => { createPanel.hidden = true;refresh(); });
  const createActions = make('div', 'ws-actions');createActions.append(createApply, createCancel);
  createPanel.append(make('h3', '', `新增${config.label}`));
  const reference = config.create?.reference;
  let resetReference;
  if (reference) {
    const choices = new Map(), block = make('div', 'ws-bulk-reference');
    const label = make('label', 'ws-bulk-field-title', '参考历史记录'), search = make('input');
    search.type = 'text';search.id = `${host.id}-new-reference`;search.placeholder = '输入文件类型、名称或系统';search.autocomplete = 'off';label.htmlFor = search.id;
    const selected = make('span', 'field-hint');selected.setAttribute('role', 'status');
    const fill = textButton('带入字段', () => {
      const row = choices.get(search.value);
      if (!row) return;
      for (const { field, input } of createControls) {
        const value = reference.read(row, field);
        if (value !== undefined) input.value = value;
      }
      selected.textContent = '已带入字段，请核对后保存。';
    });
    const controls = make('div', 'ws-bulk-reference-controls');controls.append(search, fill);
    const hint = make('p', 'field-hint');hint.id = `${search.id}-hint`;search.setAttribute('aria-describedby', hint.id);
    block.append(label, controls, hint, selected);createPanel.append(block);
    const picker = attachCombobox(search, () => [...choices.keys()], '参考记录');
    search.addEventListener('input', () => { fill.disabled = !choices.has(search.value); });
    search.addEventListener('keydown', event => { if (event.key === 'Enter') event.preventDefault(); });
    resetReference = () => {
      choices.clear();
      for (const { label, row } of reference.options()) {
        let name = label, suffix = 2;
        while (choices.has(name)) { name = `${label}（${suffix++}）`; }
        choices.set(name, row);
      }
      picker.close();search.value = '';fill.disabled = true;selected.textContent = '';hint.textContent = reference.hint;block.hidden = !choices.size;
    };
  }
  createPanel.append(createGrid, make('p', 'field-hint', '带 * 的必填，其余留空即可。'), createActions);
  createPanel.addEventListener('submit', event => {
    event.preventDefault();
    if (config.create?.available?.() === false) return;
    config.run(async () => {
      const values = {};
      for (const { field, input } of createControls) {
        const value = normalize(field, input.value);
        if (field.required && !value) throw new Error(`请填写${field.label}`);
        if (value || field.required) values[field.key] = value;
      }
      if (!Object.keys(values).length) throw new Error('请至少填写一个字段');
      await config.create.apply(values);createPanel.hidden = true;refresh();
    });
  });

  const singlePanel = config.single && make('form', 'ws-bulk-panel ws-single-edit');
  const singleTitle = singlePanel && make('h3'), singleGrid = singlePanel && make('div', 'ws-bulk-fields');
  const singleHint = singlePanel && make('p', 'field-hint');
  let editTarget = null, singleControls = [];
  function closeSingle() {
    if (!singlePanel) return;
    singlePanel.hidden = true;editTarget = null;singleControls = [];
  }
  function canEditOne(target) {
    if (!singlePanel || (config.canEdit && !config.canEdit(target))) return false;
    return config.single.canEdit ? config.single.canEdit(target) : !config.editable?.();
  }
  function editOne(target) {
    if (!canEditOne(target)) return;
    editPanel.hidden = importPanel.hidden = createPanel.hidden = true;
    editTarget = target;
    singleTitle.textContent = `编辑${config.label} ${target.label || target.id}`;
    singleHint.textContent = config.single.hint?.(target) || '';
    singleHint.hidden = !singleHint.textContent;
    singleControls = buildRecordFields(singleGrid, config.fields(), target);
    singlePanel.hidden = false;
    singlePanel.scrollIntoView?.({ block: 'nearest' });
    singleControls[0]?.input.focus({ preventScroll: true });
  }
  if (singlePanel) {
    singlePanel.hidden = true;singlePanel.setAttribute('aria-label', `单条编辑${config.label}`);
    const save = make('button', 'secondary-button ws-bulk-apply', '保存');save.type = 'submit';
    const actions = make('div', 'ws-actions');actions.append(save, textButton('取消', closeSingle));
    singlePanel.append(singleTitle, singleHint, singleGrid, actions);
    singlePanel.addEventListener('submit', event => {
      event.preventDefault();
      config.run(async () => {
        if (!editTarget) return;
        const values = {};
        for (const { field, input, original } of singleControls) {
          const value = normalize(field, input.value);
          if (value !== original) values[field.key] = value;
        }
        if (!Object.keys(values).length) { closeSingle();return; }
        await config.single.apply(editTarget, values);
        closeSingle();
      });
    });
  }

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
      } else if (field.type === 'select') {
        input = document.createElement('select');input.setAttribute('aria-label', `${field.label}的新值`);
        for (const [value, text] of field.options) input.append(new Option(text, value));box.append(input);
      } else {
        input = document.createElement(field.type === 'textarea' ? 'textarea' : 'input');if (field.type !== 'textarea') input.type = field.type === 'date' ? 'date' : 'text';
        if (input.type === 'date') attachDateInput(input);
        if (field.type === 'textarea') input.rows = 2;input.setAttribute('aria-label', `${field.label}的新值`);input.maxLength = field.maxLength || 500;box.append(input);
      }
      const enable = () => { box.classList.toggle('active', check.checked);input.disabled = !check.checked;if (mode) mode.disabled = !check.checked; };
      check.addEventListener('change', () => { enable();if (check.checked) input.focus(); });enable();
      controls.push({ field, check, input, picker, mode });grid.append(box);
    }
  }
  const editHint = make('p', 'field-hint', '只修改勾选的字段，未勾选的字段保持不变；勾选后留空表示清空该字段。');
  const apply = make('button', 'secondary-button ws-bulk-apply', '应用');apply.type = 'submit';
  const cancelEdit = textButton('取消', () => { editPanel.hidden = true;refresh(); });
  const editActions = make('div', 'ws-actions');editActions.append(apply, cancelEdit);
  editPanel.append(make('h3', '', `批量修改${config.label}`), scopeBox, grid, editHint, editActions);
  editPanel.addEventListener('submit', event => {
    event.preventDefault();
    config.run(async () => {
      const targets = scope() === 'selected' ? config.selected() : editableFiltered(), chosen = controls.filter(item => item.check.checked);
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
  file.addEventListener('change', () => { previewButton.disabled = !file.files.length;table = null;plan = null;renderPlan(); });
  clearEmpty.addEventListener('change', () => { if (table) config.run(makePlan); });
  const importHint = make('p', 'field-hint');
  const result = make('div', 'ws-bulk-preview');
  const importRow = make('div', 'ws-bulk-import-row');importRow.append(file, clearLabel, previewButton);
  importPanel.append(make('h3', '', `导入更新${config.label}`), importHint, importRow, result);
  let table = null, plan = null;
  function resetImport() {
    plan = null;table = null;file.value = '';previewButton.disabled = true;clearEmpty.checked = false;renderPlan();
  }
  function makePlan() {
    plan = null;renderPlan();
    plan = planImport(table, { keyHeader: config.keyHeader, fields: config.fields(), find: config.find, read: config.read,
      clearEmpty: clearEmpty.checked, begin: config.begin, ...config.importOptions?.() });
    plan.revision = config.revision?.();
    renderPlan();
  }
  async function preview() {
    const source = file.files[0], keyHeader = config.keyHeader;
    plan = null;table = null;renderPlan();
    const sheet = await readSheet(source, keyHeader);
    if (file.files[0] !== source || config.keyHeader !== keyHeader) return;
    table = sheet;makePlan();
  }
  function renderPlan() {
    result.replaceChildren();if (!plan) return;
    const fieldCount = plan.changes.reduce((sum, change) => sum + change.diffs.length, 0);
    result.append(make('p', 'ws-bulk-summary', `匹配 ${plan.matched} 条：${plan.changes.length} 条有变更（共 ${fieldCount} 处），${plan.unchanged} 条无变化。更新的列：${plan.fields.map(field => field.label).join('、') || '无'}。`));
    const issues = make('ul', 'ws-issues');
    if (plan.unmatched.length) issues.append(make('li', '', `${plan.unmatched.length} 行没有找到对应的记录，将被忽略：${plan.unmatched.slice(0, 8).map(item => `第 ${item.row} 行 ${item.key}`).join('、')}${plan.unmatched.length > 8 ? ' 等' : ''}`));
    if (plan.duplicates.length) issues.append(make('li', '', `${plan.duplicates.length} 行与前面的行重复，只按第一次出现的行更新：${plan.duplicates.slice(0, 8).map(item => `第 ${item.row} 行 ${item.key}`).join('、')}`));
    if (plan.ambiguous.length) issues.append(make('li', '', `${plan.ambiguous.length} 行匹配多条记录，将跳过。请重新导出清单以补齐定位信息：${plan.ambiguous.slice(0, 8).map(item => `第 ${item.row} 行 ${item.key}`).join('、')}`));
    if (plan.conflicts.length) issues.append(make('li', '', `以下行对同一字段填写了不同的新值，请修改表格后重新预览：${plan.conflicts.slice(0, 8).map(item => `第 ${item.previousRow}、${item.row} 行 ${item.key} 的“${item.field}”`).join('、')}`));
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
      if (!plan || plan.conflicts.length) return;
      if (plan.revision !== config.revision?.()) throw new Error('清单已更新，请重新预览变更后再确认');
      const items = plan.changes.map(change => ({ target: change.target, values: Object.fromEntries(change.diffs.map(item => [item.field.key, item.field.type === 'tasks' ? splitTaskNos(item.after) : item.after])) }));
      if (config.confirm && !config.confirm(items.map(item => item.target), plan.fields)) return;
      await config.apply(items);file.value = '';table = null;plan = null;previewButton.disabled = true;importPanel.hidden = true;renderPlan();refresh();
    }), `确认导入更新${config.label}`);
    confirm.disabled = !plan.changes.length || Boolean(plan.conflicts.length);
    const cancel = textButton('取消', resetImport);
    const buttons = make('div', 'ws-actions');buttons.append(confirm, cancel);result.append(buttons);
  }

  function scope() { return scopes.selected.radio.checked ? 'selected' : 'filtered'; }
  function editableFiltered() {
    const records = config.filtered();
    return config.canEdit ? records.filter(config.canEdit) : records;
  }
  function toggle(panel) {
    if (panel === createPanel && config.create?.available?.() === false) return;
    const open = panel.hidden;editPanel.hidden = true;importPanel.hidden = true;createPanel.hidden = true;closeSingle();panel.hidden = !open;
    if (open && panel === createPanel) {
      createControls = buildRecordFields(createGrid, config.create.fields());resetReference?.();
    }
    if (open && panel === editPanel) { buildFields();(config.selected().length ? scopes.selected : scopes.filtered).radio.checked = true; }
    refresh();
  }
  function refresh() {
    const selected = config.selected().length, filtered = config.filtered().length, reason = config.editable ? config.editable() : '';
    info.textContent = selected ? `已勾选 ${selected} 条` : `筛选结果 ${filtered} 条`;clear.hidden = !selected;
    exportButton.textContent = pushing ? `推送全部 ${filtered} 条到云文档` : `导出全部 ${filtered} 条`;
    exportChecked.textContent = pushing ? `推送勾选 ${selected} 条到云文档` : `导出勾选 ${selected} 条`;exportChecked.hidden = !selected;
    for (const { action, control } of extra) {
      control.textContent = action.text(selected);
      const unavailable = action.available?.() === false;
      if (action.available) control.disabled = unavailable;
      control.hidden = unavailable || (!action.always && !selected);
    }
    for (const control of [importButton, editButton, ...(createButton ? [createButton] : [])]) { control.disabled = Boolean(reason);control.title = reason; }
    if (createButton) {
      createButton.hidden = config.create.available?.() === false;
      if (createButton.hidden) { createButton.disabled = true;createPanel.hidden = true; }
    }
    if (reason) { editPanel.hidden = true;importPanel.hidden = true;createPanel.hidden = true; }
    if (editTarget && !canEditOne(editTarget)) closeSingle();
    const filteredEditable = editableFiltered().length;
    scopes.selected.count.textContent = ` ${selected} 条`;scopes.filtered.count.textContent = ` ${filteredEditable} 条`;
    scopes.selected.radio.disabled = !selected;if (!selected && scopes.selected.radio.checked) scopes.filtered.radio.checked = true;
    const targets = scope() === 'selected' ? selected : filteredEditable;apply.textContent = `应用到 ${targets} 条`;
    importHint.textContent = config.importHint?.() || `按“${config.keyHeader}”列匹配，只更新表中有的列：${config.fields().map(field => field.label).join('、')}。可以先导出筛选结果，修改后再导入。`;
  }
  host.append(bar, editPanel, importPanel, createPanel);
  if (singlePanel) host.append(singlePanel);
  refresh();
  return {
    refresh, editOne,
    reset() { editPanel.hidden = importPanel.hidden = createPanel.hidden = true;resetImport();closeSingle(); },
    panels: { edit: editPanel, import: importPanel, create: createPanel }
  };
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

// Page controls of a list: count, page size, previous / next, page numbers with gaps, and a page to jump to.
export function attachPager(prefix, what, { get, set, render }) {
  let pages = 1;
  const go = page => { if (!Number.isInteger(page)) return;set({ page: Math.max(0, page) });render();$(`${prefix}-records`).closest('.ws-table-scroll').scrollTop = 0; };
  $(`${prefix}-prev`).addEventListener('click', () => go(get().page - 1));
  $(`${prefix}-next`).addEventListener('click', () => go(get().page + 1));
  $(`${prefix}-page-numbers`).addEventListener('click', event => {
    const control = event.target.closest('button[data-page]');if (!control) return;
    go(Number(control.dataset.page));$(`${prefix}-page-numbers`).querySelector('[aria-current="page"]')?.focus();
  });
  $(`${prefix}-page-size`).addEventListener('change', () => { const size = Number($(`${prefix}-page-size`).value);if (![20, 50, 100].includes(size)) return;set({ size, page: 0 });render(); });
  const jump = () => { const value = $(`${prefix}-page-input`).value.trim(), page = Number(value);if (!value || !Number.isInteger(page)) { $(`${prefix}-page-input`).value = String(get().page + 1);return; }go(page - 1); };
  $(`${prefix}-page-go`).addEventListener('click', jump);
  $(`${prefix}-page-input`).addEventListener('keydown', event => { if (event.key === 'Enter') { event.preventDefault();jump(); } });
  return {
    // Clamps the page to the list and returns the rows to show.
    slice(records) {
      const { size } = get();pages = Math.max(1, Math.ceil(records.length / size));set({ page: Math.max(0, Math.min(get().page, pages - 1)) });
      const { page } = get();return records.slice(page * size, (page + 1) * size);
    },
    draw(total) {
      const { page, size } = get();
      $(`${prefix}-count`).textContent = total ? `当前 ${page * size + 1}-${Math.min((page + 1) * size, total)} 条 · 共 ${total} 条 · 第 ${page + 1} / ${pages} 页` : `暂无${what}`;
      $(`${prefix}-prev`).disabled = page === 0;$(`${prefix}-next`).disabled = page >= pages - 1;$(`${prefix}-page-size`).value = String(size);
      const input = $(`${prefix}-page-input`);input.value = String(page + 1);input.max = String(pages);input.disabled = pages < 2;$(`${prefix}-page-go`).disabled = pages < 2;
      const box = $(`${prefix}-page-numbers`);box.replaceChildren();if (!total) return;
      const visible = [...new Set([0, pages - 1, page - 1, page, page + 1].filter(item => item >= 0 && item < pages))].sort((x, y) => x - y);
      const add = item => {
        const control = element('button', 'secondary-button ws-page-number', String(item + 1));control.type = 'button';control.dataset.page = item;
        control.setAttribute('aria-label', `${what}第 ${item + 1} 页`);if (item === page) control.setAttribute('aria-current', 'page');box.append(control);
      };
      for (let index = 0; index < visible.length; index++) {
        const previous = visible[index - 1], item = visible[index];
        if (index && item - previous === 2) add(previous + 1);
        else if (index && item - previous > 2) { const gap = element('span', 'ws-page-gap', '…');gap.setAttribute('aria-hidden', 'true');box.append(gap); }
        add(item);
      }
    },
  };
}

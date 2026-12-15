// File gateway interface list on the interface summary page (modules FILEGD 国内 / FILEGO 海外): the 申请明细 and 涉及系统
// sheets of the BPS file gateway workbook as tabs (FILEGD: 批转联订阅清单, 申请明细, 涉及系统; FILEGO: 申请明细, 涉及系统), with filters, paging, export, import-update,
// batch edit, add and delete of the rows, and a sync from the file set on the 文档路径 page. Rows struck through in the
// workbook are marked deleted; deleting a row marks it deleted too.
import { $, element, requestJson as api } from './app-core.js?v=@frontend.asset.version@';
import { attachBulkTools, attachPager, selectAllBox, rowBox } from './bulk.js?v=@frontend.asset.version@';

const DELETED = '_deleted';

/** {@code act(action)} runs an action with the page's busy state and error notice; {@code notice(text)} shows a message. */
export function createGatewayPage({ act, notice }) {
  const state = { module: null, data: null, sheet: '', selected: new Set(), filtered: [], page: 0, size: 20, preview: null, matched: new Set(), filterKey: '' };
  const base = () => `/api/workstation/gateway/${encodeURIComponent(state.module)}`;
  const date = value => (value ? new Date(value).toLocaleString() : '—');
  const today = () => new Date().toISOString().slice(0, 10);
  const td = (row, value, className) => { const cell = element('td', className || '');if (value instanceof Node) cell.append(value);else { cell.textContent = value ?? '';if (value) cell.title = value; }row.append(cell);return cell; };

  function sheet() { return state.data?.sheets.find(item => item.key === state.sheet) || state.data?.sheets[0] || null; }
  function record(id) { return sheet()?.rows.find(row => row.id === id); }

  /** Shows the list of a module; switching modules starts on the first tab with no filters, selection or pending import. */
  async function load(module) {
    bulk.reset();
    if (module !== state.module) {
      state.module = module;state.sheet = '';state.selected.clear();state.page = 0;clearFilters();clearPreview();
    }
    state.data = await api(base());render();
  }

  // ---- filters
  /** The filters of a sheet; a list stored before the filters were kept gets its system, batch and status columns. */
  function filtersOf(current) {
    if (current.filters?.length) return current.filters;
    return [['订阅系统', current.systemColumn], ['批次', current.batchColumn], ['状态', current.statusColumn]].filter(([, column]) => column).map(([label, column]) => ({ label, column }));
  }
  /** The column an uploaded sheet is matched by: the stored one, or for a list stored before it was kept the interface name (else the first key). */
  const matchOf = current => current?.matchColumn || current?.keyColumns?.find(column => column.includes('英文名称')) || current?.keyColumns?.[0] || '';
  const selects = () => [...$('gateway-filter-fields').querySelectorAll('select')];
  /** Builds the drop-downs of the sheet (once per sheet) and lists the values of each column, keeping a choice that is still valid. */
  function renderFilters(current) {
    const box = $('gateway-filter-fields'), list = filtersOf(current), key = `${state.module}|${current.key}`;
    if (state.filterKey !== key) {
      state.filterKey = key;box.replaceChildren();
      list.forEach((filter, index) => {
        const label = element('label', '', filter.label), select = element('select');select.id = `gateway-filter-${index}`;select.dataset.column = filter.column;select.setAttribute('aria-label', filter.label);
        select.addEventListener('change', () => { state.page = 0;render(); });label.append(select);box.append(label);
      });
    }
    selects().forEach((select, index) => {
      const values = distinct(current.rows, select.dataset.column), chosen = select.value;
      select.replaceChildren(new Option(`全部${list[index].label}`, ''));for (const value of values) select.append(new Option(value, value));
      select.value = values.includes(chosen) ? chosen : '';
    });
  }
  function distinct(rows, column) {
    if (!column) return [];
    return [...new Set(rows.map(row => String(row.values[column] ?? '').trim()).filter(Boolean))].sort((a, b) => a.localeCompare(b, 'zh-CN', { numeric: true }));
  }
  function filterRows(current) {
    const chosen = selects().filter(select => select.value).map(select => [select.dataset.column, select.value]);
    const showDeleted = $('gateway-deleted-filter').checked, keyword = $('gateway-keyword').value.trim().toLowerCase();
    return current.rows.filter(row => {
      for (const [column, value] of chosen) if (String(row.values[column] ?? '').trim() !== value) return false;
      if (row.deleted && !showDeleted) return false;
      return !keyword || Object.values(row.values).some(value => String(value).toLowerCase().includes(keyword));
    });
  }
  function clearFilters() { for (const select of selects()) select.value = '';$('gateway-keyword').value = '';$('gateway-deleted-filter').checked = false; }

  // ---- rendering
  function renderTabs() {
    const tabs = $('gateway-views');tabs.replaceChildren();
    for (const item of state.data?.sheets || []) {
      const tab = element('button', '', `${item.title}`);tab.type = 'button';tab.id = `gateway-view-${item.key}`;tab.dataset.sheet = item.key;
      tab.setAttribute('role', 'tab');tab.setAttribute('aria-controls', 'gateway-results');
      const active = item.key === sheet().key;tab.setAttribute('aria-selected', String(active));tab.tabIndex = active ? 0 : -1;
      tab.addEventListener('click', () => select(item.key));tabs.append(tab);
    }
  }
  function select(key, focus = false) {
    if (state.sheet === key) return;
    bulk.reset();
    state.sheet = key;state.selected.clear();state.page = 0;clearFilters();render();
    if (focus) $(`gateway-view-${key}`)?.focus();
  }
  $('gateway-views').addEventListener('keydown', event => {
    const keys = (state.data?.sheets || []).map(item => item.key), index = keys.indexOf(state.sheet);if (index < 0) return;
    const next = { ArrowRight: index + 1, ArrowLeft: index - 1, Home: 0, End: keys.length - 1 }[event.key];
    if (next === undefined) return;event.preventDefault();select(keys[(next + keys.length) % keys.length], true);
  });

  function render() {
    const current = sheet(), empty = !current;
    $('gateway-empty').hidden = !empty;$('gateway-content').hidden = empty;
    if (empty) { bulk.refresh();return; }
    state.sheet = current.key;
    renderTabs();
    renderFilters(current);
    const rows = state.filtered = filterRows(current);
    for (const id of [...state.selected]) if (!current.rows.some(row => row.id === id)) state.selected.delete(id);
    renderTable(current, pager.slice(rows));pager.draw(rows.length);
    bulk.refresh();
  }
  function renderTable(current, rows) {
    const head = element('tr');
    for (const column of current.columns) {
      const th = element('th', '', column.name);th.title = column.formula ? `${column.name}（公式列，只读）` : column.name;head.append(th);
    }
    head.append(element('th', 'ws-record-actions', '操作'));
    $('gateway-head').replaceChildren(head);
    const body = $('gateway-records');body.replaceChildren();
    for (const row of rows) {
      const tr = element('tr', row.deleted ? 'ws-gateway-deleted' : '');tr.dataset.recordId = row.id;
      for (const column of current.columns) td(tr, row.values[column.name] ?? '', column.formula ? 'ws-gateway-formula' : '');
      const label = (current.keyColumns || []).map(column => row.values[column]).filter(Boolean).join(' · ') || row.values[matchOf(current)] || row.id;
      const edit = element('button', 'secondary-button', '编辑');edit.type = 'button';edit.disabled = !state.data.source;
      edit.setAttribute('aria-label', `编辑记录 ${label}`);
      edit.addEventListener('click', () => bulk.editOne({ ...row, label }));
      td(tr, edit, 'ws-record-actions');
      if (row.editedAt) tr.title = `页面修改：${date(row.editedAt)}`;
      tr.cells[0].prepend(rowBox(state.selected, row.id, render, `选择${row.values[current.columns[0]?.name] || ''}第 ${row.row} 行`));tr.classList.toggle('ws-selected', state.selected.has(row.id));
      body.append(tr);
    }
    if (!rows.length) { const tr = element('tr'), cell = td(tr, '没有符合条件的记录', 'field-hint');cell.colSpan = head.cells.length;body.append(tr); }
    const th = $('gateway-head').rows[0].cells[0];th.prepend(selectAllBox(state.selected, rows.map(row => row.id), render, '选择本页记录'));
  }
  const pager = attachPager('gateway', '记录', { get: () => ({ page: state.page, size: state.size }), set: ({ page, size }) => { if (page !== undefined) state.page = page;if (size !== undefined) state.size = size; }, render });
  for (const id of ['gateway-keyword', 'gateway-deleted-filter']) $(id).addEventListener(id === 'gateway-keyword' ? 'input' : 'change', () => { state.page = 0;render(); });
  $('reset-gateway-filters').addEventListener('click', () => { clearFilters();state.page = 0;render(); });

  // ---- list tools: export, import-update (rows matched by the sheet's key columns), batch edit (kept in the system only)
  function fields() {
    const current = sheet();if (!current) return [];
    return [...current.columns.filter(column => !column.formula).map(column => ({ key: column.name, label: column.name, type: /备注|说明|回复/.test(column.name) ? 'textarea' : 'text', maxLength: 4000 })),
      { key: DELETED, label: '已删除', type: 'select', options: [['否', '否'], ['是', '是']] }];
  }
  async function post(edits, message) {
    state.data = await api(`${base()}/edits`, { method: 'POST', body: JSON.stringify({ revision: state.data.revision, edits }) });
    state.selected.clear();render();notice(message);
  }
  function fieldEdit(target, values) {
    const edit = { sheet: sheet().key, id: target.id, fields: {} };
    for (const [key, value] of Object.entries(values)) {
      if (key !== DELETED) { edit.fields[key] = value;continue; }
      if (value !== '是' && value !== '否') throw new Error(`${target.label || target.id}：已删除只能填写“是”或“否”`);
      edit.deleted = value === '是';
    }
    return edit;
  }
  /** Deleting marks the records deleted (struck through, hidden by default); 显示已删除 shows them and 批量修改 can restore them. */
  async function remove(targets) {
    const rows = targets.filter(row => !row.deleted);if (!rows.length) throw new Error('勾选的记录都已删除');
    if (!window.confirm(`删除 ${rows.length} 条记录？\n记录会标记为已删除并默认隐藏，勾选“显示已删除”可查看，也可以用批量修改把“已删除”改回“否”。\n删除只保存在系统里，不会改动原表。`)) return;
    await post(rows.map(row => ({ sheet: sheet().key, id: row.id, deleted: true })), `已删除 ${rows.length} 条记录。`);
  }
  const bulk = attachBulkTools($('gateway-bulk'), {
    label: '记录', get keyHeader() { return matchOf(sheet()); }, fields,
    begin: () => state.matched.clear(),
    selected: () => (sheet()?.rows || []).filter(row => state.selected.has(row.id)),
    filtered: () => state.filtered,
    clearSelection: () => { state.selected.clear();render(); },
    editable: () => (!state.data?.source ? '请先导入文件网关接口清单' : ''),
    exportTable: records => {
      const current = sheet();
      return { fileName: `${state.module}_${current.title}_${today()}.xlsx`, sheet: current.title, headers: [...current.columns.map(column => column.name), '已删除'],
        rows: records.map(row => [...current.columns.map(column => String(row.values[column.name] ?? '')), row.deleted ? '是' : '否']) };
    },
    // A row is found by the sheet's match column; the other key columns of the file tell same-named rows apart, and rows
    // with all keys equal are taken in order, as the sync pairs them.
    find: (key, cell) => {
      const current = sheet(), same = (a, b) => String(a ?? '').trim().toUpperCase() === String(b ?? '').trim().toUpperCase();
      let rows = (current?.rows || []).filter(row => same(row.values[matchOf(current)], key));
      for (const column of current?.keyColumns || []) if (column !== matchOf(current) && cell(column) !== null) rows = rows.filter(row => same(row.values[column], cell(column)));
      const next = rows.find(row => !state.matched.has(row.id));if (!next) return [];
      state.matched.add(next.id);
      return [{ ...next, label: (current.keyColumns || []).map(column => next.values[column]).filter(Boolean).join(' · ') || key }];
    },
    read: (row, field) => (field.key === DELETED ? (row.deleted ? '是' : '否') : row.values[field.key] ?? ''),
    run: action => act(action),
    single: { apply: (target, values) => post([fieldEdit(target, values)], '已保存这条记录。') },
    actions: [
      { text: () => '同步文档', name: '从文档路径同步文件网关清单', always: true, run: () => sync() },
      { text: count => `删除 ${count} 条`, name: '删除勾选的记录', run: targets => remove(targets) },
    ],
    create: {
      reference: {
        options: () => {
          const current = sheet();
          const names = current.columns.filter(column => /中文名|文件名称/.test(column.name)).map(column => column.name);
          const columns = [...new Set([matchOf(current), ...names, current.systemColumn, ...(current.keyColumns || [])])];
          return current.rows.map(row => ({
            label: [...new Set(columns.map(column => row.values[column]).filter(Boolean)), `第 ${row.row} 行`, ...(row.deleted ? ['已删除'] : [])].join(' · '), row
          }));
        },
        read: (row, field) => {
          const current = sheet();
          if (field.key === matchOf(current) || field.key === current.statusColumn) return undefined;
          return row.values[field.key] ?? '';
        },
        get hint() {
          const key = matchOf(sheet());
          return `可查找当前清单的记录。带入后请${key ? `填写本次的“${key}”，并` : ''}核对其余字段。`;
        },
      },
      fields: () => (sheet()?.columns || []).filter(column => !column.formula).map(column => ({ key: column.name, label: column.name, type: /备注|说明|回复/.test(column.name) ? 'textarea' : 'text', maxLength: 4000 })),
      apply: async values => post([{ sheet: sheet().key, create: true, fields: values }], '已新增 1 条记录，只保存在系统里。'),
    },
    confirm: (targets, chosen) => window.confirm(`修改 ${targets.length} 条记录的 ${chosen.map(field => field.label).join('、')}？\n修改只保存在系统里，不会改动原表；之后导入新的文件网关清单时以新表为准。`),
    apply: items => post(items.map(({ target, values }) => fieldEdit(target, values)), `已修改 ${items.length} 条记录，只保存在系统里。`),
  });

  // ---- sync: the file set for this module on the 文档路径 page is compared first, then confirmed
  function clearPreview() { state.preview = null;$('gateway-import-preview').hidden = true; }
  function renderPreview() {
    const plan = state.preview;$('gateway-import-preview').hidden = !plan;if (!plan) return;
    $('gateway-import-counts').textContent = `${plan.name}：新增 ${plan.added}、修改 ${plan.changed}、移除 ${plan.removed}、未变更 ${plan.unchanged}。`
      + plan.sheets.map(item => `${item.title} ${item.total} 条（已删除 ${item.deleted}）`).join('；') + '。';
    $('gateway-import-warnings').replaceChildren(...plan.warnings.map(text => element('li', '', text)));
    const body = $('gateway-import-changes');body.replaceChildren();
    for (const change of plan.changes.slice(0, 200)) {
      const tr = element('tr');td(tr, change.sheet);td(tr, change.action);td(tr, `${change.key}（第 ${change.row} 行）`);
      if (change.fields.length) {
        const details = element('details'), list = element('dl');
        for (const [column, before, after] of change.fields) list.append(element('dt', '', column), element('dd', '', `${before || '（空）'}\n→ ${after || '（空）'}`));
        details.append(element('summary', '', `查看差异（${change.fields.length} 项）`), list);td(tr, details);
      } else td(tr, change.action === '新增' ? '新记录' : '新表中没有这条记录');
      body.append(tr);
    }
    $('gateway-import-more').textContent = plan.changeCount > Math.min(200, plan.changes.length) ? `只列出前 200 项，共 ${plan.changeCount} 项变更。` : plan.changeCount ? '' : '与当前清单相同。';
  }
  $('gateway-confirm').addEventListener('click', () => act(async () => {
    const plan = state.preview;if (!plan) return;
    if (!window.confirm(`确认导入 ${plan.name} 到 ${state.module}？新增 ${plan.added}、修改 ${plan.changed}、移除 ${plan.removed}。${plan.edited ? `\n${plan.edited} 条页面修改会被新表覆盖。` : ''}`)) return;
    state.data = await api(`${base()}/imports/${encodeURIComponent(plan.token)}/confirm`, { method: 'POST', body: JSON.stringify({ revision: plan.revision }) });
    clearPreview();bulk.reset();state.selected.clear();state.page = 0;clearFilters();render();notice(`${state.module} 文件网关接口清单已导入。`);
  }));
  async function sync() {
    bulk.reset();
    const result = await api(`/api/settings/documents/interfaces-${encodeURIComponent(state.module)}/compare`, { method: 'POST' });
    if (result.same) { clearPreview();notice(`${state.module} 与文档一致，无需同步。`);return; }
    state.preview = result.plan;renderPreview();$('gateway-import-preview').scrollIntoView?.({ block: 'nearest' });
    notice('同步预览已生成，尚未修改清单。请核对后确认。');
  }
  $('gateway-sync-empty').addEventListener('click', () => act(sync));
  $('gateway-cancel').addEventListener('click', clearPreview);

  return {
    load,
    // After the page's busy state ends: buttons and page numbers may have been drawn while controls were locked.
    refresh() { if (state.data) render(); },
  };
}

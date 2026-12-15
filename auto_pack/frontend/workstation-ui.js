import { formatBytes, $, element, requestJson as api, safeApiUrl } from './app-core.js?v=@frontend.asset.version@';
import { createSettingsTables } from './settings-tables.js?v=@frontend.asset.version@';
import { artifactTable, createProductDirectory, directoryFields } from './product-directory.js?v=@frontend.asset.version@';
import { attachCombobox, attachDateInput, attachDateRange, attachTaskPicker } from './pickers.js?v=@frontend.asset.version@';
import { attachBulkTools, attachPager, selectAllBox, rowBox, splitTaskNos, downloadFile } from './bulk.js?v=@frontend.asset.version@';
import { createGatewayPage } from './gateway-ui.js?v=@frontend.asset.version@';
import { createVersionCompare } from './version-compare.js?v=@frontend.asset.version@';
import { enableTableColumns, textWidth, KEY_COLUMN } from './table-columns.js?v=@frontend.asset.version@';

export function createWorkstationUi({ onSystemSettingsSaved = () => {} } = {}) {
  enableTableColumns();
  const batchDate = $('batch-date');
  const setBatchDate = attachDateInput(batchDate);
  const taskDateFields = [['task-edit-b', 'featureDate'], ['task-edit-sp', 'spDate']].map(([id, key]) => {
    const input = $(id);
    return { key, input, setValue: attachDateInput(input) };
  });
  const state = { versions: [], batches: [], tasks: null, documents: [], compare: null, mergeBatch: null, mergeSelected: new Set(), mergeSelectedKey: null, plan: null, summary: null, busy: false, page: 0, pageSize: 20, interfaceTotalRows: 0, interfaceView: 'entries', pendingReviewId: null, typeOptions: [], typeSelection: null, typeOpen: false, typeIndex: -1, typeMatches: [], validateTypeScope: false, importPlan: null, importPage: 0, mergeSelected: new Set(), mergePrepared: null, editingTasks: null, editingTask: null, taskPage: 0, taskPageSize: 20, versionPage: 0, versionPageSize: 20, versionSelected: new Set(), versionFiltered: [], taskSelected: new Set(), taskFiltered: [], interfaceSelected: new Set(), interfaceFiltered: [] };
  const labels = { pack: '版本打包', versions: '版本发布清单', compare: '版本比对', merge: '版本合并', tasks: '生产任务', interfaces: '接口汇总', system: '系统配置', settings: '文档路径' };
  function cell(row, value) { const td = element('td');if (value instanceof Node) td.append(value);else td.textContent = value ?? '';row.append(td);return td; }
  function date(value) { return value ? new Date(value).toLocaleString() : '—'; }
  function showInterfaceWorktime(module) { return module !== 'OFILE'; }
  function notice(message, error = false) { $('workstation-notice').hidden = !message;$('workstation-notice').textContent = message;$('workstation-notice').className = `ws-notice${error ? ' ws-error' : ''}`; }
  // Disabled state of each control before busy(true); busy(false) restores it instead of enabling everything.
  let enabledBeforeBusy = new Map();
  const pagingControls = ['interface-prev', 'interface-next', 'interface-page-input', 'interface-page-go'];
  function busy(value) {
    state.busy = value;
    if (value) closeTypeSuggestions();
    const controls = ['versions-workspace', 'merge-workspace', 'tasks-workspace', 'interfaces-workspace', 'settings-workspace'].flatMap(pane => [...$(pane).querySelectorAll('button,input,select')]);
    controls.push(...$('system-workspace').querySelectorAll('button,input,select,textarea'));
    if (value) { enabledBeforeBusy = new Map(controls.map(control => [control, control.disabled]));for (const control of controls) control.disabled = true; }
    else {
      // Controls created while busy are rendered for the current state already and are left alone.
      for (const control of controls) if (enabledBeforeBusy.has(control)) control.disabled = enabledBeforeBusy.get(control);
      enabledBeforeBusy = new Map();
      if (!state.summary) { for (const id of pagingControls) $(id).disabled = true;$('interface-page-numbers').replaceChildren(); }
    }
    if (state.plan) $('mark-published').disabled = value || publishBlocked(state.plan);
    if (!value && state.summary) renderInterfaces();if (state.importPlan) renderImportPreview();
    // The merge button is derived from the chain, which may have been re-rendered while the controls were locked.
    if (!value && currentBatch()) updateMergeControls();
    // The task list (with its pending bar and page buttons) may have been rendered while the controls were locked.
    if (!value && state.tasks && document.getElementById('task-pending')) renderTasks();
    if (!value && state.versions.length) renderVersions();
    if (!value && gateway) gateway.refresh();
  }
  // Page loads requested while another action runs are queued (latest wins) instead of being dropped.
  let queuedLoad = null;
  let gateway = null;
  const gatewayModules = ['FILEGD', 'FILEGO'];
  async function act(action) {
    if (state.busy) return;busy(true);notice('');
    try { await action(); } catch (error) { notice(error.message, true); }
    finally {
      busy(false);
      if (queuedLoad) { const next = queuedLoad;queuedLoad = null;act(next); }
    }
  }
  function load(action) { if (state.busy) queuedLoad = action;else act(action); }
  function button(text, action, name) { const control = element('button', 'secondary-button', text);control.type = 'button';if (name) control.setAttribute('aria-label', name);control.addEventListener('click', () => act(action));return control; }
  // A row checkbox in the first cell keeps the column positions; the header cell gets a box for the rows on the page.
  function checkFirst(row, selected, id, label, onChange) { row.cells[0].prepend(rowBox(selected, id, onChange, label));row.classList.toggle('ws-selected', selected.has(id)); }
  function checkHead(table, selected, ids, label, onChange) { const th = table.tHead.rows[0].cells[0];th.querySelector('input')?.remove();th.prepend(selectAllBox(selected, ids, onChange, label)); }
  function link(label, href) { const a = element('a', '', label);a.href = href;return a; }
  // Server-supplied download addresses are used only when they stay under /api/.
  function downloadLink(label, url) { const a = element('a', '', label), safe = safeApiUrl(url);if (safe) a.href = safe;return a; }
  async function versions() {
    const [records, batches, tasks] = await Promise.all([api('/api/workstation/versions'), api('/api/workstation/batches'), api('/api/workstation/tasks').catch(() => null)]);
    state.versions = records;state.batches = Array.isArray(batches) ? batches.filter(batch => Array.isArray(batch.versions)) : [];
    if (tasks && Array.isArray(tasks.tasks)) state.tasks = tasks;
    renderVersions();
  }
  const sortedBatches = values => [...new Set(values.filter(Boolean))].sort((x, y) => y.localeCompare(x, 'zh-CN', { numeric: true }));
  // Production tasks as picker options: one entry per task number.
  function taskOptions() {
    const seen = new Set(), options = [];
    for (const task of ((state.tasks || {}).tasks || [])) if (task.taskNo && !seen.has(task.taskNo)) { seen.add(task.taskNo);options.push({ no: task.taskNo, name: task.name, batchNo: task.batchNo }); }
    return options;
  }
  function taskTitle(no) { const task = taskOptions().find(item => item.no === no);return task ? [task.no, task.name].filter(Boolean).join(' ') : `${no}（已删除）`; }
  async function saveVersionTasks(id, taskNos) {
    await api(`/api/workstation/versions/${encodeURIComponent(id)}/tasks`, { method: 'PUT', body: JSON.stringify({ taskNos }) });
    state.editingTasks = null;await versions();notice('已更新关联的生产任务。');
  }
  // The pack page links tasks when the new version is registered.
  // The batch field suggests the batches of the production tasks (fuzzy search, free input still allowed).
  let packTasks = null, packBatch = null, packTasksLoaded = false;
  function loadPackTasks() {
    if (packTasksLoaded) return;packTasksLoaded = true;
    api('/api/workstation/tasks').then(tasks => { if (tasks && Array.isArray(tasks.tasks)) { state.tasks = tasks;if (packTasks) packTasks.refresh();if (packBatch) packBatch.refresh(); } }).catch(() => { packTasksLoaded = false; });
  }
  function taskBatches() {
    const counts = new Map();
    for (const task of ((state.tasks || {}).tasks || [])) { const batch = String(task.batchNo || '').trim();if (batch) counts.set(batch, (counts.get(batch) || 0) + 1); }
    return counts;
  }
  if (document.getElementById('pack-tasks')) {
    packTasks = attachTaskPicker($('pack-tasks'), { getTasks: taskOptions, preferBatch: () => (document.getElementById('batchNo') || {}).value || '', filterBatch: true, label: '关联的生产任务' });
    packTasks.input.addEventListener('focus', loadPackTasks);
  }
  if (document.getElementById('batchNo') && document.getElementById('pack-tasks')) {
    const batchInput = $('batchNo');
    packBatch = attachCombobox(batchInput, () => sortedBatches([...taskBatches().keys()]), '投产批次', batch => `${taskBatches().get(batch)} 个任务`);
    batchInput.addEventListener('focus', loadPackTasks);
    batchInput.addEventListener('input', () => packTasks?.refresh());
  }
  const STATUS_LABELS = { unpublished: '未发布', published: '已发布', voided: '已作废' };
  function versionStatus(version) { return version.status || (version.published ? 'published' : 'unpublished'); }
  // An older published SP/PTF can still have a ledger event to reverse. Use the server's decision.
  function updatesInterfaces(version) { return version.updatesInterfaces !== false; }
  // Batch suggestions and environments come from the registered versions, keeping the current input.
  function refreshVersionFilterOptions() {
    const select = $('version-env-filter'), previous = select.value;
    const environments = [...new Set(state.versions.map(version => version.environment).filter(Boolean))].sort();
    select.replaceChildren(Object.assign(element('option'), { value: '', textContent: '全部环境' }), ...environments.map(env => Object.assign(element('option'), { value: env, textContent: env })));
    select.value = environments.includes(previous) ? previous : '';
  }
  // A mark change either runs directly or hands over to the change review, which publishing needs.
  async function markVersion(version, target) {
    const current = versionStatus(version), body = JSON.stringify({ revision: version.revision }), path = `/api/workstation/versions/${encodeURIComponent(version.id)}`;
    if (target === current) return;
    if (target === 'published') {
      if (current === 'voided') throw new Error('已作废的版本不能直接发布，请先恢复为未发布。');
      await openPlan(version.id);
      notice(updatesInterfaces(state.plan.version) ? '请核对变更，然后点击「标记已发布并更新汇总」。' : '请核对版本信息，然后点击「标记已发布」。');return;
    }
    if (target === 'voided') {
      if (current === 'published') throw new Error('已发布的版本需要先标记为未发布（撤销发布），才能作废。');
      if (!window.confirm(`将 ${version.version} 标记为已作废？作废后不能发布，也不会参与版本合并。`)) return;
      await api(`${path}/void`, { method: 'POST', body });clearMergeResult();await versions();notice('已标记为已作废。');return;
    }
    if (current === 'voided') { await api(`${path}/restore`, { method: 'POST', body });clearMergeResult();await versions();notice('已恢复为未发布。');return; }
    await openPlan(version.id);notice('请在下方核对版本并点击「撤销已发布」。');
  }
  let linkedVersionId = null;
  function renderVersions() {
    refreshVersionFilterOptions();
    const module = $('version-module-filter').value, status = $('version-status-filter').value, env = $('version-env-filter').value;
    const name = $('version-name-filter').value.trim().toLowerCase(), batch = $('version-batch-filter').value.trim().toLowerCase(), task = $('version-task-filter').value.trim().toLowerCase();
    const nodes = nodeIndex();
    const records = state.versions.filter(version => (!module || version.module === module) && (!status || versionStatus(version) === status)
      && (!env || version.environment === env) && (!task || (version.taskNos || []).some(no => no.toLowerCase().includes(task))) && (!name || String(version.version).toLowerCase().includes(name)) && (!batch || String(version.batchNo).toLowerCase().includes(batch)));
    $('version-records').replaceChildren();state.versionFiltered = records;
    const known = new Set(state.versions.map(version => version.id));for (const id of [...state.versionSelected]) if (!known.has(id)) state.versionSelected.delete(id);
    for (const version of versionPager.slice(records)) {
      const row = element('tr');row.dataset.versionId = version.id;
      if (version.id === linkedVersionId) row.setAttribute('aria-current', 'location');
      cell(row, version.version);cell(row, version.module);cell(row, version.batchNo);cell(row, version.environment);
      cell(row, versionTaskCell(version));
      const node = nodes.get(version.id);cell(row, node ? relationTag(node) : (/_SP[0-9]+$/.test(version.version) ? element('span', 'tag tag-plain', '正式版本') : '—'));
      const note = cell(row, version.note || '');note.className = 'ws-note-cell';note.title = version.note || '';
      cell(row, date(version.createdAt));
      const mark = element('select', `ws-mark ws-mark-${versionStatus(version)}`);mark.setAttribute('aria-label', `标记版本 ${version.version}`);
      for (const [value, label] of Object.entries(STATUS_LABELS)) { const option = element('option', '', label);option.value = value;mark.append(option); }
      mark.value = versionStatus(version);
      mark.addEventListener('change', () => act(async () => { try { await markVersion(version, mark.value); } finally { mark.value = versionStatus(version); } }));
      const markCell = cell(row, mark);if (node && node.skipped) markCell.append(' ', element('span', 'tag tag-plain', `被 ${shortVersion(node.skippedBy)} 覆盖`));
      // Download and delete work on the checked rows from the tools bar above the table.
      const actions = element('div', 'ws-row-actions');actions.append(button(updatesInterfaces(version) ? '查看变更' : '查看发布记录', () => openPlan(version.id), `查看版本 ${version.id}`));
      cell(row, actions);checkFirst(row, state.versionSelected, version.id, `选择版本 ${version.version}`, renderVersions);$('version-records').append(row);
    }
    const shown = [...$('version-records').rows].map(row => row.dataset.versionId);
    checkHead($('version-records').closest('table'), state.versionSelected, shown, '选择本页版本', renderVersions);versionPager.draw(records.length);
    versionBulk.refresh();
    renderMerge();
  }
  const versionFields = () => [
    { key: 'batchNo', label: '投产批次', maxLength: 40 }, { key: 'environment', label: '测试环境', maxLength: 40 },
    { key: 'taskNos', label: '生产任务', type: 'tasks', getTasks: taskOptions, merge: (version, mode, list) => mergeTasks(version.taskNos || [], mode, list) },
    { key: 'note', label: '备注', type: 'textarea', maxLength: 500 }];
  function mergeTasks(current, mode, list) { return mode === 'replace' ? [...list] : mode === 'remove' ? current.filter(no => !list.includes(no)) : [...new Set([...current, ...list])]; }
  function versionExport(records) {
    const headers = ['版本号', '模块', '投产批次', '测试环境', '生产任务', '备注', '与上一版关系', '打包时间', '版本状态', '发布时间'], nodes = nodeIndex();
    const relation = version => { const node = nodes.get(version.id);return node ? (node.skipped ? `被 ${shortVersion(node.skippedBy)} 覆盖` : ({ first: '首个版本', increment: '增量', override: '覆盖', pending: '待复核' })[node.relation] || '') : (/_SP[0-9]+$/.test(version.version) ? '正式版本' : ''); };
    return { fileName: `版本发布清单_${new Date().toISOString().slice(0, 10)}.xlsx`, sheet: '版本发布清单', headers, rows: records.map(version => [version.version, version.module, version.batchNo, version.environment, (version.taskNos || []).join(', '), version.note || '', relation(version), date(version.createdAt), STATUS_LABELS[versionStatus(version)], version.publishedAt ? date(version.publishedAt) : '']) };
  }
  // Published versions can be edited; the dialog says what an edit does and does not change, and suggests revoking first.
  function confirmVersionEdit(targets, fields) {
    const published = targets.filter(version => version.published);if (!published.length) return true;
    const keys = new Set(fields.map(field => field.key)), lines = [`其中 ${published.length} 个版本已发布：${published.slice(0, 5).map(version => version.version).join('、')}${published.length > 5 ? ' 等' : ''}。`, '', '建议：'];
    if (keys.has('batchNo') && published.some(updatesInterfaces)) lines.push('· 投产批次：有接口变更的已发布版本，其新增接口会在接口汇总中改记为新批次，版本合并中的批次归属也会变化。如果只是登记错了批次，建议先撤销发布、修改后再重新发布，便于核对变更。');
    if (keys.has('batchNo') || keys.has('environment')) lines.push('· 版本包里的文件名和流程编排不会重新生成，仍是打包时的批次和环境；需要一致时请重新打包。');
    if (keys.has('taskNos')) lines.push('· 生产任务：只改变关联关系，不影响已发布的接口汇总。');
    if (keys.has('note')) lines.push('· 备注：只用于记录，不影响发布。');
    lines.push('', '仍要修改这些已发布的版本吗？');return window.confirm(lines.join('\n'));
  }
  const versionBulk = attachBulkTools($('version-bulk'), {
    label: '版本', keyHeader: '版本号', fields: versionFields,
    selected: () => state.versions.filter(version => state.versionSelected.has(version.id)), filtered: () => state.versionFiltered,
    clearSelection: () => { state.versionSelected.clear();renderVersions(); },
    exportTable: records => versionExport(records),
    find: key => state.versions.filter(version => version.version === key).map(version => ({ ...version, label: version.version })),
    read: (version, field) => (field.key === 'taskNos' ? (version.taskNos || []).join(', ') : version[field.key] ?? ''),
    confirm: confirmVersionEdit, run: action => act(action),
    actions: [
      { text: count => `下载 ${count} 个`, name: '下载勾选的版本包', run: async targets => {
        await downloadFile('/api/workstation/versions/download', { ids: targets.map(version => version.id) }, targets.length === 1 ? targets[0].fileName || `${targets[0].version}.zip` : '版本包.zip');
        notice(targets.length === 1 ? `已下载 ${targets[0].version}。` : `已下载 ${targets.length} 个版本包（打包为一个 ZIP）。`);
      } },
      { text: count => `删除记录 ${count} 条`, name: '删除勾选的版本记录', run: async targets => {
        const kept = targets.filter(version => version.published || version.publishedAt);
        if (kept.length) throw new Error(`有发布历史的版本需要保留追溯，不能删除记录：${kept.map(version => version.version).join('、')}。请取消勾选这些版本后再删除。`);
        if (!window.confirm(`删除 ${targets.length} 条未发布记录及保存的版本包？\n${targets.slice(0, 10).map(version => version.version).join('\n')}${targets.length > 10 ? `\n等 ${targets.length} 个` : ''}`)) return;
        await api('/api/workstation/versions/delete', { method: 'POST', body: JSON.stringify({ revision: targets[0].revision, ids: targets.map(version => version.id) }) });
        if (targets.some(version => state.plan?.version.id === version.id)) $('version-review').hidden = true;
        state.versionSelected.clear();await versions();notice(`已删除 ${targets.length} 条未发布记录。`);
      } },
    ],
    apply: async items => {
      const revision = state.versions[0]?.revision;
      await api('/api/workstation/versions/batch', { method: 'PUT', body: JSON.stringify({ revision, updates: items.map(({ target, values }) => ({ id: target.id, ...values, ...(values.taskNos !== undefined ? { taskNos: Array.isArray(values.taskNos) ? values.taskNos : splitTaskNos(values.taskNos) } : {}) })) }) });
      state.versionSelected.clear();await versions();notice(`已修改 ${items.length} 个版本。`);
    },
  });
  function versionTaskCell(version) {
    const box = element('div', 'ws-task-cell');
    if (state.editingTasks === version.id) {
      const host = element('div');box.append(host);
      const picker = attachTaskPicker(host, { getTasks: taskOptions, preferBatch: () => version.batchNo, initial: version.taskNos || [], label: `${version.version} 关联的生产任务` });
      const actions = element('div', 'ws-row-actions');
      actions.append(button('保存', () => saveVersionTasks(version.id, picker.get()), `保存 ${version.version} 的生产任务`));
      const cancel = element('button', 'secondary-button', '取消');cancel.type = 'button';cancel.addEventListener('click', () => { state.editingTasks = null;renderVersions(); });actions.append(cancel);
      box.append(actions);return box;
    }
    for (const no of version.taskNos || []) { const tag = element('span', 'tag task-tag', taskTitle(no));tag.title = tag.textContent;box.append(tag); }
    if (!(version.taskNos || []).length) box.append(element('span', 'field-hint', '未关联'));
    const edit = element('button', 'text-button ws-task-edit', '编辑');edit.type = 'button';edit.setAttribute('aria-label', `编辑 ${version.version} 的生产任务`);
    edit.addEventListener('click', () => { state.editingTasks = version.id;renderVersions();const row = [...$('version-records').rows].find(item => item.dataset.versionId === version.id), input = row && row.querySelector('.tp-search input');if (input) input.focus(); });
    box.append(edit);return box;
  }
  // Merge page: pick a batch, check the B versions to merge, see the tasks they bring, then merge them into one SP release.
  // A batch can be merged in parts (several SP releases); formal releases are packed per product module.
  function nodeIndex() {
    const index = new Map();
    for (const batch of state.batches || []) for (const node of batch.versions) index.set(node.id, node);
    return index;
  }
  function batchKey(batch) { return `${batch.module}|${batch.batchNo}`; }
  // The batches of all modules with one batch number, shown as one batch.
  function mergeGroups() {
    const groups = new Map();
    for (const batch of state.batches || []) {
      if (!groups.has(batch.batchNo)) groups.set(batch.batchNo, { batchNo: batch.batchNo, entries: [] });
      groups.get(batch.batchNo).entries.push(batch);
    }
    return [...groups.values()];
  }
  function currentGroup() { return mergeGroups().find(group => group.batchNo === state.mergeBatch); }
  function currentBatch() { return currentGroup(); }
  function groupTasks(group) {
    const tasks = new Map();for (const batch of group.entries) for (const task of batch.tasks) if (!tasks.has(task.no)) tasks.set(task.no, task);
    return tasks;
  }
  function groupNodes(group) { return group.entries.flatMap(batch => batch.versions.map(node => ({ ...node, module: batch.module }))); }
  function shortVersion(name) { return String(name || '').replace(/^.*_(?=[A-Z]+[0-9])/, ''); }
  function taskTag(task) { const tag = element('span', 'tag task-tag', task.name ? `${task.no} ${task.name}` : task.no);tag.title = task.name ? `${task.no} ${task.name}` : task.no;return tag; }
  function batchApi(batch, suffix = '') { return `/api/workstation/batches/${encodeURIComponent(batch.module)}/${encodeURIComponent(batch.batchNo)}${suffix}`; }
  function renderMerge() {
    const groups = mergeGroups(), list = $('merge-batches');list.replaceChildren();
    if (!groups.some(group => group.batchNo === state.mergeBatch)) state.mergeBatch = groups.length ? groups[0].batchNo : null;
    $('merge-empty').hidden = groups.length > 0;$('merge-batch-count').textContent = groups.length ? `${groups.length} 个` : '';
    for (const group of groups) {
      const nodes = groupNodes(group), open = nodes.filter(node => !node.skipped && !(node.mergedInto || []).length), pending = nodes.filter(node => node.relation === 'pending').length;
      const merged = [...new Set(group.entries.flatMap(batch => batch.mergedVersions || (batch.merged ? [batch.merged] : [])))];
      const item = element('button', `ws-batch-item${group.batchNo === state.mergeBatch ? ' active' : ''}`);item.type = 'button';item.dataset.batchKey = group.batchNo;
      const head = element('div', 'ws-batch-head');head.append(element('b', '', group.batchNo));
      for (const batch of group.entries) head.append(element('span', 'tag tag-plain', batch.module));
      if (pending) head.append(element('span', 'tag tag-warn', `${pending} 个待复核`));
      else if (merged.length && !open.length) head.append(element('span', 'tag tag-done', `已合并 ${merged.map(shortVersion).join('、')}`));
      else if (merged.length) head.append(element('span', 'tag tag-plain', `部分合并 ${merged.map(shortVersion).join('、')}`));
      else if (nodes.length) head.append(element('span', 'tag tag-plain', '待合并'));
      const date = group.entries.map(batch => batch.plannedDate).find(Boolean);
      item.append(head, element('small', '', `计划发布 ${date || '待定'} · ${nodes.length} 个版本 · ${groupTasks(group).size} 个任务`));
      item.addEventListener('click', () => { state.mergeBatch = group.batchNo;clearMergeResult();renderMerge(); });
      list.append(item);
    }
    renderBatchDetail();
  }
  function renderBatchDetail() {
    const group = currentGroup();
    for (const id of ['batch-info', 'batch-chain', 'merge-task-card', 'merge-card']) $(id).hidden = !group;
    if (!group) return;
    $('batch-title').textContent = `批次 ${group.batchNo} · ${group.entries.map(batch => batch.module).join('、')}`;
    if (document.activeElement !== batchDate) setBatchDate(group.entries.map(batch => batch.plannedDate).find(Boolean));
    renderChain(group);updateMergeControls();
  }
  function relationTag(node) {
    if (node.relation === 'first') return element('span', 'tag tag-plain', '首个版本');
    if (node.relation === 'pending') return element('span', 'tag tag-danger', '待复核');
    const manual = node.relationSource === 'manual';
    if (node.relation === 'override') return element('span', 'tag tag-override', `覆盖 ${shortVersion(node.overrides)}${manual ? '（已标记）' : ''}`);
    return element('span', 'tag tag-increment', manual ? '增量（已标记）' : '增量');
  }
  function diffBlock(diff) {
    const box = element('div', 'ws-diff');box.append(element('div', 'ws-diff-title', `${diff.name}：${diff.summary}`));
    if (diff.removed.length || diff.added.length) {
      const pre = element('pre');
      pre.textContent = [...diff.removed.map(text => `- ${text}`), ...diff.added.map(text => `+ ${text}`)].join('\n') + (diff.truncated ? '\n…（仅显示前 30 条）' : '');
      box.append(pre);
    }
    return box;
  }
  async function setRelation(node, relation) {
    await api(`/api/workstation/versions/${encodeURIComponent(node.id)}/relation`, { method: 'PUT', body: JSON.stringify({ relation }) });
    clearMergeResult();await versions();
  }
  function chainStatusButton(record, target, label) {
    const control = button(label, () => markVersion(record, target), `${label} ${record.version}`);
    control.className = 'text-button ws-chain-state-action';
    return control;
  }
  function renderChain(group) {
    const chain = $('merge-chain');chain.replaceChildren();
    const nodes = groupNodes(group), selectable = nodes.filter(node => !node.skipped && node.relation !== 'pending').map(node => node.id);
    // Nothing is checked when a batch opens: the versions to merge are picked first, then their tasks are shown.
    if (state.mergeSelectedKey !== state.mergeBatch) { state.mergeSelected = new Set();state.mergeSelectedKey = state.mergeBatch; }
    else for (const id of [...state.mergeSelected]) if (!selectable.includes(id)) state.mergeSelected.delete(id);
    if (!nodes.length && !group.entries.some(batch => batch.voidedVersions?.length)) chain.append(element('p', 'field-hint', '该批次下还没有登记功能测试（B）版本。'));
    const known = groupTasks(group);
    const records = new Map(state.versions.map(record => [record.id, record]));
    for (const batch of group.entries) {
      const voided = batch.voidedVersions || [];
      if (!batch.versions.length && !voided.length) continue;
      const open = batch.versions.filter(node => selectable.includes(node.id) && !(node.mergedInto || []).length);
      const heading = element('div', 'ws-chain-module');heading.append(element('b', '', batch.module), element('span', 'field-hint', `${batch.versions.length} 个版本`));
      if (open.length) {
        const all = element('button', 'text-button', `勾选 ${open.length} 个未合并的版本`);all.type = 'button';all.setAttribute('aria-label', `勾选 ${batch.module} 未合并的版本`);
        all.addEventListener('click', () => { for (const node of open) state.mergeSelected.add(node.id);clearMergeResult();renderChain(group);updateMergeControls(); });heading.append(all);
      }
      chain.append(heading);
      const list = element('div', 'ws-chain-list');chain.append(list);
      for (const node of batch.versions) {
        const box = element('div', `ws-chain-node${node.skipped ? ' skipped' : ''}${node.relation === 'pending' ? ' pending' : ''}${state.mergeSelected.has(node.id) ? ' picked' : ''}`);box.dataset.versionId = node.id;
        const head = element('div', 'ws-chain-head'), check = document.createElement('input');check.type = 'checkbox';check.dataset.versionId = node.id;
        check.disabled = node.skipped || node.relation === 'pending';check.checked = state.mergeSelected.has(node.id);check.setAttribute('aria-label', `合并 ${node.version}`);
        check.addEventListener('change', () => { if (check.checked) state.mergeSelected.add(node.id);else state.mergeSelected.delete(node.id);box.classList.toggle('picked', check.checked);clearMergeResult();updateMergeControls(); });
        head.append(check, element('span', 'ws-chain-name', node.version), relationTag(node));
        if (node.skipped) head.append(element('span', 'tag tag-plain', `被 ${shortVersion(node.skippedBy)} 覆盖，不参与合并`));
        for (const sp of node.mergedInto || []) head.append(element('span', 'tag tag-done', `已合并到 ${shortVersion(sp)}`));
        const record = records.get(node.id);
        if (node.published || record && versionStatus(record) === 'published') head.append(element('span', 'tag tag-done', '已发布'));
        else if (record) head.append(chainStatusButton(record, 'voided', '标记作废'));
        box.append(head);
        const tasks = element('div', 'ws-chain-tasks');
        tasks.append(element('span', 'ws-chain-label', '生产任务'));
        for (const no of node.taskNos) { const task = known.get(no), tag = taskTag(task && !task.deleted ? task : { no: `${no}（已删除）`, name: '' });if (!task || task.deleted) tag.classList.add('tp-deleted');tasks.append(tag); }
        if (!node.taskNos.length) tasks.append(element('span', 'field-hint', '未关联'));
        const editor = taskPicker(batch, node);tasks.append(editor.toggle);
        box.append(tasks, editor.panel);
        if (node.relation === 'pending') {
          box.append(element('p', 'ws-chain-hint', node.error ? `无法比较文件：${node.error}` : `与 ${shortVersion(node.predecessor)} 有 ${node.conflicts.length} 个同名文件内容不同，请核对后标记它们的关系：`));
          for (const diff of node.conflicts) box.append(diffBlock(diff));
          const actions = element('div', 'ws-actions');
          actions.append(button('标记为增量（两个版本都部署，同名文件以本版为准）', () => setRelation(node, 'increment'), `${node.version} 标记为增量`),
            button(`标记为覆盖（替代 ${shortVersion(node.predecessor)}，该版本不部署）`, () => setRelation(node, 'override'), `${node.version} 标记为覆盖`));
          box.append(actions);
        } else if (node.relation !== 'first') {
          if (node.conflicts.length) {
            const details = element('details', 'ws-chain-diff');details.append(element('summary', '', `查看与 ${shortVersion(node.predecessor)} 的 ${node.conflicts.length} 处差异`), ...node.conflicts.map(diffBlock));box.append(details);
          }
          if (node.relationSource === 'manual') {
            const actions = element('div', 'ws-actions');
            actions.append(button(node.relation === 'override' ? '改标为增量' : '改标为覆盖', () => setRelation(node, node.relation === 'override' ? 'increment' : 'override'), `${node.version} 修改关系`),
              button('恢复自动判断', () => setRelation(node, 'auto'), `${node.version} 恢复自动判断`));
            box.append(actions);
          }
        }
        list.append(box);
      }
      if (voided.length) {
        const retired = element('section', 'ws-voided-versions');
        const title = `已作废（${voided.length}）`;
        retired.setAttribute('aria-label', `${batch.module} 已作废的功能测试版本`);
        retired.append(element('h3', '', title));
        for (const node of voided) {
          const row = element('div', 'ws-chain-head'), record = records.get(node.id);
          row.append(element('span', 'ws-chain-name', node.version));
          if (record) row.append(chainStatusButton(record, 'unpublished', '恢复为未发布'));
          retired.append(row);
        }
        chain.append(retired);
      }
    }
  }
  // A small "修改" button opens the picker below the version's tasks; it is built on first open.
  function taskPicker(batch, node) {
    const toggle = element('button', 'text-button ws-chain-edit', '修改');toggle.type = 'button';toggle.setAttribute('aria-label', `修改 ${node.version} 的关联任务`);
    const panel = element('div', 'ws-chain-picker');panel.hidden = true;let picker = null;
    toggle.addEventListener('click', () => {
      panel.hidden = !panel.hidden;toggle.textContent = panel.hidden ? '修改' : '收起';
      if (panel.hidden || picker) return;
      const host = element('div');panel.append(host);
      picker = attachTaskPicker(host, { getTasks: taskOptions, preferBatch: () => batch.batchNo, initial: node.taskNos, label: `${node.version} 关联的生产任务` });
      const actions = element('div', 'ws-row-actions');actions.append(button('保存关联', () => saveVersionTasks(node.id, picker.get()), `保存 ${node.version} 的关联任务`));
      const cancel = element('button', 'secondary-button', '取消');cancel.type = 'button';cancel.addEventListener('click', () => { picker.set(node.taskNos);panel.hidden = true;toggle.textContent = '修改'; });
      actions.append(cancel);panel.append(actions);picker.input.focus();
    });
    return { toggle, panel };
  }
  function lastSpRelease(module) {
    return (state.versions || []).filter(version => version.module === module && /_SP[0-9]+(\.[0-9]+)?$/.test(version.version) && !version.voidedAt && version.status !== 'voided')
      .sort((a, b) => String(b.createdAt || '').localeCompare(String(a.createdAt || '')))[0] || null;
  }
  function updateMergeControls() {
    const group = currentGroup();if (!group) return;
    const nodes = groupNodes(group), version = $('merge-version').value.trim(), picked = nodes.filter(node => state.mergeSelected.has(node.id));
    const modules = [...new Set(picked.map(node => node.module))], mixed = modules.length > 1;
    // Tasks come from the checked versions, each with the versions that bring it.
    const known = groupTasks(group), bring = new Map();
    for (const node of picked) for (const no of node.taskNos) { if (!bring.has(no)) bring.set(no, []);bring.get(no).push(shortVersion(node.version)); }
    const tasks = $('merge-tasks');tasks.replaceChildren();$('merge-task-count').textContent = bring.size ? `${bring.size} 个` : '';
    if (!picked.length) tasks.append(element('p', 'field-hint', '先在上方勾选要合并的功能测试版本（B 包），这里会列出它们涉及的生产任务。'));
    else if (!bring.size) tasks.append(element('p', 'field-hint', '所选版本还没有关联生产任务，可在版本卡片上点“修改”关联。'));
    for (const [no, from] of bring) {
      const task = known.get(no), row = element('div', `ws-batch-task${!task || task.deleted ? ' tp-deleted' : ''}`);
      row.append(element('b', '', no), element('span', 'ws-batch-task-name', !task || task.deleted ? '已从生产任务中删除' : task.name || '—'), element('span', 'tag tag-plain', from.join('、')));
      row.title = [no, task?.name, `来自 ${from.join('、')}`].filter(Boolean).join(' ');tasks.append(row);
    }
    const rest = [...known.values()].filter(task => task.inBatch && !task.deleted && !bring.has(task.no));
    $('merge-rest').hidden = !picked.length || !rest.length;
    $('merge-rest').textContent = rest.length ? `本批次另有 ${rest.length} 个任务不在所选版本中：${rest.slice(0, 8).map(task => task.no).join('、')}${rest.length > 8 ? ' 等' : ''}。可以之后勾选其他版本，另行合并为一个正式版本。` : '';
    const warning = $('merge-warning');warning.hidden = !mixed;
    warning.textContent = mixed ? `所选版本来自不同产品模块（${modules.map(module => `${module}：${picked.filter(node => node.module === module).map(node => shortVersion(node.version)).join('、')}`).join('；')}）。正式版本通常按模块分开打包，版本号、安装脚本和流程编排都属于一个模块，请只勾选一个模块的版本再合并。` : '';
    $('merge-version').placeholder = picked.length ? picked[0].version.replace(/_[A-Z]+(\d+)(\.\d+)?$/, '_SP$1') : '如 T-BPS_V02.0D_SP30';
    // The last SP release of each module concerned (all batches), so the next number is easy to pick.
    const concerned = modules.length ? modules : group.entries.map(batch => batch.module);
    $('merge-last').replaceChildren(...concerned.map(module => {
      const last = lastSpRelease(module), line = element('span', 'ws-merge-last-line');
      line.textContent = last ? `${module} 上一次合并的正式版本：${last.version}（批次 ${last.batchNo || '未填'}，${date(last.createdAt)}）` : `${module} 还没有合并过正式版本`;
      return line;
    }));
    $('merge-run').disabled = state.busy || !picked.length || !version || mixed;
    const lines = [picked.length ? `将合并 ${picked.length} 个版本：${picked.map(node => shortVersion(node.version)).join('、')}。` : '请先勾选要合并的版本。'];
    const again = picked.filter(node => (node.mergedInto || []).length);
    if (again.length) lines.push(`${again.map(node => `${shortVersion(node.version)} 已合并到 ${node.mergedInto.map(shortVersion).join('、')}`).join('；')}，再次合并会把它也放进新的正式版本。`);
    const pending = nodes.filter(node => node.relation === 'pending');
    if (pending.length) lines.push(`${pending.map(node => shortVersion(node.version)).join('、')} 待复核，复核前不能勾选。`);
    lines.push('按版本号顺序合并，同名文件以后面的版本为准；重新生成安装脚本、客户化参数表和流程编排，不含参数配置。同一批次可以分几次合并为多个正式版本。');
    if (picked.length && !version) lines.push('请填写 SP 版本号。');
    $('merge-note').textContent = lines.join(' ');
  }
  function clearMergeResult() {
    if (state.mergePrepared) fetch(`/api/release/prepared/${encodeURIComponent(state.mergePrepared.token)}`, { method: 'DELETE' }).catch(() => {});
    state.mergePrepared = null;$('merge-result').hidden = true;$('merge-problems').hidden = true;
  }
  function renderMergeResult(prepared) {
    const merge = prepared.merge, download = $('merge-download'), safe = safeApiUrl(prepared.downloadUrl);
    $('merge-summary').textContent = `已合并 ${merge.from.length} 个版本（${merge.from.join('、')}），共 ${merge.fileCount} 个源文件，生成 ${prepared.fileName}。`;
    $('merge-overrides').replaceChildren(...merge.overrides.map(change => element('li', '', `${change.file}：${change.by} 覆盖了 ${change.from} 中的同名文件`)));
    const warnings = merge.warnings || [];
    $('merge-advisories').hidden = warnings.length === 0;
    $('merge-warnings').replaceChildren(...warnings.map(message => element('li', '', message)));
    if (safe) { download.href = safe;download.download = prepared.fileName; } else download.removeAttribute('href');
    $('merge-register').hidden = false;$('merge-result').hidden = false;
  }
  $('merge-version').addEventListener('input', () => { clearMergeResult();updateMergeControls(); });
  $('batch-date-save').addEventListener('click', () => act(async () => {
    const group = currentGroup();if (!group) return;
    for (const batch of group.entries) await api(batchApi(batch), { method: 'PUT', body: JSON.stringify({ plannedDate: $('batch-date').value }) });await versions();notice('计划发布日期已保存。');
  }));
  $('merge-run').addEventListener('click', () => act(async () => {
    clearMergeResult();const group = currentGroup();
    const picked = groupNodes(group).filter(node => state.mergeSelected.has(node.id)), ids = picked.map(node => node.id);
    if (new Set(picked.map(node => node.module)).size > 1) throw new Error('所选版本来自不同产品模块，请按模块分开合并。');
    try {
      const prepared = await api('/api/release/merge', { method: 'POST', body: JSON.stringify({ version: $('merge-version').value.trim(), versionIds: ids }) });
      state.mergePrepared = prepared;renderMergeResult(prepared);
    } catch (error) {
      $('merge-errors').replaceChildren(...error.message.split(/\r?\n/).filter(Boolean).map(message => element('li', '', message)));
      $('merge-problems').hidden = false;
    }
  }));
  $('merge-register').addEventListener('click', () => act(async () => {
    const prepared = state.mergePrepared;if (!prepared) return;
    await api('/api/workstation/versions', { method: 'POST', body: JSON.stringify({ token: prepared.token, taskNos: prepared.merge.taskNos || [] }) });
    // The merged versions are now marked with the new SP release; the rest of the batch can be merged next.
    $('merge-register').hidden = true;state.mergeSelected.clear();$('merge-version').value = '';await versions();notice(`${prepared.merge.version} 已登记到版本发布清单，当前为未发布。本批次其他版本可以继续勾选合并。`);
  }));
  // Production tasks page: the scheduled tasks imported from the product management workbook, filtered in the browser.
  attachCombobox($('version-batch-filter'), () => sortedBatches(state.versions.map(version => version.batchNo)), '投产批次');
  attachCombobox($('task-batch-filter'), () => sortedBatches(((state.tasks || {}).tasks || []).map(task => task.batchNo)), '批次');
  const taskRanges = [attachDateRange($('task-b-range'), $('task-b-from'), $('task-b-to'), 'B包时间'), attachDateRange($('task-sp-range'), $('task-sp-from'), $('task-sp-to'), 'SP包时间')];
  const SOURCE_NAMES = { git: 'git 仓库', url: '下载链接', file: '服务器文件', wps: '金山文档' };
  function renderTaskSync(ledger) {
    const sync = ledger.sync || {}, last = sync.lastCheck, configured = sync.type && sync.type !== 'none';
    $('task-sync-bar').hidden = false;$('task-sync-run').hidden = !configured;
    if (!configured) { $('task-sync-status').textContent = '尚未配置产品管理表的来源，请在“系统配置 › 文档路径”中设置。';$('task-sync-status').classList.remove('ws-sync-error');return; }
    const parts = [`产品管理表来自${SOURCE_NAMES[sync.type]}${sync.autoSync ? '，每天 10:00、16:00 自动更新' : '，需手动同步'}`];
    if (ledger.source === 'upload') parts.push('当前记录来自历史上传');else if (ledger.commit) parts.push(`当前版本：${ledger.commit}`);
    if (last) parts.push(`${last.ok ? '上次' : '上次失败'}（${date(last.at)}）：${last.message}`);
    $('task-sync-status').textContent = parts.join('；');$('task-sync-status').classList.toggle('ws-sync-error', Boolean(last && !last.ok));
  }
  $('task-sync-run').addEventListener('click', () => act(async () => {
    const result = await api('/api/workstation/tasks/sync', { method: 'POST' });state.tasks = result;renderTasks();
    notice(`已按文档同步 ${result.tasks.length} 条生产任务。`);
  }));
  const TASK_FILTERS = ['task-batch-filter', 'task-no-filter', 'task-name-filter', 'task-b-from', 'task-b-to', 'task-sp-from', 'task-sp-to'];
  async function productionTasks() { state.tasks = await api('/api/workstation/tasks');renderTasks(); }
  function renderTaskBatchWarnings(panel, warnings) {
    const items = warnings || [];
    panel.hidden = !items.length;
    if (!items.length) { panel.replaceChildren();return; }
    const list = element('ul', 'ws-issues');
    for (const item of items) {
      const row = element('li');
      const version = link(item.version, `#/versions?record=${encodeURIComponent(item.versionId)}`);
      version.setAttribute('aria-label', `在版本发布清单中查看 ${item.version}`);
      row.append(`任务 ${item.taskNo} 的批次由 ${item.previousBatchNo || '（空）'} 改为 ${item.newBatchNo || '（空）'}，已发布版本 `, version, ` 当前批次为 ${item.versionBatchNo || '（空）'}。`);
      list.append(row);
    }
    panel.replaceChildren(element('h3', '', '请核对已发布版本的投产批次'), list);
  }
  // Task maintenance: edits stay on the page (pending) until they are written back to the product management workbook.
  function renderPending(ledger) {
    const pending = ledger.pending || { total: 0, added: [], removed: [], changed: [] }, sync = ledger.sync || {};
    $('task-pending').hidden = !pending.total;if (!pending.total) return;
    $('task-pending-title').textContent = `有 ${pending.total} 处修改尚未写回产品管理表：新增 ${pending.added.length}、修改 ${pending.changed.length}、删除 ${pending.removed.length}`;
    const name = task => [task.taskNo, task.name].filter(Boolean).join(' ');
    $('task-pending-list').replaceChildren(...pending.added.map(task => element('li', '', `新增 ${name(task)}`)),
      ...pending.changed.map(task => element('li', '', `修改 ${name(task)}：${task.fields.map(field => `${field.field} ${field.before || '（空）'} → ${field.after || '（空）'}`).join('；')}`)),
      ...pending.removed.map(task => element('li', '', `删除 ${name(task)}`)));
    let hint = '写回时先读取最新文档；如果文档在上次获取后被别人改过，会拒绝写回，请先在“文档路径”中对比。';
    if (!sync.writable) hint = `当前获取方式${sync.type && sync.type !== 'none' ? `（${SOURCE_NAMES[sync.type] || sync.type}）` : '未配置'}不能写回，请在“系统配置 › 文档路径”中改为金山文档或服务器文件。`;
    else if (!ledger.writable) hint = '当前任务来自手动上传或旧数据，与文档没有对应关系：请先在“文档路径”中对比并按文档更新，再修改和写回。';
    $('task-pending-hint').textContent = hint;$('task-write-back').disabled = state.busy || !sync.writable || !ledger.writable;
  }
  function openTaskEditor(task) {
    state.editingTask = task ? task.id : 'new';$('task-editor').hidden = false;$('task-editor-title').textContent = task ? `编辑任务 ${task.taskNo || ''}` : '新增任务';
    $('task-edit-batch').value = task ? task.batchNo || '' : $('task-batch-filter').value.trim();$('task-edit-no').value = task ? task.taskNo || '' : '';$('task-edit-name').value = task ? task.name || '' : '';
    // A date kept as text in the document (such as 待定) stays text until it is replaced.
    for (const { key, input, setValue } of taskDateFields) {
      const value = task ? task[key] : '';
      input.type = !value || /^\d{4}-\d{2}-\d{2}$/.test(value) ? 'date' : 'text';
      setValue(value);
    }
    $('task-edit-content').value = task ? task.content || '' : '';$('task-edit-no').focus();
  }
  function closeTaskEditor() { state.editingTask = null;$('task-editor').hidden = true; }
  $('task-add').addEventListener('click', () => openTaskEditor(null));
  $('task-edit-cancel').addEventListener('click', closeTaskEditor);
  $('task-editor').addEventListener('submit', event => {
    event.preventDefault();
    act(async () => {
      const id = state.editingTask;if (!id) return;
      const body = JSON.stringify({ batchNo: $('task-edit-batch').value, taskNo: $('task-edit-no').value, name: $('task-edit-name').value, featureDate: $('task-edit-b').value, spDate: $('task-edit-sp').value, content: $('task-edit-content').value });
      state.tasks = await api(id === 'new' ? '/api/workstation/tasks' : `/api/workstation/tasks/${encodeURIComponent(id)}`, { method: id === 'new' ? 'POST' : 'PUT', body });
      if (id === 'new') state.taskPage = Number.MAX_SAFE_INTEGER;
      closeTaskEditor();renderTasks();notice(id === 'new' ? '任务已新增，尚未写回文档。' : '任务已修改，尚未写回文档。');
    });
  });
  $('task-write-back').addEventListener('click', () => act(async () => {
    const pending = (state.tasks || {}).pending || { total: 0 };
    if (!window.confirm(`把 ${pending.total} 处修改写回产品管理表？只改“已排期”工作表中对应的行，其他工作表和格式保持不变。`)) return;
    const result = await api('/api/workstation/tasks/write-back', { method: 'POST' });state.tasks = result;renderTasks();
    notice(`${(result.sync && result.sync.message) || '已写回'}，产品管理表已更新。`);
  }));
  $('task-discard').addEventListener('click', () => act(async () => {
    const pending = (state.tasks || {}).pending || { total: 0 };
    if (!window.confirm(`放弃 ${pending.total} 处尚未写回的修改？任务列表恢复为文档中的内容。`)) return;
    state.tasks = await api('/api/workstation/tasks/discard', { method: 'POST' });closeTaskEditor();renderTasks();notice('已放弃未写回的修改。');
  }));
  function inRange(value, from, to) {
    if (!from && !to) return true;
    if (!/^\d{4}-\d{2}-\d{2}$/.test(value || '')) return false;
    return (!from || value >= from) && (!to || value <= to);
  }
  let renderedTaskBatchWarnings;
  function renderTasks() {
    const ledger = state.tasks || { tasks: [] }, tasks = ledger.tasks || [];
    for (const picker of taskRanges) picker.refresh();renderTaskSync(ledger);renderPending(ledger);
    if (renderedTaskBatchWarnings !== ledger.taskBatchWarnings) {
      renderedTaskBatchWarnings = ledger.taskBatchWarnings;
      renderTaskBatchWarnings($('task-batch-warnings'), renderedTaskBatchWarnings);
    }
    const pending = ledger.pending || { added: [], changed: [] }, added = new Set(pending.added.map(task => task.id)), changed = new Set(pending.changed.map(task => task.id));
    const value = id => $(id).value.trim(), batch = value('task-batch-filter').toLowerCase(), no = value('task-no-filter').toLowerCase(), name = value('task-name-filter').toLowerCase();
    const records = tasks.filter(task => (!batch || String(task.batchNo || '').toLowerCase().includes(batch)) && (!no || String(task.taskNo || '').toLowerCase().includes(no))
      && (!name || String(task.name || '').toLowerCase().includes(name))
      && inRange(task.featureDate, value('task-b-from'), value('task-b-to')) && inRange(task.spDate, value('task-sp-from'), value('task-sp-to')));
    // Paged like the interface list; the page is kept across edits and clamped when the list shrinks.
    $('task-records').replaceChildren();state.taskFiltered = records;
    const knownTasks = new Set(tasks.map(task => task.id));for (const id of [...state.taskSelected]) if (!knownTasks.has(id)) state.taskSelected.delete(id);
    const pageTasks = taskPager.slice(records);
    for (const task of pageTasks) {
      const row = element('tr');
      row.dataset.taskId = task.id;
      cell(row, task.batchNo);
      const no = element('div', 'ws-task-no', task.taskNo || '');
      if (added.has(task.id)) no.append(element('span', 'tag tag-increment', '新增'));else if (changed.has(task.id)) no.append(element('span', 'tag tag-warn', '已修改'));
      cell(row, no);cell(row, task.name);cell(row, task.featureDate || '—');cell(row, task.spDate || '—');
      const content = element('div', 'ws-task-content', task.content || '');content.title = task.content || '';cell(row, content);
      const edit = element('button', 'secondary-button', '编辑');edit.type = 'button';edit.setAttribute('aria-label', `编辑任务 ${task.taskNo}`);
      edit.addEventListener('click', () => openTaskEditor(task));
      cell(row, edit).className = 'ws-record-actions';checkFirst(row, state.taskSelected, task.id, `选择任务 ${task.taskNo}`, renderTasks);
      $('task-records').append(row);
    }
    checkHead($('task-records').closest('table'), state.taskSelected, pageTasks.map(task => task.id), '选择本页任务', renderTasks);
    taskBulk.refresh();
    $('task-list-note').textContent = !tasks.length ? '还没有生产任务。可同步“文档路径”中配置的产品管理表，也可以直接新增任务。'
      : `来自 ${ledger.fileName || '产品管理表'}（${ledger.sheet || '已排期'}），${ledger.source === 'git' ? '同步' : '导入'}时间 ${date(ledger.importedAt)}。`;
    taskPager.draw(records.length);
  }
  const taskFields = () => [
    { key: 'batchNo', label: '批次', maxLength: 40 }, { key: 'name', label: '任务名称', maxLength: 300 },
    { key: 'featureDate', label: 'B包时间', type: 'date' }, { key: 'spDate', label: 'SP包时间', type: 'date' }, { key: 'content', label: '改造内容', type: 'textarea', maxLength: 4000 }];
  async function removeTasks(targets) {
    if (!targets.length) return;
    const preview = targets.slice(0, 8).map(task => [task.taskNo, task.name].filter(Boolean).join(' ')).join('\n');
    const more = targets.length > 8 ? `\n另有 ${targets.length - 8} 条` : '';
    if (!window.confirm(`删除勾选的 ${targets.length} 条任务？\n${preview}${more}\n写回文档后才会从产品管理表移除，已关联的版本保留任务编号。`)) return;
    const ids = targets.map(task => task.id);
    state.tasks = await api('/api/workstation/tasks/delete', { method: 'POST', body: JSON.stringify({ ids }) });
    if (ids.includes(state.editingTask)) closeTaskEditor();
    state.taskSelected.clear();renderTasks();notice(`已删除 ${ids.length} 条任务，尚未写回文档。`);
  }
  /** Pushes tasks into the product management workbook on 金山文档: a dry run lists the changes, the user confirms, then it writes. */
  async function pushTasks(records) {
    const ids = records.map(task => task.id);
    const plan = await api('/api/workstation/tasks/push', { method: 'POST', body: JSON.stringify({ ids, dryRun: true }) });
    const lines = [`将推送到云文档“${plan.sheet}”工作表（表头在第 ${plan.headerRow} 行）：`, `· 更新 ${plan.updatedRows} 行，共 ${plan.updatedCells} 个单元格`, `· 追加 ${plan.appendedRows} 行（文档中没有的任务编号）`, `· ${plan.unchanged} 行与文档一致，不写入`];
    for (const row of plan.updated.slice(0, 8)) lines.push(`  第 ${row.row} 行 ${row.key}：${row.changes.map(change => `${change.column}「${change.before || '空'}」→「${change.after}」`).join('；')}`.slice(0, 200));
    if (plan.updated.length > 8) lines.push(`  …… 另有 ${plan.updatedRows - 8} 行`);
    for (const item of plan.renamed || []) lines.push(`· 表头“${item.from}”改为“${item.to}”`);
    if (plan.missing.length) lines.push(`文档表头中没有这些列，不会写入：${plan.missing.join('、')}`);
    if (plan.withoutVersions) lines.push(`${plan.withoutVersions} 条任务在版本发布清单中没有关联版本，版本号单元格保持原样。`);
    if (plan.withoutKey.length) lines.push(`${plan.withoutKey.length} 条任务没有任务编号，不推送。`);
    if (plan.duplicates.length) lines.push(`文档中有重复的任务编号：${plan.duplicates.map(item => item.key).join('、')}，按出现顺序对应。`);
    if (plan.skipped.length) lines.push(`${plan.skipped.length} 个单元格处于合并单元格中，不写入。`);
    if (!plan.updatedRows && !plan.appendedRows && !(plan.renamed || []).length) { notice(`云文档“${plan.sheet}”与这 ${ids.length} 条任务一致，没有需要推送的内容。`);return; }
    lines.push('', `只改上面列出的单元格${(plan.renamed || []).length ? '和表头' : ''}，不改工作表和格式；文档中多出的行保持不变。确认推送吗？`);
    if (!window.confirm(lines.join('\n'))) return;
    const result = await api('/api/workstation/tasks/push', { method: 'POST', body: JSON.stringify({ ids, dryRun: false }) });
    notice(`已推送到云文档“${result.sheet}”：更新 ${result.updatedRows} 行（${result.updatedCells} 个单元格），追加 ${result.appendedRows} 行${(result.renamed || []).length ? `，表头“${result.renamed.map(item => item.from).join('、')}”已改为“${result.renamed.map(item => item.to).join('、')}”` : ''}。`);
  }
  const taskBulk = attachBulkTools($('task-bulk'), {
    label: '生产任务', keyHeader: '任务编号', fields: taskFields, push: records => pushTasks(records),
    selected: () => ((state.tasks || {}).tasks || []).filter(task => state.taskSelected.has(task.id)), filtered: () => state.taskFiltered,
    clearSelection: () => { state.taskSelected.clear();renderTasks(); },
    actions: [{ text: count => `删除 ${count} 条任务`, name: '删除勾选的任务', run: removeTasks }],
    exportTable: records => ({ fileName: `生产任务_${new Date().toISOString().slice(0, 10)}.xlsx`, sheet: '生产任务', headers: ['批次', '任务编号', '任务名称', 'B包时间', 'SP包时间', '改造内容'],
      rows: records.map(task => [task.batchNo, task.taskNo, task.name, task.featureDate, task.spDate, task.content].map(value => value ?? '')) }),
    find: key => ((state.tasks || {}).tasks || []).filter(task => task.taskNo === key).map(task => ({ ...task, label: task.taskNo })),
    read: (task, field) => task[field.key] ?? '', run: action => act(action),
    apply: async items => {
      state.tasks = await api('/api/workstation/tasks/batch', { method: 'POST', body: JSON.stringify({ updates: items.map(({ target, values }) => ({ id: target.id, fields: values })) }) });
      state.taskSelected.clear();renderTasks();notice(`已修改 ${items.length} 个任务，尚未写回文档。`);
    },
  });
  const taskPager = attachPager('task', '任务', { get: () => ({ page: state.taskPage, size: state.taskPageSize }), set: ({ page, size }) => { if (page !== undefined) state.taskPage = page;if (size !== undefined) state.taskPageSize = size; }, render: () => renderTasks() });
  for (const id of TASK_FILTERS) $(id).addEventListener('input', () => { state.taskPage = 0;renderTasks(); });
  $('reset-task-filters').addEventListener('click', () => { for (const id of TASK_FILTERS) $(id).value = '';state.taskPage = 0;renderTasks(); });

  let system = null;
  const settingsTables = createSettingsTables(module => {
    $('system-artifacts').replaceChildren(artifactTable(system.artifacts[module] || []));
  }, notice);
  const productDirectory = createProductDirectory();
  let systemImport = null;
  async function loadSystemSettings() {
    renderSystemSettings(await api('/api/settings/system'));
  }
  function renderSystemSettings(settings) {
    system = settings;
    productDirectory.set(system.products);
    $('system-delivery-directories').replaceChildren(directoryFields(system.directories));
    for (const module of system.modules) {
      for (const id of ['interface-module', 'version-module-filter']) {
        const option = [...$(id).options].find(item => item.value === module.module);
        if (option) option.textContent = `${module.module} · ${module.name}`;
      }
    }
    $('system-environments').textContent = `测试环境（可选） ${system.testEnvironments.join('、')}`;
    settingsTables.set(settings);
    $('system-form').hidden = false;
  }
  const transferLabels = { modules: '模块', versionTypes: '版本类型', filenames: '参数配置文件名' };
  let importScope = '', importTrigger = null;
  function resetSystemPreview() {
    systemImport = null;$('system-import-summary').textContent = '';$('system-import-stage').hidden = true;
  }
  function openSystemImport(scope, trigger) {
    const panel = $('system-import');
    const close = !panel.hidden && scope === importScope;
    importScope = scope;
    importTrigger = trigger;
    resetSystemPreview();
    $('system-import-file').value = '';
    $('system-import-title').textContent = scope ? '导入' + transferLabels[scope] : '导入配置';
    panel.hidden = close;
    if (!close) $('system-import-file').focus();
  }
  $('system-import-open').addEventListener('click', event => openSystemImport('', event.currentTarget));
  $('system-import-cancel').addEventListener('click', () => {
    resetSystemPreview();
    $('system-import-file').value = '';
    $('system-import').hidden = true;
    if (importTrigger) importTrigger.focus();
  });
  document.querySelectorAll('[data-system-transfer]').forEach(toolbar => {
    const scope = toolbar.dataset.systemTransfer;
    const download = element('a', 'secondary-button', scope === 'filenames' ? '导出全部模块文件名' : '导出本表');
    download.href = '/api/settings/system/export?scope=' + scope;
    download.download = '';
    download.setAttribute('aria-label', '导出' + transferLabels[scope]);
    const upload = element('button', 'secondary-button', '导入更新');
    upload.type = 'button';
    upload.setAttribute('aria-label', '导入' + transferLabels[scope]);
    upload.addEventListener('click', () => openSystemImport(scope, upload));
    toolbar.append(download, upload);
  });
  $('system-import-file').addEventListener('change', resetSystemPreview);
  $('system-import-preview').addEventListener('click', () => act(async () => {
    const file = $('system-import-file').files[0];
    if (!file) throw new Error('请先选择系统配置 XLSX 文件');
    resetSystemPreview();
    const body = new FormData();body.append('file', file);
    const query = importScope ? '?scope=' + importScope : '';
    systemImport = await api('/api/settings/system/import/preview' + query, { method: 'POST', body });
    $('system-import-summary').textContent = importScope
      ? `已校验 ${systemImport.rows} 行${transferLabels[importScope]}。加载后将更新草稿中的对应行。`
      : `已校验 ${systemImport.rows} 行。加载会替换未保存的草稿，表外记录按已保存配置保留。`;
    $('system-import-stage').hidden = false;
  }));
  $('system-import-stage').addEventListener('click', async () => {
    await act(() => {
      if (!systemImport) return;
      if (importScope) {
        if (system.revision !== systemImport.settings.revision) throw new Error('配置版本已变化，请核对最新配置后重新预览导入。');
        settingsTables.applyImport(importScope, systemImport.settings, systemImport.keys);
      } else {
        renderSystemSettings(systemImport.settings);
      }
      resetSystemPreview();
      $('system-import').hidden = true;$('system-import-file').value = '';
      notice('配置已加载到草稿，核对后点击“保存配置”。');
    });
    if ($('system-import').hidden && importTrigger) importTrigger.focus();
  });
  $('system-form').addEventListener('submit', event => {
    event.preventDefault();
    act(async () => {
      const tableValues = settingsTables.values();
      const artifacts = Object.fromEntries(Object.values(system.artifacts).flat().map(rule => [rule.component, rule]));
      const settings = await api('/api/settings/system', { method: 'PUT', body: JSON.stringify({ revision: system.revision,
        ...tableValues,
        products: productDirectory.get(), delivery: { directories: system.directories, artifacts } }) });
      renderSystemSettings(settings);notice('系统配置已保存。');onSystemSettingsSaved();
    });
  });

  // Settings › document sources: where each original document comes from, and how it differs from the page records.
  const SOURCE_TYPES = [['none', '未配置'], ['wps', '金山文档'], ['git', 'git 仓库'], ['url', '下载链接'], ['file', '服务器文件']];
  async function documentSettings() {
    const [documents, pushes] = await Promise.all([api('/api/settings/documents'), api('/api/settings/cloud-push')]);
    state.documents = documents;state.cloudPush = pushes;renderDocuments();
  }
  /** The 推送到云文档 part of a document card: the cloud document, its shared script's webhook and the user's script token. */
  function cloudPushSection(doc) {
    const push = (state.cloudPush || []).find(item => item.id === doc.id);if (!push) return null;
    const box = element('section', 'ws-doc-push');box.setAttribute('aria-label', `${doc.name}推送到云文档`);
    box.append(element('h3', '', '推送到云文档'));
    const last = push.lastPush ? `上次推送 ${date(push.lastPush.at)}：${push.lastPush.message}` : '还没有推送过。';
    box.append(element('p', `ws-doc-status${push.lastPush && !push.lastPush.ok ? ' ws-sync-error' : ''}`, push.configured ? last : '未配置。配置后，生产任务页的“导出”换成“推送到云文档”。'));
    const steps = element('ol', 'field-hint ws-doc-steps');
    for (const text of ['在金山文档中打开这份产品管理表，进入“效率 › 高级开发 › AirScript 脚本编辑器”。',
      '在“文档共享脚本”中新建 2.0 脚本，点下方“复制推送脚本”，把内容整段粘贴进去并保存。',
      '在侧边栏这个脚本的“更多”菜单里复制 webhook 链接，填到下面。',
      '在编辑器工具栏点“脚本令牌”，创建并复制令牌，填到下面。令牌代表你的账号，只保存在服务器上，页面不会再显示。'])
      steps.append(element('li', '', text));
    box.append(steps);
    const link = textInput(push.link, 'https://www.kdocs.cn/l/…（可选，推送后可直接打开）'), webhook = textInput(push.webhook, 'https://www.kdocs.cn/api/v3/ide/file/…/script/…/sync_task');
    const token = textInput('', push.tokenSet ? '已设置，留空保持不变' : '脚本编辑器里生成的脚本令牌', 'password');
    const form = element('div', 'ws-doc-form');
    form.append(field('云文档链接', link, '链接后面的 ?kmonFrom=… 等参数会自动去掉'), field('webhook 链接', webhook, '清空后保存即停止推送'), field('脚本令牌（AirScript-Token）', token));
    box.append(form);
    if (push.link) { const open = element('a', 'text-button', '打开云文档');open.href = push.link;open.target = '_blank';open.rel = 'noopener noreferrer';box.append(open); }
    const actions = element('div', 'ws-actions');
    actions.append(button('保存推送配置', async () => {
      const saved = await api(`/api/settings/cloud-push/${encodeURIComponent(doc.id)}`, { method: 'PUT', body: JSON.stringify({ link: link.value, webhook: webhook.value, token: token.value || null }) });
      state.cloudPush = state.cloudPush.map(item => (item.id === doc.id ? saved : item));renderDocuments();notice(saved.configured ? `${doc.name}的推送配置已保存，可以点“测试连接”核对。` : `${doc.name}已停止推送到云文档。`);
    }, `保存 ${doc.name} 推送配置`), button('测试连接', async () => {
      const result = await api(`/api/settings/cloud-push/${encodeURIComponent(doc.id)}/test`, { method: 'POST' });
      const renames = (result.renamed || []).map(item => `“${item.from}”`).join('、');
      notice(`连接正常：找到“${result.sheet}”工作表，表头在第 ${result.headerRow} 行，现有 ${result.records} 条记录。${result.missing.length ? `表头中没有这些列，推送时不会写入：${result.missing.join('、')}。` : ''}${renames ? `第一次推送时会把表头${renames}改为“版本号”。` : ''}测试不写入文档。`);
    }, `测试 ${doc.name} 云文档连接`), button('复制推送脚本', async () => {
      const response = await fetch('/api/settings/cloud-push-script');if (!response.ok) throw new Error('读取推送脚本失败');
      const text = await response.text();
      try { await navigator.clipboard.writeText(text);notice('推送脚本已复制，请粘贴到金山文档的共享脚本中并保存。'); }
      catch { scriptBox.hidden = false;scriptBox.querySelector('textarea').value = text;notice('浏览器不允许直接复制，请在下方文本框中全选复制。'); }
    }, '复制推送脚本'));
    const scriptBox = element('div', 'ws-doc-script');scriptBox.hidden = true;const area = document.createElement('textarea');area.readOnly = true;area.rows = 10;area.setAttribute('aria-label', '推送脚本');scriptBox.append(area);
    box.append(actions, scriptBox);
    return box;
  }
  function sourceSummary(doc) {
    if (doc.type === 'git') return `git 仓库 ${doc.repository} · ${doc.path}${doc.pull ? '' : '（不自动 pull）'}`;
    if (doc.type === 'url') return `下载链接 ${doc.url}${doc.tokenSet ? ' · 已设置令牌' : ''}`;
    if (doc.type === 'file') return `服务器文件 ${doc.file}`;
    if (doc.type === 'wps') return `金山文档 ${doc.driveId} / ${doc.fileId}`;
    return '未配置，只能在页面手动上传';
  }
  function field(label, input, hint) {
    const wrap = element('label', 'ws-doc-field');wrap.append(element('span', '', label), input);if (hint) wrap.append(element('small', 'field-hint', hint));return wrap;
  }
  function textInput(value, placeholder, type = 'text') { const input = document.createElement('input');input.type = type;input.value = value || '';input.placeholder = placeholder;input.autocomplete = 'off';input.spellcheck = false;return input; }
  function renderDocuments() {
    const list = $('document-list');list.replaceChildren();
    for (const doc of state.documents || []) {
      const card = element('section', 'card ws-card ws-doc-card');card.dataset.documentId = doc.id;
      const head = element('div', 'ws-doc-head');head.append(element('h2', '', doc.name), element('span', 'tag tag-plain', doc.description));card.append(head);
      const current = doc.current ? `页面记录：${doc.current.name || '—'}，${doc.kind === 'tasks' ? '更新' : '导入'}于 ${date(doc.current.at)}${doc.current.size ? `，${doc.current.size}` : ''}${doc.current.revision ? `（${doc.current.revision}）` : ''}` : '页面记录：尚未导入';
      const last = doc.lastCheck ? `；上次对比 ${date(doc.lastCheck.at)}：${doc.lastCheck.message}` : '';
      const status = element('p', `ws-doc-status${doc.lastCheck && !doc.lastCheck.ok ? ' ws-sync-error' : ''}`, current + last);card.append(status);

      const form = element('div', 'ws-doc-form'), types = element('div', 'ws-doc-types');types.setAttribute('role', 'radiogroup');types.setAttribute('aria-label', `${doc.name}获取方式`);
      let type = doc.type;const panes = {};
      const repository = textInput(doc.repository, '如 D:\\docs\\tbps-docs'), path = textInput(doc.path, '如 docs/T-BPS产品管理.xlsx');
      const pull = document.createElement('input');pull.type = 'checkbox';pull.checked = doc.type !== 'git' || doc.pull;
      const url = textInput(doc.url, 'https://…（能直接下载 xlsx 的地址）'), header = textInput(doc.headerName, 'Authorization'), token = textInput('', doc.tokenSet ? '已设置，留空保持不变' : '可选', 'password');
      const clearToken = document.createElement('input');clearToken.type = 'checkbox';
      const file = textInput(doc.file, '如 \\\\fileserver\\share\\T-BPS产品管理.xlsx');
      panes.git = element('div', 'ws-doc-pane');panes.git.append(field('仓库克隆目录（服务器上的绝对路径）', repository), field('文档在仓库内的路径', path));
      const pullLabel = element('label', 'ws-doc-check');pullLabel.append(pull, element('span', '', '获取前先执行 git pull'));panes.git.append(pullLabel);
      panes.url = element('div', 'ws-doc-pane');panes.url.append(field('下载地址', url), field('令牌请求头', header, '留空时使用 Authorization'), field('令牌', token, '只保存在服务器，不会再显示'));
      if (doc.tokenSet) { const clear = element('label', 'ws-doc-check');clear.append(clearToken, element('span', '', '清除已保存的令牌'));panes.url.append(clear); }
      panes.file = element('div', 'ws-doc-pane');panes.file.append(field('文件路径（服务器上的绝对路径，可为共享目录）', file));
      const apiBase = textInput(doc.apiBase, 'https://openapi.wps.cn'), appId = textInput(doc.appId, '企业自建应用的 APPID'), appSecret = textInput('', doc.appSecretSet ? '已设置，留空保持不变' : '企业自建应用的 APPKEY', 'password');
      const driveId = textInput(doc.driveId, '文件所在驱动盘的 drive_id'), fileId = textInput(doc.fileId, '产品管理表的 file_id');
      const signed = document.createElement('input');signed.type = 'checkbox';signed.checked = Boolean(doc.signed);
      panes.wps = element('div', 'ws-doc-pane');
      panes.wps.append(field('开放平台地址', apiBase, '公有云为 https://openapi.wps.cn；私有化部署填写内网的开放平台地址'), field('应用 APPID', appId), field('应用 APPKEY', appSecret, '只保存在服务器，不会再显示'),
        field('驱动盘 drive_id', driveId), field('文件 file_id', fileId, '应用需要“查询和管理文件”（kso.file.readwrite）权限；文件须为上传的 .xlsx'));
      const signedLabel = element('label', 'ws-doc-check');signedLabel.append(signed, element('span', '', '应用已开启接口签名（KSO-1）'));panes.wps.append(signedLabel);
      for (const [value, label] of SOURCE_TYPES) {
        const option = element('button', 'ws-doc-type', label);option.type = 'button';option.dataset.type = value;option.setAttribute('role', 'radio');
        option.addEventListener('click', () => { type = value;paint(); });types.append(option);
      }
      let auto = null;
      if (doc.autoSyncAvailable) { auto = document.createElement('input');auto.type = 'checkbox';auto.checked = doc.autoSync; }
      function paint() {
        for (const option of types.children) { const on = option.dataset.type === type;option.classList.toggle('active', on);option.setAttribute('aria-checked', String(on)); }
        for (const [key, pane] of Object.entries(panes)) pane.hidden = key !== type;
        if (auto) auto.closest('label').hidden = type === 'none';
      }
      form.append(field('获取方式', types), panes.wps, panes.git, panes.url, panes.file);
      if (auto) { const label = element('label', 'ws-doc-check');label.append(auto, element('span', '', '每天 10:00、16:00 自动按文档更新（文档有变化时）'));form.append(label); }
      card.append(form);paint();

      const actions = element('div', 'ws-actions');
      actions.append(button('保存配置', async () => {
        const body = { type, repository: repository.value, path: path.value, pull: pull.checked, url: url.value, headerName: header.value, token: token.value || null, clearToken: clearToken.checked, file: file.value, autoSync: auto ? auto.checked : false,
          apiBase: apiBase.value, appId: appId.value, appSecret: appSecret.value || null, driveId: driveId.value, fileId: fileId.value, signed: signed.checked };
        const saved = await api(`/api/settings/documents/${encodeURIComponent(doc.id)}`, { method: 'PUT', body: JSON.stringify(body) });
        state.documents = state.documents.map(item => (item.id === doc.id ? saved : item));renderDocuments();notice(`${doc.name}的获取方式已保存。`);
      }, `保存 ${doc.name} 配置`));
      const compare = button('对比文档与页面记录', async () => {
        const result = await api(`/api/settings/documents/${encodeURIComponent(doc.id)}/compare`, { method: 'POST' });
        state.compare = { ...result, document: doc.id };await documentSettings();notice(result.same ? `${doc.name}与页面记录一致。` : `${doc.name}与页面记录有差异，请在下方核对。`);
      }, `对比 ${doc.name}`);
      compare.disabled = doc.type === 'none';compare.title = doc.type === 'none' ? '先配置获取方式并保存' : '';actions.append(compare);
      card.append(actions);
      const pushSection = cloudPushSection(doc);if (pushSection) card.append(pushSection);
      if (state.compare && state.compare.document === doc.id) card.append(compareResult(doc, state.compare));
      list.append(card);
    }
  }
  function diffTable(headers, rows) {
    const table = element('table', 'ws-table'), head = element('tr');for (const text of headers) head.append(element('th', '', text));
    const thead = element('thead');thead.append(head);const body = element('tbody');for (const row of rows) body.append(row);table.append(thead, body);
    const scroll = element('div', 'ws-table-scroll');scroll.append(table);return scroll;
  }
  function compareResult(doc, result) {
    const box = element('div', 'ws-doc-compare');
    box.append(element('p', 'ws-doc-compare-title', `对比 ${result.fileName}${result.revision ? `（${result.revision}）` : ''}，获取于 ${date(result.fetchedAt)}`));
    if (result.kind === 'tasks') {
      box.append(element('p', '', result.same ? '文档与页面记录一致，无需更新。' : `文档 ${result.documentCount} 条，页面 ${result.currentCount} 条：新增 ${result.addedCount}、删除 ${result.removedCount}、修改 ${result.changedCount}。`));
      if (result.localEdits) box.append(element('p', 'ws-sync-error', `页面上有 ${result.localEdits} 处修改尚未写回${result.documentChanged ? '，且文档在上次获取后被别人改过' : ''}：下面的差异包含这些修改。按文档更新会丢弃它们；${result.documentChanged ? '如需保留，请记下后在更新后重新修改。' : '如需保留，请到“生产任务”页写回。'}`));
      const rows = [];
      const plain = (action, item, detail) => { const row = element('tr');cell(row, action);cell(row, item.batchNo);cell(row, item.taskNo);cell(row, item.name);cell(row, detail);rows.push(row); };
      for (const item of result.added) plain('新增', item, '');
      for (const item of result.removed) plain('删除', item, '');
      for (const item of result.changed) {
        const list = element('dl', 'ws-doc-fields');for (const change of item.fields) list.append(element('dt', '', change.field), element('dd', '', `${change.before || '（空）'}\n→ ${change.after || '（空）'}`));
        plain('修改', item, list);
      }
      if (rows.length) box.append(diffTable(['变更', '批次', '任务编号', '任务名称', '字段差异'], rows));
      if (result.warnings && result.warnings.length) { const list = element('ul', 'ws-issues');list.replaceChildren(...result.warnings.map(text => element('li', '', text)));box.append(list); }
      if (!result.same) {
        const actions = element('div', 'ws-actions');
        actions.append(button('按文档更新生产任务', async () => {
          if (!window.confirm(`用 ${result.fileName} 更新生产任务？新增 ${result.addedCount}、删除 ${result.removedCount}、修改 ${result.changedCount}。${result.localEdits ? `页面上 ${result.localEdits} 处尚未写回的修改将被丢弃。` : ''}`)) return;
          const saved = await api(`/api/settings/documents/${encodeURIComponent(doc.id)}/apply`, { method: 'POST', body: JSON.stringify({ token: result.token }) });
          renderTaskBatchWarnings($('document-task-batch-warnings'), saved.taskBatchWarnings);
          state.compare = null;state.tasks = null;await documentSettings();notice('生产任务已按文档更新。');
        }, `按文档更新 ${doc.name}`));
        box.append(actions);
      }
    } else if (result.gateway) {
      const plan = result.plan;
      box.append(element('p', '', plan.initial ? `页面尚无 ${doc.module} 文件网关清单，确认后将按文档建立。` : result.same ? '文档与页面记录一致，无需更新。' : `新增 ${plan.added}、修改 ${plan.changed}、移除 ${plan.removed}、未变更 ${plan.unchanged}。`));
      if (plan.warnings.length) { const list = element('ul', 'ws-issues');list.replaceChildren(...plan.warnings.map(text => element('li', '', text)));box.append(list); }
      if (plan.changeCount) box.append(element('p', 'field-hint', `变更明细请在“接口汇总”页选择 ${doc.module}，点“从文档路径获取并预览”核对。`));
      if (!result.same) {
        const actions = element('div', 'ws-actions');
        actions.append(button(plan.initial ? '按文档建立清单' : '确认导入文件网关清单', async () => {
          if (!window.confirm(`确认将 ${plan.name} 导入 ${doc.module} 文件网关接口清单？新增 ${plan.added}、修改 ${plan.changed}、移除 ${plan.removed}。${plan.edited ? `\n${plan.edited} 条页面修改会被新表覆盖。` : ''}`)) return;
          await api(`/api/workstation/gateway/${encodeURIComponent(doc.module)}/imports/${encodeURIComponent(plan.token)}/confirm`, { method: 'POST', body: JSON.stringify({ revision: plan.revision }) });
          state.compare = null;await documentSettings();notice('文件网关接口清单已导入。');
        }, `确认导入 ${doc.name}`));
        box.append(actions);
      }
    } else {
      const plan = result.plan;
      box.append(element('p', '', plan.initial ? `页面尚无 ${doc.module} 初版，确认后将按文档建立初版（${plan.incoming} 个 apsysid）。` : result.same ? '文档与页面记录一致，无需更新。' : `新增 ${plan.added}、修改 ${plan.updated}、删除 ${plan.deleted}、未变更 ${plan.unchanged}；保留文档未包含的原记录 ${plan.retained} 条。`));
      const rows = plan.changes.slice(0, 200).map(change => {
        const row = element('tr'), entry = change.after || change.before;cell(row, change.action);cell(row, change.apsysid);cell(row, entry.fileType);
        const before = importFields(change.before, plan.module), after = importFields(change.after, plan.module), list = element('dl', 'ws-doc-fields');
        for (const key of new Set([...Object.keys(before), ...Object.keys(after)])) if (before[key] !== after[key]) list.append(element('dt', '', key), element('dd', '', `${before[key] ?? '（无）'}\n→ ${after[key] ?? '（无）'}`));
        cell(row, list);return row;
      });
      if (rows.length) box.append(diffTable(['变更', 'apsysid', '文件类型', '字段差异'], rows));
      if (plan.changes.length > 200) box.append(element('p', 'field-hint', `仅显示前 200 项，共 ${plan.changes.length} 项。`));
      if (plan.warnings.length) { const list = element('ul', 'ws-issues');list.replaceChildren(...plan.warnings.map(text => element('li', '', text)));box.append(list); }
      if (!result.same) {
        const actions = element('div', 'ws-actions');
        actions.append(button(plan.initial ? '按文档建立初版' : '确认导入接口汇总', async () => {
          if (!window.confirm(`确认将 ${plan.name} 导入 ${plan.module} 生产接口台账？新增 ${plan.added}、修改 ${plan.updated}、删除 ${plan.deleted}。`)) return;
          await api(`/api/workstation/interfaces/${encodeURIComponent(plan.module)}/imports/${encodeURIComponent(plan.token)}/confirm`, { method: 'POST', body: JSON.stringify({ revision: plan.revision }) });
          state.compare = null;state.summary = null;await documentSettings();notice('接口汇总已导入，生产台账及转发、权限清单已同步更新。');
        }, `确认导入 ${doc.name}`));
        box.append(actions);
      }
    }
    return box;
  }
  async function openPlan(id) { state.plan = await api(`/api/workstation/versions/${encodeURIComponent(id)}/changes`);renderPlan();$('version-review').scrollIntoView?.({ block: 'start' }); }
  function publishBlocked(plan) { return plan.blocked || plan.baselineRequired || plan.issues.length > 0; }
  function renderPlan() {
    const plan = state.plan, version = plan.version;$('version-review').hidden = false;
    const withInterfaces = updatesInterfaces(version);
    const environment = version.environment ? ` · 测试环境 ${version.environment}` : '';
    const activity = withInterfaces ? `SQL ${version.sqlFiles} 份，接口配置操作 ${plan.operations.length} 条，汇总变化 ${plan.changes.length} 项` : '仅记录发布状态';
    $('review-title').textContent = `${version.version} · ${STATUS_LABELS[versionStatus(version)]}`;
    $('review-description').textContent = `${version.module} · ${version.batchNo}${environment} · ${formatBytes(version.size)} · ${activity}${version.publishedAt ? ` · 最近发布 ${date(version.publishedAt)}` : ''}`;
    for (const [id, items] of [['review-errors', plan.errors], ['review-warnings', plan.warnings]]) $(id).replaceChildren(...items.map(text => element('li', '', text)));
    $('review-problems').hidden = !plan.errors.length && !plan.issues.length;
    $('review-problems-title').textContent = publishBlocked(plan) ? '无法标记已发布' : '发布前需补充';
    $('review-advisories').hidden = !plan.warnings.length;
    $('review-sql-issues').replaceChildren(...plan.issues.map(issue => element('li', '', `${issue.file} · 第 ${issue.line} 行：${issue.message}`)));
    $('mark-published').hidden = version.published;$('revoke-published').hidden = !version.published;
    $('mark-published').textContent = withInterfaces ? '标记已发布并更新汇总' : '标记已发布';
    $('mark-published').disabled = publishBlocked(plan);
    $('review-interface-changes').hidden = !withInterfaces;
    $('review-interface-sql').hidden = !withInterfaces;
    $('review-changes').replaceChildren();
    $('review-operations').replaceChildren();
    if (!withInterfaces) return;
    const showWorktime = showInterfaceWorktime(version.module);
    const headings = ['变更', 'apsysid', '系统名称', '文件类型', '文件名称', '申请渠道', '文本格式', '文本正则（原值 → 新值）'];
    if (showWorktime) headings.push('营业时间');
    headings.push('权限ID');
    if (version.module === 'DFILE') headings.push('支持自动转发', '关联 FTP 服务码');
    const head = element('tr');head.append(...headings.map(title => element('th', '', title)));$('review-change-head').replaceChildren(head);
    for (const change of plan.changes) {
      const entry = change.after || change.before, row = element('tr');row.dataset.apsysid = change.apsysid;
      cell(row, change.action);cell(row, change.apsysid);
      const editable = !version.published && change.action === '新增';
      const input = (field, value, required = false) => {
        const control = element('input');control.type = 'text';control.value = value || '';control.dataset.field = field;control.maxLength = 5000;control.required = required;control.setAttribute('aria-label', `${change.apsysid} ${field}`);return control;
      };
      cell(row, editable ? input('系统名称', entry.systemName, true) : entry.systemName);cell(row, entry.fileType);
      cell(row, editable ? input('文件名称', entry.fields['文件名称'], true) : entry.fields['文件名称']);
      if (editable) {
        const select = element('select');select.dataset.field = '申请渠道';select.required = true;select.setAttribute('aria-label', `${change.apsysid} 申请渠道`);
        for (const [label, value] of [['请选择', ''], ['A.WEB渠道', 'A.WEB渠道'], ['B.自动转发', 'B.自动转发'], ['C.WEB渠道+自动转发渠道', 'C.WEB渠道+自动转发渠道']]) select.append(new Option(label, value));
        const channel = entry.fields['申请渠道'] || '';if (channel && ![...select.options].some(option => option.value === channel)) select.append(new Option(channel, channel));select.value = channel;cell(row, select);
      } else cell(row, entry.fields['申请渠道']);
      cell(row, editable ? input('文本格式', entry.fields['文本格式']) : entry.fields['文本格式']);
      const oldRegex = change.before?.fields['文本正则'] || '', newRegex = change.after?.fields['文本正则'] || '';
      cell(row, element('pre', 'ws-value', oldRegex === newRegex ? newRegex : `${oldRegex || '（空）'}\n→ ${newRegex || '（空）'}`));
      if (showWorktime) cell(row, entry.fields['营业时间']);
      cell(row, entry.permissionIds.join('、'));
      if (version.module === 'DFILE') {
        const sql = entry.sql || {};
        cell(row, ({ '0': '否', '1': '是' })[sql.isforauto] || '—');
        cell(row, [...new Set([sql.ftpsrvcde, sql.retsrvcde].filter(Boolean))].join('、') || '—');
      }
      $('review-changes').append(row);
    }
    for (const operation of plan.operations) {
      const row = element('tr');for (const value of [operation.file, operation.line, operation.table, operation.action, operation.keys.join('、'), JSON.stringify(operation.values)]) cell(row, value);$('review-operations').append(row);
    }
  }
  $('mark-published').addEventListener('click', () => act(async () => {
    const plan = state.plan;if (!plan || plan.version.published || publishBlocked(plan)) return;
    const overrides = {};
    for (const row of $('review-changes').rows) for (const input of row.querySelectorAll('[data-field]')) {
      if (input.required && !input.value.trim()) throw new Error(`请补充 ${input.getAttribute('aria-label')}`);
      (overrides[row.dataset.apsysid] ||= {})[input.dataset.field] = input.value;
    }
    const withInterfaces = updatesInterfaces(plan.version);
    if (!window.confirm(`确认 ${plan.version.version} 已在外部发布成功？${withInterfaces ? '将更新生产接口汇总。' : '本次仅记录发布状态。'}`)) return;
    const body = { revision: plan.revision };
    if (withInterfaces) body.overrides = overrides;
    await api(`/api/workstation/versions/${encodeURIComponent(plan.version.id)}/publish`, { method: 'POST', body: JSON.stringify(body) });
    await versions();await openPlan(plan.version.id);notice(withInterfaces ? '已标记发布，生产接口汇总已同步更新。' : '已记录为已发布。');
  }));
  $('revoke-published').addEventListener('click', () => act(async () => {
    const plan = state.plan;if (!plan?.version.published) return;
    const withInterfaces = updatesInterfaces(plan.version);
    const effect = withInterfaces ? '并还原接口汇总？实际版本回退需在外部完成。' : '？本次仅记录发布状态。';
    if (!window.confirm(`撤销 ${plan.version.version} 的发布标记${effect}`)) return;
    await api(`/api/workstation/versions/${encodeURIComponent(plan.version.id)}/revoke`, { method: 'POST', body: JSON.stringify({ revision: plan.revision }) });
    await versions();await openPlan(plan.version.id);notice(withInterfaces ? '发布标记已撤销，生产接口汇总已还原。' : '发布标记已撤销。');
  }));
  $('close-review').addEventListener('click', () => { $('version-review').hidden = true;state.plan = null; });
  $('refresh-versions').addEventListener('click', () => act(versions));
  const versionPager = attachPager('version', '版本', { get: () => ({ page: state.versionPage, size: state.versionPageSize }), set: ({ page, size }) => { if (page !== undefined) state.versionPage = page;if (size !== undefined) state.versionPageSize = size; }, render: () => renderVersions() });
  const firstVersionPage = () => { state.versionPage = 0;renderVersions(); };
  function clearVersionFilters() {
    for (const id of ['version-name-filter', 'version-batch-filter', 'version-task-filter', 'version-module-filter', 'version-status-filter', 'version-env-filter']) $(id).value = '';
  }
  function locateVersion(id) {
    const version = state.versions.find(item => item.id === id);
    if (!version) { notice('版本发布清单中找不到这条记录，请刷新生产任务后重新核对。', true);return; }
    clearVersionFilters();
    $('version-name-filter').value = version.version;
    state.versionSelected.clear();versionBulk.reset();
    state.plan = null;$('version-review').hidden = true;
    const matching = state.versions.filter(item => item.version.toLowerCase().includes(version.version.toLowerCase()));
    state.versionPage = Math.floor(matching.indexOf(version) / state.versionPageSize);
    renderVersions();
    $('version-records').querySelector('[aria-current="location"]')?.scrollIntoView?.({ block: 'center' });
  }
  for (const id of ['version-module-filter', 'version-status-filter', 'version-env-filter']) $(id).addEventListener('change', firstVersionPage);
  for (const id of ['version-name-filter', 'version-batch-filter', 'version-task-filter']) $(id).addEventListener('input', firstVersionPage);
  $('reset-version-filters').addEventListener('click', () => { clearVersionFilters();firstVersionPage(); });

  async function interfaces() {
    clearImportPreview();interfaceBulk.reset();
    const module = $('interface-module').value, isGateway = gatewayModules.includes(module);
    // File gateway modules keep their own list (接口明细 and 涉及系统 of the BPS file gateway workbook).
    $('interface-text').hidden = isGateway;$('interface-gateway').hidden = !isGateway;
    if (isGateway) { await gateway.load(module);return; }
    state.summary = await api(`/api/workstation/interfaces/${encodeURIComponent(module)}?includeDeleted=true`);
    configureInterfaceTabs(module, state.interfaceView);
    state.page = 0;state.interfaceSelected.clear();renderInterfaces();
  }
  const fieldFilters = ['interface-system-filter', 'interface-code-filter', 'interface-type-filter', 'interface-name-filter', 'interface-permission-group-filter'];
  let nameFilterTimer;
  function cancelNameFilter() { clearTimeout(nameFilterTimer);nameFilterTimer = undefined; }
  function clearInterfaceFilters() {
    for (const id of fieldFilters) $(id).value = '';
    $('interface-deleted-filter').checked = false;
    cancelNameFilter();
    state.typeSelection = null;state.validateTypeScope = false;closeTypeSuggestions();state.page = 0;
  }
  function detailSources(row, view) {
    if (view === 'entries' && row.variants?.length) return row.variants.map(fields => ({
      system: englishSystem(fields._sheet || row.systemName, fields._group || row.systemGroup), code: fields['系统标识'] || row.systemCode,
      type: fields['文件类型'] || row.fileType, name: fields['文件名称'] || '',
    }));
    const systems = row.systemNames?.length ? row.systemNames : [row.systemName];
    return systems.map(system => ({ system, code: row.systemCode, type: row.fileType, name: row.fields?.['文件名称'] || '' }));
  }
  function filterOptions(id, values, placeholder) {
    const select = $(id), selected = select.value;
    const options = [...new Set(values.map(value => String(value ?? '')).filter(Boolean))].sort((a, b) => a.localeCompare(b, 'zh-CN', { numeric: true }));
    select.replaceChildren(new Option(placeholder, ''), ...options.map(value => new Option(value, value)));
    select.value = options.includes(selected) ? selected : '';
  }
  function closeTypeSuggestions() {
    state.typeOpen = false;state.typeIndex = -1;
    $('interface-type-suggestions').hidden = true;$('interface-type-filter').setAttribute('aria-expanded', 'false');$('interface-type-filter').removeAttribute('aria-activedescendant');
  }
  function selectType(value) {
    if (state.busy) return;
    $('interface-type-filter').value = value;state.typeSelection = value || null;state.page = 0;closeTypeSuggestions();renderInterfaces();
  }
  function renderTypeSuggestions() {
    const input = $('interface-type-filter'), list = $('interface-type-suggestions');
    list.hidden = !state.typeOpen || state.busy;input.setAttribute('aria-expanded', String(!list.hidden));input.removeAttribute('aria-activedescendant');
    if (list.hidden) return;
    const query = input.value.trim().toLowerCase();
    state.typeMatches = state.typeOptions.filter(value => value.toLowerCase().includes(query));
    if (!query) state.typeMatches.unshift('');
    state.typeIndex = Math.min(state.typeIndex, state.typeMatches.length - 1);
    list.replaceChildren();
    for (const [index, value] of state.typeMatches.entries()) {
      const option = element('div', 'ws-type-option', value || '全部文件类型');option.id = `interface-type-option-${index}`;option.dataset.value = value;
      option.setAttribute('role', 'option');option.setAttribute('aria-selected', String(index === state.typeIndex));
      option.addEventListener('click', () => selectType(value));list.append(option);
    }
    if (!state.typeMatches.length) list.append(element('div', 'ws-type-empty', '没有匹配的文件类型'));
    if (state.typeIndex >= 0) input.setAttribute('aria-activedescendant', `interface-type-option-${state.typeIndex}`);
  }
  function typeMatches(value) {
    const query = $('interface-type-filter').value.trim().toLowerCase();
    return !query || (state.typeSelection !== null ? value === state.typeSelection : String(value || '').toLowerCase().includes(query));
  }
  const hiddenInterfaceFields = new Set(['接口公共描述', '接口文档名称']);
  const mainInterfaceFields = ['文件名称', '文本格式', '文本正则', '营业时间', '申请渠道', '投产批次'];
  function englishSystem(name, group) {
    for (const value of [group, name]) {
      const text = String(value ?? '').trim();if (/[a-z]/i.test(text) && /^[\x20-\x7E]+$/.test(text)) { const name = text.toUpperCase();return /^BOCS-D\s*\(\s*TRICKLE\s+FEED\s*\)$/.test(name) ? 'BOCS-D' : name; }
    }
    return (String(name ?? '').match(/[A-Za-z][A-Za-z0-9_-]*/)?.[0] || '—').toUpperCase();
  }
  function displayFields(source) {
    const fields = { ...source };
    for (const [alias, name] of [['文件名格式', '文本格式'], ['渠道模式', 'WEB渠道模式']]) if (Object.prototype.hasOwnProperty.call(fields, alias)) {
      if (!Object.prototype.hasOwnProperty.call(fields, name)) { fields[name] = fields[alias];delete fields[alias]; }
      else if (fields[name] === fields[alias]) delete fields[alias];
    }return fields;
  }
  function interfaceRows(summary, view) {
    if (view === 'permissions') return summary.permissions.filter(row => !row.deleted).map(row => ({ ...row, sourceSystem: row.system, system: englishSystem(row.systemName, row.system) }));
    return summary[view].flatMap(entry => {
      const variants = view === 'entries' && entry.variants?.length ? entry.variants : [entry.fields];
      return variants.map(source => {
        const fields = displayFields(source), original = fields._sheet || entry.systemName, system = englishSystem(original, fields._group || entry.systemGroup);
        // Older forwarded rows may have only a sheet. Sending a sheet-only edit is safe if it identifies one source.
        const unresolved = view === 'forward' && !fields._row && entry.variants?.length > 1
          && (!original || entry.variants.filter(row => row._sheet === original).length !== 1);
        return { ...entry, systemName: system, systemNames: [system], systemCode: fields['系统标识'] ?? entry.systemCode, fileType: fields['文件类型'] ?? entry.fileType, fields, variants: [fields], deleted: entry.deleted || fields._deleted === 'true', sourceSheet: original, sourceRow: fields._row || '', unresolved };
      });
    });
  }
  function interfaceColumns(records, view, module) {
    if (view === 'permissions') return ['系统', '文件类型', '权限分组ID', '权限ID', '权限名称'];
    const known = new Set(['系统', '系统标识', '文件类型', ...mainInterfaceFields]);
    const extra = new Set(records.flatMap(entry => [entry.fields, ...(view === 'entries' ? entry.variants || [] : [])].flatMap(fields => Object.keys(fields || {}))).filter(key => !key.startsWith('_') && !known.has(key) && !hiddenInterfaceFields.has(key)));
    const preferred = ['WEB渠道模式', 'WEB渠道所属菜单', '渠道模式', '需求', '联系人', '索引编号', '对接系统', '对公对私说明', '模块', '文件名格式', '文档位置'];
    const ordered = preferred.filter(key => extra.has(key));
    ordered.push(...[...extra].filter(key => !preferred.includes(key) && key !== '备注').sort((a, b) => a.localeCompare(b, 'zh-CN')));if (extra.has('备注')) ordered.push('备注');
    const detailFields = showInterfaceWorktime(module) ? mainInterfaceFields : mainInterfaceFields.filter(field => field !== '营业时间');
    return ['系统', '系统标识', '文件类型', ...detailFields, ...ordered, '最近更新来源', '状态'];
  }
  function columnValue(row, heading, permissionView) {
    if (permissionView) return ({ 系统: row.system, 文件类型: row.fileType, 权限分组ID: row.funcgrpid, 权限ID: row.funcid, 权限名称: row.entry })[heading] ?? '';
    return ({ 系统: row.systemName, 系统标识: row.systemCode, 文件类型: row.fileType, 状态: row.deleted ? '已删除' : '有效', 最近更新来源: row.lastVersion || (row.lastImportName ? `导入：${row.lastImportName}` : row.lastEditedAt ? `页面修改：${date(row.lastEditedAt)}` : '初版') })[heading] ?? row.fields[heading] ?? '';
  }
  function sizeInterfaceTable(headings, permissionView, records) {
    const table = $('interface-head').closest('table');table.classList.toggle('ws-interface-table', !permissionView);table.classList.toggle('ws-permission-table', permissionView);table.querySelector('colgroup')?.remove();table.dataset.columns = 'preset';
    const limits = { 系统: [100, 160], 系统标识: [74, 84], 文件类型: [84, 128], 文件名称: [180, 280], 文本格式: [220, 340], 文本正则: [240, 380], 营业时间: [100, 140], 申请渠道: [128, 200], 投产批次: [96, 160], WEB渠道模式: [140, 200], WEB渠道所属菜单: [120, 176], 需求: [120, 200], 联系人: [84, 140], 索引编号: [140, 220], 备注: [160, 280], 模块: [80, 120], 文档位置: [160, 240], 最近更新来源: [96, 220], 状态: [64, 78], 权限分组ID: [96, 110], 权限ID: [80, 96], 权限名称: [220, 360] };
    const columns = element('colgroup');let width = 0;
    const sizes = [];
    for (const heading of headings) {
      // Key columns (系统标识, 投产批次, ...) fit their longest value; the others fit nine rows in ten within their limits.
      const key = KEY_COLUMN.test(heading), [minimum, maximum] = key ? [(limits[heading] || [72])[0], Infinity] : limits[heading] || [100, 200];
      const values = records.map(row => textWidth(columnValue(row, heading, permissionView))).filter(Boolean).sort((a, b) => a - b);
      const typical = values.length ? values[key ? values.length - 1 : Math.floor((values.length - 1) * 0.9)] : 0;
      const size = Math.ceil(Math.max(minimum, Math.min(maximum, Math.max(textWidth(heading), typical) + 24)));sizes.push(size);
      const column = element('col');
      column.dataset.fill = minimum >= 160 || heading === '系统' || heading === '文件类型' ? 'content' : 'compact';
      column.style.width = `${size}px`;columns.append(column);width += size;
    }
    const action = element('col');action.style.width = '78px';columns.append(action);width += 78;
    table.prepend(columns);table.style.width = `${width}px`;table.style.setProperty('--ws-system-width', `${sizes[0]}px`);table.style.setProperty('--ws-code-width', `${sizes[1]}px`);
  }
  // Rows, per-row sources, headings and column widths depend only on the loaded summary and the list view.
  // Filtering and paging reuse them, so column widths never change while filtering (see README).
  let tableCache = null;
  function interfaceTable(summary, view) {
    const showDeleted = view === 'entries' && $('interface-deleted-filter').checked;
    if (tableCache?.summary === summary && tableCache.view === view && tableCache.showDeleted === showDeleted) return tableCache;
    const permissionView = view === 'permissions';
    const available = interfaceRows(summary, view).filter(row => showDeleted || !row.deleted).map(row => interfaceTarget(row, view));
    const rowSources = permissionView ? [] : available.map(row => detailSources(row, view)), headings = interfaceColumns(available, view, summary.module);
    sizeInterfaceTable(headings, permissionView, available);
    return tableCache = { summary, view, showDeleted, available, rowSources, sources: rowSources.flat(), headings };
  }
  // Field columns of the detail view can be edited; the system, code and type identify the interface and are fixed.
  const interfaceFields = () => {
    if (!state.summary) return [];
    if (state.interfaceView === 'permissions') return [
      { key: '权限分组ID', label: '权限分组ID', type: 'text' },
      { key: '权限名称', label: '权限名称', type: 'text', maxLength: 5000 },
    ];
    return interfaceTable(state.summary, state.interfaceView).headings.slice(3, -2).map(label => ({ key: label, label, type: label === '备注' || label === '文本格式' ? 'textarea' : 'text', maxLength: 5000 }));
  };
  function interfaceTarget(entry, view) {
    if (view === 'permissions') {
      return { ...entry, view, id: JSON.stringify([entry.apsysid, entry.funcid, entry.sourceSystem]),
        label: `文本权限 · 系统 ${entry.system} · 文件类型 ${entry.fileType} · 权限 ID ${entry.funcid}`,
        fields: { 权限分组ID: entry.funcgrpid, 权限名称: entry.entry } };
    }
    const label = `${entry.apsysid} ${entry.systemName}` + (entry.sourceRow ? `（来源第 ${entry.sourceRow} 行）` : '');
    return { ...entry, view, id: JSON.stringify([entry.apsysid, entry.sourceSheet, entry.sourceRow]), label };
  }
  function findInterfaceImport(key, cell) {
    const view = state.interfaceView, rows = interfaceTable(state.summary, view).available;
    const system = String(cell('系统') ?? '').trim();
    if (view === 'permissions') {
      const id = String(cell('apsysid') ?? '').trim(), type = String(cell('文件类型') ?? '').trim();
      // All matching rows reference one definition. Keep a matching association for the server to validate.
      const reference = rows.find(row => row.funcid === key && (!id || row.apsysid === id) && (!type || row.fileType === type)
        && (!system || row.system === system));
      return reference ? [reference] : [];
    }
    const candidates = rows.filter(row => !row.deleted && !row.unresolved && row.apsysid === key);
    const sheet = String(cell('来源表') ?? '').trim(), sourceRow = String(cell('来源行') ?? '').trim();
    return candidates.filter(row => (!sheet || row.sourceSheet === sheet) && (!sourceRow || row.sourceRow === sourceRow)
      && (!system || row.systemName === system));
  }
  function interfaceEdit(target, fields) {
    if (target.view === 'permissions') return { apsysid: target.apsysid, funcid: target.funcid, fields };
    const edit = { apsysid: target.apsysid, sheet: target.sourceSheet || null, fields };
    if (target.sourceRow) edit.sourceRow = target.sourceRow;
    return edit;
  }
  async function saveInterfaceFields(edits, message) {
    const { module, revision } = state.summary;
    state.summary = await api(`/api/workstation/interfaces/${encodeURIComponent(module)}/edits`, { method: 'POST', body: JSON.stringify({ revision, edits }) });
    state.interfaceSelected.clear();renderInterfaces();notice(message);
  }
  const interfaceBulk = attachBulkTools($('interface-bulk'), {
    label: '接口', get keyHeader() { return state.interfaceView === 'permissions' ? '权限ID' : 'apsysid'; }, fields: interfaceFields,
    selected: () => state.summary && state.interfaceSelected.size
      ? interfaceTable(state.summary, state.interfaceView).available.filter(row => !row.deleted && state.interfaceSelected.has(row.id)) : [],
    filtered: () => state.interfaceFiltered,
    canEdit: row => !row.deleted && !row.unresolved,
    clearSelection: () => { state.interfaceSelected.clear();renderInterfaces(); },
    editable: () => state.summary?.baseline ? '' : '请先点“同步文档”建立本模块初版',
    revision: () => state.summary?.revision,
    importOptions: () => ({
      recordKey: target => target.view === 'permissions' ? target.funcid : target.id,
    }),
    importHint: () => {
      if (state.interfaceView === 'permissions') return '按权限ID更新权限分组ID和权限名称，引用相同权限ID的记录会同步更新。';
      if (state.interfaceView === 'forward') return '按 apsysid、系统及来源表、来源行匹配当前转发记录。请保留导出表中的定位列。';
      return '按 apsysid 匹配接口明细。多来源接口请保留导出表中的系统、来源表和来源行。';
    },
    exportTable: records => {
      const view = state.interfaceView, permissionView = view === 'permissions', { headings } = interfaceTable(state.summary, view), module = state.summary.module;
      const names = { entries: '接口明细', forward: '自动转发支持文件清单', permissions: '文本权限清单' };
      const coordinates = permissionView ? [] : ['来源表', '来源行'];
      return { fileName: `${module}_${names[view]}_${new Date().toISOString().slice(0, 10)}.xlsx`, sheet: names[view], headers: ['apsysid', ...headings, ...coordinates],
        rows: records.map(row => [row.apsysid, ...headings.map(heading => String(columnValue(row, heading, permissionView) ?? '')),
          ...(permissionView ? [] : [row.sourceSheet || '', row.sourceRow || ''])]) };
    },
    find: findInterfaceImport,
    read: (row, field) => row.fields[field.key] ?? '', run: action => act(action),
    single: {
      canEdit: () => Boolean(state.summary?.baseline),
      hint: target => target.view === 'permissions'
        ? '权限分组 ID 和权限名称按权限 ID 共享，保存后会更新引用此权限 ID 的所有记录。' : '',
      apply: (target, fields) => {
        const messages = { entries: '已保存这条接口明细。', forward: '已保存转发记录对应的接口明细。', permissions: '已保存文本权限。' };
        return saveInterfaceFields([interfaceEdit(target, fields)], messages[target.view]);
      }
    },
    actions: [
      { text: () => '同步文档', name: '从文档路径同步接口汇总', always: true, run: () => syncInterfaces() },
      { text: count => `删除 ${count} 个接口`, name: '删除勾选的接口', available: () => state.interfaceView === 'entries', run: targets => removeInterfaces(targets) },
    ],
    create: {
      available: () => state.interfaceView === 'entries',
      reference: {
        options: () => interfaceRows(state.summary, 'entries').map(row => ({
          label: [row.fileType, row.fields['文件名称'], row.systemName, row.systemCode, row.sourceRow && `第 ${row.sourceRow} 行`, row.deleted && '已删除'].filter(Boolean).join(' · '), row
        })),
        read: (row, field) => field.key === '文件类型' ? undefined : columnValue(row, field.key, false),
        hint: '可按文件类型、文件名称或系统查找当前模块的记录。带入后请填写本次文件类型，并核对其余字段。',
      },
      fields: () => {
        const systems = state.summary ? [...new Set(interfaceTable(state.summary, 'entries').available.map(row => row.systemName).filter(Boolean))] : [];
        return [{ key: '系统', label: '系统', type: 'text', required: true, list: systems, maxLength: 100 }, { key: '系统标识', label: '系统标识', type: 'text', required: true, maxLength: 60 },
          { key: '文件类型', label: '文件类型', type: 'text', required: true, maxLength: 100 }, ...interfaceFields()];
      },
      apply: async values => {
        const summary = state.summary;
        state.summary = await api(`/api/workstation/interfaces/${encodeURIComponent(summary.module)}/edits`, { method: 'POST', body: JSON.stringify({ revision: summary.revision, edits: [{ create: true, fields: values }] }) });
        state.interfaceSelected.clear();renderInterfaces();notice('已新增接口，只保存在系统里。');
      },
    },
    confirm: (targets, fields) => {
      const columns = fields.map(field => field.label).join('、');
      if (state.interfaceView === 'permissions') {
        const count = new Set(targets.map(row => row.funcid)).size;
        return window.confirm(`修改 ${count} 个权限 ID 的${columns}？\n所有引用相同权限 ID 的记录都会同步更新。`);
      }
      return window.confirm(`修改 ${targets.length} 行接口的${columns}？\n修改只保存在系统里；之后导入的汇总或发布的版本涉及这些字段时会覆盖它们。`);
    },
    apply: items => saveInterfaceFields(
      items.map(({ target, values }) => interfaceEdit(target, values)),
      state.interfaceView === 'permissions' ? `已更新 ${new Set(items.map(item => item.target.funcid)).size} 个权限 ID。` : `已修改 ${items.length} 行接口信息，只保存在系统里。`
    ),
  });
  /** Compares the document set for this module on the 文档路径 page with the ledger and shows the import preview. */
  async function syncInterfaces() {
    const module = $('interface-module').value;clearImportPreview();interfaceBulk.reset();
    const result = await api(`/api/settings/documents/interfaces-${encodeURIComponent(module)}/compare`, { method: 'POST' });
    if (result.same) { notice(`${module} 与文档一致，无需同步。`);return; }
    state.importPlan = result.plan;state.importPage = 0;renderImportPreview();$('interface-import-preview').scrollIntoView?.({ block: 'nearest' });
    notice('同步预览已生成，尚未修改台账。请核对后确认。');
  }
  /** Marks the checked interfaces deleted: all source systems of an interface, kept in the history of the ledger. */
  async function removeInterfaces(targets) {
    const summary = state.summary, ids = [...new Set(targets.map(row => row.apsysid))];
    if (!ids.length) throw new Error('没有勾选接口');
    if (!window.confirm(`删除 ${ids.length} 个接口？\n${ids.slice(0, 10).join('\n')}${ids.length > 10 ? `\n等 ${ids.length} 个` : ''}\n接口在所有来源系统下都会标记为已删除，不再出现在清单里；同步文档或发布版本时按文档和版本内容恢复。删除只保存在系统里，不会改动生产库或源文档。`)) return;
    state.summary = await api(`/api/workstation/interfaces/${encodeURIComponent(summary.module)}/edits`, { method: 'POST', body: JSON.stringify({ revision: summary.revision, edits: ids.map(apsysid => ({ apsysid, deleted: true })) }) });
    state.interfaceSelected.clear();renderInterfaces();notice(`已删除 ${ids.length} 个接口。`);
  }
  function renderInterfaces() {
    const summary = state.summary;if (!summary) return;
    cancelNameFilter();
    $('interface-summary').replaceChildren(...(summary.baseline ? [] : [element('span', 'field-hint', '尚未建立本模块初版。版本打包仍可使用；点“同步文档”从文档路径建立初版后，才能同步接口变更。')]));
    const view = state.interfaceView;
    const permissionView = view === 'permissions';
    $('interface-code-field').hidden = permissionView;$('interface-name-field').hidden = permissionView;
    $('interface-permission-group-field').hidden = !permissionView;
    $('interface-deleted-field').hidden = view !== 'entries';
    const { available, rowSources, sources, headings } = interfaceTable(summary, view);
    filterOptions('interface-system-filter', permissionView ? available.map(row => row.system) : sources.map(row => row.system), '全部系统');
    const system = $('interface-system-filter').value;
    const scopedSources = sources.filter(row => !system || row.system === system), scopedPermissions = permissionView ? available.filter(row => !system || row.system === system) : [];
    filterOptions('interface-code-filter', scopedSources.map(row => row.code), '全部系统标识');
    const code = $('interface-code-filter').value;
    const types = permissionView ? scopedPermissions.map(row => row.fileType) : scopedSources.filter(row => !code || row.code === code).map(row => row.type);
    state.typeOptions = [...new Set(types.filter(Boolean))].sort((a, b) => a.localeCompare(b, 'zh-CN', { numeric: true }));
    const typed = $('interface-type-filter').value.trim().toLowerCase();
    if ((state.typeSelection !== null && !state.typeOptions.includes(state.typeSelection)) || (state.validateTypeScope && typed && !state.typeOptions.some(value => value.toLowerCase().includes(typed)))) { state.typeSelection = null;$('interface-type-filter').value = ''; }
    state.validateTypeScope = false;
    renderTypeSuggestions();
    filterOptions('interface-permission-group-filter', permissionView ? available.map(row => row.funcgrpid) : [], '全部权限分组');
    const name = $('interface-name-filter').value.trim().toLowerCase(), group = $('interface-permission-group-filter').value;
    const records = available.filter((row, index) => {
      const fieldsMatch = permissionView
        ? (!system || row.system === system) && typeMatches(row.fileType) && (!group || String(row.funcgrpid ?? '') === group)
        : rowSources[index].some(source => (!system || source.system === system) && (!code || source.code === code) && typeMatches(source.type) && (!name || source.name.toLowerCase().includes(name)));
      return fieldsMatch;
    });
    const head = element('tr');for (const heading of headings) head.append(element('th', '', heading));
    head.append(element('th', 'ws-record-actions', '操作'));
    $('interface-head').replaceChildren(head);$('interface-records').replaceChildren();
    state.interfaceFiltered = records;const pageRows = [];
    const pageSize = state.pageSize;state.interfaceTotalRows = records.length;
    state.page = Math.max(0, Math.min(state.page, Math.max(0, Math.ceil(records.length / pageSize) - 1)));
    for (const entry of records.slice(state.page * pageSize, (state.page + 1) * pageSize)) {
      const row = element('tr');row.dataset.apsysid = entry.apsysid;row.dataset.sourceSheet = entry.sourceSheet || '';row.dataset.sourceRow = entry.sourceRow || '';if (entry.deleted) row.className = 'ws-deleted';
      if (permissionView) for (const value of [entry.system, entry.fileType, entry.funcgrpid, entry.funcid, entry.entry]) cell(row, value);
      else {
        for (const value of [entry.systemNames?.join(' / ') || entry.systemName, entry.systemCode, entry.fileType]) cell(row, value);
        for (const key of headings.slice(3, -2)) cell(row, entry.fields[key] ?? '');
        if (entry.lastVersionId) { const a = link(entry.lastVersion, '#/versions');a.addEventListener('click', () => { state.pendingReviewId = entry.lastVersionId; });cell(row, a); }
        else if (entry.lastImportId) { const imported = (summary.imports || []).find(item => item.id === entry.lastImportId);cell(row, imported ? downloadLink(`导入：${entry.lastImportName}`, imported.downloadUrl) : `导入：${entry.lastImportName}`); }
        else cell(row, entry.lastEditedAt ? `页面修改：${date(entry.lastEditedAt)}` : '初版');
        cell(row, entry.deleted ? '已删除' : '有效');
      }for (const td of row.cells) if (!td.firstElementChild) td.title = td.textContent;
      if (!entry.deleted && !entry.unresolved) {
        checkFirst(row, state.interfaceSelected, entry.id, `选择接口 ${entry.label}`, renderInterfaces);
        pageRows.push(entry.id);
      }
      const actions = cell(row, '');actions.className = 'ws-record-actions';
      if (summary.baseline && !entry.deleted) {
        const edit = element('button', 'secondary-button', '编辑');edit.type = 'button';edit.disabled = state.busy || Boolean(entry.unresolved);
        if (entry.unresolved) edit.title = '缺少可唯一定位的来源行，请核对接口明细。';
        edit.setAttribute('aria-label', `编辑接口 ${entry.label}`);
        edit.addEventListener('click', () => interfaceBulk.editOne(entry));
        actions.append(edit);
      }
      $('interface-records').append(row);
    }
    checkHead($('interface-head').closest('table'), state.interfaceSelected, pageRows, '选择本页接口', renderInterfaces);
    interfaceBulk.refresh();
    const matches = permissionView ? records.length : new Set(records.map(row => row.apsysid)).size;
    const pageCount = Math.max(1, Math.ceil(records.length / pageSize));
    $('interface-count').textContent = records.length
      ? `匹配 ${matches} 项${matches !== records.length ? ` · 显示 ${records.length} 行` : ''} · 当前 ${state.page * pageSize + 1}-${Math.min((state.page + 1) * pageSize, records.length)} 行 · 第 ${state.page + 1} / ${pageCount} 页`
      : '匹配 0 项 · 暂无记录';
    $('interface-prev').disabled = state.busy || state.page === 0;$('interface-next').disabled = state.busy || (state.page + 1) * pageSize >= records.length;
    $('interface-page-size').value = String(pageSize);
    const jump = $('interface-page-input');jump.value = String(state.page + 1);jump.max = String(pageCount);jump.disabled = state.busy || !records.length;
    $('interface-page-go').disabled = state.busy || !records.length;
    const pages = $('interface-page-numbers');pages.replaceChildren();
    if (records.length) {
      const visible = [...new Set([0, pageCount - 1, state.page - 1, state.page, state.page + 1].filter(page => page >= 0 && page < pageCount))].sort((a, b) => a - b);
      const addPage = page => {
        const control = element('button', 'secondary-button ws-page-number', String(page + 1));control.type = 'button';control.dataset.page = page;control.disabled = state.busy;
        control.setAttribute('aria-label', `第 ${page + 1} 页`);if (page === state.page) control.setAttribute('aria-current', 'page');pages.append(control);
      };
      for (let index = 0; index < visible.length; index++) {
        const previous = visible[index - 1], page = visible[index];
        if (index && page - previous === 2) addPage(previous + 1);
        else if (index && page - previous > 2) { const gap = element('span', 'ws-page-gap', '…');gap.setAttribute('aria-hidden', 'true');pages.append(gap); }
        addPage(page);
      }
    }
  }
  const interfaceTabs = [...$('interface-views').querySelectorAll('[role="tab"]')];
  function configureInterfaceTabs(module, view) {
    for (const tab of interfaceTabs) tab.hidden = module === 'OFILE' && tab.dataset.interfaceView !== 'entries';
    const tab = interfaceTabs.find(item => !item.hidden && item.dataset.interfaceView === view) || interfaceTabs[0];
    state.interfaceView = tab.dataset.interfaceView;
    for (const item of interfaceTabs) { item.setAttribute('aria-selected', String(item === tab));item.tabIndex = item === tab ? 0 : -1; }
    $('interface-results').setAttribute('aria-labelledby', tab.id);
    document.querySelector('.ws-interface-filters').dataset.view = state.interfaceView;
  }
  function selectInterfaceView(tab, focus = false) {
    if (state.busy || tab.disabled || tab.hidden) return;
    if (focus) tab.focus();
    const view = tab.dataset.interfaceView;
    if (state.interfaceView === view) return;
    configureInterfaceTabs($('interface-module').value, view);
    state.interfaceSelected.clear();interfaceBulk.reset();
    clearInterfaceFilters();renderInterfaces();
  }
  for (const tab of interfaceTabs) tab.addEventListener('click', () => selectInterfaceView(tab));
  $('interface-views').addEventListener('keydown', event => {
    const tabs = interfaceTabs.filter(tab => !tab.hidden);
    const current = tabs.indexOf(event.target);if (current < 0 || state.busy) return;
    let next;
    if (event.key === 'ArrowRight') next = (current + 1) % tabs.length;
    else if (event.key === 'ArrowLeft') next = (current + tabs.length - 1) % tabs.length;
    else if (event.key === 'Home') next = 0;
    else if (event.key === 'End') next = tabs.length - 1;
    else return;
    event.preventDefault();selectInterfaceView(tabs[next], true);
  });
  // File name typing is debounced; change (blur or Enter) applies a pending value at once.
  $('interface-name-filter').addEventListener('input', () => { state.page = 0;clearTimeout(nameFilterTimer);nameFilterTimer = setTimeout(renderInterfaces, 150); });
  $('interface-name-filter').addEventListener('change', () => { if (nameFilterTimer !== undefined) renderInterfaces(); });
  for (const id of fieldFilters.filter(id => id !== 'interface-type-filter' && id !== 'interface-name-filter')) $(id).addEventListener('change', () => { if (id === 'interface-system-filter' || id === 'interface-code-filter') { state.validateTypeScope = true;state.typeIndex = -1; }state.page = 0;renderInterfaces(); });
  $('interface-type-filter').addEventListener('input', () => { state.typeSelection = null;state.typeOpen = true;state.typeIndex = -1;state.page = 0;renderInterfaces(); });
  $('interface-type-filter').addEventListener('focus', () => { state.typeOpen = true;state.typeIndex = -1;renderTypeSuggestions(); });
  $('interface-type-filter').addEventListener('click', () => { if (!state.typeOpen && !state.busy) { state.typeOpen = true;state.typeIndex = -1;renderTypeSuggestions(); } });
  $('interface-type-filter').addEventListener('blur', closeTypeSuggestions);
  $('interface-type-suggestions').addEventListener('pointerdown', event => event.preventDefault());
  $('interface-type-filter').addEventListener('keydown', event => {
    if (event.key === 'Escape') { event.preventDefault();closeTypeSuggestions();return; }
    if (event.key === 'Enter') { if (state.typeOpen && state.typeMatches.length) { event.preventDefault();selectType(state.typeMatches[Math.max(0, state.typeIndex)]); } else closeTypeSuggestions();return; }
    if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') return;
    event.preventDefault();state.typeOpen = true;renderTypeSuggestions();
    const length = state.typeMatches.length;if (!length) return;
    state.typeIndex = event.key === 'ArrowDown' ? (state.typeIndex + 1) % length : state.typeIndex < 0 ? length - 1 : (state.typeIndex + length - 1) % length;
    renderTypeSuggestions();$(`interface-type-option-${state.typeIndex}`).scrollIntoView?.({ block: 'nearest' });
  });
  $('reset-interface-filters').addEventListener('click', () => { clearInterfaceFilters();renderInterfaces(); });
  $('interface-deleted-filter').addEventListener('change', () => { state.page = 0;renderInterfaces(); });
  $('interface-module').addEventListener('change', () => { clearInterfaceFilters();act(interfaces); });
  function goToInterfacePage(page) {
    if (state.busy || !state.summary || !Number.isInteger(page)) return;
    state.page = Math.max(0, Math.min(page, Math.max(0, Math.ceil(state.interfaceTotalRows / state.pageSize) - 1)));
    renderInterfaces();$('interface-table-scroll').scrollTop = 0;
  }
  $('interface-prev').addEventListener('click', () => goToInterfacePage(state.page - 1));
  $('interface-next').addEventListener('click', () => goToInterfacePage(state.page + 1));
  $('interface-page-numbers').addEventListener('click', event => {
    const control = event.target.closest('button[data-page]');if (!control || control.disabled) return;
    goToInterfacePage(Number(control.dataset.page));
    $('interface-page-numbers').querySelector('[aria-current="page"]')?.focus();
  });
  $('interface-page-size').addEventListener('change', () => {
    if (state.busy) return;
    const size = Number($('interface-page-size').value);if (![20, 50, 100].includes(size)) return;
    state.pageSize = size;goToInterfacePage(0);
  });
  function jumpToInterfacePage() {
    const value = $('interface-page-input').value.trim(), page = Number(value);
    if (!value || !Number.isInteger(page)) { $('interface-page-input').value = String(state.page + 1);return; }
    goToInterfacePage(page - 1);
  }
  $('interface-page-go').addEventListener('click', jumpToInterfacePage);
  $('interface-page-input').addEventListener('keydown', event => { if (event.key === 'Enter') { event.preventDefault();jumpToInterfacePage(); } });
  function clearImportPreview() { state.importPlan = null;state.importPage = 0;$('interface-import-preview').hidden = true; }
  function importFields(entry, module) {
    if (!entry) return {};
    const systems = entry.variants?.length ? entry.variants.map(fields => englishSystem(fields._sheet || entry.systemName, fields._group || entry.systemGroup)) : [englishSystem(entry.systemName, entry.systemGroup)];
    const fields = Object.fromEntries(Object.entries(entry.fields).filter(([key]) => !key.startsWith('_')));
    if (!showInterfaceWorktime(module)) delete fields['营业时间'];
    return { 系统: [...new Set(systems)].join(' / '), 系统标识: entry.systemCode, 文件类型: entry.fileType, ...fields, 状态: entry.deleted ? '已删除' : '有效', 权限: JSON.stringify({ names: entry.permissionNames, groups: entry.permissionGroups, systems: entry.permissionSystems }) };
  }
  function renderImportPreview() {
    const plan = state.importPlan;if (!plan) return;$('interface-import-preview').hidden = false;
    $('interface-import-description').textContent = `${plan.module} · ${plan.name} · ${plan.initial ? '建立初版' : '更新当前生产台账'} · 文件包含 ${plan.incoming} 个 apsysid`;
    $('interface-import-counts').textContent = `新增 ${plan.added}、修改 ${plan.updated}、删除 ${plan.deleted}、未变更 ${plan.unchanged}；保留未包含的原记录 ${plan.retained} 条。`;
    $('interface-import-warnings').replaceChildren(...plan.warnings.map(message => element('li', '', message)));
    $('interface-import-changes').replaceChildren();
    for (const change of plan.changes.slice(state.importPage * 100, (state.importPage + 1) * 100)) {
      const row = element('tr'), entry = change.after || change.before;cell(row, change.action);cell(row, change.apsysid);cell(row, englishSystem(entry.systemName, entry.systemGroup));cell(row, entry.fileType);
      const before = importFields(change.before, plan.module), after = importFields(change.after, plan.module), details = element('details'), values = element('dl');let count = 0;
      for (const key of new Set([...Object.keys(before), ...Object.keys(after)])) if (before[key] !== after[key]) { values.append(element('dt', '', key), element('dd', '', `${before[key] ?? '（无）'}\n→ ${after[key] ?? '（无）'}`));count++; }
      details.append(element('summary', '', `查看差异（${count} 项）`), values);cell(row, details);$('interface-import-changes').append(row);
    }
    $('interface-import-page').textContent = `共 ${plan.changes.length} 项 · 第 ${state.importPage + 1} / ${Math.max(1, Math.ceil(plan.changes.length / 100))} 页`;
    $('interface-import-prev').disabled = state.busy || state.importPage === 0;$('interface-import-next').disabled = state.busy || (state.importPage + 1) * 100 >= plan.changes.length;
  }
  $('interface-import-prev').addEventListener('click', () => { state.importPage--;renderImportPreview(); });$('interface-import-next').addEventListener('click', () => { state.importPage++;renderImportPreview(); });
  $('cancel-interface-import').addEventListener('click', clearImportPreview);
  $('confirm-interface-import').addEventListener('click', () => act(async () => {
    const plan = state.importPlan;if (!plan) return;
    if (!window.confirm(`确认将 ${plan.name} 导入 ${plan.module} 生产接口台账？新增 ${plan.added}、修改 ${plan.updated}、删除 ${plan.deleted}。`)) return;
    state.summary = await api(`/api/workstation/interfaces/${encodeURIComponent(plan.module)}/imports/${encodeURIComponent(plan.token)}/confirm`, { method: 'POST', body: JSON.stringify({ revision: plan.revision }) });
    clearImportPreview();interfaceBulk.reset();state.page = 0;clearInterfaceFilters();renderInterfaces();notice('接口汇总已导入，生产台账及转发、权限清单已同步更新。');
  }));
  gateway = createGatewayPage({ act, notice });
  const comparisons = createVersionCompare();
  let previousPage = null;
  function navigate() {
    const [requested, query] = location.hash.replace(/^#\/?/, '').split('?'), page = labels[requested] ? requested : 'pack';
    if (previousPage === 'compare' && page !== 'compare') comparisons.close();
    previousPage = page;
    linkedVersionId = page === 'versions' ? new URLSearchParams(query).get('record') : null;
    for (const key of Object.keys(labels)) $(`${key === 'pack' ? 'pack' : key}-workspace`).hidden = key !== page;
    for (const anchor of document.querySelectorAll('[data-workstation-nav]')) { const active = anchor.getAttribute('href') === `#/${page}`;anchor.classList.toggle('active', active);if (active) anchor.setAttribute('aria-current', 'page');else anchor.removeAttribute('aria-current'); }
    $('workspace-title').textContent = labels[page];document.title = `${labels[page]} · 版本工作站`;
    if (page === 'versions') load(async () => { await versions();if (linkedVersionId) locateVersion(linkedVersionId);else if (state.pendingReviewId) { const id = state.pendingReviewId;state.pendingReviewId = null;await openPlan(id); } });
    else if (page === 'compare') { queuedLoad = null;comparisons.open(); }
    else if (page === 'merge') load(versions);
    else if (page === 'tasks') load(productionTasks);
    else if (page === 'settings') { renderTaskBatchWarnings($('document-task-batch-warnings'), []);load(documentSettings); }
    else if (page === 'system') load(loadSystemSettings);
    else if (page === 'interfaces') load(interfaces);
    else queuedLoad = null;
  }
  window.addEventListener('hashchange', navigate);navigate();
  return {
    async register(prepared) {
      const record = await api('/api/workstation/versions', { method: 'POST', body: JSON.stringify({ token: prepared.token, taskNos: packTasks ? packTasks.get() : [] }) });
      if (packTasks) packTasks.set([]);
      return record;
    },
    destroy() { window.removeEventListener('hashchange', navigate);comparisons.destroy();cancelNameFilter(); },
  };
}

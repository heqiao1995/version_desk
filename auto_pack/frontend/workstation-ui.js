import { formatBytes, $, element, requestJson as api, safeApiUrl } from './app-core.js?v=@frontend.asset.version@';
import { attachCombobox, attachDateRange, attachTaskPicker } from './pickers.js?v=@frontend.asset.version@';
import { attachBulkTools, selectAllBox, rowBox, splitTaskNos } from './bulk.js?v=@frontend.asset.version@';

export function createWorkstationUi() {
  const state = { versions: [], batches: [], tasks: null, documents: [], compare: null, mergeBatch: null, mergeSeen: new Set(), mergeSelectedKey: null, plan: null, summary: null, busy: false, page: 0, pageSize: 20, interfaceTotalRows: 0, interfaceView: 'entries', pendingReviewId: null, typeOptions: [], typeSelection: null, typeOpen: false, typeIndex: -1, typeMatches: [], validateTypeScope: false, importPlan: null, importPage: 0, mergeSelected: new Set(), mergePrepared: null, editingTasks: null, editingTask: null, taskPage: 0, taskPageSize: 20, versionPage: 0, versionPageSize: 20, versionSelected: new Set(), versionFiltered: [], taskSelected: new Set(), taskFiltered: [], interfaceSelected: new Set(), interfaceFiltered: [] };
  const labels = { pack: '版本打包', versions: '版本发布清单', merge: '版本合并', tasks: '生产任务', interfaces: '接口汇总', settings: '文档路径' };
  function cell(row, value) { const td = element('td');if (value instanceof Node) td.append(value);else td.textContent = value ?? '';row.append(td);return td; }
  function date(value) { return value ? new Date(value).toLocaleString() : '—'; }
  function notice(message, error = false) { $('workstation-notice').hidden = !message;$('workstation-notice').textContent = message;$('workstation-notice').className = `ws-notice${error ? ' ws-error' : ''}`; }
  // Disabled state of each control before busy(true); busy(false) restores it instead of enabling everything.
  let enabledBeforeBusy = new Map();
  const pagingControls = ['interface-prev', 'interface-next', 'interface-page-input', 'interface-page-go'];
  function busy(value) {
    state.busy = value;
    if (value) closeTypeSuggestions();
    const controls = ['versions-workspace', 'merge-workspace', 'tasks-workspace', 'interfaces-workspace', 'settings-workspace'].flatMap(pane => [...$(pane).querySelectorAll('button,input,select')]);
    if (value) { enabledBeforeBusy = new Map(controls.map(control => [control, control.disabled]));for (const control of controls) control.disabled = true; }
    else {
      // Controls created while busy are rendered for the current state already and are left alone.
      for (const control of controls) if (enabledBeforeBusy.has(control)) control.disabled = enabledBeforeBusy.get(control);
      enabledBeforeBusy = new Map();
      if (!state.summary) { for (const id of pagingControls) $(id).disabled = true;$('interface-page-numbers').replaceChildren(); }
    }
    $('import-interface-baseline').disabled = value || !$('interface-baseline').files.length;
    if (state.plan) $('mark-published').disabled = value || state.plan.baselineRequired || state.plan.issues.length > 0;
    if (!value && state.summary) renderInterfaces();if (state.importPlan) renderImportPreview();
    // The merge button is derived from the chain, which may have been re-rendered while the controls were locked.
    if (!value && currentBatch()) updateMergeControls();
    // The task list (with its pending bar and page buttons) may have been rendered while the controls were locked.
    if (!value && state.tasks && document.getElementById('task-pending')) renderTasks();
    if (!value && state.versions.length) renderVersions();
  }
  // Page loads requested while another action runs are queued (latest wins) instead of being dropped.
  let queuedLoad = null;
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
    batchInput.addEventListener('input', () => { if (packTasks) packTasks.refresh();packBatchHint(); });
    // A batch typed by hand that the production tasks do not have is allowed (patches, independent batches) but noted.
    function packBatchHint() {
      const hint = $('pack-batch-hint'), batch = batchInput.value.trim(), known = taskBatches();
      hint.textContent = batch && known.size && !known.has(batch) ? `生产任务中没有批次 ${batch}，仍可按此批次打包。` : '';
    }
  }
  const STATUS_LABELS = { unpublished: '未发布', published: '已发布', voided: '已作废' };
  function versionStatus(version) { return version.status || (version.published ? 'published' : 'unpublished'); }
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
      await openPlan(version.id);notice('请核对变更后点击“标记为已发布”。');return;
    }
    if (target === 'voided') {
      if (current === 'published') throw new Error('已发布的版本需要先标记为未发布（撤销发布），才能作废。');
      if (!window.confirm(`将 ${version.version} 标记为已作废？作废后不能发布，也不会参与版本合并。`)) return;
      await api(`${path}/void`, { method: 'POST', body });await versions();notice('已标记为已作废。');return;
    }
    if (current === 'voided') { await api(`${path}/restore`, { method: 'POST', body });await versions();notice('已恢复为未发布。');return; }
    await openPlan(version.id);notice('撤销发布需要先核对变更，请在下方点击“撤销发布标记”。');
  }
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
      const actions = element('div', 'ws-row-actions');actions.append(downloadLink('下载', version.downloadUrl), button('查看变更', () => openPlan(version.id), `查看版本 ${version.id}`));
      if (!version.published && !version.publishedAt) actions.append(button('删除记录', async () => {
        if (!window.confirm(`删除未发布记录 ${version.version} 及保存的版本包？`)) return;
        await api(`/api/workstation/versions/${encodeURIComponent(version.id)}?revision=${encodeURIComponent(version.revision)}`, { method: 'DELETE' });if (state.plan?.version.id === version.id) $('version-review').hidden = true;await versions();notice('未发布记录已删除。');
      }, `删除版本 ${version.id}`));
      cell(row, actions);checkFirst(row, state.versionSelected, version.id, `选择版本 ${version.version}`, renderVersions);$('version-records').append(row);
    }
    const shown = [...$('version-records').rows].map(row => row.dataset.versionId);
    checkHead($('version-records').closest('table'), state.versionSelected, shown, '选择本页版本', renderVersions);versionPager.draw(records.length);
    versionBulk.refresh();
    renderMerge();
    $('version-list-note').textContent = records.length ? `共 ${records.length} 条版本记录；包内容固定保存，发布标记用于同步生产接口汇总。` : '暂无版本记录。请在版本打包中生成版本包，系统会登记为未发布。';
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
    if (keys.has('batchNo')) lines.push('· 投产批次：已发布版本新增的接口会在接口汇总中改记为新批次，版本合并中的批次归属也会变化。如果只是登记错了批次，建议先撤销发布、修改后再重新发布，便于核对变更。');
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
  // Merge page: pick a batch, keep its production tasks, review how supplements relate, then merge into one SP release.
  function nodeIndex() {
    const index = new Map();
    for (const batch of state.batches || []) for (const node of batch.versions) index.set(node.id, node);
    return index;
  }
  function batchKey(batch) { return `${batch.module}|${batch.batchNo}`; }
  function currentBatch() { return (state.batches || []).find(batch => batchKey(batch) === state.mergeBatch); }
  function shortVersion(name) { return String(name || '').replace(/^.*_(?=[A-Z]+[0-9])/, ''); }
  function taskTag(task) { const tag = element('span', 'tag task-tag', task.name ? `${task.no} ${task.name}` : task.no);tag.title = task.name ? `${task.no} ${task.name}` : task.no;return tag; }
  function batchApi(batch, suffix = '') { return `/api/workstation/batches/${encodeURIComponent(batch.module)}/${encodeURIComponent(batch.batchNo)}${suffix}`; }
  function renderMerge() {
    const batches = state.batches || [], list = $('merge-batches');list.replaceChildren();
    if (!batches.some(batch => batchKey(batch) === state.mergeBatch)) state.mergeBatch = batches.length ? batchKey(batches[0]) : null;
    $('merge-empty').hidden = batches.length > 0;$('merge-batch-count').textContent = batches.length ? `${batches.length} 个` : '';
    for (const batch of batches) {
      const item = element('button', `ws-batch-item${batchKey(batch) === state.mergeBatch ? ' active' : ''}`);item.type = 'button';item.dataset.batchKey = batchKey(batch);
      const head = element('div', 'ws-batch-head');head.append(element('b', '', batch.batchNo), element('span', 'tag tag-plain', batch.module));
      if (batch.pendingCount) head.append(element('span', 'tag tag-warn', `${batch.pendingCount} 个待复核`));
      else if (batch.merged) head.append(element('span', 'tag tag-done', `已合并 ${shortVersion(batch.merged)}`));
      else if (batch.versions.length) head.append(element('span', 'tag tag-plain', '待合并'));
      item.append(head, element('small', '', `计划发布 ${batch.plannedDate || '待定'} · ${batch.versions.length} 个版本 · ${batch.tasks.length} 个任务`));
      item.addEventListener('click', () => { state.mergeBatch = batchKey(batch);clearMergeResult();renderMerge(); });
      list.append(item);
    }
    renderBatchDetail();
  }
  function renderBatchDetail() {
    const batch = currentBatch();
    for (const id of ['batch-info', 'batch-chain', 'merge-card']) $(id).hidden = !batch;
    if (!batch) return;
    $('batch-title').textContent = `批次 ${batch.batchNo} · ${batch.module}`;
    if (document.activeElement !== $('batch-date')) $('batch-date').value = batch.plannedDate || '';
    // The batch's tasks as a compact list: number, name, and a note for tasks of other batches or deleted ones.
    const tasks = $('batch-tasks');tasks.replaceChildren();
    $('batch-task-count').textContent = batch.tasks.length ? `${batch.tasks.length} 个` : '';
    if (!batch.tasks.length) tasks.append(element('p', 'field-hint', '生产任务中还没有这个批次的任务。'));
    const shown = state.batchTasksOpen === batchKey(batch) ? batch.tasks : batch.tasks.slice(0, 6);
    for (const task of shown) {
      const row = element('div', `ws-batch-task${task.deleted ? ' tp-deleted' : ''}`);
      row.append(element('b', '', task.no), element('span', 'ws-batch-task-name', task.deleted ? '已从生产任务中删除' : task.name || '—'));
      const note = task.deleted ? '已删除' : !task.inBatch ? `批次 ${task.batchNo || '未填'}` : '';
      if (note) row.append(element('span', 'tag tag-plain', note));
      row.title = [task.no, task.name].filter(Boolean).join(' ');tasks.append(row);
    }
    if (batch.tasks.length > 6) {
      const open = state.batchTasksOpen === batchKey(batch), more = element('button', 'text-button ws-batch-task-more', open ? '收起' : `展开全部 ${batch.tasks.length} 个任务`);more.type = 'button';
      more.addEventListener('click', () => { state.batchTasksOpen = open ? null : batchKey(batch);renderBatchDetail(); });tasks.append(more);
    }
    renderChain(batch);updateMergeControls();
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
  function renderChain(batch) {
    const chain = $('merge-chain');chain.replaceChildren();
    const selectable = batch.versions.filter(node => !node.skipped && node.relation !== 'pending').map(node => node.id);
    if (state.mergeSelectedKey !== state.mergeBatch) { state.mergeSelected = new Set(selectable);state.mergeSeen = new Set(selectable);state.mergeSelectedKey = state.mergeBatch; }
    else {
      for (const id of [...state.mergeSelected]) if (!selectable.includes(id)) state.mergeSelected.delete(id);
      for (const id of selectable) if (!state.mergeSeen.has(id)) { state.mergeSeen.add(id);state.mergeSelected.add(id); }
    }
    if (!batch.versions.length) chain.append(element('p', 'field-hint', '该批次下还没有登记功能测试（B）版本。'));
    for (const node of batch.versions) {
      const box = element('div', `ws-chain-node${node.skipped ? ' skipped' : ''}${node.relation === 'pending' ? ' pending' : ''}`);box.dataset.versionId = node.id;
      const head = element('div', 'ws-chain-head'), check = document.createElement('input');check.type = 'checkbox';check.dataset.versionId = node.id;
      check.disabled = node.skipped || node.relation === 'pending';check.checked = state.mergeSelected.has(node.id);check.setAttribute('aria-label', `合并 ${node.version}`);
      check.addEventListener('change', () => { if (check.checked) state.mergeSelected.add(node.id);else state.mergeSelected.delete(node.id);clearMergeResult();updateMergeControls(); });
      head.append(check, element('span', 'ws-chain-name', node.version), relationTag(node));
      if (node.skipped) head.append(element('span', 'tag tag-plain', `被 ${shortVersion(node.skippedBy)} 覆盖，不参与合并`));
      box.append(head);
      const tasks = element('div', 'ws-chain-tasks');
      const known = new Map(batch.tasks.map(task => [task.no, task]));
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
      chain.append(box);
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
  function updateMergeControls() {
    const batch = currentBatch();if (!batch) return;
    const version = $('merge-version').value.trim(), picked = batch.versions.filter(node => state.mergeSelected.has(node.id));
    const skipped = batch.versions.filter(node => node.skipped), pending = batch.versions.filter(node => node.relation === 'pending');
    $('merge-run').disabled = state.busy || !picked.length || !version || pending.length > 0;
    const lines = [picked.length ? `将合并 ${picked.length} 个版本：${picked.map(node => shortVersion(node.version)).join('、')}。` : '请至少选择一个版本。'];
    if (skipped.length) lines.push(`跳过被覆盖的版本：${skipped.map(node => shortVersion(node.version)).join('、')}。`);
    if (pending.length) lines.push(`${pending.map(node => shortVersion(node.version)).join('、')} 还没有复核，复核完成后才能合并。`);
    const taskNos = [...new Set(picked.flatMap(node => node.taskNos))];
    if (taskNos.length) lines.push(`关联任务：${taskNos.join('、')}。`);
    lines.push('按版本号顺序合并，同名文件以后面的版本为准；重新生成安装脚本、客户化参数表和流程编排，不含参数配置。');
    if (!version) lines.push('请填写 SP 版本号。');
    $('merge-note').textContent = lines.join(' ');
  }
  function clearMergeResult() {
    if (state.mergePrepared) fetch(`/api/release/prepared/${encodeURIComponent(state.mergePrepared.token)}`, { method: 'DELETE' }).catch(() => {});
    state.mergePrepared = null;$('merge-result').hidden = true;
  }
  function renderMergeResult(prepared) {
    const merge = prepared.merge, download = $('merge-download'), safe = safeApiUrl(prepared.downloadUrl);
    $('merge-summary').textContent = `已合并 ${merge.from.length} 个版本（${merge.from.join('、')}），共 ${merge.fileCount} 个源文件，生成 ${prepared.fileName}。`;
    $('merge-overrides').replaceChildren(...merge.overrides.map(change => element('li', '', `${change.file}：${change.by} 覆盖了 ${change.from} 中的同名文件`)));
    if (safe) { download.href = safe;download.download = prepared.fileName; } else download.removeAttribute('href');
    $('merge-register').hidden = false;$('merge-result').hidden = false;
  }
  $('merge-version').addEventListener('input', () => { clearMergeResult();updateMergeControls(); });
  $('batch-date-save').addEventListener('click', () => act(async () => {
    const batch = currentBatch();if (!batch) return;
    await api(batchApi(batch), { method: 'PUT', body: JSON.stringify({ plannedDate: $('batch-date').value }) });await versions();notice('计划发布日期已保存。');
  }));
  $('merge-run').addEventListener('click', () => act(async () => {
    clearMergeResult();const batch = currentBatch();
    const ids = batch.versions.map(node => node.id).filter(id => state.mergeSelected.has(id));
    const prepared = await api('/api/release/merge', { method: 'POST', body: JSON.stringify({ version: $('merge-version').value.trim(), versionIds: ids }) });
    state.mergePrepared = prepared;renderMergeResult(prepared);
  }));
  $('merge-register').addEventListener('click', () => act(async () => {
    const prepared = state.mergePrepared;if (!prepared) return;
    await api('/api/workstation/versions', { method: 'POST', body: JSON.stringify({ token: prepared.token, taskNos: prepared.merge.taskNos || [] }) });
    $('merge-register').hidden = true;await versions();notice(`${prepared.merge.version} 已登记到版本发布清单，当前为未发布。`);
  }));
  // Production tasks page: the scheduled tasks imported from the product management workbook, filtered in the browser.
  attachCombobox($('version-batch-filter'), () => sortedBatches(state.versions.map(version => version.batchNo)), '投产批次');
  attachCombobox($('task-batch-filter'), () => sortedBatches(((state.tasks || {}).tasks || []).map(task => task.batchNo)), '批次');
  const taskRanges = [attachDateRange($('task-b-range'), $('task-b-from'), $('task-b-to'), 'B包时间'), attachDateRange($('task-sp-range'), $('task-sp-from'), $('task-sp-to'), 'SP包时间')];
  const SOURCE_NAMES = { git: 'git 仓库', url: '下载链接', file: '服务器文件', wps: '金山文档' };
  function renderTaskSync(ledger) {
    const sync = ledger.sync || {}, last = sync.lastCheck, configured = sync.type && sync.type !== 'none';
    $('task-sync-bar').hidden = false;$('task-sync-run').hidden = !configured;
    if (!configured) { $('task-sync-status').textContent = '尚未配置产品管理表的获取方式，可在“系统配置 › 文档路径”中设置，或在下方手动上传。';$('task-sync-status').classList.remove('ws-sync-error');return; }
    const parts = [`产品管理表来自${SOURCE_NAMES[sync.type]}${sync.autoSync ? '，每天 10:00、16:00 自动更新' : '，需手动同步'}`];
    if (ledger.source === 'upload') parts.push('当前为手动上传');else if (ledger.commit) parts.push(`当前版本：${ledger.commit}`);
    if (last) parts.push(`${last.ok ? '上次' : '上次失败'}（${date(last.at)}）：${last.message}`);
    $('task-sync-status').textContent = parts.join('；');$('task-sync-status').classList.toggle('ws-sync-error', Boolean(last && !last.ok));
  }
  $('task-sync-run').addEventListener('click', () => act(async () => {
    const result = await api('/api/workstation/tasks/sync', { method: 'POST' });state.tasks = result;renderTasks();
    notice(`已按文档同步 ${result.tasks.length} 条生产任务。`);
  }));
  const TASK_FILTERS = ['task-batch-filter', 'task-no-filter', 'task-name-filter', 'task-b-from', 'task-b-to', 'task-sp-from', 'task-sp-to'];
  async function productionTasks() { state.tasks = await api('/api/workstation/tasks');renderTasks(); }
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
    for (const [id, value] of [['task-edit-b', task && task.featureDate], ['task-edit-sp', task && task.spDate]]) { const input = $(id), iso = !value || /^\d{4}-\d{2}-\d{2}$/.test(value);input.type = iso ? 'date' : 'text';input.value = value || ''; }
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
  function renderTasks() {
    const ledger = state.tasks || { tasks: [] }, tasks = ledger.tasks || [];
    for (const picker of taskRanges) picker.refresh();renderTaskSync(ledger);renderPending(ledger);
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
      const actions = element('div', 'ws-row-actions'), edit = element('button', 'secondary-button', '编辑');edit.type = 'button';edit.setAttribute('aria-label', `编辑任务 ${task.taskNo}`);
      edit.addEventListener('click', () => openTaskEditor(task));
      actions.append(edit, button('删除', async () => {
        if (!window.confirm(`删除任务 ${[task.taskNo, task.name].filter(Boolean).join(' ')}？写回后会从产品管理表中删除这一行；已关联的版本保留任务编号。`)) return;
        state.tasks = await api(`/api/workstation/tasks/${encodeURIComponent(task.id)}`, { method: 'DELETE' });if (state.editingTask === task.id) closeTaskEditor();renderTasks();notice('任务已删除，尚未写回文档。');
      }, `删除任务 ${task.taskNo}`));
      cell(row, actions);checkFirst(row, state.taskSelected, task.id, `选择任务 ${task.taskNo}`, renderTasks);
      $('task-records').append(row);
    }
    checkHead($('task-records').closest('table'), state.taskSelected, pageTasks.map(task => task.id), '选择本页任务', renderTasks);
    taskBulk.refresh();
    const filtered = TASK_FILTERS.some(id => value(id));
    $('task-list-note').textContent = !tasks.length ? '还没有生产任务。可在“文档路径”中配置产品管理表后同步，或上传产品管理表（读取“已排期”工作表），也可以直接新增。'
      : `${filtered ? `筛选出 ${records.length} 条，` : ''}共 ${tasks.length} 条任务；来自 ${ledger.fileName || '产品管理表'}（${ledger.sheet || '已排期'}），${ledger.source === 'git' ? '同步' : '导入'}时间 ${date(ledger.importedAt)}。`;
    taskPager.draw(records.length);
  }
  const taskFields = () => [
    { key: 'batchNo', label: '批次', maxLength: 40 }, { key: 'name', label: '任务名称', maxLength: 300 },
    { key: 'featureDate', label: 'B包时间', type: 'date' }, { key: 'spDate', label: 'SP包时间', type: 'date' }, { key: 'content', label: '改造内容', type: 'textarea', maxLength: 4000 }];
  const taskBulk = attachBulkTools($('task-bulk'), {
    label: '生产任务', keyHeader: '任务编号', fields: taskFields,
    selected: () => ((state.tasks || {}).tasks || []).filter(task => state.taskSelected.has(task.id)), filtered: () => state.taskFiltered,
    clearSelection: () => { state.taskSelected.clear();renderTasks(); },
    exportTable: records => ({ fileName: `生产任务_${new Date().toISOString().slice(0, 10)}.xlsx`, sheet: '生产任务', headers: ['批次', '任务编号', '任务名称', 'B包时间', 'SP包时间', '改造内容'],
      rows: records.map(task => [task.batchNo, task.taskNo, task.name, task.featureDate, task.spDate, task.content].map(value => value ?? '')) }),
    find: key => ((state.tasks || {}).tasks || []).filter(task => task.taskNo === key).map(task => ({ ...task, label: task.taskNo })),
    read: (task, field) => task[field.key] ?? '', run: action => act(action),
    apply: async items => {
      state.tasks = await api('/api/workstation/tasks/batch', { method: 'POST', body: JSON.stringify({ updates: items.map(({ target, values }) => ({ id: target.id, fields: values })) }) });
      state.taskSelected.clear();renderTasks();notice(`已修改 ${items.length} 个任务，尚未写回文档。`);
    },
  });
  // Page controls of a list: count, page size, previous / next, page numbers with gaps, and a page to jump to.
  function attachPager(prefix, what, { get, set, render }) {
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
  const taskPager = attachPager('task', '任务', { get: () => ({ page: state.taskPage, size: state.taskPageSize }), set: ({ page, size }) => { if (page !== undefined) state.taskPage = page;if (size !== undefined) state.taskPageSize = size; }, render: () => renderTasks() });
  for (const id of TASK_FILTERS) $(id).addEventListener('input', () => { state.taskPage = 0;renderTasks(); });
  $('reset-task-filters').addEventListener('click', () => { for (const id of TASK_FILTERS) $(id).value = '';state.taskPage = 0;renderTasks(); });
  $('task-ledger-file').addEventListener('change', () => { $('task-ledger-import').disabled = !$('task-ledger-file').files.length; });
  $('task-ledger-import').addEventListener('click', () => act(async () => {
    const file = $('task-ledger-file').files[0];if (!file) return;
    const unsaved = ((state.tasks || {}).pending || {}).total || 0;
    if (state.tasks && state.tasks.tasks.length && !window.confirm(`用 ${file.name} 的“已排期”任务替换当前 ${state.tasks.tasks.length} 条任务？${unsaved ? `页面上 ${unsaved} 处尚未写回的修改会被丢弃；` : ''}手动上传的任务不能直接写回文档。`)) return;
    const body = new FormData();body.append('file', file);
    const result = await api('/api/workstation/tasks/import', { method: 'POST', body });
    $('task-ledger-file').value = '';$('task-ledger-import').disabled = true;state.tasks = result;renderTasks();
    notice(`已导入 ${result.tasks.length} 条生产任务。${result.warnings.length ? `提示：${result.warnings.slice(0, 3).join('；')}${result.warnings.length > 3 ? `，另有 ${result.warnings.length - 3} 条` : ''}` : ''}`);
  }));
  // Settings › document sources: where each original document comes from, and how it differs from the page records.
  const SOURCE_TYPES = [['none', '未配置'], ['wps', '金山文档'], ['git', 'git 仓库'], ['url', '下载链接'], ['file', '服务器文件']];
  async function documentSettings() { state.documents = await api('/api/settings/documents');renderDocuments(); }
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
      if (doc.writeBackAvailable) form.append(element('p', 'field-hint', '金山文档和服务器文件支持把“生产任务”页的修改写回本文档；git 仓库和下载链接只能读取。'));
      if (auto) { const label = element('label', 'ws-doc-check');label.append(auto, element('span', '', '每天 10:00、16:00 自动按文档更新（文档有变化时）'));form.append(label); }
      else form.append(element('p', 'field-hint', '接口汇总会改动生产台账，不自动更新：对比后核对差异，再确认导入。'));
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
          await api(`/api/settings/documents/${encodeURIComponent(doc.id)}/apply`, { method: 'POST', body: JSON.stringify({ token: result.token }) });
          state.compare = null;state.tasks = null;await documentSettings();notice('生产任务已按文档更新。');
        }, `按文档更新 ${doc.name}`));
        box.append(actions);
      }
    } else {
      const plan = result.plan;
      box.append(element('p', '', plan.initial ? `页面尚无 ${doc.module} 初版，确认后将按文档建立初版（${plan.incoming} 个 apsysid）。` : result.same ? '文档与页面记录一致，无需更新。' : `新增 ${plan.added}、修改 ${plan.updated}、删除 ${plan.deleted}、未变更 ${plan.unchanged}；保留文档未包含的原记录 ${plan.retained} 条。`));
      const rows = plan.changes.slice(0, 200).map(change => {
        const row = element('tr'), entry = change.after || change.before;cell(row, change.action);cell(row, change.apsysid);cell(row, entry.fileType);
        const before = importFields(change.before), after = importFields(change.after), list = element('dl', 'ws-doc-fields');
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
  async function openPlan(id) { state.plan = await api(`/api/workstation/versions/${encodeURIComponent(id)}/changes`);renderPlan();$('version-review').scrollIntoView({ block: 'start' }); }
  function renderPlan() {
    const plan = state.plan, version = plan.version;$('version-review').hidden = false;
    $('review-title').textContent = `${version.version} · ${version.published ? '已发布' : '未发布'}`;
    $('review-description').textContent = `${version.module} · ${version.batchNo} · 测试环境 ${version.environment} · ${formatBytes(version.size)} · SQL ${version.sqlFiles} 份，接口配置操作 ${plan.operations.length} 条，汇总变化 ${plan.changes.length} 项${version.publishedAt ? ` · 最近发布 ${date(version.publishedAt)}` : ''}`;
    for (const [id, items] of [['review-errors', plan.errors], ['review-warnings', plan.warnings]]) $(id).replaceChildren(...items.map(text => element('li', '', text)));
    $('review-changes').replaceChildren();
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
      cell(row, entry.fields['营业时间']);cell(row, entry.permissionIds.join('、'));$('review-changes').append(row);
    }
    $('review-operations').replaceChildren();
    for (const operation of plan.operations) {
      const row = element('tr');for (const value of [operation.file, operation.line, operation.table, operation.action, operation.keys.join('、'), JSON.stringify(operation.values)]) cell(row, value);$('review-operations').append(row);
    }
    $('review-sql-issues').replaceChildren(...plan.issues.map(issue => element('li', '', `${issue.file} · 第 ${issue.line} 行：${issue.message}`)));
    $('mark-published').hidden = version.published;$('revoke-published').hidden = !version.published;
    $('mark-published').disabled = plan.baselineRequired || plan.issues.length > 0;
  }
  $('mark-published').addEventListener('click', () => act(async () => {
    const plan = state.plan;if (!plan || plan.version.published) return;
    const overrides = {};
    for (const row of $('review-changes').rows) for (const input of row.querySelectorAll('[data-field]')) {
      if (input.required && !input.value.trim()) throw new Error(`请补充 ${input.getAttribute('aria-label')}`);
      (overrides[row.dataset.apsysid] ||= {})[input.dataset.field] = input.value;
    }
    if (!window.confirm(`确认 ${plan.version.version} 已在外部发布成功？将更新生产接口汇总。`)) return;
    await api(`/api/workstation/versions/${encodeURIComponent(plan.version.id)}/publish`, { method: 'POST', body: JSON.stringify({ revision: plan.revision, overrides }) });
    await versions();await openPlan(plan.version.id);notice('已标记发布，生产接口汇总已同步更新。');
  }));
  $('revoke-published').addEventListener('click', () => act(async () => {
    const plan = state.plan;if (!plan?.version.published || !window.confirm(`撤销 ${plan.version.version} 的发布标记并还原接口汇总？实际版本回退需在外部完成。`)) return;
    await api(`/api/workstation/versions/${encodeURIComponent(plan.version.id)}/revoke`, { method: 'POST', body: JSON.stringify({ revision: plan.revision }) });
    await versions();await openPlan(plan.version.id);notice('发布标记已撤销，生产接口汇总已还原。');
  }));
  $('close-review').addEventListener('click', () => { $('version-review').hidden = true;state.plan = null; });
  $('refresh-versions').addEventListener('click', () => act(versions));
  const versionPager = attachPager('version', '版本', { get: () => ({ page: state.versionPage, size: state.versionPageSize }), set: ({ page, size }) => { if (page !== undefined) state.versionPage = page;if (size !== undefined) state.versionPageSize = size; }, render: () => renderVersions() });
  const firstVersionPage = () => { state.versionPage = 0;renderVersions(); };
  for (const id of ['version-module-filter', 'version-status-filter', 'version-env-filter']) $(id).addEventListener('change', firstVersionPage);
  for (const id of ['version-name-filter', 'version-batch-filter', 'version-task-filter']) $(id).addEventListener('input', firstVersionPage);
  $('reset-version-filters').addEventListener('click', () => { for (const id of ['version-name-filter', 'version-batch-filter', 'version-task-filter', 'version-module-filter', 'version-status-filter', 'version-env-filter']) $(id).value = '';firstVersionPage(); });

  async function interfaces() {
    clearImportPreview();
    const module = $('interface-module').value;
    state.summary = await api(`/api/workstation/interfaces/${encodeURIComponent(module)}?includeDeleted=true`);state.page = 0;state.interfaceSelected.clear();renderInterfaces();
  }
  const fieldFilters = ['interface-system-filter', 'interface-code-filter', 'interface-type-filter', 'interface-name-filter', 'interface-permission-group-filter'];
  let nameFilterTimer;
  function cancelNameFilter() { clearTimeout(nameFilterTimer);nameFilterTimer = undefined; }
  function clearInterfaceFilters() {
    for (const id of fieldFilters) $(id).value = '';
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
    if (view === 'permissions') return summary.permissions.filter(row => !row.deleted).map(row => ({ ...row, system: englishSystem(row.systemName, row.system) }));
    return summary[view].flatMap(entry => {
      const variants = view === 'entries' && entry.variants?.length ? entry.variants : [entry.fields];
      return variants.map(source => {
        const fields = displayFields(source), original = fields._sheet || entry.systemName, system = englishSystem(original, fields._group || entry.systemGroup);
        return { ...entry, systemName: system, systemNames: [system], systemCode: fields['系统标识'] ?? entry.systemCode, fileType: fields['文件类型'] ?? entry.fileType, fields, variants: [fields], deleted: entry.deleted || fields._deleted === 'true', sourceSheet: original, sourceRow: fields._row || '' };
      });
    });
  }
  function interfaceColumns(records, view) {
    if (view === 'permissions') return ['系统', '文件类型', '权限分组ID', '权限ID', '权限名称'];
    const known = new Set(['系统', '系统标识', '文件类型', ...mainInterfaceFields]);
    const extra = new Set(records.flatMap(entry => [entry.fields, ...(view === 'entries' ? entry.variants || [] : [])].flatMap(fields => Object.keys(fields || {}))).filter(key => !key.startsWith('_') && !known.has(key) && !hiddenInterfaceFields.has(key)));
    const preferred = ['WEB渠道模式', 'WEB渠道所属菜单', '渠道模式', '需求', '联系人', '索引编号', '对接系统', '对公对私说明', '模块', '文件名格式', '文档位置'];
    const ordered = preferred.filter(key => extra.has(key));
    ordered.push(...[...extra].filter(key => !preferred.includes(key) && key !== '备注').sort((a, b) => a.localeCompare(b, 'zh-CN')));if (extra.has('备注')) ordered.push('备注');
    return ['系统', '系统标识', '文件类型', ...mainInterfaceFields, ...ordered, '最近更新来源', '状态'];
  }
  function columnValue(row, heading, permissionView) {
    if (permissionView) return ({ 系统: row.system, 文件类型: row.fileType, 权限分组ID: row.funcgrpid, 权限ID: row.funcid, 权限名称: row.entry })[heading] ?? '';
    return ({ 系统: row.systemName, 系统标识: row.systemCode, 文件类型: row.fileType, 状态: row.deleted ? '已删除' : '有效', 最近更新来源: row.lastVersion || (row.lastImportName ? `导入：${row.lastImportName}` : row.lastEditedAt ? `页面修改：${date(row.lastEditedAt)}` : '初版') })[heading] ?? row.fields[heading] ?? '';
  }
  function textWidth(value) {
    return Math.max(0, ...String(value ?? '').split(/\r?\n/).map(line => [...line].reduce((size, character) => size + (character.codePointAt(0) > 255 ? 12 : 6.7), 0)));
  }
  function sizeInterfaceTable(headings, permissionView, records) {
    const table = $('interface-head').closest('table');table.classList.toggle('ws-interface-table', !permissionView);table.classList.toggle('ws-permission-table', permissionView);table.querySelector('colgroup')?.remove();
    const limits = { 系统: [100, 160], 系统标识: [74, 84], 文件类型: [84, 128], 文件名称: [180, 280], 文本格式: [220, 340], 文本正则: [240, 380], 营业时间: [100, 140], 申请渠道: [128, 200], 投产批次: [96, 160], WEB渠道模式: [140, 200], WEB渠道所属菜单: [120, 176], 需求: [120, 200], 联系人: [84, 140], 索引编号: [140, 220], 备注: [160, 280], 模块: [80, 120], 文档位置: [160, 240], 最近更新来源: [96, 220], 状态: [64, 78], 权限分组ID: [96, 110], 权限ID: [80, 96], 权限名称: [220, 360] };
    const columns = element('colgroup');let width = 0;
    const sizes = [];
    for (const heading of headings) {
      const [minimum, maximum] = limits[heading] || [100, 200], values = records.map(row => textWidth(columnValue(row, heading, permissionView))).filter(Boolean).sort((a, b) => a - b);
      const typical = values.length ? values[Math.floor((values.length - 1) * 0.9)] : 0;
      const size = Math.ceil(Math.max(minimum, Math.min(maximum, Math.max(textWidth(heading), typical) + 24)));sizes.push(size);
      const column = element('col');column.style.width = `${size}px`;columns.append(column);width += size;
    }table.prepend(columns);table.style.width = `${width}px`;table.style.setProperty('--ws-system-width', `${sizes[0]}px`);table.style.setProperty('--ws-code-width', `${sizes[1]}px`);
  }
  // Rows, per-row sources, headings and column widths depend only on the loaded summary and the list view.
  // Filtering and paging reuse them, so column widths never change while filtering (see README).
  let tableCache = null;
  function interfaceTable(summary, view) {
    if (tableCache?.summary === summary && tableCache.view === view) return tableCache;
    const permissionView = view === 'permissions', available = interfaceRows(summary, view).filter(row => !row.deleted);
    const rowSources = permissionView ? [] : available.map(row => detailSources(row, view)), headings = interfaceColumns(available, view);
    sizeInterfaceTable(headings, permissionView, available);
    return tableCache = { summary, view, available, rowSources, sources: rowSources.flat(), headings };
  }
  // Field columns of the detail view can be edited; the system, code and type identify the interface and are fixed.
  const interfaceFields = () => {
    if (!state.summary || state.interfaceView !== 'entries') return [];
    return interfaceTable(state.summary, 'entries').headings.slice(3, -2).map(label => ({ key: label, label, type: label === '备注' || label === '文本格式' ? 'textarea' : 'text', maxLength: 5000 }));
  };
  const interfaceTarget = entry => ({ ...entry, id: `${entry.apsysid}|${entry.sourceSheet || ''}`, label: `${entry.apsysid} ${entry.systemName}` });
  const interfaceBulk = attachBulkTools($('interface-bulk'), {
    label: '接口', keyHeader: 'apsysid', fields: interfaceFields,
    selected: () => (state.summary && state.interfaceView === 'entries' ? interfaceTable(state.summary, 'entries').available.map(interfaceTarget).filter(row => state.interfaceSelected.has(row.id)) : []),
    filtered: () => state.interfaceFiltered.map(interfaceTarget),
    clearSelection: () => { state.interfaceSelected.clear();renderInterfaces(); },
    editable: () => (!state.summary?.baseline ? '请先导入本模块初版' : state.interfaceView !== 'entries' ? '只能在“接口明细”中修改，切换到接口明细后再试' : ''),
    exportTable: records => {
      const view = state.interfaceView, permissionView = view === 'permissions', { headings } = interfaceTable(state.summary, view), module = state.summary.module;
      const names = { entries: '接口明细', forward: '自动转发支持文件清单', permissions: '文本权限清单' };
      return { fileName: `${module}_${names[view]}_${new Date().toISOString().slice(0, 10)}.xlsx`, sheet: names[view], headers: ['apsysid', ...headings],
        rows: records.map(row => [row.apsysid, ...headings.map(heading => String(columnValue(row, heading, permissionView) ?? ''))]) };
    },
    // An interface shown on several source systems is told apart by the 系统 column.
    find: (key, cell) => {
      const rows = interfaceTable(state.summary, 'entries').available.filter(row => row.apsysid === key), system = String(cell('系统') ?? '').trim();
      const chosen = rows.length > 1 && system ? rows.filter(row => row.systemName === system) : rows;return chosen.map(interfaceTarget);
    },
    read: (row, field) => row.fields[field.key] ?? '', run: action => act(action),
    confirm: (targets, fields) => window.confirm(`修改 ${new Set(targets.map(row => row.apsysid)).size} 个接口的 ${fields.map(field => field.label).join('、')}？\n修改只保存在系统里，不会改动生产库或源文档；之后导入的汇总或发布的版本涉及这些字段时会覆盖它们。`),
    apply: async items => {
      const summary = state.summary;
      state.summary = await api(`/api/workstation/interfaces/${encodeURIComponent(summary.module)}/edits`, { method: 'POST', body: JSON.stringify({ revision: summary.revision, edits: items.map(({ target, values }) => ({ apsysid: target.apsysid, sheet: target.sourceSheet || null, fields: values })) }) });
      state.interfaceSelected.clear();renderInterfaces();notice(`已修改 ${items.length} 行接口信息，只保存在系统里。`);
    },
  });
  function renderInterfaces() {
    const summary = state.summary;if (!summary) return;
    cancelNameFilter();
    const stat = (value, label) => { const box = element('span', 'ws-stat');box.append(element('b', '', String(value)), element('small', '', label));return box; };
    $('interface-summary').replaceChildren(...(summary.baseline ? [stat(summary.active, '有效接口'), stat(summary.baseline.name, '初版文件'), stat(date(summary.baseline.importedAt), '导入时间')] : [element('span', 'field-hint', '尚未导入本模块初版。版本打包仍可使用；同步接口变更前需先导入。')]));
    const download = $('download-interface-baseline'), baselineUrl = safeApiUrl(summary.baseline?.downloadUrl);download.hidden = !baselineUrl;if (baselineUrl) download.href = baselineUrl;
    $('interface-import-history').replaceChildren();
    for (const imported of summary.imports || []) {
      const row = element('tr');cell(row, imported.name);cell(row, date(imported.importedAt));cell(row, imported.initial ? '初版' : '导入更新');cell(row, `${imported.added} / ${imported.updated} / ${imported.deleted} / ${imported.unchanged}`);cell(row, downloadLink('下载', imported.downloadUrl));$('interface-import-history').append(row);
    }$('interface-import-history-empty').hidden = !!summary.imports?.length;
    const view = state.interfaceView;
    const permissionView = view === 'permissions';
    $('interface-column-hint').hidden = permissionView;
    $('interface-code-field').hidden = permissionView;$('interface-name-field').hidden = permissionView;
    $('interface-permission-group-field').hidden = !permissionView;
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
    const head = element('tr');for (const heading of headings) head.append(element('th', '', heading));$('interface-head').replaceChildren(head);$('interface-records').replaceChildren();
    state.interfaceFiltered = records;const rowId = entry => `${entry.apsysid}|${entry.sourceSheet || ''}`, pageRows = [];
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
      if (!permissionView && view === 'entries') { checkFirst(row, state.interfaceSelected, rowId(entry), `选择接口 ${entry.apsysid} ${entry.systemName}`, renderInterfaces);pageRows.push(rowId(entry)); }
      $('interface-records').append(row);
    }
    if (view === 'entries') checkHead($('interface-head').closest('table'), state.interfaceSelected, pageRows, '选择本页接口', renderInterfaces);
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
  function selectInterfaceView(tab, focus = false) {
    if (state.busy || tab.disabled) return;
    if (focus) tab.focus();
    const view = tab.dataset.interfaceView;
    if (state.interfaceView === view) return;
    state.interfaceView = view;state.interfaceSelected.clear();
    for (const item of interfaceTabs) { item.setAttribute('aria-selected', String(item === tab));item.tabIndex = item === tab ? 0 : -1; }
    $('interface-results').setAttribute('aria-labelledby', tab.id);
    document.querySelector('.ws-interface-filters').dataset.view = view;
    clearInterfaceFilters();renderInterfaces();
  }
  for (const tab of interfaceTabs) tab.addEventListener('click', () => selectInterfaceView(tab));
  $('interface-views').addEventListener('keydown', event => {
    const current = interfaceTabs.indexOf(event.target);if (current < 0 || state.busy) return;
    let next;
    if (event.key === 'ArrowRight') next = (current + 1) % interfaceTabs.length;
    else if (event.key === 'ArrowLeft') next = (current + interfaceTabs.length - 1) % interfaceTabs.length;
    else if (event.key === 'Home') next = 0;
    else if (event.key === 'End') next = interfaceTabs.length - 1;
    else return;
    event.preventDefault();selectInterfaceView(interfaceTabs[next], true);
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
  $('interface-module').addEventListener('change', () => { $('interface-baseline').value = '';clearInterfaceFilters();act(interfaces); });
  $('refresh-interfaces').addEventListener('click', () => act(interfaces));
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
  function importFields(entry) {
    if (!entry) return {};
    const systems = entry.variants?.length ? entry.variants.map(fields => englishSystem(fields._sheet || entry.systemName, fields._group || entry.systemGroup)) : [englishSystem(entry.systemName, entry.systemGroup)];
    return { 系统: [...new Set(systems)].join(' / '), 系统标识: entry.systemCode, 文件类型: entry.fileType, ...Object.fromEntries(Object.entries(entry.fields).filter(([key]) => !key.startsWith('_'))), 状态: entry.deleted ? '已删除' : '有效', 权限: JSON.stringify({ names: entry.permissionNames, groups: entry.permissionGroups, systems: entry.permissionSystems }) };
  }
  function renderImportPreview() {
    const plan = state.importPlan;if (!plan) return;$('interface-import-preview').hidden = false;
    $('interface-import-description').textContent = `${plan.module} · ${plan.name} · ${plan.initial ? '建立初版' : '更新当前生产台账'} · 文件包含 ${plan.incoming} 个 apsysid`;
    $('interface-import-counts').textContent = `新增 ${plan.added}、修改 ${plan.updated}、删除 ${plan.deleted}、未变更 ${plan.unchanged}；保留未包含的原记录 ${plan.retained} 条。`;
    $('interface-import-warnings').replaceChildren(...plan.warnings.map(message => element('li', '', message)));
    $('interface-import-changes').replaceChildren();
    for (const change of plan.changes.slice(state.importPage * 100, (state.importPage + 1) * 100)) {
      const row = element('tr'), entry = change.after || change.before;cell(row, change.action);cell(row, change.apsysid);cell(row, englishSystem(entry.systemName, entry.systemGroup));cell(row, entry.fileType);
      const before = importFields(change.before), after = importFields(change.after), details = element('details'), values = element('dl');let count = 0;
      for (const key of new Set([...Object.keys(before), ...Object.keys(after)])) if (before[key] !== after[key]) { values.append(element('dt', '', key), element('dd', '', `${before[key] ?? '（无）'}\n→ ${after[key] ?? '（无）'}`));count++; }
      details.append(element('summary', '', `查看差异（${count} 项）`), values);cell(row, details);$('interface-import-changes').append(row);
    }
    $('interface-import-page').textContent = `共 ${plan.changes.length} 项 · 第 ${state.importPage + 1} / ${Math.max(1, Math.ceil(plan.changes.length / 100))} 页`;
    $('interface-import-prev').disabled = state.busy || state.importPage === 0;$('interface-import-next').disabled = state.busy || (state.importPage + 1) * 100 >= plan.changes.length;
  }
  $('interface-import-prev').addEventListener('click', () => { state.importPage--;renderImportPreview(); });$('interface-import-next').addEventListener('click', () => { state.importPage++;renderImportPreview(); });
  $('cancel-interface-import').addEventListener('click', clearImportPreview);
  $('interface-baseline').addEventListener('change', () => { clearImportPreview();$('import-interface-baseline').disabled = state.busy || !$('interface-baseline').files.length; });
  $('import-interface-baseline').addEventListener('click', () => act(async () => {
    const file = $('interface-baseline').files[0];if (!file) return;
    if (!file.size || file.size > 10 * 1024 * 1024 || !/\.xlsx$/i.test(file.name)) throw new Error('接口汇总须为非空 XLSX，且不能超过 10 MB');
    clearImportPreview();
    const data = new FormData();data.append('file', file, file.name);
    state.importPlan = await api(`/api/workstation/interfaces/${encodeURIComponent($('interface-module').value)}/imports/preview`, { method: 'POST', body: data });renderImportPreview();notice('导入预览已生成，尚未修改台账。请核对后确认。');
  }));
  $('confirm-interface-import').addEventListener('click', () => act(async () => {
    const plan = state.importPlan;if (!plan) return;
    if (!window.confirm(`确认将 ${plan.name} 导入 ${plan.module} 生产接口台账？新增 ${plan.added}、修改 ${plan.updated}、删除 ${plan.deleted}。`)) return;
    state.summary = await api(`/api/workstation/interfaces/${encodeURIComponent(plan.module)}/imports/${encodeURIComponent(plan.token)}/confirm`, { method: 'POST', body: JSON.stringify({ revision: plan.revision }) });
    clearImportPreview();$('interface-baseline').value = '';state.page = 0;clearInterfaceFilters();renderInterfaces();notice('接口汇总已导入，生产台账及转发、权限清单已同步更新。');
  }));
  function navigate() {
    const requested = location.hash.replace(/^#\/?/, ''), page = labels[requested] ? requested : 'pack';
    for (const key of Object.keys(labels)) $(`${key === 'pack' ? 'pack' : key}-workspace`).hidden = key !== page;
    for (const anchor of document.querySelectorAll('[data-workstation-nav]')) { const active = anchor.getAttribute('href') === `#/${page}`;anchor.classList.toggle('active', active);if (active) anchor.setAttribute('aria-current', 'page');else anchor.removeAttribute('aria-current'); }
    $('workspace-title').textContent = labels[page];document.title = `${labels[page]} · 版本工作站`;
    if (page === 'versions') load(async () => { await versions();if (state.pendingReviewId) { const id = state.pendingReviewId;state.pendingReviewId = null;await openPlan(id); } });
    else if (page === 'merge') load(versions);
    else if (page === 'tasks') load(productionTasks);
    else if (page === 'settings') load(documentSettings);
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
    destroy() { window.removeEventListener('hashchange', navigate);cancelNameFilter(); },
  };
}

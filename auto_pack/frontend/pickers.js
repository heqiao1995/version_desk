// Small input widgets shared by the workstation pages: a one-calendar date range picker and a filter combobox.

const pad = value => String(value).padStart(2, '0');
const iso = date => `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
const parse = text => { const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(text || '');return match ? new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3])) : null; };
const WEEK = ['一', '二', '三', '四', '五', '六', '日'];

/**
 * Fuzzy match for the dropdown filters, ignoring case and spaces: 3 = starts with the query, 2 = contains it,
 * 1 = contains its characters in order (such as "26独" for "26年12月独立"), 0 = no match.
 */
export function fuzzyScore(text, query) {
  const value = String(text || '').toLowerCase().replace(/\s+/g, ''), wanted = String(query || '').toLowerCase().replace(/\s+/g, '');
  if (!wanted) return 3;
  if (value.startsWith(wanted)) return 3;
  if (value.includes(wanted)) return 2;
  let at = 0;for (const char of value) if (char === wanted[at]) at++;
  return at === wanted.length ? 1 : 0;
}

function make(tag, className, text) { const node = document.createElement(tag);if (className) node.className = className;if (text !== undefined) node.textContent = text;return node; }

/** Hide the native format hint while empty. Use the returned setter when loading a date from app state. */
export function attachDateInput(input) {
  const refresh = () => input.classList.toggle('date-empty', input.type === 'date' && !input.value && !input.validity.badInput);
  input.addEventListener('input', refresh);
  input.addEventListener('change', refresh);
  refresh();
  return value => {
    input.value = value || '';
    refresh();
  };
}

/**
 * Date range on one calendar: the first click picks the start, the second the end (an earlier day restarts the range,
 * the same day twice gives a single day). The chosen dates are written to the two hidden inputs, which get an
 * "input" event, so filters keep reading plain yyyy-MM-dd values.
 */
export function attachDateRange(host, fromInput, toInput, label) {
  const trigger = make('button', 'dr-trigger');trigger.type = 'button';trigger.setAttribute('aria-haspopup', 'dialog');trigger.setAttribute('aria-expanded', 'false');
  const clear = make('button', 'dr-clear', '✕');clear.type = 'button';clear.setAttribute('aria-label', `清除${label}`);
  const panel = make('div', 'dr-panel');panel.hidden = true;panel.setAttribute('role', 'dialog');panel.setAttribute('aria-label', `${label}范围`);
  host.append(trigger, clear, panel);
  let month = new Date(), start = null, end = null, hover = null;

  function emit() { for (const input of [fromInput, toInput]) input.dispatchEvent(new Event('input', { bubbles: true })); }
  function label_() {
    const from = fromInput.value, to = toInput.value;
    const text = from || to ? (from === to ? from : `${from || '…'} 至 ${to || '…'}`) : '';
    trigger.textContent = text;
    trigger.setAttribute('aria-label', text ? `${label}范围：${text}` : `选择${label}范围`);
    clear.hidden = !text;
  }
  function render() {
    panel.replaceChildren();
    const head = make('div', 'dr-head'), prev = make('button', 'dr-nav', '‹'), next = make('button', 'dr-nav', '›');
    prev.type = next.type = 'button';prev.setAttribute('aria-label', '上个月');next.setAttribute('aria-label', '下个月');
    prev.addEventListener('click', () => { month = new Date(month.getFullYear(), month.getMonth() - 1, 1);render(); });
    next.addEventListener('click', () => { month = new Date(month.getFullYear(), month.getMonth() + 1, 1);render(); });
    head.append(prev, make('span', 'dr-title', `${month.getFullYear()} 年 ${month.getMonth() + 1} 月`), next);
    const grid = make('div', 'dr-grid');for (const day of WEEK) grid.append(make('span', 'dr-week', day));
    const first = new Date(month.getFullYear(), month.getMonth(), 1), offset = (first.getDay() + 6) % 7;
    for (let i = 0; i < offset; i++) grid.append(make('span'));
    const days = new Date(month.getFullYear(), month.getMonth() + 1, 0).getDate(), today = iso(new Date());
    for (let d = 1; d <= days; d++) {
      const value = iso(new Date(month.getFullYear(), month.getMonth(), d)), cell = make('button', 'dr-day', String(d));cell.type = 'button';cell.dataset.date = value;
      if (value === today) cell.classList.add('dr-today');
      // Hover only repaints the highlight; rebuilding the cells here would replace the one under the pointer.
      cell.addEventListener('mouseenter', () => { if (start && !end) { hover = value;paint(); } });
      cell.addEventListener('click', () => pick(value));grid.append(cell);
    }
    panel.append(head, grid, make('p', 'dr-hint'));paint();
  }
  function paint() {
    const low = start, high = end || (start && hover && hover > start ? hover : null);
    for (const cell of panel.querySelectorAll('.dr-day')) {
      const value = cell.dataset.date;
      cell.classList.toggle('dr-edge', value === low || value === end);
      cell.classList.toggle('dr-inside', Boolean(low && high && value > low && value < high));
    }
    const hint = panel.querySelector('.dr-hint');
    if (hint) hint.textContent = start && !end ? '再选结束日期（同一天再点一次即只选这一天）' : '先选开始日期，再选结束日期';
  }
  function pick(value) {
    if (!start || end || value < start) { start = value;end = null;hover = null;paint();return; }
    end = value;fromInput.value = start;toInput.value = end;label_();close();emit();
  }
  function open() {
    start = fromInput.value || null;end = toInput.value || null;hover = null;
    month = parse(start) || new Date();month = new Date(month.getFullYear(), month.getMonth(), 1);
    render();panel.hidden = false;trigger.setAttribute('aria-expanded', 'true');
  }
  function close() { panel.hidden = true;trigger.setAttribute('aria-expanded', 'false');start = fromInput.value || null;end = toInput.value || null; }
  trigger.addEventListener('click', () => (panel.hidden ? open() : close()));
  clear.addEventListener('click', () => { fromInput.value = toInput.value = '';label_();close();emit(); });
  document.addEventListener('pointerdown', event => { if (!panel.hidden && !host.contains(event.target)) close(); });
  host.addEventListener('keydown', event => { if (event.key === 'Escape' && !panel.hidden) { event.preventDefault();close();trigger.focus(); } });
  label_();
  return { refresh: label_ };
}

/**
 * Text input with a suggestion list. Typing narrows the list; when the input holds one of the options exactly
 * (or is empty), opening the list shows every option, so a chosen value can be switched to another one.
 */
export function attachCombobox(input, getOptions, label, describe = () => '') {
  const wrap = make('div', 'cb-wrap');input.parentNode.insertBefore(wrap, input);wrap.append(input);
  const toggle = make('button', 'cb-toggle', '▾');toggle.type = 'button';toggle.tabIndex = -1;toggle.setAttribute('aria-label', `展开${label}候选`);
  const list = make('div', 'cb-list');list.hidden = true;list.setAttribute('role', 'listbox');list.id = `${input.id}-options`;list.setAttribute('aria-label', `${label}候选`);
  wrap.append(toggle, list);
  input.setAttribute('role', 'combobox');input.setAttribute('aria-autocomplete', 'list');input.setAttribute('aria-expanded', 'false');input.setAttribute('aria-controls', list.id);
  let matches = [], active = -1, showAll = false, choosing = false;

  function render() {
    const options = getOptions(), query = input.value.trim().toLowerCase();
    // Better matches first; options with the same score keep their order.
    matches = showAll || !query || options.some(option => option.toLowerCase() === query) ? options
      : options.map((option, index) => ({ option, index, score: fuzzyScore(option, query) })).filter(item => item.score > 0).sort((x, y) => y.score - x.score || x.index - y.index).map(item => item.option);
    list.replaceChildren(...(matches.length ? matches.map((option, index) => {
      const item = make('div', `cb-option${index === active ? ' active' : ''}${option === input.value ? ' selected' : ''}`, option);item.setAttribute('role', 'option');item.id = `${list.id}-${index}`;
      const detail = describe(option);if (detail) item.append(make('small', 'cb-detail', detail));
      item.addEventListener('pointerdown', event => event.preventDefault());// The input sits in a <label>: a click here must not reach it, or the label refocuses the input and reopens the list.
      item.addEventListener('click', event => { event.preventDefault();event.stopPropagation();choose(option); });return item;
    }) : [make('div', 'cb-empty', '没有匹配的选项')]));
    if (active >= 0 && matches[active]) input.setAttribute('aria-activedescendant', `${list.id}-${active}`);else input.removeAttribute('aria-activedescendant');
  }
  function open(all) { showAll = all;active = -1;render();list.hidden = false;input.setAttribute('aria-expanded', 'true'); }
  function close() { list.hidden = true;input.setAttribute('aria-expanded', 'false');input.removeAttribute('aria-activedescendant');active = -1; }
  function choose(option) { input.value = option;close();choosing = true;try { input.dispatchEvent(new Event('input', { bubbles: true })); } finally { choosing = false; } }
  input.addEventListener('focus', () => open(true));
  input.addEventListener('click', () => { if (list.hidden) open(true); });
  input.addEventListener('input', () => { if (choosing || document.activeElement !== input) return;if (list.hidden) open(false);else { showAll = false;active = -1;render(); } });
  input.addEventListener('blur', close);
  toggle.addEventListener('pointerdown', event => event.preventDefault());
  toggle.addEventListener('click', event => { event.preventDefault();event.stopPropagation();if (list.hidden) { input.focus();open(true); } else close(); });
  input.addEventListener('keydown', event => {
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();if (list.hidden) open(true);
      if (matches.length) { active = (active + (event.key === 'ArrowDown' ? 1 : -1) + matches.length) % matches.length;render(); }
    } else if (event.key === 'Enter' && !list.hidden && active >= 0 && matches[active]) { event.preventDefault();choose(matches[active]); }
    else if (event.key === 'Escape' && !list.hidden) { event.preventDefault();close(); }
  });
  return { refresh: () => { if (!list.hidden) render(); }, close };
}

/**
 * Multi-select of production tasks: the chosen tasks as removable tags, and a search box listing the tasks (number,
 * name, batch). Tasks of {@code preferBatch()} are listed first; with {@code filterBatch} only that batch's tasks are
 * listed, and a switch at the end of the list shows all batches. {@code getTasks()} returns {no, name, batchNo}
 * items; chosen numbers missing from it (deleted tasks) stay as tags marked as deleted.
 */
export function attachTaskPicker(host, { getTasks, preferBatch = () => '', filterBatch = false, onChange = () => {}, label = '生产任务', initial = [] }) {
  host.classList.add('tp');
  let chosen = [...initial], matches = [], active = -1, showAll = false, scopedBatch = '';
  const tags = make('div', 'tp-tags'), wrap = make('div', 'tp-search'), input = make('input');
  input.type = 'text';input.placeholder = '搜索任务编号、名称或批次';input.autocomplete = 'off';input.spellcheck = false;input.setAttribute('aria-label', `搜索${label}`);
  const list = make('div', 'cb-list tp-list');list.hidden = true;list.setAttribute('role', 'listbox');list.setAttribute('aria-multiselectable', 'true');
  list.id = `tp-${Math.random().toString(36).slice(2, 9)}`;list.setAttribute('aria-label', `${label}候选`);
  input.setAttribute('role', 'combobox');input.setAttribute('aria-expanded', 'false');input.setAttribute('aria-controls', list.id);
  wrap.append(input, list);host.replaceChildren(tags, wrap);
  const byNo = () => new Map(getTasks().map(task => [task.no, task]));
  function title(task) { return [task.no, task.name].filter(Boolean).join(' '); }
  function renderTags() {
    const known = byNo();tags.replaceChildren();
    if (!chosen.length) tags.append(make('span', 'field-hint', '未关联'));
    for (const no of chosen) {
      const task = known.get(no), tag = make('span', `tag task-tag${task ? '' : ' tp-deleted'}`, task ? title(task) : `${no}（已删除）`);tag.title = tag.textContent;
      const remove = make('button', 'tag-remove', '✕');remove.type = 'button';remove.setAttribute('aria-label', `取消关联 ${no}`);
      remove.addEventListener('click', () => { chosen = chosen.filter(item => item !== no);renderTags();if (!list.hidden) render();onChange(chosen); });
      tag.append(remove);tags.append(tag);
    }
  }
  function render() {
    const query = input.value.trim().toLowerCase(), batch = String(preferBatch() || '').trim();
    // A different batch starts filtered again.
    if (batch !== scopedBatch) { scopedBatch = batch;showAll = false; }
    const inBatch = getTasks().filter(task => String(task.batchNo || '').trim() === batch).length;
    const scoped = filterBatch && batch && !showAll;
    const score = task => (query ? Math.max(...[task.no, task.name, task.batchNo].map(value => fuzzyScore(value, query))) : 3);
    const ranked = getTasks().map((task, index) => ({ task, index, score: score(task), here: String(task.batchNo || '').trim() === batch }))
      .filter(item => item.score > 0 && (!scoped || item.here));
    // The batch's own tasks first, then better matches; otherwise the ledger order.
    ranked.sort((x, y) => Number(Boolean(batch) && y.here) - Number(Boolean(batch) && x.here) || y.score - x.score || x.index - y.index);
    matches = ranked.slice(0, 200).map(item => item.task);
    const empty = !getTasks().length ? '还没有生产任务，请先在“生产任务”页维护' : scoped && !inBatch ? `批次 ${batch} 下没有生产任务` : '没有匹配的任务';
    const footer = [];
    if (filterBatch && batch) {
      const scope = make('div', 'tp-scope');scope.setAttribute('role', 'button');scope.tabIndex = -1;
      scope.append(make('span', '', scoped ? `只显示批次 ${batch} 的 ${inBatch} 个任务` : '显示全部批次的任务'), make('a', '', scoped ? '显示全部批次' : `只看批次 ${batch}`));
      scope.addEventListener('pointerdown', event => event.preventDefault());
      scope.addEventListener('click', event => { event.preventDefault();event.stopPropagation();showAll = !showAll;active = -1;render(); });
      footer.push(scope);
    }
    list.replaceChildren(...(matches.length ? matches.map((task, index) => {
      const on = chosen.includes(task.no), item = make('div', `cb-option tp-option${index === active ? ' active' : ''}${on ? ' selected' : ''}`);
      item.setAttribute('role', 'option');item.setAttribute('aria-selected', String(on));item.id = `${list.id}-${index}`;
      item.append(make('span', 'tp-check', on ? '✓' : ''), make('b', '', task.no), make('span', 'tp-name', task.name || ''), make('small', '', task.batchNo || ''));
      item.addEventListener('pointerdown', event => event.preventDefault());
      item.addEventListener('click', event => { event.preventDefault();event.stopPropagation();toggle(task.no); });
      return item;
    }) : [make('div', 'cb-empty', empty)]), ...footer);
    if (active >= 0 && matches[active]) input.setAttribute('aria-activedescendant', `${list.id}-${active}`);else input.removeAttribute('aria-activedescendant');
  }
  function toggle(no) { chosen = chosen.includes(no) ? chosen.filter(item => item !== no) : [...chosen, no];renderTags();render();onChange(chosen); }
  function open() { active = -1;render();list.hidden = false;input.setAttribute('aria-expanded', 'true'); }
  function close() { list.hidden = true;input.setAttribute('aria-expanded', 'false');input.removeAttribute('aria-activedescendant');active = -1; }
  input.addEventListener('focus', open);
  input.addEventListener('click', () => { if (list.hidden) open(); });
  input.addEventListener('input', () => { active = -1;if (list.hidden) open();else render(); });
  input.addEventListener('blur', close);
  input.addEventListener('keydown', event => {
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();if (list.hidden) open();
      if (matches.length) { active = (active + (event.key === 'ArrowDown' ? 1 : -1) + matches.length) % matches.length;render(); }
    } else if (event.key === 'Enter' && !list.hidden && active >= 0 && matches[active]) { event.preventDefault();toggle(matches[active].no); }
    else if (event.key === 'Escape' && !list.hidden) { event.preventDefault();close(); }
  });
  renderTags();
  return {
    get: () => [...chosen],
    set(values) { chosen = [...values];renderTags();if (!list.hidden) render(); },
    refresh() { renderTags();if (!list.hidden) render(); },
    input,
  };
}

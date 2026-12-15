// Column layout of every list table (.ws-table): one line per row, columns sized to their content, and widths the user
// can drag. Key columns (interface ids, task numbers, batches, versions, ...) and columns with controls are wide enough
// for their whole content; other columns stop at COLUMN_CAP and cut the rest off with an ellipsis (the full text is the
// cell's tooltip). A dragged width is kept in localStorage per table and column title; a double click on the handle
// gives the column back its automatic width.
//
// A table may size its own columns (data-columns="preset" with a <colgroup>, e.g. the interface list, which sizes from all
// of its rows rather than the shown page). Its data-fill columns can grow to fill the available viewport.

/** Titles of the columns shown in full. */
export const KEY_COLUMN = /编号|单号|批次|版本|^生产任务$|标识|接口id|apsysid|英文名称/i;
const FIT_COLUMN = /^(操作|标记)$/;
export const COLUMN_CAP = 200;
const MIN_WIDTH = 56, STORE = 'versiondesk.columns.';

/** Estimated width of a text in the 12px table font: wide (CJK) characters 12px, others 6.7px; the longest line counts. */
export function textWidth(value) {
  return Math.max(0, ...String(value ?? '').split(/\r?\n/).map(line => [...line].reduce((size, character) => size + (character.codePointAt(0) > 255 ? 12 : 6.7), 0)));
}

const tableKey = table => table.tBodies[0]?.id || table.querySelector('thead[id]')?.id || [...table.classList].filter(name => name !== 'ws-table').join('.') || 'table';
const headCells = table => [...(table.tHead?.rows[table.tHead.rows.length - 1]?.cells || [])];
const title = th => th.textContent.trim();
function stored(table) { try { return JSON.parse(localStorage.getItem(STORE + tableKey(table)) || '{}'); } catch { return {}; } }
function store(table, widths) { try { localStorage.setItem(STORE + tableKey(table), JSON.stringify(widths)); } catch { /* storage full or blocked: the width lasts for this page only */ } }

/** The width a cell needs for its whole content: measured when the table is shown, estimated from the text otherwise. */
function needed(cell) {
  if (cell.scrollWidth) return cell.scrollWidth + 2;
  const controls = cell.querySelectorAll('button, select, input:not([type=checkbox])').length, box = cell.querySelector('input[type=checkbox]') ? 24 : 0;
  return textWidth(cell.textContent) + 26 + box + controls * 28;
}

const auto = new WeakMap();
/** Lays out one table: automatic widths (never shrinking while the columns stay the same), then the dragged ones. */
export function layoutTable(table) {
  const heads = headCells(table);if (!heads.length) return;
  const titles = heads.map(title), signature = titles.join('\u0001'), preset = table.dataset.columns === 'preset';
  let group = table.querySelector(':scope > colgroup');
  if (!group) { group = document.createElement('colgroup');table.prepend(group); }
  while (group.children.length < heads.length) group.append(document.createElement('col'));
  while (group.children.length > heads.length) group.lastElementChild.remove();
  const cols = [...group.children];
  let widths, full = heads.map(() => true);
  if (preset) widths = cols.map((col, i) => Number(col.dataset.auto) || parseFloat(col.style.width) || needed(heads[i]));
  else {
    const previous = auto.get(table), rows = [...table.tBodies].flatMap(body => [...body.rows]).filter(row => row.cells.length === heads.length);
    // Measure with the table laid out freely (no column widths, no caps), so scrollWidth reports the content's own width.
    for (const col of cols) col.style.width = '';
    table.classList.add('ws-columns', 'ws-measuring');const measured = table.offsetWidth > 0;
    widths = heads.map((th, i) => {
      full[i] = KEY_COLUMN.test(titles[i]) || FIT_COLUMN.test(titles[i]) || rows.some(row => row.cells[i].querySelector('button, select, input:not([type=checkbox]), .tag'));
      const content = Math.max(needed(th), ...rows.map(row => needed(row.cells[i])));
      const width = Math.ceil(Math.max(MIN_WIDTH, full[i] ? content : Math.min(COLUMN_CAP, content)));
      // Paging and filtering only widen a column; an estimate made while the table was hidden gives way to a measurement.
      return previous?.signature === signature && previous.measured === measured ? Math.max(previous.widths[i], width) : width;
    });
    table.classList.remove('ws-measuring');
    auto.set(table, { signature, measured, widths: widths.slice() });
  }
  cols.forEach((col, i) => { col.dataset.auto = String(Math.round(widths[i])); });
  const dragged = stored(table), shown = titles.map((name, i) => dragged[name] || widths[i]);
  // A table narrower than its box gives the spare width to the capped columns the user has not dragged (else the last column).
  const room = (table.closest('.ws-table-scroll')?.clientWidth || 0) - shown.reduce((sum, width) => sum + width, 0);
  if (preset && room > 0) {
    // Keep explicit widths and the action column. Prefer the name / description fields over short identifiers.
    const marked = cols.map((col, i) => i).filter(i => cols[i].dataset.fill);
    const free = marked.filter(i => !dragged[titles[i]]);
    const available = free.length ? free : marked;
    const content = available.filter(i => cols[i].dataset.fill === 'content');
    const targets = content.length ? content : available;
    const basis = targets.reduce((sum, i) => sum + widths[i], 0);
    let remaining = room;
    targets.forEach((i, position) => {
      const extra = position === targets.length - 1 ? remaining : Math.floor(room * widths[i] / basis);
      shown[i] += extra;
      remaining -= extra;
    });
  } else if (!preset && room > 0) {
    const open = titles.map((name, i) => i).filter(i => !full[i] && !dragged[titles[i]]), takers = open.length ? open : [titles.length - 1];
    takers.forEach(i => { shown[i] += Math.floor(room / takers.length); });
  }
  let total = 0;
  cols.forEach((col, i) => { col.style.width = `${shown[i]}px`;total += shown[i]; });
  table.style.width = `${Math.ceil(total)}px`;table.classList.add('ws-columns');
  if (table.style.getPropertyValue('--ws-system-width')) { table.style.setProperty('--ws-system-width', cols[0].style.width);table.style.setProperty('--ws-code-width', cols[1]?.style.width || '0px'); }
  heads.forEach((th, i) => handle(table, th, cols[i]));
  for (const cell of table.querySelectorAll('tbody td')) if (!cell.title && !cell.querySelector('[title], select, button') && cell.textContent.trim()) cell.title = cell.textContent.trim();
}

/** The drag handle at the right edge of a column title. */
function handle(table, th, col) {
  if (th.querySelector(':scope > .ws-col-resize')) return;
  th.dataset.title = title(th);if (!th.title) th.title = th.dataset.title;
  const grip = document.createElement('span');grip.className = 'ws-col-resize';grip.setAttribute('aria-hidden', 'true');grip.title = '拖动调整列宽，双击恢复';
  grip.addEventListener('click', event => event.stopPropagation());
  grip.addEventListener('dblclick', event => {
    event.preventDefault();event.stopPropagation();
    const widths = stored(table);delete widths[th.dataset.title];store(table, widths);layoutTable(table);
  });
  grip.addEventListener('pointerdown', event => {
    event.preventDefault();event.stopPropagation();
    const start = event.clientX, from = parseFloat(col.style.width) || th.offsetWidth, tableFrom = parseFloat(table.style.width) || table.offsetWidth;
    grip.setPointerCapture?.(event.pointerId);document.body.classList.add('ws-col-resizing');
    const move = moved => {
      const width = Math.max(MIN_WIDTH, Math.round(from + moved.clientX - start));
      col.style.width = `${width}px`;table.style.width = `${tableFrom - from + width}px`;
      if (table.style.getPropertyValue('--ws-system-width')) { const cols = table.querySelectorAll(':scope > colgroup > col');table.style.setProperty('--ws-system-width', cols[0].style.width);table.style.setProperty('--ws-code-width', cols[1]?.style.width || '0px'); }
    };
    const up = () => {
      grip.removeEventListener('pointermove', move);grip.removeEventListener('pointerup', up);grip.removeEventListener('pointercancel', up);document.body.classList.remove('ws-col-resizing');
      const widths = stored(table);widths[th.dataset.title] = parseFloat(col.style.width);store(table, widths);
      if (table.dataset.columns === 'preset') layoutTable(table);
    };
    grip.addEventListener('pointermove', move);grip.addEventListener('pointerup', up);grip.addEventListener('pointercancel', up);
  });
  th.append(grip);
}

/**
 * Lays out every .ws-table under root now and whenever its rows or titles change or it becomes visible
 * (a table rendered on a hidden page is estimated, then measured once it is shown).
 */
const enabled = new WeakSet();
export function enableTableColumns(root = document.body) {
  if (enabled.has(root) || typeof MutationObserver !== 'function') return null;enabled.add(root);
  const pending = new Set();let queued = false;
  const flush = () => { queued = false;for (const table of pending) if (table.isConnected) layoutTable(table);pending.clear(); };
  const queue = table => { if (!table) return;pending.add(table);if (!queued) { queued = true;Promise.resolve().then(flush); } };
  // Re-measure when a table's box changes width: shown after being hidden, or the window resized. Height changes are ignored.
  const seen = new WeakMap();
  const shown = typeof ResizeObserver === 'function' ? new ResizeObserver(entries => {
    for (const entry of entries) { const width = Math.round(entry.contentRect.width);if (width && seen.get(entry.target) !== width) queue(entry.target.querySelector('table.ws-table'));seen.set(entry.target, width); }
  }) : null;
  const watch = table => { const box = table.closest('.ws-table-scroll');if (shown && box && !box.dataset.columnsWatched) { box.dataset.columnsWatched = '1';shown.observe(box); }queue(table); };
  const observer = new MutationObserver(records => {
    for (const record of records) {
      if (record.target.closest?.('.ws-col-resize') || [...record.addedNodes].every(node => node.nodeType === 1 && (node.matches('colgroup, col, .ws-col-resize')))) continue;
      const owner = record.target.closest?.('table.ws-table');
      if (owner) watch(owner);
      for (const node of record.addedNodes) if (node.nodeType === 1) for (const table of node.matches('table.ws-table') ? [node] : node.querySelectorAll('table.ws-table')) watch(table);
    }
  });
  observer.observe(root, { childList: true, subtree: true });
  root.querySelectorAll('table.ws-table').forEach(watch);
  return observer;
}

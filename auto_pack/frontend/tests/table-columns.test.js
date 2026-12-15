import { layoutTable, COLUMN_CAP, textWidth } from '../table-columns.js';

function table(headers, rows) {
  document.body.innerHTML = '<div class="ws-table-scroll"><table class="ws-table"><thead><tr></tr></thead><tbody id="demo-records"></tbody></table></div>';
  const head = document.querySelector('thead tr'), body = document.getElementById('demo-records');
  for (const text of headers) { const th = document.createElement('th');th.textContent = text;head.append(th); }
  for (const values of rows) { const tr = document.createElement('tr');for (const value of values) { const td = document.createElement('td');td.textContent = value;tr.append(td); }body.append(tr); }
  return document.querySelector('table');
}
const widths = element => [...element.querySelectorAll('col')].map(col => parseFloat(col.style.width));

beforeEach(() => localStorage.clear());

test('key columns fit their whole content, other columns stop at the cap and show the full text as a tooltip', () => {
  const long = '很长的改造内容'.repeat(10), task = 'RCPMS-2025-11-00012345-CHANGE-FOR-RELEASE';
  const element = table(['批次', '任务编号', '改造内容'], [['2511', task, long]]);
  layoutTable(element);
  const [, no, content] = widths(element);
  expect(element.classList.contains('ws-columns')).toBe(true);
  expect(no).toBeGreaterThanOrEqual(textWidth(task));expect(content).toBe(COLUMN_CAP);
  expect(element.style.width).toBe(`${widths(element).reduce((a, b) => a + b, 0)}px`);
  expect(element.querySelector('tbody td:nth-child(3)').title).toBe(long);
  expect(element.querySelectorAll('th .ws-col-resize').length).toBe(3);
});

test('paging only widens a column, and new titles size afresh', () => {
  const element = table(['批转联接口英文名称', '备注'], [['A_VERY_LONG_INTERFACE_NAME', 'x']]);
  layoutTable(element);const before = widths(element)[0];
  element.tBodies[0].innerHTML = '<tr><td>A</td><td>y</td></tr>';layoutTable(element);
  expect(widths(element)[0]).toBe(before);
  element.tHead.rows[0].cells[0].textContent = '系统';layoutTable(element);
  expect(widths(element)[0]).toBeLessThan(before);
});

test('a dragged width is kept for the table and column title until the handle is double-clicked', () => {
  let element = table(['版本号', '备注'], [['V1', '说明']]);layoutTable(element);
  const auto = widths(element)[1], grip = element.querySelectorAll('.ws-col-resize')[1];
  grip.dispatchEvent(Object.assign(new MouseEvent('pointerdown', { bubbles: true, clientX: 100 }), { pointerId: 1 }));
  grip.dispatchEvent(Object.assign(new MouseEvent('pointermove', { bubbles: true, clientX: 260 }), { pointerId: 1 }));
  grip.dispatchEvent(Object.assign(new MouseEvent('pointerup', { bubbles: true, clientX: 260 }), { pointerId: 1 }));
  expect(widths(element)[1]).toBe(auto + 160);
  // Rendered again (e.g. after a reload): the dragged width comes back.
  element = table(['版本号', '备注'], [['V2', '另一条']]);layoutTable(element);expect(widths(element)[1]).toBe(auto + 160);
  element.querySelectorAll('.ws-col-resize')[1].dispatchEvent(new MouseEvent('dblclick', { bubbles: true }));
  expect(widths(element)[1]).toBeLessThan(auto + 160);
});

test('a table that sizes its own columns keeps them, with dragged widths on top', () => {
  const element = table(['系统', '文件名称'], [['A', 'b']]);element.dataset.columns = 'preset';
  const group = document.createElement('colgroup');for (const width of [100, 280]) { const col = document.createElement('col');col.style.width = `${width}px`;group.append(col); }element.prepend(group);
  layoutTable(element);expect(widths(element)).toEqual([100, 280]);expect(element.querySelector('colgroup')).toBe(group);
  localStorage.setItem('versiondesk.columns.demo-records', JSON.stringify({ 文件名称: 150 }));layoutTable(element);
  expect(widths(element)).toEqual([100, 150]);expect(element.style.width).toBe('250px');
});

test('permission columns fill a wide scroll box while short IDs and the sticky action column stay compact', () => {
  const element = table(['系统', '权限ID', '权限名称', '操作'], [['UCIF', '0105', '上传', '编辑']]);
  element.dataset.columns = 'preset';
  const group = document.createElement('colgroup');
  for (const [width, fill] of [[100, 'content'], [80, 'compact'], [220, 'content'], [78, '']]) {
    const col = document.createElement('col');
    col.style.width = width + 'px';
    if (fill) col.dataset.fill = fill;
    group.append(col);
  }
  element.prepend(group);
  let viewport = 1200;
  Object.defineProperty(element.parentElement, 'clientWidth', { get: () => viewport });
  layoutTable(element);
  expect(element.style.width).toBe('1200px');
  expect(widths(element)[1]).toBe(80);
  expect(widths(element)[3]).toBe(78);
  expect(widths(element)[2]).toBeGreaterThan(widths(element)[0]);
  const grip = element.querySelectorAll('.ws-col-resize')[0];
  const old = widths(element)[0];
  for (const [type, x] of [['pointerdown', 100], ['pointermove', 70], ['pointerup', 70]]) {
    grip.dispatchEvent(Object.assign(new MouseEvent(type, { bubbles: true, clientX: x }), { pointerId: 1 }));
  }
  expect(widths(element)[0]).toBe(old - 30);
  expect(element.style.width).toBe('1200px');
  viewport = 320;
  layoutTable(element);
  expect(widths(element)).toEqual([old - 30, 80, 220, 78]);
  expect(parseInt(element.style.width, 10)).toBeGreaterThan(viewport);
});

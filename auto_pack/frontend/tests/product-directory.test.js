import fs from 'fs';
import path from 'path';
import { createProductDirectory } from '../product-directory.js';

if (!Element.prototype.replaceChildren) Element.prototype.replaceChildren = function (...children) {
  this.textContent = '';
  this.append(...children);
};

const byId = id => document.getElementById(id);
const input = label => byId('system-product-editor').querySelector(`[aria-label="${label}"]`);

function enter(label, text) {
  const field = input(label);
  field.value = text;
  field.dispatchEvent(new Event('input', { bubbles: true }));
}

beforeEach(() => {
  document.body.innerHTML = fs.readFileSync(path.resolve(__dirname, '../index.html'), 'utf8');
});

test('cancelling from T-BPS discards the entire new product without submitting the settings form', () => {
  const directory = createProductDirectory();
  directory.set([]);
  const cancel = byId('system-product-cancel');
  const onSubmit = jest.fn(event => event.preventDefault());
  byId('system-form').addEventListener('submit', onSubmit);

  byId('system-product-add').click();
  expect(cancel.hidden).toBe(false);
  enter('产品编码', 'NEW');
  enter('产品名称', '未完成的产品');
  const addModule = [...byId('system-product-editor').querySelectorAll('button')].find(button => button.textContent === '新增模块');
  addModule.click();
  enter('模块 1 版本标识', '01');
  cancel.click();

  expect(onSubmit).not.toHaveBeenCalled();
  expect(directory.get()).toEqual([]);
  expect(byId('system-product-select').selectedOptions[0].textContent).toBe('T-BPS');
  expect(byId('system-native-settings').hidden).toBe(false);
  expect(cancel.hidden).toBe(true);
});

test('cancelling from another product restores that product and preserves its unsubmitted edits', () => {
  const directory = createProductDirectory();
  directory.set([{ code: 'A', name: '旧名称', modules: [], directories: {} }]);
  const selector = byId('system-product-select');
  selector.value = '0';
  selector.dispatchEvent(new Event('change'));
  enter('产品名称', '修改中的名称');
  enter('SQL 包目录', 'custom/sql');

  byId('system-product-add').click();
  byId('system-product-cancel').click();

  expect(input('产品编码').value).toBe('A');
  expect(input('产品名称').value).toBe('修改中的名称');
  expect(input('SQL 包目录').value).toBe('custom/sql');
  expect(directory.get()).toEqual([{ code: 'A', name: '修改中的名称', modules: [], directories: { sql: 'custom/sql' } }]);
});

function press(label, parent = byId('system-product-editor')) {
  const button = [...parent.querySelectorAll('button')].find(item => item.textContent === label);
  button.click();
}

test('module and upload filename edits can be applied or cancelled, and belong to the selected module', () => {
  const directory = createProductDirectory();
  const first = { code: '01', englishName: 'WEB', name: '网页', fileRules: [], artifacts: [] };
  directory.set([{ code: 'A', name: '产品', modules: [first], directories: {} }]);
  const selector = byId('system-product-select');
  selector.value = '0';selector.dispatchEvent(new Event('change'));

  press('新增模块');
  enter('模块 2 版本标识', '02');enter('模块 2 英文名', 'FILE');enter('模块 2 中文名', '文件');
  expect(() => directory.get()).toThrow('请先应用或取消');
  press('应用');
  const second = directory.get()[0].modules[1];
  expect(second.englishName).toBe('FILE');
  press('新增文件名规则');
  enter('第 1 条组件', 'web');enter('第 1 条节点', 'FJ');enter('第 1 条上传文件名', 'app.xml\nother.xml');
  press('应用');
  expect(first.fileRules).toHaveLength(0);
  expect(second.fileRules[0].names).toEqual(['app.xml', 'other.xml']);

  const table = () => byId('system-product-editor').querySelector('[aria-label="参数配置文件名 · FILE"]');
  press('编辑', table());
  enter('第 1 条上传文件名', 'new.xml');press('取消');
  expect(table().textContent).toContain('other.xml');
  expect(second.fileRules[0].names).toEqual(['app.xml', 'other.xml']);
  table().querySelector('[aria-label="选择文件名规则 1"]').click();
  press('删除所选', table().closest('section'));
  expect(second.fileRules).toHaveLength(0);

  const modules = byId('system-product-editor').querySelector('[aria-label="模块"]');
  press('配置', modules.tBodies[0].rows[0]);
  expect(byId('system-product-editor').querySelector('[aria-label="参数配置文件名 · WEB"]')).not.toBeNull();
});

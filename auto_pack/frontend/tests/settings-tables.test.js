import fs from 'fs';
import path from 'path';
import { createSettingsTables } from '../settings-tables.js';

if (!Element.prototype.replaceChildren) Element.prototype.replaceChildren = function (...children) {
  this.textContent = '';
  this.append(...children);
};

const byId = id => document.getElementById(id);
const click = name => document.querySelector('button[aria-label="' + name + '"]').click();
const action = (editor, label) => [...byId(editor).querySelectorAll('button')].find(button => button.textContent === label).click();
const settings = () => ({
  modules: [
    { code: '02.0D', module: 'DFILE', name: '国内文本', configuration: { fileFiles: [
      { configName: 'online_fj', publicationConfigName: 'one', componentCode: 'ol', node: 'fj', uploadName: 'one+log4j2.xml', uploadAliases: ['legacy.xml'] },
      { configName: 'online_fk', componentCode: 'ol', node: 'fk', uploadName: 'two+log4j2.xml' },
    ], applicationFiles: [] } },
    { code: '02.1H', module: 'FILEGO', name: '海外网关', configuration: { fileFiles: [], applicationFiles: [] } },
  ],
  versionTypes: { B: '功能测试版本', SP: '正式版本' }, customizationName: null,
});
let tables;
beforeEach(() => {
  document.body.innerHTML = fs.readFileSync(path.resolve(__dirname, '../index.html'), 'utf8');
  tables = createSettingsTables(jest.fn(), jest.fn());
  tables.set(settings());
});

test('module and version lists stage changes only when applied and block a global save during editing', () => {
  expect(byId('system-modules').querySelector('input')).toBeNull();
  click('编辑 DFILE 模块');
  byId('system-module-editor').querySelector('input').value = '国内文本上下传';
  expect(() => tables.values()).toThrow('应用或取消');
  action('system-module-editor', '应用到草稿');
  expect(tables.values().moduleNames['02.0D']).toBe('国内文本上下传');
  expect(byId('system-config-module').selectedOptions[0].textContent).toContain('国内文本上下传');
  click('编辑 B 版本类型');
  byId('system-type-editor').querySelector('input').value = '临时';
  action('system-type-editor', '取消');
  expect(tables.values().versionTypeNames.B).toBe('功能测试版本');
});

test('only a configured long XML name is accepted, and the separate publication name can be edited and filtered', () => {
  click('编辑 DFILE 文件级 ol FJ');
  const editor = byId('system-filename-editor');
  const [upload, publication] = editor.querySelectorAll('input');
  expect(editor.querySelector('textarea')).toBeNull();
  expect(document.querySelector('[aria-labelledby="system-filenames-title"]').textContent).not.toContain('兼容文件名');
  expect(publication.value).toBe('one');
  upload.value = 'renamed.xml';
  action(editor.id, '应用到草稿');
  expect(editor.querySelector('[role="alert"]').textContent).toContain('+log4j2.xml');
  upload.value = 'TWO+LOG4J2.XML';
  action(editor.id, '应用到草稿');
  expect(editor.querySelector('[role="alert"]').textContent).toContain('重复');
  upload.value = 'renamed+log4j2.xml';publication.value = 'archive.xml';
  action(editor.id, '应用到草稿');
  expect(editor.querySelector('[role="alert"]').textContent).toContain('不含 .xml');
  publication.value = 'archive';
  action(editor.id, '应用到草稿');
  const search = byId('system-config-search');
  search.value = 'ARCHIVE';search.dispatchEvent(new Event('input'));
  expect(byId('system-config-tables').rows).toHaveLength(1);
  search.value = 'LEGACY.XML';search.dispatchEvent(new Event('input'));
  expect(byId('system-config-tables').rows).toHaveLength(0);
  expect(tables.values().uploadNames['DFILE|fileConfig_ol_fj']).toEqual(['renamed+log4j2.xml']);
  expect(tables.values().publicationConfigNames['DFILE|fileConfig_ol_fj']).toBe('archive');
  expect(tables.values().publicationConfigNames['DFILE|fileConfig_ol_fk']).toBe('online_fk');
  byId('system-config-reset').click();
  byId('system-config-module').value = 'FILEGO';
  byId('system-config-module').dispatchEvent(new Event('change'));
  byId('system-config-level').value = 'file';
  byId('system-config-level').dispatchEvent(new Event('change'));
  expect(byId('system-config-tables').rows).toHaveLength(0);
  expect(byId('system-filename-count').textContent).toContain('没有符合');
});

test('scoped imports merge only keyed records with applied drafts', () => {
  click('编辑 参数客户化表文件名');
  byId('system-filename-editor').querySelector('input').value = 'customer.xlsx';
  action('system-filename-editor', '应用到草稿');
  const imported = settings();
  imported.versionTypes.B = '导入说明';
  imported.modules[0].configuration.fileFiles[0].uploadName = 'incoming+log4j2.xml';
  imported.modules[0].configuration.fileFiles[0].publicationConfigName = 'book';
  imported.modules[0].configuration.fileFiles[1].uploadName = 'other+log4j2.xml';
  tables.applyImport('versionTypes', imported, ['B']);
  tables.applyImport('filenames', imported, ['DFILE|fileConfig_ol_fj']);
  const values = tables.values();
  expect(values.versionTypeNames.B).toBe('导入说明');
  expect(values.customizationName).toBe('customer.xlsx');
  expect(values.uploadNames['DFILE|fileConfig_ol_fj']).toEqual(['incoming+log4j2.xml']);
  expect(values.uploadNames['DFILE|fileConfig_ol_fk']).toEqual(['two+log4j2.xml']);
  expect(values.publicationConfigNames['DFILE|fileConfig_ol_fj']).toBe('book');
});

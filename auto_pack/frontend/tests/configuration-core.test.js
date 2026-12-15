
import { strict as assert } from 'assert';
import { configurationSlot, configurationError, resolveConfigurationFiles, CONFIGURATION_FILE_LIMIT, CONFIGURATION_TOTAL_LIMIT } from '../configuration-core.js';

test('a saved primary name and aliases replace the old upload rules', () => {
  const definition = { fileFiles: [], customizationName: '客户化.xlsx', applicationFiles: [{
    uploadName: 'new-fj.yml', uploadAliases: ['legacy-fj.yml'], componentCode: 'batch', node: 'fj'
  }] };
  for (const name of ['NEW-FJ.yaml', 'legacy-fj.yml']) {
    const input = { name };
    const result = resolveConfigurationFiles(definition, { file: [], application: [input, { name: '客户化.xlsx' }] });
    assert.equal(result.files.applicationConfig_batch_fj, input);
    assert.equal(result.mappingError, '');
  }
  assert.match(resolveConfigurationFiles(definition, { file: [], application: [{ name: 'old.yml' }] }).mappingError, /无法识别/);
  assert.match(resolveConfigurationFiles(definition, { file: [], application: [{ name: '参数客户化信息.xlsx' }] }).mappingError, /须为 客户化\.xlsx/);
});

const file = (name, size = 100) => ({ name, size });
function model() {
  return { catalog: catalog(), fileEnabled: true, applicationEnabled: false, version: 'v2612.1.0',
    selected: { file: ['tbpsd_ol'], application: [] }, files: { fileConfig_tbpsd_ol_fj: file('tbpsd_log4j2_ol_fj+log4j2.xml'), fileConfig_tbpsd_ol_fk: file('tbpsd_log4j2_ol_fk+log4j2.xml') }, customization: null };
}
test('configuration is optional, uses explicit component/node slots, and requires complete pairs', () => {
  assert.equal(configurationSlot('application', 'filegw_d', 'fk'), 'applicationConfig_filegw_d_fk');
  assert.equal(configurationError({ fileEnabled: false, applicationEnabled: false }), '');
  const data = model(); assert.equal(configurationError(data), '');
  data.files.fileConfig_tbpsd_ol_fk = file('tbpsd_log4j2_ol_fk.xml');assert.match(configurationError(data), /上传文件名/);
  delete data.files.fileConfig_tbpsd_ol_fk; assert.match(configurationError(data), /FK/);
  data.selected.file = []; assert.match(configurationError(data), /识别/);
});

function catalog() {
  return { fileLevelEnabled: true,
    fileFiles: ['fj', 'fk'].map(node => ({ componentCode: 'tbpsd_ol', node, configName: `tbpsd_log4j2_ol_${node}`, uploadName: `tbpsd_log4j2_ol_${node}+log4j2.xml` })),
    applicationFiles: ['fj', 'fk'].map(node => ({ componentCode: 'tbpsd_ol', node, configName: `tbpsd_application_ol_${node}`, uploadName: `tbpsd_application_ol_${node}.yml` })) };
}
test('bulk XML selection identifies both nodes without component selections', () => {
  const result = resolveConfigurationFiles(catalog(), { file: [file('TBPSD_LOG4J2_OL_FJ+LOG4J2.XML'), file('tbpsd_log4j2_ol_fk+log4j2.xml')], application: [] });
  assert.equal(result.mappingError, ''); assert.deepEqual(result.selected.file, ['tbpsd_ol']);
  assert.ok(result.files.fileConfig_tbpsd_ol_fj); assert.ok(result.files.fileConfig_tbpsd_ol_fk);
  assert.equal(configurationError({ ...result, catalog: catalog(), version: 'v2612.1.0' }), '');
});
test('only the configured long XML name identifies a file slot, even with an older catalog', () => {
  const data = catalog(), spec = data.fileFiles[0];
  spec.uploadName = 'custom+log4j2.xml';spec.publicationConfigName = 'manifest-only';spec.uploadAliases = ['legacy.xml', 'legacy+log4j2.xml'];
  for (const name of ['manifest-only','manifest-only.xml','legacy.xml','legacy+log4j2.xml','tbpsd_log4j2_ol_fj.xml','tbpsd_log4j2_ol_fj+log4j2.xml','log4j2.xml']) {
    const rejected = resolveConfigurationFiles(data, { file:[file(name)], application:[] });
    assert.match(rejected.mappingError,/无法识别/);assert.deepEqual(rejected.files,{});
  }
  assert.equal(resolveConfigurationFiles(data,{file:[file('CUSTOM+LOG4J2.XML')],application:[]}).mappingError,'');
  spec.uploadName = 'obsolete.xml';
  assert.match(resolveConfigurationFiles(data,{file:[file('obsolete.xml')],application:[]}).mappingError,/无法识别/);
});
test('one application batch contains all YML and the customization workbook', () => {
  const result = resolveConfigurationFiles(catalog(), { file: [], application: [file('tbpsd_application_ol_fj.yaml'), file('tbpsd_application_ol_fk.yml'), file('参数客户化信息.xlsx')] });
  assert.equal(result.mappingError, ''); assert.equal(result.matches.length, 3);
  assert.equal(configurationError({ ...result, catalog: catalog(), version: 'v2612.1.0' }), '');
});
test('bulk filename errors identify unknown components, duplicate nodes and multiple workbooks', () => {
  for (const batches of [
    { file: [file('unknown.xml')], application: [] },
    { file: [file('TBPSD_LOG4J2_OL_FJ+LOG4J2.XML'), file('tbpsd_log4j2_ol_fj+log4j2.xml')], application: [] },
    { file: [], application: [file('a.xlsx'), file('b.xlsx')] },
  ]) {
    const result = resolveConfigurationFiles(catalog(), batches);
    assert.notEqual(result.mappingError, '');
    assert.equal(configurationError({ ...result, catalog: catalog(), version: 'v2612.1.0' }), result.mappingError);
  }
});
test('gateways cannot enable file publishing and configuration version is independent', () => {
  const data = model(); data.catalog.fileLevelEnabled = false; assert.match(configurationError(data), /网关/);
  data.catalog.fileLevelEnabled = true; data.version = ''; assert.match(configurationError(data), /配置版本号/);
});
test('application configuration requires YML pair and customization workbook without inspecting values', () => {
  const data = model(); data.fileEnabled = false; data.applicationEnabled = true; data.selected.application = ['tbpsd_web'];
  data.files.applicationConfig_tbpsd_web_fj = file('a.yml'); data.files.applicationConfig_tbpsd_web_fk = file('b.yaml');
  assert.match(configurationError(data), /客户化信息/);
  data.customization = file('参数客户化信息.xlsx'); assert.equal(configurationError(data), '');
  data.files.applicationConfig_tbpsd_web_fk = file('b.txt'); assert.match(configurationError(data), /YML/);
});
test('configuration file size and aggregate limits are enforced at selection', () => {
  const data = model(); data.files.fileConfig_tbpsd_ol_fj.size = CONFIGURATION_FILE_LIMIT + 1; assert.match(configurationError(data), /10 MB/);
  data.selected.file = ['a', 'b', 'c']; data.files = {};
  for (const component of data.selected.file) for (const node of ['fj', 'fk']) {
    const name = component + '_' + node + '+log4j2.xml';
    data.catalog.fileFiles.push({componentCode: component, node, uploadName: name});
    data.files[configurationSlot('file', component, node)] = file(name, CONFIGURATION_TOTAL_LIMIT / 5);
  }
  assert.match(configurationError(data), /50 MB/);
});

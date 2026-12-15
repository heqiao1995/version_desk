
import { strict as assert } from 'assert';
import { formatBytes, validateBatch, validateUpload, validateFlowUpload, flowIssueText, safeBatchFileName, sqlBatchFileName, buildPackagePreview, validateSupplements, validateRequestUploads, packBlockers,
  element, errorText, readErrorMessage, requestJson, safeApiUrl, createRevisionGate, shouldReparseOnBlur, createProgressThrottle, resetPrepared, versionErrorMessage } from '../app-core.js';

test('lists every missing required field and optional uploads do not create requirements', () => {
  assert.deepEqual(packBlockers(), [
    '版本号：请填写完整版本号，例如 T-BPS_V02.0D_B30.1', '投产批次：请填写投产批次',
    '交付内容：请上传执行码或参数配置',
  ]);
  assert.deepEqual(packBlockers({ version:'T-BPS_V02.0D_B30.1', versionReady:true, batch:'27年1月独立批次', file:{name:'code.zip',size:500*1024*1024} }),[]);
  const configurationOnly={ version:'T-BPS_V02.0D_B30.1', versionReady:true, batch:'2611', hasConfiguration:true };
  assert.deepEqual(packBlockers(configurationOnly),[]);
  assert.deepEqual(packBlockers({...configurationOnly,configurationError:'请填写配置版本号'}),['参数配置：请填写配置版本号']);
});

test('distinguishes version recognition in progress, failure and configuration catalog failure', () => {
  const valid={ version:'T-BPS_V02.0D_B30.1', versionReady:true, batch:'2612', file:{name:'code.zip',size:1} };
  assert.deepEqual(packBlockers({...valid,versionLoading:true}),['版本号：正在识别版本及加载组件，请稍候']);
  assert.deepEqual(packBlockers({...valid,versionReady:false,versionError:'版本号格式不正确'}),['版本号：版本号格式不正确']);
  assert.deepEqual(packBlockers({...valid,versionError:'参数配置组件加载失败，请刷新页面重试'}),['版本号：参数配置组件加载失败，请刷新页面重试']);
});

test('preserves concrete upload and optional configuration errors beside the pack button', () => {
  const reasons=packBlockers({version:'T-BPS_V02.0D_B30',versionReady:true,batch:'2612',
    uploadError:'执行码 ZIP 不能超过 500 MB',supplementError:'不支持 notes.txt',flowError:'请选择 XLSX 格式的流程编排',configurationError:'请上传 tbpsd_ol 的 FK 节点文件'});
  assert.deepEqual(reasons,['执行码：执行码 ZIP 不能超过 500 MB','执行码：不支持 notes.txt','流程编排：请选择 XLSX 格式的流程编排','参数配置：请上传 tbpsd_ol 的 FK 节点文件']);
});

test('accepts production batches as text and rejects missing or control characters', () => {
  assert.equal(validateBatch('2611'), '');
  assert.equal(validateBatch('26年12月独立'), '');
  assert.notEqual(validateBatch('  '), '');
  assert.notEqual(validateBatch('26\n12'), '');
  assert.notEqual(validateBatch('x'.repeat(101)), '');
});

test('independent SQL ZIP names use year_month and other batch formats stay unchanged', () => {
  assert.equal(sqlBatchFileName('26年12月独立批次'), '26_12');
  assert.equal(sqlBatchFileName('26年12月独立'), '26_12');
  assert.equal(sqlBatchFileName('27年1月独立批次'), '27_1');
  assert.equal(sqlBatchFileName(' 27年01月独立 '), '27_1');
  for (const batch of ['2611', '2612全量', '26年12月全量', '26年13月独立', '26年0月独立', '2026年12月独立']) assert.equal(sqlBatchFileName(batch), batch);
  assert.equal(sqlBatchFileName('26/12:独立'), '26_12_独立');
});

test('validates ZIP selection, empty files and the upload boundary', () => {
  assert.equal(validateUpload({ name: '执行码.ZIP', size: 500 * 1024 * 1024 }), '');
  for (const file of [null, { name: 'app.jar', size: 100 }, { name: 'app.zip', size: 0 },
    { name: 'app.zip', size: 500 * 1024 * 1024 + 1 }]) assert.notEqual(validateUpload(file), '');
});

test('supplements accept ZIP and loose execution files and bound each request without loading contents', () => {
  assert.equal(validateSupplements([{name:'patch.ZIP',size:500*1024*1024},{name:'a.SQL',size:0},{name:'pre_install.sh',size:2},{name:'app.JAR',size:3}]),'');
  for(const file of [{name:'notes.txt',size:1},{name:'app.jar',size:0},{name:'patch.zip',size:0},{name:'app.jar',size:500*1024*1024+1}]) assert.notEqual(validateSupplements([file]),'');
  assert.notEqual(validateSupplements(Array(2001).fill({name:'a.sql',size:1})), '');
  assert.equal(validateRequestUploads([{size:500*1024*1024},{size:60*1024*1024}]),'');
  assert.notEqual(validateRequestUploads([{size:500*1024*1024},{size:100*1024*1024}]),'');
});

test('package preview preserves full version and Chinese batch without adding directories', () => {
  const preview = buildPackagePreview('T-BPS_V02.1H_PTF30.1', '26年12月独立', true, 'FILEGO', 'T3');
  assert.equal(preview.archive, 'T-BPS_V02.1H_PTF30.1.zip');
  assert.equal(preview.script, 'version_sql_26_12.zip');
  assert.equal(preview.tsf, '生成时间_T-BPS_FILEGO_tsf.zip');
  assert.equal(preview.workbook, '环境参数_T-BPS_FILEGO_T3_红字客户化.xlsx');
  assert.equal(preview.flow, 'T-BPS_FILEGO_26年12月独立_流程编排.xlsx');
  assert.equal(safeBatchFileName('26/12:独立'), '26_12_独立');
  assert.equal(safeBatchFileName('2611.'), '2611_');
});

test('flow upload is optional, bounded and names use the four flow attachment labels', () => {
  assert.equal(validateFlowUpload(null), '');
  assert.equal(validateFlowUpload({ name: '流程.XLSX', size: 10 * 1024 * 1024 }), '');
  for (const file of [{ name: 'x.xls', size: 10 }, { name: 'x.xlsx', size: 0 }, { name: 'x.xlsx', size: 10 * 1024 * 1024 + 1 }]) assert.notEqual(validateFlowUpload(file), '');
  for (const [module, name] of [['DFILE', 'D-FILE'], ['OFILE', 'O-FILE'], ['FILEGD', 'FILEGD'], ['FILEGO', 'FILEGO']]) assert.equal(buildPackagePreview('v','26/12',true,module).flow, `T-BPS_${name}_26_12_流程编排.xlsx`);
  assert.equal(flowIssueText({ sheet: '作业列表', row: 4, message: '作业名称重复' }), '作业列表 · 第 4 行：作业名称重复');
});

test('formats file size without rounding small files to zero', () => {
  assert.equal(formatBytes(0), '0 B');
  assert.equal(formatBytes(100), '100 B');
  assert.equal(formatBytes(1024), '1.0 KB');
  assert.equal(formatBytes(1048576), '1.0 MB');
});

test('only the latest version request may apply its response', () => {
  const gate = createRevisionGate(), first = gate.begin(), second = gate.begin();
  assert.equal(gate.isCurrent(first), false);assert.equal(gate.isCurrent(second), true);
  gate.invalidate();assert.equal(gate.isCurrent(second), false);
});

test('blur re-requests a version unless the same value is loading or was rejected', () => {
  assert.equal(shouldReparseOnBlur('  ', false, {}), false);
  assert.equal(shouldReparseOnBlur('T-BPS_V02.0D_B30.1', true, {}), false);
  assert.equal(shouldReparseOnBlur('T-BPS_V02.0D_B30.1', false, {}), true);
  assert.equal(shouldReparseOnBlur(' T-BPS_V02.0D_B30.1 ', false, { value: 'T-BPS_V02.0D_B30.1', outcome: 'loading' }), false);
  assert.equal(shouldReparseOnBlur('bad', false, { value: 'bad', outcome: 'invalid' }), false);
  assert.equal(shouldReparseOnBlur('T-BPS_V02.0D_B30.1', false, { value: 'T-BPS_V02.0D_B30.1', outcome: 'error' }), true);
  assert.equal(shouldReparseOnBlur('bad2', false, { value: 'bad', outcome: 'invalid' }), true);
});

test('upload progress reports each whole percentage once and unknown sizes as null', () => {
  const seen = [], onProgress = createProgressThrottle(percent => seen.push(percent));
  for (const loaded of [0, 1, 5, 10, 999, 1000]) onProgress({ lengthComputable: true, loaded, total: 1000 });
  onProgress({ lengthComputable: false, loaded: 5, total: 0 });onProgress({ lengthComputable: false, loaded: 9, total: 0 });
  assert.deepEqual(seen, [0, 1, 99, 100, null]);
});

test('server download links must stay under /api/', () => {
  assert.equal(safeApiUrl('/api/release/prepared/a/download'), '/api/release/prepared/a/download');
  for (const url of ['https://evil.example/api/x', '//evil.example/api/x', 'javascript:alert(1)', '/apix', '/source.xlsx', null, undefined, 3]) assert.equal(safeApiUrl(url), '');
});

test('a 410 reset forgets the prepared token, merged count and selections only', () => {
  const state = { prepared: { token: 't' }, appliedCount: 2, selectedSources: new Set(['a.sql']), supplements: [1, 2], sourceRemovals: [{ afterSupplement: 2, names: ['b.sql'] }] };
  resetPrepared(state);
  assert.equal(state.prepared, null);assert.equal(state.appliedCount, 0);assert.equal(state.selectedSources.size, 0);
  assert.equal(state.supplements.length, 2);assert.equal(state.sourceRemovals.length, 1);
});

test('timeouts name the stage that was running', () => {
  const abort = Object.assign(new Error('aborted'), { name: 'AbortError' });
  assert.equal(versionErrorMessage(abort, false), '版本识别超时，请重新填写或稍后重试');
  assert.match(versionErrorMessage(abort, true), /^参数配置目录加载超时/);
  assert.equal(versionErrorMessage(new Error('参数配置组件加载失败，请刷新页面重试'), true), '参数配置组件加载失败，请刷新页面重试');
});

test('shared element and JSON request helpers keep text literal and parse server errors', async () => {
  const item = element('li', 'flow-rule', '<b>x</b>');assert.equal(item.className, 'flow-rule');assert.equal(item.textContent, '<b>x</b>');assert.equal(item.children.length, 0);
  assert.equal(element('div').className, '');
  assert.equal(errorText({ error: '已过期' }, 'x'), '已过期');assert.equal(errorText({ a: '缺少版本', b: '缺少批次' }, 'x'), '缺少版本；缺少批次');assert.equal(errorText(null, '默认'), '默认');
  assert.equal(await readErrorMessage({ json: async () => ({ error: '冲突' }) }, 'x'), '冲突');
  assert.equal(await readErrorMessage({ json: async () => { throw new SyntaxError('html'); } }, 'x', '无效'), '无效');
  global.AbortSignal.timeout ||= () => undefined;
  global.fetch = jest.fn(async () => ({ ok: true, status: 200, json: async () => ({ id: 1 }) }));
  assert.deepEqual(await requestJson('/api/a', { method: 'POST', body: '{}' }), { id: 1 });
  assert.equal(fetch.mock.calls[0][1].headers['Content-Type'], 'application/json');
  fetch.mockImplementation(async () => ({ ok: false, status: 409, json: async () => ({ error: '台账已更新' }) }));
  await expect(requestJson('/api/a')).rejects.toThrow('台账已更新');
  fetch.mockImplementation(async () => ({ ok: true, status: 204 }));assert.equal(await requestJson('/api/a'), null);
});

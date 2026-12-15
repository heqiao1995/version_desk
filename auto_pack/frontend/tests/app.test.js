import fs from 'fs';
import path from 'path';
import Vue from '../vendor/vue-2.6.14.esm.js';

if (!Element.prototype.replaceChildren) Element.prototype.replaceChildren = function (...children) { this.textContent = '';this.append(...children); };
AbortSignal.timeout ||= () => undefined;
const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
const $ = id => document.getElementById(id);
const VERSION = 'T-BPS_V02.0D_B30.1';
const info = version => ({ version, moduleName: '国内文本上下传', moduleCode: '02.0D', moduleEnglishName: 'DFILE', versionTypeName: '功能测试版本', versionType: 'B', versionNumber: '30.1', supplementNumber: null });
const catalog = { module: 'DFILE', fileLevelEnabled: true, fileFiles: [], applicationFiles: [] };
const json = (body, status = 200) => ({ ok: status >= 200 && status < 300, status, json: async () => body });
let requests;

class FakeXhr {
  constructor() { this.upload = {};this.headers = {};requests.push(this); }
  open(method, url) { this.method = method;this.url = url; }
  setRequestHeader(name, value) { this.headers[name] = value; }
  send(body) { this.body = body; }
  abort() { this.onabort?.(); }
}

// Loads the real app.js against index.html; each test gets fresh module state.
function startApp(fetchImpl) {
  location.hash = '#/pack';
  document.body.innerHTML = fs.readFileSync(path.resolve(__dirname, '../index.html'), 'utf8');
  requests = [];global.XMLHttpRequest = FakeXhr;
  global.fetch = jest.fn(fetchImpl);
  jest.isolateModules(() => { require('../app.js'); });
}
function type(value) { $('version').value = value;$('version').dispatchEvent(new Event('input')); }

test('consecutive version input applies only the last response and blur does not repeat a pending or rejected request', async () => {
  const pending = {};
  startApp(url => {
    if (url.startsWith('/api/version/parse')) {
      const version = decodeURIComponent(url.split('version=')[1]);
      return new Promise(resolve => { pending[version] = resolve; });
    }
    if (url.startsWith('/api/configuration/catalog')) return Promise.resolve(json(catalog));
    return Promise.resolve(json({}));
  });
  const parseCalls = () => fetch.mock.calls.filter(([url]) => url.startsWith('/api/version/parse')).length;
  type('T-BPS_V02.0D_B30.0');await wait(450);
  expect(parseCalls()).toBe(1);
  $('version').dispatchEvent(new Event('blur'));expect(parseCalls()).toBe(1);
  type(VERSION);await wait(450);expect(parseCalls()).toBe(2);
  pending[VERSION](json(info(VERSION)));await wait(10);
  pending['T-BPS_V02.0D_B30.0'](json(info('T-BPS_V02.0D_B30.0')));await wait(10);
  await Vue.nextTick();
  expect($('version-details')).toBeNull();expect($('version-error').textContent).toBe('');
  expect($('application-config-upload').disabled).toBe(false);
  expect($('pack-environment').value).toBe('');expect($('summary-environment').textContent).toBe('未指定');
  expect($('package-tree').textContent).toContain('环境参数_T-BPS_DFILE_红字客户化.xlsx');
  expect($('archive-name').textContent).toBe(`${VERSION}.zip`);

  type('BAD');await wait(450);pending.BAD(json({ error: 'bad' }, 400));await wait(10);
  expect($('version-error').textContent).toContain('版本号格式不正确');
  const calls = parseCalls();$('version').dispatchEvent(new Event('blur'));expect(parseCalls()).toBe(calls);
});

test('a catalog timeout is reported as a configuration catalog timeout', async () => {
  startApp(url => {
    if (url.startsWith('/api/version/parse')) return Promise.resolve(json(info(VERSION)));
    if (url.startsWith('/api/configuration/catalog')) return Promise.reject(Object.assign(new Error('aborted'), { name: 'AbortError' }));
    return Promise.resolve(json({}));
  });
  type(VERSION);await wait(450);await wait(10);
  expect($('version-error').textContent).toMatch(/^参数配置目录加载超时/);
});

async function prepareUpload(fetchImpl) {
  startApp(url => {
    if (url.startsWith('/api/version/parse')) return Promise.resolve(json(info(VERSION)));
    if (url.startsWith('/api/configuration/catalog')) return Promise.resolve(json(catalog));
    return fetchImpl ? fetchImpl(url) : Promise.resolve(json({}));
  });
  type(VERSION);await wait(450);await wait(10);
  $('batchNo').value = '2612';$('batchNo').dispatchEvent(new Event('input'));
  const environment = $('pack-environment');environment.value = 'T3';environment.dispatchEvent(new Event('change'));
  Object.defineProperty($('code-file'), 'files', { configurable: true, value: [new File(['zip'], 'code.zip')] });
  $('code-file').dispatchEvent(new Event('change'));
  await wait(450);
  return requests[0];
}

test('a selected dist.zip is sent as a loose file, not as the main execution archive', async () => {
  startApp(url => {
    if (url.startsWith('/api/version/parse')) return Promise.resolve(json(info(VERSION)));
    if (url.startsWith('/api/configuration/catalog')) return Promise.resolve(json(catalog));
    return Promise.resolve(json({}));
  });
  type(VERSION);await wait(450);await wait(10);
  $('batchNo').value = '2612';$('batchNo').dispatchEvent(new Event('input'));
  Object.defineProperty($('code-file'), 'files', { configurable: true, value: [new File(['zip'], 'dist.zip')] });
  $('code-file').dispatchEvent(new Event('change'));
  await wait(450);
  const body = requests[0].body;
  expect(body.has('executionArchive')).toBe(false);
  expect(body.getAll('supplements').map(file => file.name)).toEqual(['dist.zip']);
});

test('upload progress updates a silent percentage once per whole percent and keeps the announced stage', async () => {
  const request = await prepareUpload();
  expect(request.url).toBe('/api/release/prepare');
  expect($('summary-environment').textContent).toBe('T3');
  expect(request.body.get('environment')).toBe('T3');
  const status = $('pack-status'), stage = status.firstChild, progress = status.querySelector('.upload-progress');
  expect(stage.nodeValue).toBe('正在上传执行码');expect(progress.getAttribute('aria-live')).toBe('off');
  const setText = jest.spyOn(progress, 'textContent', 'set');
  for (const loaded of [10, 11, 12, 15, 500]) request.upload.onprogress({ lengthComputable: true, loaded, total: 1000 });
  expect(status.textContent).toBe('正在上传执行码 50%');expect(setText).toHaveBeenCalledTimes(2);
  expect(status.firstChild).toBe(stage);
  request.upload.onload();expect(status.textContent).toBe('正在识别文件并生成交付包，请稍候…');
});

test('a 410 on download again drops the prepared result and returns to the preview state', async () => {
  let expired = false;
  const request = await prepareUpload(url => Promise.resolve(expired && url.startsWith('/api/release/prepared/') ? json({ error: 'gone' }, 410) : json({})));
  request.status = 200;
  request.response = { token: 'tok/1', downloadUrl: '/api/release/prepared/tok%2F1/download', fileName: `${VERSION}.zip`, size: 3, inputs: [{ name: 'a.sql', size: 1 }], deliveryTree: [], validation: { errors: [], suggestions: [] } };
  request.upload.onload();request.onload();await wait(10);
  expect($('preview-package').textContent).toBe('更新真实预览');
  expired = true;$('download-again').click();await wait(10);
  expect(fetch.mock.calls.some(([url]) => url === '/api/release/prepared/tok%2F1')).toBe(true);
  expect($('preview-package').textContent).toBe('生成真实预览');expect($('pack-status').textContent).toContain('临时准备结果已过期');
  expect($('execution-inventory').hidden).toBe(true);
});

test('clearing a selected test environment discards the old preview and allows a new preview with no environment', async () => {
  const request = await prepareUpload();
  request.status = 200;
  request.response = { token: 'with-env', downloadUrl: '/api/release/prepared/with-env/download', fileName: `${VERSION}.zip`, size: 3,
    inputs: [{ name: 'a.sql', size: 1 }], deliveryTree: [], validation: { errors: [], suggestions: [] } };
  request.onload();await wait(10);
  const environment = $('pack-environment');environment.value = '';environment.dispatchEvent(new Event('change'));
  expect(environment.options[0].disabled).toBe(false);
  expect($('summary-environment').textContent).toBe('未指定');
  expect($('pack-button').disabled).toBe(false);
  expect(fetch.mock.calls.some(([url, options]) => url === '/api/release/prepared/with-env' && options.method === 'DELETE')).toBe(true);
  $('preview-package').click();await wait(10);
  expect(requests[1].body.has('environment')).toBe(false);
});

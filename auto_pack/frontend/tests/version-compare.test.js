import fs from 'fs';
import path from 'path';
import { createWorkstationUi } from '../workstation-ui.js';

const api = '/api/workstation/comparisons', tick = () => new Promise(resolve => setTimeout(resolve, 10));
const $ = id => document.getElementById(id);
const merged = { id: 'sp', version: 'T-BPS_V02.0D_SP15', module: 'DFILE', batchNo: '2612' };
const options = {
  merged: [merged],
  baselines: [
    { id: 'b0', version: 'T-BPS_V02.0D_B15', module: 'DFILE', batchNo: '2612' },
    { id: 'b2', version: 'T-BPS_V02.0D_B15.2', module: 'DFILE', batchNo: '2612' },
    merged,
  ],
  supplements: [{ id: 'b2', version: 'T-BPS_V02.0D_B15.2', predecessorId: 'b1', candidateIds: ['b0','b1'] }],
  candidates: [{ id: 'b0', version: 'B15' }, { id: 'b1', version: 'B15.1' }, { id: 'other', version: 'B16' }],
};
const result = {
  leftLabel:'T-BPS_V02.0D_SP15', rightLabel:'手工.zip', added:1, removed:1, changed:1, unchanged:4,
  rows:[
    { status:'added', path:'exe/新增.sh' }, { status:'removed', path:'reldoc/旧.xml' },
    { status:'changed', path:'exe/script/sql!/a.sql', summary:'SQL 语句有变化', removedLines:["SELECT '<img>'"], addedLines:['SELECT 2'] },
  ],
};
let ui;
function reply(body) { return { ok: true, json: async () => body }; }
function fail(error) { return { ok: false, json: async () => ({ error }) }; }
function change(id,value) { $(id).value = value;$(id).dispatchEvent(new Event('change')); }
function upload(name, contents) {
  const file = new File(contents, name);
  Object.defineProperty($('compare-file'), 'files', { configurable:true, value:[file] });
  $('compare-file').dispatchEvent(new Event('change'));
}
async function open(handler) {
  location.hash = '#/compare';
  global.fetch = jest.fn(async (url, config) => handler(url,config));
  ui = createWorkstationUi();await tick();
}
function fillManual(id = 'sp') { change('compare-baseline',id);upload('手工.zip',['sample']); }
beforeEach(() => {
  if (!Element.prototype.replaceChildren) Element.prototype.replaceChildren = function (...items) { this.textContent = '';this.append(...items); };
  AbortSignal.timeout ||= () => undefined;
  document.body.innerHTML = fs.readFileSync(path.resolve(__dirname, '../index.html'), 'utf8');
});
afterEach(() => { ui?.destroy();ui = null; });

test.each(['b0','b2','sp'])('以发布清单中的 %s 为基准比对上传包，按文件选择并下载', async baselineId => {
  const base = options.baselines.find(item => item.id === baselineId);
  let sentChoices;
  await open((url, config) => {
    if (url.endsWith('/options')) return reply(options);
    if (url.endsWith('/manual')) {
      expect(config.body.get('versionId')).toBe(baselineId);
      expect(config.body.get('file').name).toBe('手工.zip');
      expect(config.headers['Content-Type']).toBeUndefined();
      return reply({...result,leftLabel:base.version,token:'comparison-1'});
    }
    if (url.endsWith('/build')) { sentChoices = JSON.parse(config.body).choices;return reply({downloadUrl:'/api/example/download',fileName:'核对.zip'}); }
    if (config.method === 'DELETE') return {status:204};
    throw Error('unexpected ' + url);
  });
  expect($('compare-workspace').hidden).toBe(false);
  expect(document.querySelectorAll('a[href="#/compare"][aria-current="page"]')).toHaveLength(2);
  expect($('compare-run').disabled).toBe(true);
  expect(Array.from($('compare-baseline').options, option => option.value)).toEqual(['','b0','b2','sp']);
  expect($('compare-baseline').options[0].textContent).toBe('请选择基准版本');
  fillManual(baselineId);$('compare-run').click();await tick();
  expect($('compare-left-name').textContent).toBe('基准版本');
  expect($('compare-left-label').textContent).toBe(base.version);
  expect($('compare-right-name').textContent).toBe('上传版本包');
  expect($('compare-counts').textContent).toContain('已修改 1 项');
  expect($('compare-rows').textContent).toContain("SELECT '<img>'");
  expect($('compare-rows').querySelector('img')).toBeNull();
  const selects = $('compare-rows').querySelectorAll('select');
  expect(selects[0].options[1].textContent).toContain('舍弃');
  expect(selects[1].options[2].textContent).toContain('舍弃');
  expect($('compare-build').disabled).toBe(true);
  $('compare-use-left').click();
  const revised = $('compare-rows').querySelectorAll('select')[2];
  revised.value = 'right';revised.dispatchEvent(new Event('change'));
  $('compare-build').click();await tick();
  expect(sentChoices).toEqual({'exe/新增.sh':'left','reldoc/旧.xml':'left','exe/script/sql!/a.sql':'right'});
  expect($('compare-download').getAttribute('href')).toBe('/api/example/download');
  $('compare-use-right').click();expect($('compare-download').hidden).toBe(true);
  change('compare-baseline','');await tick();
  expect($('compare-result').hidden).toBe(true);
  expect(fetch.mock.calls.some(([url,config])=>url===api+'/comparison-1' && config.method==='DELETE')).toBe(true);
});

test('没有可用基准包时提示登记 B 或合并 SP', async () => {
  await open(() => reply({...options, baselines:[], merged:[]}));
  expect($('compare-baseline').options).toHaveLength(1);
  expect($('compare-hint').textContent).toContain('B 版');
  expect($('compare-hint').textContent).toContain('SP 版');
  upload('上传.zip',['sample']);
  expect($('compare-run').disabled).toBe(true);
});

test('补充版默认上一版，可改选同批次候选，结果只核对', async () => {
  await open((url,config) => {
    if (url.endsWith('/options')) return reply(options);
    expect(url).toBe(api+'/supplement');
    expect(JSON.parse(config.body)).toEqual({versionId:'b2',previousId:'b0'});
    return reply({...result,leftLabel:'B15',rightLabel:'B15.2'});
  });
  $('compare-manual-tab').dispatchEvent(new KeyboardEvent('keydown',{key:'ArrowRight'}));
  expect($('compare-supplement-tab').getAttribute('aria-selected')).toBe('true');
  change('compare-supplement','b2');
  expect($('compare-previous').value).toBe('b1');
  expect(Array.from($('compare-previous').options, item=>item.value)).toEqual(['','b0','b1']);
  change('compare-previous','b0');$('compare-run').click();await tick();
  expect($('compare-left-label').textContent).toBe('B15');
  expect($('compare-right-label').textContent).toBe('B15.2');
  expect($('compare-rows').querySelector('select')).toBeNull();
  expect($('compare-build-tools').hidden).toBe(true);
  expect(fetch.mock.calls.some(([,config])=>config.method==='PUT')).toBe(false);
});

test('换页签前发起的上传在完成时释放，不覆盖当前结果', async () => {
  let finish;
  await open((url,config) => {
    if (url.endsWith('/options')) return reply(options);
    if (config.method==='DELETE') return {status:204};
    return new Promise(resolve=>{finish=resolve;});
  });
  fillManual();$('compare-run').click();
  $('compare-supplement-tab').click();
  finish(reply({...result,token:'obsolete'}));await tick();
  expect($('compare-result').hidden).toBe(true);
  expect(fetch.mock.calls.some(([url,config])=>url===api+'/obsolete' && config.method==='DELETE')).toBe(true);
});

test('生成期间改变选用结果后，等上一次完成再生成，过时结果不会成为下载地址', async () => {
  let finishBuild;
  await open((url,config) => {
    if (url.endsWith('/options')) return reply(options);
    if (url.endsWith('/manual')) return reply({...result,token:'active'});
    if (config.method === 'DELETE') return {status:204};
    return new Promise(resolve=>{finishBuild=resolve;});
  });
  fillManual();$('compare-run').click();await tick();
  $('compare-use-left').click();$('compare-build').click();$('compare-use-right').click();
  expect($('compare-build').disabled).toBe(true);
  finishBuild(reply({downloadUrl:'/api/obsolete/download',fileName:'旧选择.zip'}));await tick();
  expect($('compare-build').disabled).toBe(false);expect($('compare-download').hidden).toBe(true);
  $('compare-build').click();finishBuild(reply({downloadUrl:'/api/reviewed/download',fileName:'新选择.zip'}));await tick();
  expect($('compare-download').getAttribute('href')).toBe('/api/reviewed/download');
});

test('文件输入校验，服务错误可重试，相同版本可以直接生成', async () => {
  let attempts = 0;
  await open((url,config) => {
    if (url.endsWith('/options')) return ++attempts === 1 ? fail('暂时无法读取版本') : reply(options);
    if (url.endsWith('/build')) { expect(JSON.parse(config.body).choices).toEqual({});return fail('比对已过期，请重新比对'); }
    if (url.endsWith('/manual')) return reply({ ...result,rows:[],changed:0,added:0,removed:0,token:'valid' });
    return {status:204};
  });
  expect($('compare-error').textContent).toContain('暂时无法读取版本');
  $('compare-retry').click();await tick();change('compare-baseline','sp');
  upload('invalid.txt',['example']);expect($('compare-run').disabled).toBe(true);expect($('compare-error').textContent).toContain('ZIP');
  upload('empty.zip',[]);expect($('compare-run').disabled).toBe(true);expect($('compare-error').textContent).toContain('为空');
  upload('ok.zip',['ok']);$('compare-run').click();await tick();
  expect($('compare-build').disabled).toBe(false);$('compare-build').click();await tick();
  expect($('compare-build-error').textContent).toContain('比对已过期');
  expect($('compare-download').hidden).toBe(true);
});

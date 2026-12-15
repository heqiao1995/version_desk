import { $, element, formatBytes, MAX_UPLOAD_BYTES, requestJson, safeApiUrl } from './app-core.js?v=@frontend.asset.version@';

const API = '/api/workstation/comparisons';
const PAGE_SIZE = 50;
const statusNames = { added: '新增', removed: '缺少', changed: '已修改', unchanged: '相同' };

function fillVersions(select, versions, placeholder) {
  const options = versions.map(item => new Option([item.version, item.module, item.batchNo, item.voided ? '已作废' : ''].filter(Boolean).join(' · '), item.id));
  select.replaceChildren(new Option(placeholder, ''), ...options);
}

function fileError(file) {
  if (!file) return '';
  if (!/\.zip$/i.test(file.name)) return '请选择 ZIP 格式的版本包。';
  if (!file.size) return '上传版本包为空，请重新选择。';
  return file.size > MAX_UPLOAD_BYTES ? '上传版本包不能超过 500 MB。' : '';
}

function differences(row, manual) {
  const removed = row.removedLines || row.removed || [], added = row.addedLines || row.added || [];
  const details = element('details', 'ws-compare-details');
  details.append(element('summary', '', row.summary || '查看差异'));
  if (row.leftPath && row.rightPath && row.leftPath !== row.rightPath) {
    details.append(element('p', 'field-hint', '基准文件路径　' + row.leftPath), element('p', 'field-hint', '待核对文件路径　' + row.rightPath));
  }
  const lines = [...removed.map(line => '− ' + line), ...added.map(line => '+ ' + line)];
  if (lines.length) details.append(element('pre', '', lines.join('\n')));
  if (row.truncated) details.append(element('p', 'field-hint', '仅显示部分差异。'));
  if (!lines.length) {
    for (const [side, label] of [['left', manual ? '基准包' : '上一版'], ['right', manual ? '上传包' : '补充版']]) {
      const digest = row[side + 'Sha256'];
      if (digest) details.append(element('p', 'field-hint', label + '　' + formatBytes(row[side + 'Size']) + '　SHA-256　' + digest));
    }
  }
  if (details.childElementCount > 1) return details;
  return element('span', 'field-hint', row.summary || '');
}

export function createVersionCompare() {
  const baseline = $('compare-baseline'), file = $('compare-file'), supplement = $('compare-supplement'), previous = $('compare-previous');
  const manualTab = $('compare-manual-tab'), supplementTab = $('compare-supplement-tab');
  let mode = 'manual', options = null, result = null, rows = [], choices = new Map(), shown = 0;
  let loading = false, building = false, generation = 0, optionsGeneration = 0;

  function clearDownload() {
    const link = $('compare-download');
    link.hidden = true;link.removeAttribute('href');link.removeAttribute('download');
    $('compare-build-error').hidden = true;
  }
  function release(token) {
    if (token) requestJson(API + '/' + encodeURIComponent(token), { method: 'DELETE', keepalive:true }).catch(() => {});
  }
  function clearResult() {
    ++generation;loading = false;building = false;
    release(result?.token);
    result = null;rows = [];choices.clear();shown = 0;
    $('compare-result').hidden = true;$('compare-rows').replaceChildren();clearDownload();
    $('compare-error').hidden = true;
  }
  function showError(id, message) {
    const node = $(id);node.textContent = message;node.hidden = !message;
  }
  function refreshForm() {
    const manual = mode === 'manual', currentFile = file.files[0];
    const error = manual ? fileError(currentFile) : '';
    const possible = options && (manual ? baseline.value && currentFile && !error : supplement.value && previous.value);
    $('compare-run').disabled = loading || !possible;
    $('compare-run').textContent = loading ? '正在比对…' : '开始比对';
    let hint = '';
    if (!options) hint = $('compare-retry').hidden ? '正在加载版本…' : '';
    else if (manual && !options.baselines.length) hint = '暂无可用的基准版本。请先在发布清单登记 B 版，或在「版本合并」中生成并登记 SP 版。';
    else if (!manual && !options.supplements.length) hint = '发布清单中暂无可比对的补充版本。';
    else if (!manual && supplement.value && previous.options.length === 1) hint = '该补充版本在同一模块和批次下没有更早的版本。';
    else if (!manual && supplement.value && !previous.value) hint = '请选择要核对的上一版。';
    $('compare-hint').textContent = hint;
    if (error) showError('compare-error', error);
  }

  function refreshPrevious() {
    const version = options?.supplements.find(item => item.id === supplement.value);
    const allowed = new Set(version?.candidateIds || []);
    fillVersions(previous, (options?.candidates || []).filter(item => allowed.has(item.id)), '请选择上一版');
    previous.value = version?.predecessorId || '';
    previous.disabled = !version || previous.options.length <= 1;
  }
  function switchMode(next) {
    if (next === mode) return;
    mode = next;clearResult();
    const manual = mode === 'manual';
    manualTab.setAttribute('aria-selected', String(manual));manualTab.tabIndex = manual ? 0 : -1;
    supplementTab.setAttribute('aria-selected', String(!manual));supplementTab.tabIndex = manual ? -1 : 0;
    $('compare-manual-panel').hidden = !manual;$('compare-supplement-panel').hidden = manual;
    refreshForm();
  }
  for (const [tab, type] of [[manualTab, 'manual'], [supplementTab, 'supplement']]) {
    tab.addEventListener('click', () => switchMode(type));
    tab.addEventListener('keydown', event => {
      if (!['ArrowLeft','ArrowRight','Home','End'].includes(event.key)) return;
      event.preventDefault();
      const next = event.key === 'Home' ? 'manual' : event.key === 'End' ? 'supplement' : mode === 'manual' ? 'supplement' : 'manual';
      switchMode(next);(next === 'manual' ? manualTab : supplementTab).focus();
    });
  }
  for (const control of [baseline, file, supplement, previous]) {
    control.addEventListener('change', () => {
      clearResult();if (control === supplement) refreshPrevious();refreshForm();
    });
  }
  async function open() {
    const revision = ++optionsGeneration;
    clearResult();options = null;
    fillVersions(baseline, [], '请选择基准版本');fillVersions(supplement, [], '请选择补充版本');refreshPrevious();
    file.value = '';$('compare-retry').hidden = true;refreshForm();
    try {
      const loaded = await requestJson(API + '/options');
      if (revision !== optionsGeneration) return;
      options = loaded;
      fillVersions(baseline, options.baselines, '请选择基准版本');fillVersions(supplement, options.supplements, '请选择补充版本');
    } catch (error) {
      if (revision !== optionsGeneration) return;
      showError('compare-error', error.message);$('compare-retry').hidden = false;
    }
    refreshForm();
  }
  function close() { ++optionsGeneration;clearResult();file.value = ''; }
  function pageHide(event) { if (!event.persisted) close(); }
  window.addEventListener('pagehide', pageHide);
  $('compare-retry').addEventListener('click', open);

  function refreshChoices() {
    $('compare-selected-count').textContent = '已选择 ' + choices.size + ' / ' + rows.length + ' 项';
    $('compare-build').disabled = building || choices.size !== rows.length;
    $('compare-build').textContent = building ? '正在生成…' : '生成交付包';
  }
  function selector(row) {
    const select = element('select');
    select.setAttribute('aria-label', '选择交付内容 ' + row.path);
    select.append(new Option('请选择', ''), new Option(row.status === 'added' ? '采用基准包 · 舍弃文件' : '采用基准包 · 保留文件', 'left'),
      new Option(row.status === 'removed' ? '采用上传包 · 舍弃文件' : '采用上传包 · 保留文件', 'right'));
    select.value = choices.get(row.path) || '';
    select.addEventListener('change', () => {
      ++generation;
      if (select.value) choices.set(row.path, select.value);else choices.delete(row.path);
      clearDownload();refreshChoices();
    });
    return select;
  }
  function renderRows() {
    const list = $('compare-rows'), fragment = document.createDocumentFragment();
    for (const row of rows.slice(0,shown)) {
      const item = element('div', 'ws-compare-row');
      const body = element('div', 'ws-compare-path');
      body.append(element('strong', '', row.path), differences(row,mode === 'manual'));
      item.append(element('span', 'tag tag-plain', statusNames[row.status]), body);
      if (mode === 'manual') item.append(selector(row));
      fragment.append(item);
    }
    list.replaceChildren(fragment);
    $('compare-more').hidden = shown >= rows.length;
  }
  function showResult(data) {
    result = data;rows = (data.rows || []).filter(row => row.status !== 'unchanged');
    const manual = mode === 'manual';
    $('compare-left-name').textContent = manual ? '基准版本' : '上一版';
    $('compare-right-name').textContent = manual ? '上传版本包' : '补充版本';
    $('compare-left-label').textContent = data.leftLabel;$('compare-right-label').textContent = data.rightLabel;
    $('compare-counts').textContent = '新增 ' + data.added + ' 项 · 缺少 ' + data.removed + ' 项 · 已修改 ' + data.changed + ' 项 · 相同 ' + data.unchanged + ' 项';
    $('compare-result').hidden = false;$('compare-choice-tools').hidden = !manual || !rows.length;
    $('compare-build-tools').hidden = !manual;
    shown = PAGE_SIZE;renderRows();refreshChoices();
  }
  $('compare-more').addEventListener('click', () => { shown += PAGE_SIZE;renderRows(); });
  for (const side of ['left','right']) {
    $('compare-use-' + side).addEventListener('click', () => {
      ++generation;choices = new Map(rows.map(row => [row.path, side]));
      clearDownload();renderRows();refreshChoices();
    });
  }
  $('compare-form').addEventListener('submit', async event => {
    event.preventDefault();
    if ($('compare-run').disabled) return;
    clearResult();
    const revision = generation, manual = mode === 'manual';
    const body = manual ? new FormData() : JSON.stringify({ versionId: supplement.value, previousId: previous.value });
    if (manual) { body.append('versionId', baseline.value);body.append('file', file.files[0]); }
    loading = true;refreshForm();
    try {
      const data = await requestJson(API + '/' + mode, { method: 'POST', body });
      if (generation !== revision) { release(data.token);return; }
      showResult(data);
    } catch (error) {
      if (generation === revision) showError('compare-error', error.message);
    } finally {
      if (generation === revision) { loading = false;refreshForm(); }
    }
  });
  $('compare-build').addEventListener('click', async () => {
    if (!result?.token || $('compare-build').disabled) return;
    const revision = generation, session = result.token;
    clearDownload();building = true;refreshChoices();
    try {
      const data = await requestJson(API + '/' + encodeURIComponent(session) + '/build', {
        method: 'POST', body: JSON.stringify({ choices: Object.fromEntries(choices) }),
      });
      if (revision !== generation) return;
      const url = safeApiUrl(data.downloadUrl);
      if (!url) throw new Error('服务未返回交付包下载地址，请重新生成。');
      const link = $('compare-download');link.download = data.fileName;link.href = url;link.hidden = false;
    } catch (error) {
      if (revision === generation) showError('compare-build-error', error.message);
    } finally {
      if (result?.token === session) { building = false;refreshChoices(); }
    }
  });
  return { open, close, destroy() { window.removeEventListener('pagehide',pageHide);close(); } };
}

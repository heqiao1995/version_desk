import { formatBytes, validateBatch, validateUpload, validateFlowUpload, flowIssueText, buildPackagePreview, validateSupplements, validateRequestUploads, packBlockers,
  $, element, errorText, readErrorMessage, safeApiUrl, createRevisionGate, shouldReparseOnBlur, createProgressThrottle, resetPrepared, versionErrorMessage } from './app-core.js?v=@frontend.asset.version@';
import { createConfigurationUi } from './configuration-ui.js?v=@frontend.asset.version@';
import { createWorkspaceView } from './workspace-view.js?v=@frontend.asset.version@';
import { createWorkstationUi } from './workstation-ui.js?v=@frontend.asset.version@';

const form = $('pack-form');
const versionInput = $('version');
const batchInput = $('batchNo');
const uploadInput = $('code-file');
const fields = $('form-fields');
const packButton = $('pack-button');
const workspaceView = createWorkspaceView({ onSelectFile: selectSourceFile });
const workstation = createWorkstationUi();
const state = { version: null, file: null, busy: false, error: '', activity: '' };
state.versionLoading = false;
state.flowFile = null;
state.prepared = null;
state.supplements = [];
state.appliedCount = 0;
state.record = null;
state.selectedSources = new Set();
state.sourceRemovals = [];
state.autoPreview = false;
let previewTimer;
let activeUpload = null;
const EXPIRED_MESSAGE = '临时准备结果已过期（超过 30 分钟或已被新的结果替换），请点击“生成真实预览”重新上传；已删除的文件会按记录自动重放。';
const CANCELLED_MESSAGE = '已取消上传，原有结果保持不变。可重新点击“生成真实预览”或“生成并下载版本包”。';
const configuration = createConfigurationUi(() => { clearResult(); updateSummary(); });
let parseTimer;
let parseController;
const parseGate = createRevisionGate();
// Last version value sent to /api/version/parse and its outcome: loading, ok, invalid (400) or error.
let parseAttempt = { value: '', outcome: '' };
// Upload percentage lives in its own aria-live="off" span inside #pack-status, so only stage changes are announced.
const uploadProgress = element('span', 'upload-progress');
uploadProgress.setAttribute('aria-live', 'off');

function text(id, value) { $(id).textContent = value; }
const readError = response => readErrorMessage(response, '打包失败，请检查上传文件', '服务返回异常，请确认压缩包大小和内容后重试');
const preparedUrl = (token, action = '') => `/api/release/prepared/${encodeURIComponent(token)}${action}`;
function triggerDownload(url, name) {
  const link = document.createElement('a');link.href = url;if (name) link.download = name;link.click();
}

function clearResult(invalidate = true) {
  clearTimeout(previewTimer);
  text('execution-edit-error', '');
  state.record = null;
  if (invalidate && state.prepared) {
    fetch(preparedUrl(state.prepared.token), { method: 'DELETE' }).catch(() => {});
    state.prepared = null;
  }
  if (invalidate) { state.appliedCount = 0;state.selectedSources.clear(); }
  renderSupplements();
  state.error = '';
  $('result-card').hidden = true;
  $('download-again').removeAttribute('href');
  $('flow-report').replaceChildren();
}

function showVersion(info) { workspaceView.showVersion(info); }

// The server dropped the cached result (410). Forget it so the page stops offering edits on it;
// the next preview re-uploads everything and replays recorded removals.
function expirePrepared() {
  resetPrepared(state);
  clearResult(false);
}

async function parseVersion() {
  clearTimeout(parseTimer);
  parseController?.abort();
  const revision = parseGate.begin();
  const version = versionInput.value.trim();
  state.versionLoading = Boolean(version);
  state.version = null;
  showVersion(null);
  text('version-error', '');
  versionInput.removeAttribute('aria-invalid');
  updateSummary();
  if (!version) return;
  const attempt = parseAttempt = { value: version, outcome: 'loading' };
  parseController = new AbortController();
  const controller = parseController;
  const timeout = setTimeout(() => controller.abort(), 10000);
  workspaceView.setBadge('识别中…');
  let catalogStage = false;
  try {
    const response = await fetch(`/api/version/parse?version=${encodeURIComponent(version)}`, { signal: controller.signal });
    if (!parseGate.isCurrent(revision)) return;
    if (!response.ok) {
      if (response.status === 400) { attempt.outcome = 'invalid';throw new Error('版本号格式不正确，请按 T-BPS_V02.0D_B30.1 格式填写'); }
      throw new Error('版本识别服务暂不可用，请稍后重试');
    }
    const info = await response.json();
    if (!parseGate.isCurrent(revision)) return;
    state.version = info;
    showVersion(info);
    catalogStage = true;
    await configuration.load(info, controller.signal);
    attempt.outcome = 'ok';
  } catch (error) {
    if (attempt.outcome === 'loading') attempt.outcome = 'error';
    if (!parseGate.isCurrent(revision)) return;
    workspaceView.setBadge(catalogStage ? '配置目录加载失败' : '识别失败');
    text('version-error', versionErrorMessage(error, catalogStage));
    versionInput.setAttribute('aria-invalid', 'true');
  } finally {
    clearTimeout(timeout);
    if (parseGate.isCurrent(revision)) { state.versionLoading = false;updateSummary(); }
  }
}

function updateSummary() {
  const environment = form.querySelector('input[name=environment]:checked')?.value || '';
  const validVersion = state.version?.version === versionInput.value.trim() ? state.version : null;
  const preview = buildPackagePreview(validVersion?.version, batchInput.value, hasCode(), validVersion?.moduleEnglishName, environment);
  text('flow-filename', `exe/deployflow/${preview.flow}`);
  text('archive-name', validVersion ? preview.archive : '版本号.zip');
  text('summary-batch', batchInput.value.trim() || '待填写');
  text('summary-environment', environment || '待选择');
  const activeUploads = state.prepared ? state.supplements.slice(state.appliedCount) : initialUploads();
  const supplementError = validateSupplements(state.supplements) || validateRequestUploads(activeUploads);
  text('supplement-error', supplementError);
  $('cancel-upload').hidden = !activeUpload;
  text('summary-files', `${activeUploads.length} 个 · ${formatBytes(activeUploads.reduce((total, file) => total + file.size, 0))}`);
  const pending = state.supplements.length > state.appliedCount;
  workspaceView.update(preview, hasCode(), configuration.enabled() ? configuration.preview() : [], {
    tree: state.prepared?.deliveryTree, selected: [...state.selectedSources], busy: state.busy || pending,
  });
  const blockers = packBlockers({ version: versionInput.value, versionReady: Boolean(validVersion), versionLoading: state.versionLoading,
    versionError: $('version-error').textContent, batch: batchInput.value, file: state.file, hasLoose: state.supplements.length > 0, uploadError: $('code-error').textContent,
    environment, configurationError: configuration.error(), supplementError,
    configurationMatches: !configuration.enabled() || !validVersion || configuration.matches(validVersion.moduleEnglishName),
    flowError: form.querySelector('input[name=flowMode]:checked')?.value === 'manual' ? $('flow-file-error').textContent : '' });
  const ready = blockers.length === 0;
  const uploadedStatus = $('code-files').querySelector('.file-size');
  if (uploadedStatus && state.file) {
    const note = state.busy ? '正在处理，请稍候' : state.prepared ? (pending ? '有补充内容待合并' : '已解析，可编辑')
      : blockers.length ? '等待补全信息，请查看右侧原因' : state.error ? '解析未完成，请查看右侧错误提示'
      : state.autoPreview ? '即将开始解析' : '待解析，请点击“生成真实预览”';
    uploadedStatus.textContent = `${formatBytes(state.file.size)} · ${note}`;
  }
  packButton.disabled = state.busy || !ready;
  $('check-flow').disabled = state.busy || !ready;
  $('preview-package').disabled = state.busy || !ready;
  $('preview-package').textContent = state.prepared ? '更新真实预览' : '生成真实预览';
  text('preview-kind', state.prepared ? (pending ? '待更新' : '真实目录') : '结构示意');
  text('preview-description', state.prepared ? (pending ? '有待合并内容，更新预览后再编辑文件。' : '以下为本次生成包的真实目录，ZIP 可展开，上传文件可勾选删除。') : '填写版本信息并上传执行码后，生成真实交付目录。');
  updateSelectionControls();
  if (ready && state.autoPreview && !state.busy && !state.error && !state.prepared) {
    clearTimeout(previewTimer);previewTimer = setTimeout(() => { state.autoPreview = false;previewPackage(); }, 400);
  }
  packButton.classList.toggle('loading', state.busy);
  packButton.querySelector('span').textContent = state.busy ? '正在生成版本包…' : '生成并下载版本包';
  const status = $('pack-status');
  status.className = 'pack-status';
  if (state.busy) {
    status.classList.add('working');
    // Rewriting the stage text announces it; the percentage span keeps its own text and stays silent.
    if (status.firstChild?.nodeValue !== state.activity || status.lastChild !== uploadProgress) status.replaceChildren(document.createTextNode(state.activity), uploadProgress);
  }
  else if (blockers.length) {
    status.classList.add('blocked');
    const list = element('ul', 'pack-blockers');
    for (const reason of blockers) list.append(element('li', '', reason));
    if (state.error) list.append(element('li', '', state.error));
    status.replaceChildren(element('strong', '', '暂时不能打包，请检查以下内容：'), list);
  }
  else if (state.error) { status.classList.add('error'); status.textContent = state.error; }
  else if (ready) { status.classList.add('ready'); status.textContent = '信息已就绪，可以开始打包'; }
}

// A general ZIP that is not a component artifact can serve as the main execution archive.
const isMainArchive = file => /\.zip$/i.test(file.name) && file.name.toLowerCase() !== 't-bps-dbse.zip';
const hasCode = () => Boolean(state.file || state.supplements.length);

// One entry point: the first selection starts a new upload (its leading ZIP becomes the main archive,
// everything else is merged after it); later selections are appended in order.
function selectFile(files) {
  if (state.busy || !files.length) return;
  const incoming = [...files];uploadInput.value = '';
  if (hasCode()) { appendFiles(incoming); return; }
  state.supplements = []; state.appliedCount = 0;
  state.sourceRemovals = [];state.selectedSources.clear();state.autoPreview = false;
  clearResult();
  const main = isMainArchive(incoming[0]) ? incoming[0] : null, loose = main ? incoming.slice(1) : incoming;
  const error = (main && validateUpload(main)) || validateSupplements(loose);
  text('code-error', error);
  if (error) { state.file = null; $('code-files').replaceChildren(); renderSupplements(); updateSummary(); return; }
  state.file = main; state.supplements = loose;
  state.autoPreview = true;
  renderMainFile();renderSupplements();updateSummary();
}

function renderMainFile() {
  const file = state.file;
  if (!file) { $('code-files').replaceChildren(); return; }
  const row = element('div', 'file-row');
  const description = element('div', 'file-description');
  const name = element('span', 'file-name', file.name);
  name.title = file.name;
  description.append(name, element('small', 'file-size', `${formatBytes(file.size)} · 等待解析归档`));
  const remove = element('button', 'remove-file', '×');
  remove.type = 'button';
  remove.setAttribute('aria-label', `移除 ${file.name}`);
  remove.addEventListener('click', () => {
    // Other selected files stay and are re-sent in full on the next preview.
    state.sourceRemovals = [];state.autoPreview = false;clearResult(); state.file = null; text('code-error', '');renderMainFile();renderSupplements(); updateSummary();
  });
  row.append(element('span', 'file-icon', 'ZIP'), description, remove);
  $('code-files').replaceChildren(row);
}

function appendFiles(incoming) {
  const error = validateSupplements([...state.supplements, ...incoming]);
  if (error) { text('supplement-error', error); return; }
  state.supplements.push(...incoming);
  state.selectedSources.clear();
  clearResult(false);renderSupplements();updateSummary();
}

// label names what is being sent: 执行码 for a full prepare, 补充内容 for a supplement patch.
function upload(formData, endpoint = '/api/release/prepare', label = '执行码') {
  const request = new XMLHttpRequest();
  activeUpload = request;
  return new Promise((resolve, reject) => {
    request.onabort = () => reject(Object.assign(new Error(CANCELLED_MESSAGE), { cancelled: true }));
    request.open('POST', endpoint);
    request.setRequestHeader('Accept', 'application/json');
    request.responseType = 'json';
    request.timeout = 600000;
    state.activity = `正在上传${label}`;uploadProgress.textContent = '…';
    // Progress events only touch the silent percentage span, once per whole percent.
    request.upload.onprogress = createProgressThrottle(percent => { uploadProgress.textContent = percent === null ? '…' : ` ${percent}%`; });
    request.upload.onload = () => { state.activity = '正在识别文件并生成交付包，请稍候…';uploadProgress.textContent = ''; updateSummary(); };
    request.onerror = () => reject(new Error('网络连接失败，请检查服务后重试'));
    request.ontimeout = () => reject(new Error('打包请求超时，请稍后重试'));
    request.onload = () => {
      if (request.status >= 200 && request.status < 300 && request.response?.token) resolve(request.response);
      else reject(new Error(errorText(request.response, '版本包准备失败，请检查文件和服务后重试')));
    };
    request.send(formData);
    updateSummary();
  }).finally(() => { uploadProgress.textContent = '';if (activeUpload === request) activeUpload = null; });
}
$('cancel-upload').addEventListener('click', () => activeUpload?.abort());

form.addEventListener('submit', async (event) => {
  event.preventDefault();
  if (state.busy || packButton.disabled) return;
  const version = state.version.version;
  const environment = form.querySelector('input[name=environment]:checked').value;
  const data = requestData();
  clearResult(false);
  state.busy = true; state.activity = '准备上传执行码…';
  fields.disabled = true;
  updateSummary();
  try {
    state.activity = '正在核对流程编排…'; updateSummary();
    const prepared = await checkFlow(data);
    try {
      state.activity = '正在保存版本记录并解析接口 SQL…';updateSummary();
      state.record = await workstation.register(prepared);
      text('register-result', '已登记到版本发布清单，当前为未发布。');$('register-version').hidden = true;
    } catch (error) {
      text('register-result', `版本包已生成，登记失败：${error.message}。可点击重新登记。`);$('register-version').hidden = false;
    }
    const downloadUrl = safeApiUrl(prepared.downloadUrl);
    if (!downloadUrl) throw new Error('服务返回的下载地址无效，请重新生成版本包');
    const link = $('download-again');
    link.href = downloadUrl; link.download = prepared.fileName;
    text('result-description', `${version}.zip · ${formatBytes(prepared.size)} · ${environment} · ${state.record ? '已保存到版本发布清单' : '临时保留，最多30分钟'}`);
    $('result-card').hidden = false;
    triggerDownload(downloadUrl, prepared.fileName);
  } catch (error) { state.error = error.message || '打包失败，请稍后重试'; }
  finally { state.busy = false; fields.disabled = false; updateSummary(); }
});


function requestData() {
  const data = new FormData();
  data.append('version', state.version.version);
  data.append('batchNo', batchInput.value);
  data.append('environment', form.querySelector('input[name=environment]:checked').value);
  if (state.file) data.append('executionArchive', state.file, state.file.name);
  for (const file of state.supplements) data.append('supplements', file, file.name);
  if (state.sourceRemovals.length) data.append('sourceRemovals', JSON.stringify(state.sourceRemovals));
  configuration.appendTo(data);
  if (form.querySelector('input[name=flowMode]:checked').value === 'manual' && state.flowFile) data.append('deployFlow', state.flowFile, state.flowFile.name);
  return data;
}

function showFlowReport(report) {
  const box = $('flow-report');
  box.replaceChildren(element('strong', '', `规则提示 ${report.errors.length} 项，内容建议 ${report.suggestions.length} 项。均不阻止打包。`));
  const list = element('ul');
  for (const issue of report.errors) list.append(element('li', 'flow-rule', flowIssueText(issue)));
  for (const issue of report.suggestions) list.append(element('li', 'flow-advice', flowIssueText(issue)));
  box.append(list);
}

async function checkFlow(data) {
  if (state.prepared) {
    const previous = state.prepared;
    const response = await fetch(preparedUrl(previous.token), { signal: AbortSignal.timeout(10000) });
    if (response.ok) {
      const pending = state.supplements.slice(state.appliedCount);
      if (pending.length) {
        const patch = new FormData();
        for (const file of pending) patch.append('supplements', file, file.name);
        const next = await upload(patch, preparedUrl(previous.token, '/supplement'), '补充内容');
        state.prepared = next; state.appliedCount = state.supplements.length;state.selectedSources.clear();
        fetch(preparedUrl(previous.token), { method: 'DELETE' }).catch(() => {});
      } else state.prepared = await response.json();
      renderSupplements();showFlowReport(state.prepared.validation);return state.prepared;
    }
    if (response.status !== 410) throw new Error(await readError(response));
    resetPrepared(state);
  }
  const error = validateRequestUploads(initialUploads());
  if (error) throw new Error(error);
  state.prepared = await upload(data);
  state.appliedCount = state.supplements.length;
  renderSupplements();showFlowReport(state.prepared.validation);return state.prepared;
}

function initialUploads() {
  const files = [state.file, ...state.supplements, ...configuration.activeFiles().map(([, file]) => file)].filter(Boolean);
  if (form.querySelector('input[name=flowMode]:checked')?.value === 'manual' && state.flowFile) files.push(state.flowFile);
  return files;
}

function renderSupplements() {
  const list = $('supplement-files'); list.replaceChildren();
  for (const [index, file] of state.supplements.entries()) {
    const row = element('div', 'file-row');
    const description = element('div', 'file-description');
    description.append(element('span', 'file-name', `${index + 1}. ${file.name}`), element('small', 'file-size', `${formatBytes(file.size)} · ${index < state.appliedCount ? '已合并' : '待合并'}`));
    const remove = element('button', 'remove-file', '×'); remove.type = 'button';
    remove.disabled = index < state.appliedCount;
    remove.title = remove.disabled ? '已合并上传项保留用于重放，请在文件清单或真实目录中勾选删除具体文件' : `移除 ${file.name}`;
    remove.setAttribute('aria-label', `移除补充 ${file.name}`);
    remove.addEventListener('click', () => {
      state.supplements.splice(index, 1);
      // Reachable: after clearResult()/410 resets appliedCount, merged supplements become removable again
      // while recorded removals still point past them, so shift their replay position.
      for (const removal of state.sourceRemovals) if (removal.afterSupplement > index) removal.afterSupplement--;
      clearResult(false);renderSupplements();updateSummary();
    });
    row.append(description, remove);list.append(row);
  }
  const inventory = state.prepared?.inputs || [];
  $('execution-inventory').hidden = !inventory.length;
  $('execution-inventory-files').replaceChildren(...inventory.map(file => {
    const label = element('label', 'execution-source');const checkbox = document.createElement('input');checkbox.type = 'checkbox';checkbox.dataset.sourceName = file.name;checkbox.checked = state.selectedSources.has(file.name);
    checkbox.addEventListener('change', () => selectSourceFile(file.name, checkbox.checked));
    label.append(checkbox, element('span', '', `${file.name} · ${formatBytes(file.size)}${file.replaced ? ' · 原安装脚本由系统替换' : ''}`));return label;
  }));
  const changes = state.prepared?.changes;
  text('supplement-changes', changes ? `本次新增 ${changes.added.length} 项：${changes.added.join('、') || '无'}；覆盖 ${changes.overwritten.length} 项：${changes.overwritten.join('、') || '无'}；删除 ${changes.removed?.length || 0} 项：${changes.removed?.join('、') || '无'}。${state.supplements.length > state.appliedCount ? '另有待合并内容，请校验或打包。' : ''}` : '合并后将显示新增、覆盖、删除和执行码清单。');
  updateSelectionControls();
}

function selectSourceFile(name, selected) {
  if (state.busy || state.supplements.length > state.appliedCount || !state.prepared?.inputs.some(file => file.name === name)) return;
  if (selected) state.selectedSources.add(name);else state.selectedSources.delete(name);
  text('execution-edit-error', '');updateSelectionControls();updateSummary();
}
function updateSelectionControls() {
  const inputs = state.prepared?.inputs || [], pending = state.supplements.length > state.appliedCount, disabled = state.busy || pending || !state.prepared;
  for (const checkbox of $('execution-inventory-files').querySelectorAll('input[type=checkbox]')) { checkbox.disabled = disabled;checkbox.checked = state.selectedSources.has(checkbox.dataset.sourceName); }
  const all = $('execution-select-all');all.disabled = disabled || !inputs.length;all.checked = inputs.length > 0 && inputs.every(file => state.selectedSources.has(file.name));all.indeterminate = state.selectedSources.size > 0 && !all.checked;
  text('execution-selection-count', `已选 ${state.selectedSources.size} / ${inputs.length} 个上传文件`);
  for (const id of ['delete-execution-files','delete-preview-files']) $(id).disabled = disabled || !state.selectedSources.size;
  text('delete-preview-files', `删除所选文件${state.selectedSources.size ? `（${state.selectedSources.size}）` : ''}`);
}
$('execution-select-all').addEventListener('change', () => {
  if (state.busy) return;
  state.selectedSources = new Set($('execution-select-all').checked ? (state.prepared?.inputs || []).map(file => file.name) : []);updateSummary();
});
async function deleteSelectedFiles() {
  if (state.busy || !state.prepared || !state.selectedSources.size || state.supplements.length > state.appliedCount) return;
  const previous = state.prepared, names = [...state.selectedSources], afterSupplement = state.appliedCount;
  state.busy = true;fields.disabled = true;state.activity = '正在删除所选文件并重建脚本、文档和流程…';text('execution-edit-error', '');updateSummary();
  try {
    const response = await fetch(preparedUrl(previous.token, '/remove-files'), { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ names }), signal: AbortSignal.timeout(600000) });
    if (response.status === 410) { expirePrepared(); throw new Error(EXPIRED_MESSAGE); }
    if (!response.ok) throw new Error(await readError(response));
    state.prepared = await response.json();state.sourceRemovals.push({ afterSupplement, names });state.selectedSources.clear();
    clearResult(false);showFlowReport(state.prepared.validation);renderSupplements();
    fetch(preparedUrl(previous.token), { method: 'DELETE' }).catch(() => {});
  } catch (error) { text('execution-edit-error', error.message);state.error = error.message; }
  finally { state.busy = false;fields.disabled = false;updateSummary(); }
}
$('delete-execution-files').addEventListener('click', deleteSelectedFiles);
$('delete-preview-files').addEventListener('click', deleteSelectedFiles);

$('download-again').addEventListener('click', async event => {
  event.preventDefault();
  const invalidUrl = '服务返回的下载地址无效，请重新生成版本包';
  if (state.record) {
    const url = safeApiUrl(state.record.downloadUrl);
    if (url) triggerDownload(url, state.record.fileName);else { state.error = invalidUrl;updateSummary(); }
    return;
  }
  const prepared = state.prepared;
  if (!prepared) return;
  try {
    const response = await fetch(preparedUrl(prepared.token), { signal: AbortSignal.timeout(10000) });
    if (response.status === 410) { expirePrepared(); throw new Error(EXPIRED_MESSAGE); }
    if (!response.ok) throw new Error(await readError(response));
    const url = safeApiUrl(prepared.downloadUrl);
    if (!url) throw new Error(invalidUrl);
    triggerDownload(url, prepared.fileName);
  } catch (error) { state.error = error.message || '下载失败，请重新生成版本包'; updateSummary(); }
});

$('register-version').addEventListener('click', async () => {
  if (state.busy || !state.prepared) return;
  state.busy = true;fields.disabled = true;state.activity = '正在登记版本…';updateSummary();
  try { state.record = await workstation.register(state.prepared);$('register-version').hidden = true;text('register-result', '已登记到版本发布清单，当前为未发布。'); }
  catch (error) { text('register-result', error.message); }
  finally { state.busy = false;fields.disabled = false;updateSummary(); }
});

$('flow-file').addEventListener('change', () => {
  clearResult();
  const file = $('flow-file').files[0] || null;
  const error = validateFlowUpload(file);
  state.flowFile = error ? null : file;
  if (error) $('flow-file').value = '';
  text('flow-file-error', error);
  updateSummary();
});
form.querySelectorAll('input[name=flowMode]').forEach(input => input.addEventListener('change', () => {
  clearResult(); $('flow-upload').hidden = input.value !== 'manual'; updateSummary();
}));
async function previewPackage() {
  if (state.busy || !hasCode() || !state.version) return;
  clearTimeout(previewTimer);state.autoPreview = false;state.error = '';text('execution-edit-error', '');
  state.busy = true; state.activity = '正在核对流程编排…'; fields.disabled = true; updateSummary();
  try { await checkFlow(requestData()); }
  catch (error) { state.error = error.message;if (!error.cancelled) $('flow-report').replaceChildren(element('p', 'flow-rule', error.message)); }
  finally { state.busy = false; fields.disabled = false; updateSummary(); }
}
$('check-flow').addEventListener('click', previewPackage);
$('preview-package').addEventListener('click', previewPackage);

versionInput.addEventListener('input', () => {
  clearResult(); clearTimeout(parseTimer); parseController?.abort(); parseGate.invalidate();
  state.version = null; showVersion(null); text('version-error', ''); versionInput.removeAttribute('aria-invalid');
  state.versionLoading = Boolean(versionInput.value.trim());
  updateSummary(); parseTimer = setTimeout(parseVersion, 400);
});
versionInput.addEventListener('blur', () => { if (shouldReparseOnBlur(versionInput.value, Boolean(state.version), parseAttempt)) parseVersion(); });
$('fill-example').addEventListener('click', () => {
  clearResult(); versionInput.value = 'T-BPS_V02.0D_B30.1'; parseVersion();
});
batchInput.addEventListener('input', () => { clearResult(); text('batch-error', ''); batchInput.removeAttribute('aria-invalid'); updateSummary(); });
batchInput.addEventListener('blur', () => { const error = validateBatch(batchInput.value); text('batch-error', error); batchInput.setAttribute('aria-invalid', String(Boolean(error))); });
form.querySelectorAll('input[name=environment]').forEach((input) => input.addEventListener('change', () => { clearResult(); updateSummary(); }));
$('choose-code').addEventListener('click', () => uploadInput.click());
uploadInput.addEventListener('change', () => selectFile(uploadInput.files));
const dropzone = $('code-drop');
['dragenter', 'dragover'].forEach((name) => dropzone.addEventListener(name, (event) => {
  event.preventDefault(); if (!state.busy) dropzone.classList.add('dragging');
}));
['dragleave', 'drop'].forEach((name) => dropzone.addEventListener(name, (event) => { event.preventDefault(); dropzone.classList.remove('dragging'); }));
dropzone.addEventListener('drop', (event) => selectFile(event.dataTransfer.files));


async function checkConnection() {
  const connection = $('connection');
  try {
    const response = await fetch('/api/pack/health', { signal: AbortSignal.timeout(5000) });
    if (!response.ok) throw new Error('offline');
    connection.className = 'connection connected'; connection.replaceChildren(element('i'), document.createTextNode('服务已连接'));
  } catch {
    connection.className = 'connection offline'; connection.replaceChildren(element('i'), document.createTextNode('服务连接异常'));
  }
}
showVersion(null); updateSummary(); checkConnection();

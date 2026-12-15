export const MAX_UPLOAD_BYTES = 500 * 1024 * 1024;
export const MAX_REQUEST_BYTES = 600 * 1024 * 1024;

export function validateSupplements(files) {
  if (files.length > 2000) return '执行码文件最多选择 2000 份，请先整理为 ZIP';
  for (const file of files) {
    if (!/\.(zip|sql|sh|jar)$/i.test(file.name)) return `执行码仅支持 ZIP、SQL、Shell、JAR：${file.name}`;
    if (file.size > MAX_UPLOAD_BYTES) return `单个执行码文件不能超过 500 MB：${file.name}`;
    if (!file.size && !/\.(sql|sh)$/i.test(file.name)) return `不能上传空的 ZIP 或 JAR：${file.name}`;
  }
  return '';
}

export function validateRequestUploads(files) {
  return files.reduce((sum, file) => sum + file.size, 0) > MAX_REQUEST_BYTES - 1024 * 1024
    ? '本次待上传内容过大（请求上限 600 MB）。请先校验主 ZIP，再分批补充；也可重新整理主 ZIP。' : '';
}

export function formatBytes(bytes) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function validateBatch(value) {
  if (!value.trim()) return '请填写投产批次';
  if (value.length > 100) return '投产批次不能超过 100 个字符';
  if (/[\u0000-\u001f\u007f-\u009f]/.test(value)) return '投产批次不能包含换行或控制字符';
  return '';
}

export function validateUpload(file) {
  if (!file) return '请上传执行码 ZIP 压缩包';
  if (!file.name.toLowerCase().endsWith('.zip')) return '请选择 ZIP 格式的执行码压缩包';
  if (!file.size) return '不能上传空文件';
  if (file.size > MAX_UPLOAD_BYTES) return '执行码 ZIP 不能超过 500 MB';
  return '';
}

export function safeBatchFileName(value) {
  return value.trim().replace(/[\\/:*?"<>|\u0000-\u001f\u007f-\u009f]/g, '_').replace(/[. ]+$/g, '_');
}

export function sqlBatchFileName(value) {
  const match = /^([0-9]{2})年(0?[1-9]|1[0-2])月独立(?:批次)?$/.exec(value.trim());
  return match ? `${match[1]}_${Number(match[2])}` : safeBatchFileName(value);
}

export function validateFlowUpload(file) {
  if (!file) return '';
  if (!file.name.toLowerCase().endsWith('.xlsx')) return '请选择 XLSX 格式的流程编排';
  if (!file.size || file.size > 10 * 1024 * 1024) return '流程编排须为非空文件且不能超过 10 MB';
  return '';
}

export function packBlockers({ version = '', versionReady = false, versionLoading = false, versionError = '',
  batch = '', file = null, uploadError = '', configurationError = '',
  configurationMatches = true, supplementError = '', flowError = '', hasLoose = false, hasConfiguration = false } = {}) {
  const reasons = [];
  const add = (field, message) => { if (message) reasons.push(`${field}：${message}`); };
  if (!version.trim()) add('版本号', '请填写完整版本号，例如 T-BPS_V02.0D_B30.1');
  else if (versionError) add('版本号', versionError);
  else if (versionLoading) add('版本号', '正在识别版本及加载组件，请稍候');
  else if (!versionReady) add('版本号', '尚未识别成功，请重新输入版本号或点击“填入示例”');
  add('投产批次', validateBatch(batch));
  if (!file && !hasLoose && !hasConfiguration && !uploadError) add('交付内容', '请上传执行码或参数配置');
  add('执行码', uploadError || (file ? validateUpload(file) : ''));
  add('执行码', supplementError);
  add('流程编排', flowError);
  add('参数配置', configurationError || (!configurationMatches ? '上传配置所属模块与当前版本不一致，请重新选择配置文件' : ''));
  return reasons;
}

export function flowIssueText(issue) {
  const location = [issue.sheet, issue.row > 0 ? `第 ${issue.row} 行` : ''].filter(Boolean).join(' · ');
  return `${location ? `${location}：` : ''}${issue.message}`;
}

export function buildPackagePreview(version, batch, hasFile, moduleEnglishName, environment, directories) {
  const root = version || '完整版本号';
  const environmentSuffix = environment ? `_${environment}` : '';
  return {
    archive: `${root}.zip`,
    sqlDirectory: directories?.sql ?? 'script', tsfDirectory: directories?.tsf ?? '',
    flowDirectory: directories?.flow ?? 'deployflow', configDirectory: directories?.configuration ?? 'param/参数配置',
    documentDirectory: directories?.documents ?? '',
    script: hasFile ? `version_sql_${sqlBatchFileName(batch) || '批次号'}.zip` : 'SQL 与 Shell 脚本包',
    tsf: hasFile ? `生成时间_T-BPS_${moduleEnglishName || '英文模块名'}_tsf.zip` : '',
    workbook: `环境参数_T-BPS_${moduleEnglishName || '英文模块名'}${environmentSuffix}_红字客户化.xlsx`,
    flow: `T-BPS_${({ DFILE: 'D-FILE', OFILE: 'O-FILE' })[moduleEnglishName] || moduleEnglishName || '模块名'}_${safeBatchFileName(batch) || '批次号'}_流程编排.xlsx`,
  };
}

// Shared DOM helpers for app.js, configuration-ui.js and workstation-ui.js.
export const $ = id => document.getElementById(id);
export function element(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

// Error text from a JSON error body: { error } first, otherwise the joined field messages.
export function errorText(body, fallback) {
  if (!body || typeof body !== 'object') return fallback;
  return body.error || Object.values(body).filter(value => typeof value === 'string' && value).join('；') || fallback;
}
export async function readErrorMessage(response, fallback, invalid = '服务返回异常，请检查服务状态后重试') {
  let body;
  try { body = await response.json(); } catch { return invalid; }
  return errorText(body, fallback);
}
export async function requestJson(url, options = {}) {
  const headers = { Accept: 'application/json', ...options.headers };if (typeof options.body === 'string') headers['Content-Type'] = 'application/json';
  const response = await fetch(url, { signal: AbortSignal.timeout(600000), ...options, headers });
  if (response.status === 204) return null;
  let data;try { data = await response.json(); } catch { throw new Error('服务返回异常，请检查服务状态后重试'); }
  if (!response.ok) throw new Error(errorText(data, '操作失败，请刷新后重试'));return data;
}

// Server-supplied download links must stay on this service's API.
export function safeApiUrl(url) {
  return typeof url === 'string' && url.startsWith('/api/') ? url : '';
}

// Only the latest started request may apply its response.
export function createRevisionGate() {
  let current = 0;
  return { begin() { return ++current; }, invalidate() { ++current; }, isCurrent(revision) { return revision === current; } };
}

// Re-request on blur unless the same value is still loading or was just rejected as invalid (400).
export function shouldReparseOnBlur(value, recognized, attempt = {}) {
  const version = value.trim();
  if (!version || recognized) return false;
  return !(attempt.value === version && (attempt.outcome === 'loading' || attempt.outcome === 'invalid'));
}

// Calls onChange only when the whole-number percentage changes; null means the size is unknown.
export function createProgressThrottle(onChange) {
  let last;
  return event => {
    const percent = event.lengthComputable && event.total > 0 ? Math.min(100, Math.floor(100 * event.loaded / event.total)) : null;
    if (percent === last) return false;
    last = percent;onChange(percent);return true;
  };
}

// The server dropped the cached result (410): forget its token, merged count and selections.
export function resetPrepared(state) {
  state.prepared = null;
  state.appliedCount = 0;
  state.selectedSources.clear();
  return state;
}

export function versionErrorMessage(error, catalogStage) {
  if (error.name !== 'AbortError') return error.message;
  return catalogStage ? '参数配置目录加载超时，请稍后重试或重新填写版本号' : '版本识别超时，请重新填写或稍后重试';
}

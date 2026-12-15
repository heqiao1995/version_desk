export const CONFIGURATION_FILE_LIMIT = 10 * 1024 * 1024;
export const CONFIGURATION_TOTAL_LIMIT = 50 * 1024 * 1024;

export function configurationSlot(level, component, node) {
  return `${level}Config_${component}_${node}`;
}
const normalizedFileName = name => name.toLowerCase().replace(/\.yaml$/, '.yml');
export const isFileConfigUploadName = name => typeof name === 'string' && /^.+\+log4j2\.xml$/i.test(name);
const matchesFileUpload = (spec, name) => isFileConfigUploadName(spec.uploadName) && spec.uploadName.toLowerCase() === name.toLowerCase();

export function resolveConfigurationFiles(catalog, batches) {
  const result = { fileEnabled: batches.file.length > 0, applicationEnabled: batches.application.length > 0,
    selected: { file: [], application: [] }, files: {}, customization: null, matches: [], mappingError: '' };
  if (!catalog) return result;
  for (const level of ['file', 'application']) {
    const specs = catalog[level === 'file' ? 'fileFiles' : 'applicationFiles'];
    for (const file of batches[level]) {
      const name = file.name.split(/[\\/]/).pop().toLowerCase();
      if (level === 'application' && name.endsWith('.xlsx')) {
        if (catalog.customizationName && name !== catalog.customizationName.toLowerCase()) {
          result.mappingError ||= `参数客户化信息文件名须为 ${catalog.customizationName}`;continue;
        }
        if (result.customization) { result.mappingError ||= '应用级参数发布只能选择一份参数客户化信息 XLSX'; continue; }
        result.customization = file;
        result.matches.push({ file, label: '参数客户化信息' });
        continue;
      }
      const normalized = normalizedFileName(name);
      const spec = specs.find(item => {
        if (level === 'file') return matchesFileUpload(item, name);
        return [item.uploadName, ...(item.uploadAliases || [])].some(candidate => normalizedFileName(candidate) === normalized);
      });
      if (!spec) { result.mappingError ||= `无法识别 ${file.name} 的组件和节点，请参照下方文件名示例`; continue; }
      const slot = configurationSlot(level, spec.componentCode, spec.node);
      if (result.files[slot]) { result.mappingError ||= `${spec.componentCode} 的 ${spec.node.toUpperCase()} 节点文件重复，请移除多余文件`; continue; }
      result.files[slot] = file;
      if (!result.selected[level].includes(spec.componentCode)) result.selected[level].push(spec.componentCode);
      result.matches.push({ file, label: `${spec.componentCode} · ${spec.node.toUpperCase()}` });
    }
  }
  return result;
}

export function configurationError(model) {
  if (!model.fileEnabled && !model.applicationEnabled) return '';
  if (!model.catalog) return '请先填写有效版本号并等待参数配置组件加载';
  if (model.fileEnabled && !model.catalog.fileLevelEnabled) return '国内和海外文件网关不支持文件级参数发布';
  if (model.mappingError) return model.mappingError;
  if (!model.version.trim() || model.version.trim().length > 80 || /[\u0000-\u001f\u007f-\u009f]/.test(model.version)) return '请填写配置版本号，最多 80 个字符，不能包含控制字符';
  let total = 0;
  for (const level of ['file', 'application']) {
    if (!(level === 'file' ? model.fileEnabled : model.applicationEnabled)) continue;
    if (!model.selected[level].length) return `未识别到${level === 'file' ? '文件级 XML' : '应用级 YML'}组件，请检查上传文件`;
    for (const component of model.selected[level]) {
      for (const node of ['fj', 'fk']) {
        const file = model.files[configurationSlot(level, component, node)];
        if (!file) return `请上传 ${component} 的 ${node.toUpperCase()} 节点文件`;
        const extension = level === 'file' ? /\.xml$/i : /\.ya?ml$/i;
        if (!extension.test(file.name)) return level === 'file' ? '文件级配置只能上传 XML' : '应用级配置只能上传 YML/YAML';
        if (level === 'file' && !model.catalog.fileFiles.some(spec => spec.componentCode === component && spec.node === node && matchesFileUpload(spec, file.name))) {
          return `${component} 的 ${node.toUpperCase()} 节点文件须使用系统配置中的上传文件名`;
        }
        if (!file.size || file.size > CONFIGURATION_FILE_LIMIT) return '每个参数配置文件须为非空文件且不能超过 10 MB';
        total += file.size;
      }
    }
  }
  if (model.applicationEnabled) {
    const file = model.customization;
    if (!file) return `应用级参数发布还需上传${model.catalog.customizationName || '参数客户化信息.xlsx'}`;
    if (!/\.xlsx$/i.test(file.name) || !file.size || file.size > CONFIGURATION_FILE_LIMIT) return '参数客户化信息须为非空 XLSX 且不能超过 10 MB';
    total += file.size;
  }
  return total > CONFIGURATION_TOTAL_LIMIT ? '参数配置文件和客户化信息合计不能超过 50 MB' : '';
}

import { configurationError, resolveConfigurationFiles } from './configuration-core.js?v=@frontend.asset.version@';
import { $ } from './app-core.js?v=@frontend.asset.version@';

export function createConfigurationUi(onChange) {
  let catalog = null;
  const batches = { file: [], application: [] };
  function snapshot() {
    return { ...resolveConfigurationFiles(catalog, batches), catalog, version: $('configuration-version').value };
  }
  function renderList(level, model) {
    const list = $(level === 'file' ? 'file-config-files' : 'application-config-files');
    list.replaceChildren();
    for (const [index, file] of batches[level].entries()) {
      const row = document.createElement('div'); row.className = 'file-row';
      const description = document.createElement('div'); description.className = 'file-description';
      const name = document.createElement('span'); name.className = 'file-name'; name.textContent = file.name; name.title = file.name;
      const note = document.createElement('small'); note.className = 'file-size';
      note.textContent = model.matches.find(match => match.file === file)?.label || '待识别';
      const remove = document.createElement('button'); remove.type = 'button'; remove.className = 'remove-file'; remove.textContent = '×';
      remove.setAttribute('aria-label', `移除 ${file.name}`);
      remove.addEventListener('click', () => {
        batches[level].splice(index, 1);
        $(level === 'file' ? 'file-config-upload' : 'application-config-upload').value = '';
        changed();
      });
      description.append(name, note); row.append(description, remove); list.append(row);
    }
  }
  function changed() {
    const model = snapshot();
    $('configuration-version').disabled = !model.fileEnabled && !model.applicationEnabled;
    $('configuration-error').textContent = configurationError(model);
    renderList('file', model); renderList('application', model); onChange();
  }
  function examples(level) {
    const box = $(level === 'file' ? 'file-config-examples' : 'application-config-examples');
    const specs = catalog[level === 'file' ? 'fileFiles' : 'applicationFiles'];
    box.replaceChildren();
    for (const spec of specs) {
      const item = document.createElement('div');
      item.textContent = level === 'file' ? spec.uploadName : [spec.uploadName, ...(spec.uploadAliases || [])].join('、');
      box.append(item);
    }
    if (level === 'application') { const item = document.createElement('div'); item.textContent = catalog.customizationName || '参数客户化信息.xlsx'; box.append(item); }
  }
  for (const level of ['file', 'application']) {
    const input = $(level === 'file' ? 'file-config-upload' : 'application-config-upload');
    input.addEventListener('change', () => {
      const incoming = [...input.files];
      batches[level] = [...batches[level].filter(old => !incoming.some(file => file.name.toLowerCase() === old.name.toLowerCase())), ...incoming];
      if (incoming.length) $('configuration-reset-notice').hidden = true;
      // Files are kept in batches; clearing lets the same file be chosen again and still fire change.
      input.value = '';
      changed();
    });
  }
  $('configuration-version').addEventListener('input', changed);
  return {
    async load(info, signal) {
      const response = await fetch(`/api/configuration/catalog?version=${encodeURIComponent(info.version)}`, { signal, cache: 'no-store' });
      if (!response.ok) throw new Error('参数配置组件加载失败，请刷新页面重试');
      const next = await response.json(); if (signal.aborted) return;
      const previous = catalog?.module;
      catalog = next;
      const switched = previous !== next.module;
      const dropped = switched ? batches.file.length + batches.application.length : 0;
      if (switched) { batches.file = []; batches.application = []; }
      // Files of another module cannot be reused; say so instead of clearing them silently.
      const reset = $('configuration-reset-notice');
      if (switched) {
        reset.hidden = !dropped;
        reset.textContent = dropped ? `产品模块已从 ${previous} 变为 ${catalog.module}，已清除之前选择的 ${dropped} 个参数配置文件，请按新模块重新选择。` : '';
      }
      $('file-config-upload').value = ''; $('application-config-upload').value = '';
      $('file-config-upload').disabled = !catalog.fileLevelEnabled; $('application-config-upload').disabled = false;
      $('file-config-notice').hidden = catalog.fileLevelEnabled;
      $('file-config-notice').textContent = catalog.fileLevelEnabled ? '' : '当前模块不支持文件级参数发布。';
      $('file-config-names').hidden = !catalog.fileLevelEnabled;
      examples('file'); examples('application'); changed();
    },
    error() { return configurationError(snapshot()); },
    matches(module) { return catalog?.module === module; },
    enabled() { return batches.file.length > 0 || batches.application.length > 0; },
    activeFiles() {
      const model = snapshot(), result = Object.entries(model.files);
      if (model.customization) result.push(['parameterCustomization', model.customization]);
      return result;
    },
    appendTo(data) {
      if (!this.enabled()) return;
      data.append('configurationVersion', $('configuration-version').value.trim());
      data.append('validateConfigurationNames', 'true');
      for (const [slot, file] of this.activeFiles()) data.append(slot, file, file.name);
    },
    preview() { return [batches.file.length ? '文件级配置/' : '', batches.application.length ? '应用级配置/' : ''].filter(Boolean); },
    directories() { return catalog?.directories; },
  };
}

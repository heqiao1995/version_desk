import { $, element } from './app-core.js?v=@frontend.asset.version@';
import { configurationSlot, isFileConfigUploadName } from './configuration-core.js?v=@frontend.asset.version@';

const levels = { file: '文件级', application: '应用级' };

function fileRules(module) {
  return Object.entries(levels).flatMap(([level, label]) => module.configuration[level + 'Files'].map(spec => ({
    level, label, spec, key: module.module + '|' + configurationSlot(level, spec.componentCode, spec.node),
  })));
}

function action(label, run) {
  const button = element('button', 'secondary-button', label);
  button.type = 'button';
  button.addEventListener('click', run);
  return button;
}

function editRow(body, values, description, edit) {
  const row = body.insertRow();
  for (const value of values) row.insertCell().textContent = value || '—';
  const button = action('编辑', () => edit(button));
  button.setAttribute('aria-label', '编辑 ' + description);
  const operations = row.insertCell();
  operations.className = 'ws-record-actions';
  operations.append(button);
}

function normalizeName(value) {
  return value.toLowerCase().replace(/\.yaml$/, '.yml');
}

function uploadNames(rule) {
  return rule.level === 'file' ? [rule.spec.uploadName] : [rule.spec.uploadName, ...(rule.spec.uploadAliases || [])];
}

const invalidName = /[\\/:*?"<>|\x00-\x1f\x7f-\x9f]/;

function checkName(value, extension) {
  if (value.length <= extension.length || value.length > 255 || invalidName.test(value)
      || !normalizeName(value).endsWith(extension)) {
    throw new Error('请填写有效的 ' + extension + ' 文件名');
  }
}

export function createSettingsTables(onModuleChange, notice) {
  const moduleFilter = $('system-config-module'), levelFilter = $('system-config-level'), search = $('system-config-search');
  const moduleRows = $('system-modules'), typeRows = $('system-types'), fileRows = $('system-config-tables');
  let settings, editing;

  function requireFinished() {
    if (editing) throw new Error('请先在 T-BPS 配置中应用或取消「' + editing.title + '」');
  }

  function closeEditor() {
    if (!editing) return;
    editing.host.hidden = true;
    editing.host.replaceChildren();
    editing = null;
  }

  function openEditor(id, source, fields, apply) {
    if (editing) {
      notice('请先应用或取消「' + editing.title + '」', true);
      editing.input.focus();
      return;
    }
    const host = $(id), title = source.getAttribute('aria-label');
    const inputs = fields.map(field => {
      const control = element('input');
      control.value = field.value || '';
      if (field.maxLength) control.maxLength = field.maxLength;
      control.autocomplete = 'off';
      control.spellcheck = false;
      return control;
    });
    const grid = element('div', 'ws-task-editor-grid');
    fields.forEach((field, i) => {
      const label = element('label', 'ws-task-editor-full');
      label.append(element('span', '', field.label), inputs[i]);
      grid.append(label);
    });
    const error = element('p', 'field-error');
    error.hidden = true;
    error.setAttribute('role', 'alert');
    const commit = () => {
      try {
        apply(...inputs.map(input => input.value.trim()));
      } catch (failure) {
        error.textContent = failure.message;
        error.hidden = false;
        return;
      }
      closeEditor();
      render();
      notice('已应用到草稿，点击「保存配置」生效。');
      const replacement = [...$(id).parentElement.querySelectorAll('button')].find(button => button.getAttribute('aria-label') === title);
      (replacement || moduleFilter).focus();
    };
    for (const input of inputs) input.addEventListener('keydown', event => {
      if (event.key === 'Enter' && !event.isComposing) { event.preventDefault();commit(); }
    });
    const actions = element('div', 'ws-actions');
    actions.append(action('应用到草稿', commit), action('取消', () => {
      closeEditor();
      notice('');
      (source.isConnected ? source : moduleFilter).focus();
    }));
    host.append(element('h3', '', title), grid, error, actions);
    host.hidden = false;
    editing = { host, title, input: inputs[0] };
    inputs[0].focus();
  }

  function editLabel(host, button, label, current, save) {
    openEditor(host, button, [{ label, value: current, maxLength: 100 }], value => {
      if (!value) throw new Error('请填写' + label);
      save(value);
    });
  }

  function editNames(button, module, rule) {
    const spec = rule.spec;
    const isFile = rule.level === 'file', fields = [{ label: '上传文件名', value: spec.uploadName, maxLength: 255 }];
    if (isFile) fields.push({ label: '配置名称（两张参数表使用，不含 .xml）', value: spec.publicationConfigName || spec.configName, maxLength: 255 });
    openEditor('system-filename-editor', button, fields, (primary, publicationName) => {
      checkName(primary, isFile ? '.xml' : '.yml');
      if (isFile && !isFileConfigUploadName(primary)) throw new Error('上传文件名须为「前缀+log4j2.xml」格式');
      if (isFile && (!publicationName || publicationName.length > 255 || invalidName.test(publicationName)
          || publicationName === '.' || publicationName === '..' || /\.xml$/i.test(publicationName))) {
        throw new Error('请填写不含 .xml 后缀的有效配置名称');
      }
      const occupied = fileRules(module).filter(other => other.level === rule.level && other.key !== rule.key)
        .flatMap(uploadNames).map(normalizeName);
      if (occupied.includes(normalizeName(primary))) throw new Error('同一模块和配置类型中的文件名重复：' + primary);
      if (!isFile && spec.uploadAliases) spec.uploadAliases = spec.uploadAliases.filter(name => normalizeName(name) !== normalizeName(primary));
      spec.uploadName = primary;
      if (isFile) spec.publicationConfigName = publicationName;
    });
  }

  function renderFiles() {
    fileRows.replaceChildren();
    const module = settings.modules.find(item => item.module === moduleFilter.value);
    const keyword = search.value.trim().toLowerCase();
    function matches(level, values) {
      return (!levelFilter.value || levelFilter.value === level) && values.some(value => (value || '').toLowerCase().includes(keyword));
    }
    for (const rule of fileRules(module)) {
      const spec = rule.spec;
      const values = [rule.label, rule.level === 'file' ? spec.publicationConfigName || spec.configName : spec.configName, spec.componentCode, spec.node.toUpperCase(), spec.uploadName];
      if (matches(rule.level, values)) editRow(fileRows, values, module.module + ' ' + rule.label + ' ' + spec.componentCode + ' ' + spec.node.toUpperCase(),
        button => editNames(button, module, rule));
    }
    const customer = ['客户化表', '参数客户化表（全部模块）', '', '', settings.customizationName || '任意 XLSX'];
    if (matches('customization', customer)) editRow(fileRows, customer, '参数客户化表文件名', button => {
      openEditor('system-filename-editor', button, [{ label: '参数客户化表文件名（留空接受任意 XLSX）', value: settings.customizationName, maxLength: 255 }], name => {
        if (name) checkName(name, '.xlsx');
        settings.customizationName = name;
      });
    });
    $('system-filename-count').textContent = fileRows.rows.length ? '共 ' + fileRows.rows.length + ' 条规则' : '没有符合筛选条件的文件名规则';
  }

  function render() {
    const selectedModule = moduleFilter.value;
    moduleRows.replaceChildren();
    moduleFilter.replaceChildren();
    for (const module of settings.modules) {
      editRow(moduleRows, [module.code, module.module, module.name], module.module + ' 模块', button =>
        editLabel('system-module-editor', button, '中文显示名', module.name, name => { module.name = name; }));
      moduleFilter.append(new Option(module.module + ' · ' + module.name, module.module));
    }
    if (settings.modules.some(item => item.module === selectedModule)) moduleFilter.value = selectedModule;
    typeRows.replaceChildren();
    for (const [code, description] of Object.entries(settings.versionTypes)) {
      editRow(typeRows, [code, description], code + ' 版本类型', button =>
        editLabel('system-type-editor', button, '版本类型说明', description, name => { settings.versionTypes[code] = name; }));
    }
    renderFiles();
    onModuleChange(moduleFilter.value);
  }

  moduleFilter.addEventListener('change', () => { renderFiles();onModuleChange(moduleFilter.value); });
  levelFilter.addEventListener('change', renderFiles);
  search.addEventListener('input', renderFiles);
  search.addEventListener('keydown', event => { if (event.key === 'Enter') event.preventDefault(); });
  $('system-config-reset').addEventListener('click', () => {
    levelFilter.value = '';
    search.value = '';
    renderFiles();
  });

  return {
    requireFinished,
    set(value) {
      closeEditor();
      settings = value;
      render();
    },
    values() {
      requireFinished();
      const names = {}, publicationConfigNames = {};
      for (const module of settings.modules) for (const rule of fileRules(module)) {
        names[rule.key] = uploadNames(rule);
        if (rule.level === 'file') publicationConfigNames[rule.key] = rule.spec.publicationConfigName || rule.spec.configName;
      }
      return { moduleNames: Object.fromEntries(settings.modules.map(item => [item.code, item.name])),
        versionTypeNames: settings.versionTypes, customizationName: settings.customizationName, uploadNames: names, publicationConfigNames };
    },
    applyImport(scope, preview, keys) {
      requireFinished();
      const changed = new Set(keys);
      if (scope === 'versionTypes') {
        for (const code of changed) settings.versionTypes[code] = preview.versionTypes[code];
      } else if (scope === 'modules') {
        for (const item of preview.modules) if (changed.has(item.code)) {
          settings.modules.find(module => module.code === item.code).name = item.name;
        }
      } else if (scope === 'filenames') {
        const incoming = new Map(preview.modules.flatMap(module => fileRules(module)).map(rule => [rule.key, rule.spec]));
        for (const module of settings.modules) for (const { level, key, spec } of fileRules(module)) if (changed.has(key)) {
          spec.uploadName = incoming.get(key).uploadName;
          if (level === 'file') spec.publicationConfigName = incoming.get(key).publicationConfigName;
          else spec.uploadAliases = (incoming.get(key).uploadAliases || []).slice();
        }
        if (changed.has('customizationName')) settings.customizationName = preview.customizationName;
      }
      render();
    },
  };
}

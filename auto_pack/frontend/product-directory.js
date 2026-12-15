import { $, element } from './app-core.js?v=@frontend.asset.version@';
import { rowBox, selectAllBox } from './bulk.js?v=@frontend.asset.version@';

export const deliveryRoles = [
  ['sql', 'SQL 包', 'exe/'], ['tsf', 'TSF 包', 'exe/'], ['flow', '流程编排', 'exe/'],
  ['configuration', '参数配置', 'exe/'], ['documents', '下发文档', 'reldoc/'],
];

function field(label, input) {
  const field = element('label', 'ws-doc-field');
  field.append(element('span', '', label), input);
  return field;
}

function edit(record, key, name, multiline = false) {
  const input = element(multiline ? 'textarea' : 'input');
  if (!multiline) input.type = 'text';else input.rows = 2;
  input.value = multiline ? (record[key] || []).join('\n') : record[key] || '';
  input.setAttribute('aria-label', name);input.spellcheck = false;
  input.addEventListener('input', () => {
    record[key] = multiline ? input.value.split(/\r?\n/).map(line => line.trim()).filter(Boolean) : input.value;
  });
  return input;
}

function action(title, run) {
  const button = element('button', 'secondary-button', title);button.type = 'button';
  button.addEventListener('click', run);return button;
}

function row(table, names, values) {
  const tr = element('tr');table.append(tr);
  for (const value of values) {
    const cell = element(names ? 'th' : 'td');
    if (names) cell.scope = 'col';
    cell.append(value);tr.append(cell);
  }
  return tr;
}

export function directoryFields(directories) {
  const panel = element('div', 'system-delivery-directories');
  for (const [role, name, base] of deliveryRoles) {
    const input = edit(directories, role, name + '目录');input.placeholder = '根目录';input.maxLength = 220;
    panel.append(field(`${name} · ${base}`, input));
  }
  return panel;
}

export function artifactTable(artifacts, remove) {
  const wrap = element('div', 'ws-table-scroll'), table = element('table', 'system-naming-table');
  row(table, true, remove ? ['组件', 'JAR 文件名', '组件目录', '操作'] : ['组件', 'JAR 文件名', '组件目录']);
  artifacts.forEach((artifact, index) => {
    const title = artifact.component || `第 ${index + 1} 行`;
    const values = [remove ? edit(artifact, 'component', `JAR 组件 ${title}`) : title,
      edit(artifact, 'fileName', `${title} JAR 文件名`), edit(artifact, 'directory', `${title} 组件目录`)];
    if (remove) values.push(action('删除', () => remove(index)));
    row(table, false, values);
  });
  wrap.append(table);return wrap;
}

function moduleFields(module, number) {
  return [
    field('版本标识', edit(module, 'code', `模块 ${number} 版本标识`)),
    field('模块英文名', edit(module, 'englishName', `模块 ${number} 英文名`)),
    field('模块中文名', edit(module, 'name', `模块 ${number} 中文名`)),
  ];
}

function ruleFields(rule, number) {
  const level = element('select');
  level.setAttribute('aria-label', `第 ${number} 条配置级别`);
  level.append(new Option('文件级', 'file'), new Option('应用级', 'application'));
  level.value = rule.level;
  level.addEventListener('change', () => { rule.level = level.value; });
  const names = field('上传文件名（每行一个）', edit(rule, 'names', `第 ${number} 条上传文件名`, true));
  names.classList.add('ws-task-editor-full');
  return [field('配置级别', level), field('组件', edit(rule, 'component', `第 ${number} 条组件`)),
    field('节点', edit(rule, 'node', `第 ${number} 条节点`)), names];
}

export function createProductDirectory() {
  let products = [], selected = -1;
  let pending = null, activeModule = null;
  const previousProductByDraft = new Map();
  const selector = $('system-product-select'), editor = $('system-product-editor'), remove = $('system-product-delete');
  const add = $('system-product-add'), cancel = $('system-product-cancel');
  function drawPicker() {
    selector.replaceChildren(new Option('T-BPS', '-1'));
    products.forEach((product, index) => selector.append(new Option([product.code, product.name].filter(Boolean).join(' · ') || '新产品', index)));
    selector.value = String(selected);
  }
  function editList(name, records, headers, values, fields, create, isModule = false) {
    const section = element('section'), toolbar = element('div', 'ws-doc-head');
    const actions = element('div', 'system-transfer-actions'), selectedRecords = new Set();
    const createButton = action('新增' + name, () => begin(null));
    const deleteButton = action('删除所选', () => {
      for (const record of selectedRecords) records.splice(records.indexOf(record), 1);
      render();
    });
    createButton.disabled = Boolean(pending);
    deleteButton.disabled = true;
    actions.append(createButton, deleteButton);
    const heading = isModule ? '模块' : '参数配置文件名 · ' + activeModule.englishName;
    toolbar.append(element('h3', '', heading), actions);
    section.append(toolbar);

    function begin(original) {
      const draft = original ? { ...original } : create();
      pending = { name, records, original, draft };
      render();
      editor.querySelector('.ws-task-editor input, .ws-task-editor select').focus();
    }
    if (pending && pending.records === records) {
      const { draft, original } = pending;
      const panel = element('section', 'ws-task-editor');
      const grid = element('div', 'ws-task-editor-grid');
      grid.append(...fields(draft, original ? records.indexOf(original) + 1 : records.length + 1));
      const error = element('p', 'field-error');
      error.setAttribute('role', 'alert');
      const apply = () => {
        const missing = [...grid.querySelectorAll('input, textarea')].find(input => !input.value.trim());
        if (missing) {
          error.textContent = '请填写' + missing.closest('label').querySelector('span').textContent;
          missing.focus();
          return;
        }
        if (original) Object.assign(original, draft);
        else records.push(draft);
        if (isModule) activeModule = original || draft;
        pending = null;
        render();
      };
      const buttons = element('div', 'ws-actions');
      buttons.append(action('应用', apply), action('取消', () => { pending = null;render(); }));
      panel.append(element('h3', '', (original ? '编辑' : '新增') + name), grid, error, buttons);
      section.append(panel);
    }

    const wrap = element('div', 'ws-table-scroll'), table = element('table', 'ws-table system-record-table');
    table.setAttribute('aria-label', heading);
    const boxes = new Map();
    function updateSelection() {
      for (const [record, box] of boxes) box.checked = selectedRecords.has(record);
      all.checked = records.length > 0 && selectedRecords.size === records.length;
      all.indeterminate = selectedRecords.size > 0 && !all.checked;
      deleteButton.disabled = Boolean(pending) || selectedRecords.size === 0;
    }
    const all = selectAllBox(selectedRecords, records, updateSelection, '全选' + name);
    all.disabled = all.disabled || Boolean(pending);
    row(table.createTHead(), true, [all, ...headers, '操作']);
    const body = table.createTBody();
    records.forEach((record, index) => {
      const check = rowBox(selectedRecords, record, updateSelection, '选择' + name + ' ' + (index + 1));
      check.disabled = Boolean(pending);
      boxes.set(record, check);
      const controls = element('div', 'ws-row-actions');
      controls.append(action('编辑', () => begin(record)));
      if (isModule) {
        const configure = action('配置', () => { activeModule = record;render(); });
        configure.disabled = record === activeModule;
        controls.append(configure);
      }
      if (pending) for (const button of controls.children) button.disabled = true;
      const tr = row(body, false, [check, ...values(record), controls]);
      tr.lastElementChild.className = 'ws-record-actions';
    });
    if (!records.length) {
      const empty = body.insertRow().insertCell();
      empty.colSpan = headers.length + 2;empty.textContent = '暂无' + name;
    }
    wrap.append(table);section.append(wrap);
    return section;
  }
  function render() {
    drawPicker();editor.replaceChildren();
    const product = products[selected];
    const builtIn = !product;
    const isNew = previousProductByDraft.has(product);
    cancel.hidden = !isNew;
    remove.hidden = isNew;
    selector.disabled = Boolean(pending);add.disabled = Boolean(pending);
    editor.hidden = builtIn;remove.disabled = builtIn || Boolean(pending);$('system-native-settings').hidden = !builtIn;
    if (builtIn) return;
    const fields = element('div', 'system-portable-fields');
    for (const [key, label] of [['code', '产品编码'], ['name', '产品名称']]) {
      const input = edit(product, key, label);input.addEventListener('change', drawPicker);fields.append(field(label, input));
    }
    const modules = product.modules;
    if (!modules.includes(activeModule)) activeModule = modules[0];
    editor.append(fields, element('h3', '', '交付目录'), directoryFields(product.directories),
      editList('模块', modules, ['版本标识', '模块英文名', '模块中文名'], module => [module.code, module.englishName, module.name],
        moduleFields, () => ({ fileRules: [], artifacts: [] }), true));
    if (!activeModule) return;
    editor.append(editList('文件名规则', activeModule.fileRules, ['配置级别', '组件', '节点', '上传文件名'],
      rule => [rule.level === 'file' ? '文件级' : '应用级', rule.component, rule.node, rule.names.join('、')],
      ruleFields, () => ({ level: 'file', names: [] })));
    const artifacts = activeModule.artifacts;
    const jarTitle = element('div', 'ws-doc-head');
    jarTitle.append(element('h3', '', 'JAR · ' + activeModule.englishName),
      action('新增 JAR 规则', () => { artifacts.push({});render(); }));
    editor.append(jarTitle, artifactTable(artifacts, index => { artifacts.splice(index, 1);render(); }));
  }
  selector.addEventListener('change', () => { selected = Number(selector.value);render(); });
  add.addEventListener('click', () => {
    const draft = { modules: [], directories: {} };
    previousProductByDraft.set(draft, products[selected]);
    selected = products.push(draft) - 1;
    render();
    editor.querySelector('input').focus();
  });
  cancel.addEventListener('click', () => {
    const draft = products[selected];
    if (!previousProductByDraft.has(draft)) return;
    const previous = previousProductByDraft.get(draft);
    pending = null;
    previousProductByDraft.delete(draft);
    products.splice(selected, 1);
    selected = products.indexOf(previous);
    render();
    add.focus();
  });
  remove.addEventListener('click', () => {
    if (selected < 0) return;
    products.splice(selected, 1);selected = -1;render();
  });
  return {
    set(value) {
      const last = products[selected]?.code?.trim().toUpperCase();
      pending = null;
      previousProductByDraft.clear();
      products = value;
      selected = last ? products.findIndex(product => product.code === last) : -1;
      render();
    },
    get() {
      if (pending) throw new Error('请先应用或取消正在编辑的' + pending.name + '，再保存配置');
      return products;
    },
  };
}

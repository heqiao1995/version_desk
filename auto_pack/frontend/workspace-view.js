import Vue from './vendor/vue-2.6.14.esm.js?v=@frontend.asset.version@';

// Shallow comparison for the flat preview object and string arrays handed to update().
function sameValues(current, next) {
  if (current === next) return true;
  if (!current || !next || typeof current !== 'object' || typeof next !== 'object') return false;
  const keys = Object.keys(next);
  return Object.keys(current).length === keys.length && keys.every(key => current[key] === next[key]);
}

// Keep the existing upload/API adapters; Vue owns the reactive display regions.
export function createWorkspaceView({ onSelectFile = () => {} } = {}) {
  const version = new Vue({
    el: '#version-details',
    data: { info: null, badge: '自动解析' },
    render(h) {
      const info = this.info;
      const detail = (title, value, note, id, noteId) => h('div', [h('span', title), h('strong', { attrs: { id } }, value), h('small', { attrs: { id: noteId } }, note)]);
      return h('div', { class: ['version-details', { parsed: !!info }], attrs: { id: 'version-details', 'aria-live': 'polite' } }, [
        detail('产品模块', info ? info.moduleName : '等待识别', info ? `${info.moduleCode} · ${info.moduleEnglishName}` : '支持四种产品模块', 'module-name', 'module-code'),
        detail('版本类型', info ? info.versionTypeName : '等待识别', info ? `${info.versionType}${info.versionNumber}${info.supplementNumber != null ? ' · 补充版本' : ''}` : '支持 B / SP / PTF', 'version-type', 'version-number'),
        h('span', { class: 'parse-badge', attrs: { id: 'parse-badge' } }, this.badge),
      ]);
    },
  });
  const tree = new Vue({
    el: '#package-tree',
    data: { preview: null, hasFile: false, configurationNames: [], delivery: null, selected: [], busy: false },
    render(h) {
      if (this.delivery) {
        const renderNode = (item, depth) => {
          const text = h('span', { class: 'delivery-name', attrs: { title: item.path } }, item.name + (item.type === 'directory' ? '/' : ''));
          if (item.children?.length || item.type === 'directory' || item.type === 'archive') return h('details', { key: item.path, class: 'delivery-branch', attrs: { open: depth <= 2 && item.type !== 'archive' } }, [
            h('summary', [h('span', { class: 'delivery-kind' }, item.type === 'archive' ? 'ZIP' : '目录'), text]),
            h('div', { class: 'delivery-children' }, item.children.map(child => renderNode(child, depth + 1))),
          ]);
          const children = [text, h('small', { class: 'delivery-origin' }, item.sourceName ? '上传文件' : '只读')];
          if (item.sourceName) children.unshift(h('input', { attrs: { type: 'checkbox', 'aria-label': `选择删除 ${item.sourceName}`, 'data-source-name': item.sourceName, disabled: this.busy }, domProps: { checked: this.selected.includes(item.sourceName) }, on: { change: event => onSelectFile(item.sourceName, event.target.checked) } }));
          return h(item.sourceName ? 'label' : 'div', { key: item.path, class: 'delivery-leaf' }, children);
        };
        return h('div', { class: 'tree delivery-tree', attrs: { id: 'package-tree', 'aria-label': '真实交付目录' } }, this.delivery.map(item => renderNode(item, 0)));
      }
      const p = this.preview;
      const row = (className, text, style) => h('div', { class: className, style }, text);
      const children = p ? [row('tree-folder', '├─ exe/'), row('tree-file', '├─ script/'),
        row('tree-file', p.script, { paddingLeft: '45px' }), row('tree-file', '├─ tsf/'),
        row('tree-file', this.hasFile ? `${p.tsf}（含组件时）` : '按识别的组件生成'), row('tree-file', '├─ deployflow/'), row('tree-file', p.flow)] : [];
      if (p && this.configurationNames.length) children.push(row('tree-file', '├─ param/参数配置/'), ...this.configurationNames.map(name => row('tree-file', `　 ${name}`)));
      if (p) children.push(row('tree-folder', '└─ reldoc/'), row('tree-file', p.workbook), row('tree-file', '脚本服务器分组__T-BPS_模块名_日期_时间.xlsx'));
      return h('div', { class: 'tree', attrs: { id: 'package-tree', 'aria-live': 'polite' } }, children);
    },
  });
  return {
    showVersion(info) { version.info = info; version.badge = info ? '已识别 ✓' : '自动解析'; },
    setBadge(value) { version.badge = value; },
    // Callers pass fresh objects and arrays on every summary refresh; assign only real changes so Vue
    // does not re-render the whole delivery tree for each call.
    update(preview, hasFile, configurationNames, actual = {}) {
      if (!sameValues(tree.preview, preview)) tree.preview = preview;
      tree.hasFile = hasFile;
      if (!sameValues(tree.configurationNames, configurationNames)) tree.configurationNames = configurationNames;
      tree.delivery = actual.tree || null;
      const selected = actual.selected || [];if (!sameValues(tree.selected, selected)) tree.selected = selected;
      tree.busy = !!actual.busy;
    },
    destroy() { version.$destroy(); tree.$destroy(); },
  };
}

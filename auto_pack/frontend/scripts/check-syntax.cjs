const fs = require('fs');
const path = require('path');
const babel = require('@babel/core');
const root = path.resolve(__dirname, '..');
const files = ['app.js', 'app-core.js', 'configuration-core.js', 'configuration-ui.js', 'workspace-view.js', 'workstation-ui.js', 'version-compare.js', 'pickers.js', 'bulk.js', 'gateway-ui.js', 'table-columns.js', 'user-guide.js', 'product-directory.js', 'settings-tables.js'];
for (const name of files) {
  const filename = path.join(root, name);
  babel.transformSync(fs.readFileSync(filename, 'utf8'), { filename, configFile: path.join(root, 'babel.config.js') });
}
console.log('Checked syntax for ' + files.length + ' frontend modules.');

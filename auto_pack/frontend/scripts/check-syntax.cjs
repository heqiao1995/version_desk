const fs = require('fs');
const path = require('path');
const babel = require('@babel/core');
const root = path.resolve(__dirname, '..');
const files = ['app.js', 'app-core.js', 'configuration-core.js', 'configuration-ui.js', 'workspace-view.js', 'workstation-ui.js', 'pickers.js', 'bulk.js'];
for (const name of files) {
  const filename = path.join(root, name);
  babel.transformSync(fs.readFileSync(filename, 'utf8'), { filename, configFile: path.join(root, 'babel.config.js') });
}
console.log('Checked syntax for ' + files.length + ' frontend modules.');

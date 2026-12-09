// Read-only validation with the bundled spreadsheet runtime.
import fs from 'node:fs/promises';
import { FileBlob, SpreadsheetFile } from '@oai/artifact-tool';
const [input, output] = process.argv.slice(2);
if (!input || !output) throw new Error('Usage: render_parameter_workbook.mjs input.xlsx output-prefix');
const workbook = await SpreadsheetFile.importXlsx(await FileBlob.load(input));
for (const [sheetName, range, suffix] of [['【填写说明】', 'A1:S11', 'instructions'], ['环境变量参数', 'A1:G10', 'parameters']]) {
  if (process.argv.includes('--instructions-only') && suffix !== 'instructions') continue;
  const preview = await workbook.render({sheetName, range, scale:1.5, format:'png'});
  await fs.writeFile(`${output}-${suffix}.png`, new Uint8Array(await preview.arrayBuffer()));
}
console.log('Rendered both workbook sheets.');

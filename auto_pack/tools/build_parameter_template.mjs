// Run with the bundled @oai/artifact-tool runtime; not a server dependency.
import fs from 'node:fs/promises';
import { execFileSync } from 'node:child_process';
import { Workbook, SpreadsheetFile } from '@oai/artifact-tool';

const workbook = Workbook.create();
const instructions = workbook.worksheets.add('【填写说明】');
instructions.getRange('A1:S1').merge();
instructions.getRange('A1:S1').format.font = { name: 'Calibri', size: 11, bold: true };
instructions.getRange('A1:S1').format.rowHeight = 24;
const sheet = workbook.worksheets.add('环境变量参数');
sheet.getRange('A1:G2').format.font = { name: '宋体', size: 11, color: '#000000' };
sheet.getRange('A1:F1').values = [['产品', '环境', '参数KEY', '参数VALUE', '是否隐藏VALUE', '备注']];
sheet.getRange('A1:F1').format.font = { name: 'Calibri', size: 11, bold: true, color: '#000000' };
sheet.getRange('A1:G1').format.rowHeight = 24;
sheet.getRange('A2:G2').values = [['', '', '', '', '', '', '']];
sheet.getRange('A2:G2').format.rowHeight = 42;
sheet.getRange('A2:G2').format.verticalAlignment = 'center';
sheet.getRange('B2').format.font = { name: '宋体', size: 11, color: '#FF0000' };
sheet.getRange('D2').format.font = { name: '宋体', size: 11, color: '#FF0000' };
sheet.getRange('F2:G2').format.wrapText = true;
sheet.getRange('C2').format.wrapText = true;
for (const [column, width] of [['A', 20], ['B', 20], ['C', 45], ['D', 30.91], ['E', 20], ['F', 77.18], ['G', 33.36]]) {
  sheet.getRange(`${column}:${column}`).format.columnWidth = width;
}
await fs.mkdir('src/main/resources/templates', {recursive:true});
const file = await SpreadsheetFile.exportXlsx(workbook);
await file.save('src/main/resources/templates/customer-parameters.xlsx');
// Restore the complete reference instruction sheet and its own original styles.
execFileSync('python', ['tools/preserve_instruction_template.py'], {stdio:'inherit'});
console.log('Created sanitized workbook template with red environment and VALUE cells.');

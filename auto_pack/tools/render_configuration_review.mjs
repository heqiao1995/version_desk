import fs from 'node:fs/promises';
import path from 'node:path';
import {FileBlob,SpreadsheetFile} from '@oai/artifact-tool';
const root=path.resolve('examples/generated/20261118_configuration/review');
for(const module of ['DFILE','OFILE','FILEGD','FILEGO']) {
  const directory=path.join(root,module);
  for(const name of await fs.readdir(directory)) {
    if(!name.endsWith('.xlsx')) continue;
    const config=JSON.parse(await fs.readFile(path.join(directory,name.replace('.xlsx','.render.json')),'utf8'));
    const workbook=await SpreadsheetFile.importXlsx(await FileBlob.load(path.join(directory,name)));
    const sheet=workbook.worksheets.getItemAt(0),values=sheet.getRange(`A1:${config.lastColumn}15`).values;
    let rows=values.length;while(rows>1&&!values[rows-1].some(value=>value!==null&&value!=='')) rows--;
    const preview=await workbook.render({sheetName:sheet.name,range:`A1:${config.lastColumn}${rows}`,format:'png',scale:1});
    await fs.writeFile(path.join(directory,name.replace('.xlsx','.png')),new Uint8Array(await preview.arrayBuffer()));
  }
  console.log(module+': rendered generated configuration metadata');
}

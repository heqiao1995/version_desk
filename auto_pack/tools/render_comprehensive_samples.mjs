import fs from 'node:fs/promises';
import path from 'node:path';
import {FileBlob,SpreadsheetFile} from '@oai/artifact-tool';
const root=path.resolve(process.argv[2]);
const manifest=JSON.parse(await fs.readFile(path.join(root,'render-manifest.json'),'utf8'));
let count=0;
for(const item of manifest) {
  const workbook=await SpreadsheetFile.importXlsx(await FileBlob.load(path.join(root,item.file)));
  for(const sheet of item.sheets) {
    const preview=await workbook.render({sheetName:sheet.name,range:sheet.range,scale:1,format:'png'});
    const target=path.join(root,sheet.preview);await fs.mkdir(path.dirname(target),{recursive:true});
    await fs.writeFile(target,new Uint8Array(await preview.arrayBuffer()));count++;
  }
}
console.log(`Rendered ${count} generated workbook views for four complete samples.`);

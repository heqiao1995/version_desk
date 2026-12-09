import fs from 'node:fs/promises';
import path from 'node:path';
import {FileBlob,SpreadsheetFile} from '@oai/artifact-tool';
const root=path.resolve('examples/generated/20261118_deployflow/review');
for(const module of ['DFILE','OFILE','FILEGD','FILEGO']) {
  if(process.argv[2] && module!==process.argv[2]) continue;
  for(const filename of ['flow','server-groups']) {
    const workbook=await SpreadsheetFile.importXlsx(await FileBlob.load(path.join(root,module,filename+'.xlsx')));
    const specs=filename==='flow'?[['阶段划分','B'],['作业列表','C'],['附属信息-脚本','C']]:[['服务器分组','J'],['引用服务器IP','D'],['引用环境变量','D']];
    for(let i=0;i<specs.length;i++) {
      const [name,last]=specs[i];
      const requested=process.argv.find(value=>value.startsWith('--sheets='))?.substring(9).split(',');
      if(requested && !requested.includes(name)) continue;
      const sheet=workbook.worksheets.getItem(name);
      const values=sheet.getRange(`A1:${last}100`).values;
      let rows=values.length;while(rows>1&&!values[rows-1].some(value=>value!==null&&value!=='')) rows--;
      const preview=await workbook.render({sheetName:name,range:`A1:${last}${rows}`,scale:1,format:'png'});
      await fs.writeFile(path.join(root,module,`${filename}-${i+2}.png`),new Uint8Array(await preview.arrayBuffer()));
    }
  }
  console.log(module+': rendered three flow sheets and three server-group sheets');
}

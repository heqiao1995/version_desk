import fs from 'node:fs/promises';
import path from 'node:path';
import {Workbook,SpreadsheetFile} from '@oai/artifact-tool';
const root=path.resolve(process.argv[2]);
if(!process.argv[2]) throw new Error('Pass the output directory.');
for(const module of ['DFILE','OFILE','FILEGD','FILEGO']) {
  const book=Workbook.create(),sheet=book.worksheets.add('参数客户化信息');
  const values=[
    ['请以 $[xxxx] 或 ${xxxx} 格式填写','g02-fj','g02-fk','备注'],
    ['${APP_NODE}','FJ','FK','机房节点'],
    ['${APP_DB_HOST}','192.0.2.10','192.0.2.20','演示数据库主机'],
    ['${APP_DB_PORT}','5432','5432','数据库端口'],
    ['${APP_DB_NAME}','autopack_demo','autopack_demo','演示数据库名'],
    ['${APP_DB_USER}',`demo_${module.toLowerCase()}_fj`,`demo_${module.toLowerCase()}_fk`,'演示账号'],
    ['$[APP_DB_PASSWORD]',Buffer.from('demo-password-fj').toString('base64'),Buffer.from('demo-password-fk').toString('base64'),'仅演示的 Base64 密文'],
    ['${APP_SHARE_DIR}',`/tmp/autopack-demo/${module}/fj`,`/tmp/autopack-demo/${module}/fk`,'演示共享目录'],
    ['${APP_API_ENDPOINT}','https://fj.example.invalid/demo','https://fk.example.invalid/demo','演示服务地址'],
  ];
  sheet.getRange(`A1:D${values.length}`).values=values;
  sheet.getRange(`A1:D${values.length}`).format.font={name:'宋体',size:11};
  sheet.getRange('A1:D1').format.font={name:'宋体',size:11,bold:true};
  sheet.getRange(`A1:D${values.length}`).format.rowHeight=27;
  sheet.getRange('A:A').format.columnWidth=44;sheet.getRange('B:C').format.columnWidth=44;sheet.getRange('D:D').format.columnWidth=30;
  const directory=path.join(root,module,'输入/应用级配置');await fs.mkdir(directory,{recursive:true});
  book.recalculate();
  const check=await book.inspect({kind:'match',searchTerm:'#REF!|#DIV/0!|#VALUE!|#NAME\\?',options:{useRegex:true,maxResults:5},maxChars:300});
  const xlsx=await SpreadsheetFile.exportXlsx(book);await xlsx.save(path.join(directory,'参数客户化信息.xlsx'));
  const preview=await book.render({sheetName:sheet.name,range:`A1:D${values.length}`,scale:1,format:'png'});
  const review=path.join(root,'检查预览');await fs.mkdir(review,{recursive:true});
  await fs.writeFile(path.join(review,module+'-客户化信息.png'),new Uint8Array(await preview.arrayBuffer()));
  console.log(module+': customization sample exported and rendered. '+(check.ndjson||''));
}

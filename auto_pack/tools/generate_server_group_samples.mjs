// Four review samples. This does not execute scripts or modify runtime packaging APIs.
// Uses the bundled spreadsheet runtime via the checkout-local tools/node_modules junction.
import fs from 'node:fs/promises';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { Workbook, SpreadsheetFile, FileBlob } from '@oai/artifact-tool';

const project = process.cwd();
const python = process.env.AUTOPACK_WORKBOOK_PYTHON || 'python';
const reference = process.argv[2];
if (!reference) throw new Error('Pass the absolute server-group reference XLSX path.');
const now = new Date();
const parts = Object.fromEntries(new Intl.DateTimeFormat('en-GB', {
  timeZone:'Asia/Shanghai',year:'2-digit',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',hourCycle:'h23'
}).formatToParts(now).map(part => [part.type,part.value]));
const date = parts.year + parts.month + parts.day;
const time = parts.hour + parts.minute + parts.second;
const output = path.join(project, 'examples/generated', `20${date}_server_groups_${time}`);
await fs.mkdir(output, {recursive:false});
const environment = 'T3';
// Display labels apply to server group names and server-group workbook filenames.
const serverGroupModuleNames = {DFILE:'D-FILE', OFILE:'O-FILE', FILEGD:'国内网关', FILEGO:'海外网关'};
const modules = [
  {code:'02.0D', english:'DFILE', name:'国内文本上下传', dbHost:'TBPSD_BATCH_GAUSS_HOST',dbPort:'TBPSD_BATCH_GAUSS_PORT',dbSid:'TBPSD_BATCH_GAUSS_SID',dbUser:'TBPSD_BATCH_GAUSS_USER',dbPass:'TBPSD_BATCH_GAUSS_PASSWORD'},
  {code:'02.0H', english:'OFILE', name:'海外文本上下传', dbHost:'TBPSH_BATCH_GAUSS_HOST',dbPort:'TBPSH_BATCH_GAUSS_PORT',dbSid:'TBPSH_BATCH_GAUSS_SID',dbUser:'TBPSH_BATCH_GAUSS_USER',dbPass:'TBPSH_BATCH_GAUSS_PASSWORD'},
  {code:'02.1D', english:'FILEGD', name:'国内文件网关', dbHost:'gd_dbhost',dbPort:'gd_db_port',dbSid:'gd_dbname',dbUser:'gd_db_user',dbPass:'gd_db_passwd'},
  {code:'02.1H', english:'FILEGO', name:'海外文件网关', dbHost:'go_dbhost',dbPort:'go_db_port',dbSid:'go_dbname',dbUser:'go_db_user',dbPass:'go_db_passwd'},
];
const helperDirectory = path.join(project,'target/server-group-helper');
await fs.mkdir(helperDirectory,{recursive:true});
const javaSource = `import java.nio.file.*;import java.nio.charset.*;import java.util.*;import com.autopack.util.ShellParameterUtils;
public class ShellParameterDump { public static void main(String[] args) throws Exception {
List<String> scripts=new ArrayList<>();for(String file:args)scripts.add(new String(Files.readAllBytes(Paths.get(file)),StandardCharsets.UTF_8));
for(String key:ShellParameterUtils.extractExternalVariables(scripts))System.out.println(key);}}`;
await fs.writeFile(path.join(helperDirectory,'ShellParameterDump.java'),javaSource);
execFileSync('javac',['-cp',path.join(project,'target/classes'),'-d',helperDirectory,path.join(helperDirectory,'ShellParameterDump.java')]);
function variables(files) {
  return execFileSync('java',['-cp',[path.join(project,'target/classes'),helperDirectory].join(path.delimiter),'ShellParameterDump',...files],{encoding:'utf8'})
    .trim().split(/\r?\n/).filter(Boolean);
}
const header2 = ['产品','环境','服务器分组名','执行空间路径','超时时间','执行用户','正向脚本','回退脚本','清理策略(天)','备注'];
const header3 = ['产品','环境','服务器分组名','服务器IP'];
const header4 = ['产品','环境','服务器分组名','环境变量KEY'];
const reports = [];
for (const module of modules) {
  const directory = path.join(output,module.code);
  const scripts = path.join(directory,'sample-scripts');
  await fs.mkdir(scripts,{recursive:true});
  const oldProduct = path.join(project,'examples/generated/20261117_customer_parameters',module.code);
  // Reuse the real generated install.sh from the preceding SQL + TSF sample.
  const archivePath = path.join(oldProduct,'unpacked',`T-BPS_V${module.code}_B30.1`,'exe/script/version_sql_26年12月独立.zip');
  const readInstall = 'import sys,zipfile;sys.stdout.buffer.write(zipfile.ZipFile(sys.argv[1]).read("sqls/install.sh"))';
  const install = execFileSync(python,['-X','utf8','-c',readInstall,archivePath],{encoding:'utf8'});
  const databaseParameters = [module.dbHost,module.dbPort,module.dbSid,module.dbUser,module.dbPass];
  const dbParameters = new Set(databaseParameters.map(key=>key.toLowerCase()));
  const databaseReferences = ': ' + databaseParameters.map(key=>'${'+key+'}').join(' ') + '\n';
  const contents = {
    'install.sh':install,
    'uninstall.sh':'#!/bin/bash\n# SQL rollback variable-reference demonstration only.\n'+databaseReferences+': ${record_id} ${rollback_record_id}\n',
    'pre_install.sh':'#!/bin/bash\n# SQL backup variable-reference demonstration only.\n'+databaseReferences+': ${sql_backup_dir} ${sql_backup_retention_days}\n',
    'mkdir_share.sh':'#!/bin/bash\n# Directory demonstration; not executed by this generator.\nmkdir -p ${shared_dir}\n',
    'batch_install.sh':'#!/bin/bash\n# Batch deployment variable-reference demonstration only.\n: ${p6_newline_batch_ftpserver} ${batch_ftp_user} ${batch_ftp_password}\n',
    'batch_uninstall.sh':'#!/bin/bash\n# Matching batch rollback demonstration only.\n: ${batch_rollback_dir}\n',
    'post_install.sh':'#!/bin/bash\n# Unpaired script demonstration, no rollback supplied.\n: ${audit_endpoint}\n',
  };
  for (const [name,content] of Object.entries(contents)) await fs.writeFile(path.join(scripts,name),content);
  const serverGroupModuleName = serverGroupModuleNames[module.english];
  const prefix = `T-BPS_${serverGroupModuleName}_`;
  const rows2 = [];
  function row(group,forward,rollback,remark='') {
    rows2.push(['T-BPS',environment,prefix+group,'/appuser',10,'appuser',forward,rollback,20,remark]);
  }
  row('指令服务器','sh install.sh','sh uninstall.sh');
  row('备份服务器','sh pre_install.sh','#echo');
  const hasTsf = true; // All four review versions contain SQL + TSF artifacts.
  // File gateways stop through SQL and auto-start after installation.
  const hasLifecycleServers = hasTsf && ['DFILE','OFILE'].includes(module.english);
  if (hasLifecycleServers) {
    const stop = 'cd /appuser/batch-dbse/ap/encrypt\necho -e "1" | ./support.sh';
    const start = 'cd /appuser/batch-dbse/ap/encrypt\n./encryption.sh\necho -e "2" | ./support.sh';
    const startRollback = 'cd /appuser/batch-dbse/ap/encrypt\necho -e "2" | ./support.sh';
    row('停服服务器',stop,stop);
    row('启服服务器',start,startRollback);
  }
  for (const node of ['FJ','FK']) row(`${node}建目录服务器`,'sh mkdir_share.sh','#echo',`${node}指令服务器，用于创建目录`);
  const batchGroups = [];
  for (const node of ['FJ','FK']) {
    for (const server of [1,2]) {
      const name = `${node}批量服务器${server}`;
      batchGroups.push(prefix+name);
      row(name,'sh batch_install.sh','sh batch_uninstall.sh',`${node}批量服务器${server}，用于批量部署`);
      row(name,'sh post_install.sh','#echo',`${node}批量服务器${server}，未提供配对回退脚本`);
    }
  }
  const groupNames = [...new Set(rows2.map(row=>row[2]))];
  const rows3 = groupNames.map(group=>['T-BPS',environment,group,'XXX.XXX.XXX.XXX']);
  const nonDbInstructionKeys = variables(['install.sh','pre_install.sh','uninstall.sh'].map(name=>path.join(scripts,name)))
    .filter(key=>!dbParameters.has(key.toLowerCase()));
  const batchKeys = variables(['mkdir_share.sh','batch_install.sh','batch_uninstall.sh','post_install.sh'].map(name=>path.join(scripts,name)))
    .filter(key=>!dbParameters.has(key.toLowerCase()));
  // Route database references to the groups that actually execute their scripts.
  // A shared KEY can have one row per consuming group; deduplicate within a group.
  const databaseGroupKeys = {};
  for (const group of groupNames) {
    const scriptNames = new Set();
    for (const config of rows2.filter(row=>row[2]===group)) {
      for (const command of [config[6],config[7]]) {
        const match = /^sh ([A-Za-z0-9_.-]+\.sh)$/.exec(command);
        if (match) scriptNames.add(match[1]);
      }
    }
    databaseGroupKeys[group] = scriptNames.size ? variables([...scriptNames].map(name=>path.join(scripts,name)))
      .filter(key=>dbParameters.has(key.toLowerCase())) : [];
  }
  const instructionKeys = [...new Set([...databaseGroupKeys[prefix+'指令服务器'],...nonDbInstructionKeys])];
  const backupKeys = databaseGroupKeys[prefix+'备份服务器'];
  const rows4 = [];
  for (const group of groupNames) {
    const ordinary = group===prefix+'指令服务器' ? nonDbInstructionKeys : batchGroups.includes(group) ? batchKeys : [];
    for (const key of new Set([...databaseGroupKeys[group],...ordinary])) rows4.push(['T-BPS',environment,group,key]);
  }
  const expectedGroupCount = hasLifecycleServers ? 10 : 8;
  const expectedExecutionCount = hasLifecycleServers ? 14 : 12;
  if (groupNames.length!==expectedGroupCount || rows2.length!==expectedExecutionCount || rows3.length!==expectedGroupCount) throw new Error('Unexpected group cardinality');
  if (rows4.some(row=>!groupNames.includes(row[2]))) throw new Error('Environment key references an undefined group');
  for (const group of [prefix+'指令服务器',prefix+'备份服务器']) {
    if (!databaseParameters.every(key=>rows4.some(row=>row[2]===group && row[3]===key))) throw new Error('Shared DB references must appear in both consuming groups');
  }
  if (!rows4.some(row=>row[3]==='ftp_host') || !rows4.some(row=>row[3]==='ftp_port')) throw new Error('Business host and port parameters must remain');
  if (!rows4.some(row=>row[3]==='ftp_password') || !rows4.some(row=>row[3]==='batch_ftp_password')) throw new Error('Non-DB passwords must remain');
  const book = Workbook.create();
  book.worksheets.add('【填写说明】');
  const definitions = [
    ['服务器分组',header2,rows2,[13,12,43,17,16,16,61,61,19,42]],
    ['引用服务器IP',header3,rows3,[13,12,43,25]],
    ['引用环境变量',header4,rows4,[13,12,43,47]],
  ];
  for (const [name,headers,rows,widths] of definitions) {
    const sheet = book.worksheets.add(name);
    const last = String.fromCharCode(64+headers.length);
    sheet.getRange(`A1:${last}${rows.length+1}`).values = [headers,...rows];
    sheet.getRange(`A1:${last}${rows.length+1}`).format.font = {name:'宋体',size:11,color:'#000000'};
    sheet.getRange(`A1:${last}${rows.length+1}`).format.verticalAlignment = 'center';
    sheet.getRange(`A1:${last}1`).format.font = {name:'宋体',size:11,bold:true,color:'#000000'};
    sheet.getRange(`A1:${last}1`).format.rowHeight = 25;
    sheet.getRange(`A2:${last}${rows.length+1}`).format.rowHeight = 24;
    sheet.getRange(`B2:B${rows.length+1}`).format.font = {name:'宋体',size:11,color:'#FF0000'};
    sheet.getRange(`C2:C${rows.length+1}`).format.wrapText = true;
    widths.forEach((width,i)=>{sheet.getRange(`${String.fromCharCode(65+i)}:${String.fromCharCode(65+i)}`).format.columnWidth=width;});
    if (name==='服务器分组') {
      sheet.getRange(`G2:J${rows.length+1}`).format.wrapText = true;
      for (let i=0;i<rows.length;i++) {
        const rowNumber = i+2;
        sheet.getRange(`A${rowNumber}:J${rowNumber}`).format.rowHeight = Math.max(30,18*Math.max(rows[i][6].split('\n').length,rows[i][7].split('\n').length));
        if (rows[i][6].includes('【待提供')) sheet.getRange(`G${rowNumber}:H${rowNumber}`).format.font={name:'宋体',size:11,color:'#FF0000',bold:true};
      }
    }
    if (name==='引用服务器IP') sheet.getRange(`D2:D${rows.length+1}`).format.font={name:'宋体',size:11,color:'#FF0000'};
  }
  const fileName = `脚本服务器分组__T-BPS_${serverGroupModuleName}_${date}_${time}.xlsx`;
  const filePath = path.join(directory,fileName);
  book.recalculate();
  const xlsx = await SpreadsheetFile.exportXlsx(book);
  await xlsx.save(filePath);
  execFileSync(python,['-X','utf8','tools/preserve_server_group_instructions.py',reference,filePath]);
  const report = {module:module.code,moduleEnglishName:module.english,moduleName:module.name,serverGroupModuleName,version:`T-BPS_V${module.code}_B30.1`,environment,
    fileName,generatedAt:now.toISOString(),timeZone:'Asia/Shanghai',hasTsf,hasLifecycleServers,lifecycleMode:hasLifecycleServers?'standalone-scripts':'sql-stop-auto-start',serverGroupRows:rows2.length,uniqueGroups:groupNames,
    ipRows:rows3.length,environmentRows:rows4.length,instructionKeys,backupKeys,batchKeys,databaseParameters,databaseGroupKeys,
    pendingCommands:[]};
  await fs.writeFile(path.join(directory,'sample-model.json'),JSON.stringify({report,sheet2:rows2,sheet3:rows3,sheet4:rows4},null,2)+'\n');
  reports.push(report);
  // Render the actual exported/restored file, rather than an earlier in-memory state.
  const review = await SpreadsheetFile.importXlsx(await FileBlob.load(filePath));
  let renderedSheets = 0;
  const renderOnly = process.argv.find(value=>value.startsWith('--render-only='))?.split('=')[1];
  for (const [name,range,suffix] of [['【填写说明】','A1:K13','instructions'],['服务器分组',`A1:J${rows2.length+1}`,'groups'],['引用服务器IP',`A1:D${rows3.length+1}`,'ip'],['引用环境变量',`A1:D${rows4.length+1}`,'variables']]) {
    if (process.argv.includes('--variables-only') && suffix!=='variables') continue;
    if (process.argv.includes('--group-names-only') && suffix==='instructions') continue;
    if (renderOnly && renderOnly!==`${module.english}:${suffix}`) continue;
    if (process.argv.includes('--gateway-groups-only') && (!['FILEGD','FILEGO'].includes(module.english) || !['groups','ip'].includes(suffix))) continue;
    const preview = await review.render({sheetName:name,range,scale:1,format:'png'});
    await fs.writeFile(path.join(directory,`preview-${suffix}.png`),new Uint8Array(await preview.arrayBuffer()));
    renderedSheets++;
  }
  console.log(`${module.code} ${module.english}: ${rows2.length} execution rows, ${groupNames.length} groups, ${rows4.length} variable rows; rendered ${renderedSheets} requested sheets.`);
}
await fs.writeFile(path.join(output,'verification.json'),JSON.stringify(reports,null,2)+'\n');
const readme = ['# 脚本服务器分组四模块审核样例','','环境：T3。日期为六位 YYMMDD，时间为六位 HHmmss，使用生成时的北京时间。文件名前缀按要求使用双下划线。','',
  '服务器分组名和表格文件名中的模块名称：DFILE 对应 D-FILE，OFILE 对应 O-FILE，FILEGD 对应国内网关，FILEGO 对应海外网关；后三张表和表格文件名统一使用该名称。',
  'DFILE、OFILE 各有 14 条执行行、10 个去重服务器分组；FILEGD、FILEGO 各有 12 条执行行、8 个去重服务器分组。同一批量服务器的两个正向脚本各占一行。IP 沿用附件占位符，待填写真实地址。',
  'DFILE 启停命令沿用表格附件；OFILE 四项启停命令已按图片补入。FILEGD、FILEGO 不配置启停服务器：停服由版本 SQL 脚本实现，安装后自启动。',
  '备份服务器节点为空。数据库主机、端口、SID/库名、账号、密码 5 个 KEY 保留，并按实际执行脚本的服务器分组引用；本例安装/回退与备份脚本均引用这 5 个参数，因此指令服务器和备份服务器分别列出一组。其他非数据库变量沿用此前分组规则。',
  '每模块 sample-scripts 是用于核对的演示输入；只复用此前样例的实际生成 install.sh，其他脚本为变量引用示例，不执行任何部署。四份均含 SQL + TSF，仅文本上下传模块配置独立启停组；未提供实际网关停服 SQL，本工具不会编造停服语句。','',
  '| 模块 | 表格 |','|---|---|',...reports.map(report=>`| ${report.module} ${report.moduleName} | [下载](${report.module}/${report.fileName}) |`),''];
await fs.writeFile(path.join(output,'README.md'),readme.join('\n'));
console.log('Output: '+output);

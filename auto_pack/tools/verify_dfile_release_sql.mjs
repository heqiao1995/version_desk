// Run on a disposable workstation (port 18081) with the latest server and frontend.
// A small UCIF baseline is created through the workbook API only when no baseline exists.
import assert from 'node:assert/strict';
import { chromium } from 'playwright';

const origin = 'http://127.0.0.1:18081';
const api = '/api/workstation/interfaces/DFILE';
const batch = 'DFILE浏览器核对-' + Date.now();
const major = Math.floor(Date.now() / 1000) % 1000000000;
const baseVersion = 'T-BPS_V02.0D_B' + major;
const upload = 'UCE2UP', download = 'UCE2DN';
const permissionIds = ['9651', '9652', '9653'];
const group = 'UCIF（统一客户信息管理组件）';
const mime = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';

function copyFtp(direction, id) {
  const prefix = direction === 'SEND' ? '00000_A_B_SEND_' : '00000_B_A_GET_';
  const target = prefix + id;
  return `INSERT INTO bpsftpconf (srvcde,opflag,ipaddr,port,ftpuser,ftppasswd,optimeout,retrynum,retrysleeptime,localpath,remotepath,tmpsuffix,localbakpath,remotebakpath,remark,dataconnectmode,sendway)
SELECT '${target}' AS srvcde,opflag,ipaddr,port,ftpuser,ftppasswd,optimeout,retrynum,retrysleeptime,localpath,'/qa/${id}/' AS remotepath,tmpsuffix,localbakpath,remotebakpath,'${target}' AS remark,dataconnectmode,sendway
FROM bpsftpconf WHERE srvcde = '${prefix}UCTEST';`;
}

const statements = [
  "INSERT INTO bptoption(optionid,optionsn,label,value,description) VALUES ('009600',19,'浏览器上传核对','E2UP','UCE2UP');",
];
for (const [i, action] of ['上传','复核','查询'].entries()) {
  const id = permissionIds[i], parent = ['0101','0103','0104'][i];
  statements.push(
    `INSERT INTO wttfunction(funcid,funcgrpid,functype,entry) VALUES ('${id}','91','4','E2UP浏览器上传核对${action}');`,
    `INSERT INTO wttrolefuncrelation(roleid,funcid,adminflag) VALUES ('999999','${id}','1');`,
    `INSERT INTO wttoptionfuncrelation(functionid,optionid,parentfid,optionsn) VALUES ('${id}','009600','${parent}',19);`,
  );
}
statements.push(copyFtp('SEND',upload),
  "INSERT INTO wttfileregexp(apsysid,fileregexp,ftpsrvcde,ftpmode,script,retsrvcde,isforauto,namerule,reserved2) VALUES ('UCE2UP','^E2UP$','00000_A_B_SEND_UCE2UP','I','浏览器上传核对',NULL,'1','E2UP.DAT','0700-2200');",
  copyFtp('GET',download),
  "INSERT INTO wttfileregexp(apsysid,fileregexp,ftpsrvcde,ftpmode,script,retsrvcde,isforauto,namerule,reserved4) VALUES ('UCE2DN','^E2DN$','REF_EXISTING','I','浏览器纯自动下载核对','00000_B_A_GET_UCE2DN','1','E2DN.DAT','0600-2030');",
);

const browser = await chromium.launch({channel:'msedge'});
let publishedRecord, context;
try {
  context = await browser.newContext({baseURL:origin,viewport:{width:1440,height:960}});
  const page = await context.newPage(), errors = [];
  page.on('dialog', dialog => dialog.accept());
  context.on('weberror', event => errors.push(event.error().message));
  async function result(reply) {
    assert.ok(reply.ok(), (await reply.text()).slice(0,1500));
    return reply.json();
  }
  const summary = () => context.request.get(api).then(result);
  if (!(await summary()).baseline) {
    const sheet = await context.request.post('/api/workstation/export', {data:{
      sheet:group, headers:['系统标识','文件类型','文件名称','申请渠道','文本正则'],
      rows:[['UC','TEST','测试历史文本','A.WEB渠道','^TEST$']],
    }});
    if (!sheet.ok()) throw new Error(await sheet.text());
    await result(await context.request.post(api+'/baseline', {multipart:{
      file:{name:'DFILE测试初版.xlsx',mimeType:mime,buffer:await sheet.body()},
    }}));
  }
  const baseline = await summary();
  assert.ok(baseline.entries.some(e => e.systemCode === 'UC'), 'The test baseline must include system code UC.');
  assert.ok(!baseline.entries.some(e => [upload,download].includes(e.apsysid)), 'The test interface IDs must be unused.');
  assert.ok(!baseline.permissions.some(p => permissionIds.includes(p.funcid)), 'The test permission IDs must be unused.');

  async function register(version, file, body) {
    // Use a fresh page for each package so earlier attachments are never carried into the supplement.
    const form = await context.newPage();
    try {
      await form.goto('/#/pack', {waitUntil:'networkidle'});
      await form.locator('#version').fill(version);
      await form.locator('#version').blur();
      await form.locator('#batchNo').fill(batch);
      await form.locator('#pack-environment').selectOption('T2');
      await form.locator('#code-file').setInputFiles({name:file,mimeType:'application/octet-stream',buffer:Buffer.from(body)});
      await form.waitForFunction(() => document.querySelector('#preview-kind').textContent === '真实目录' &&
        !document.querySelector('#pack-button').disabled, null, {timeout:120000});
      const registration = form.waitForResponse(r => r.url().endsWith('/api/workstation/versions') && r.request().method() === 'POST');
      await form.locator('#pack-button').click();
      const record = await result(await registration);
      assert.equal(record.published,false);
      return record;
    } finally {
      await form.close();
    }
  }
  const record = await register(baseVersion, '01-interfaces.sql', statements.join('\n') + '\n');
  assert.deepEqual((await summary()).entries, baseline.entries, 'Registration must not alter interface details.');
  await page.goto('/#/versions', {waitUntil:'networkidle'});
  await page.getByRole('button',{name:'查看版本 '+record.id,exact:true}).click();
  const review = page.locator('#review-changes');
  await review.locator('tr[data-apsysid="UCE2UP"]').waitFor();
  await review.locator('tr[data-apsysid="UCE2DN"]').waitFor();
  assert.equal(await page.getByLabel(upload+' 文件名称',{exact:true}).inputValue(),'浏览器上传核对');
  assert.match(await page.getByLabel(upload+' 申请渠道',{exact:true}).inputValue(),/^C\./);
  assert.match(await page.getByLabel(download+' 申请渠道',{exact:true}).inputValue(),/^B\./);
  assert.ok((await review.innerText()).includes('00000_B_A_GET_UCE2DN'));
  const plan = await result(await context.request.get('/api/workstation/versions/'+record.id+'/changes'));
  assert.deepEqual(plan.errors,[]);
  assert.deepEqual(plan.issues,[]);
  assert.deepEqual(plan.operations.filter(op => op.table === 'bpsftpconf').flatMap(op => op.keys).sort(),
    ['00000_A_B_SEND_UCE2UP','00000_B_A_GET_UCE2DN']);
  assert.deepEqual((await summary()).permissions, baseline.permissions, 'Preview must not alter permissions.');

  async function changeStatus(button, action, id = record.id) {
    const pending = page.waitForResponse(r => r.request().method() === 'POST' && r.url().endsWith('/'+id+'/'+action));
    await page.locator(button).click();
    await result(await pending);
  }
  await changeStatus('#mark-published','publish');
  publishedRecord = record.id;
  await page.locator('#revoke-published').waitFor();
  const live = await summary();
  const entry = id => live.entries.find(e => e.apsysid === id);
  assert.equal(entry(upload).fields['文本正则'], '^E2UP$');
  assert.equal(entry(upload).fields['营业时间'], '0700-2200');
  assert.equal(entry(download).fields['文件名称'], '浏览器纯自动下载核对');
  assert.equal(entry(download).sql.isforauto,'1');
  assert.deepEqual(live.forward.filter(e => [upload,download].includes(e.apsysid)).map(e => e.apsysid).sort(),[download,upload]);
  assert.deepEqual(live.permissions.filter(p => p.apsysid === upload).map(p => p.funcid).sort(),permissionIds);
  assert.ok(!live.permissions.some(p => p.apsysid === download));
  await page.goto('/#/interfaces', {waitUntil:'networkidle'});
  await page.locator('[data-interface-view="forward"]').click();
  const fileType = page.locator('#interface-type-filter');
  await fileType.fill('E2DN');
  await page.getByRole('option',{name:'E2DN',exact:true}).click();
  await page.locator('#interface-records tr').filter({hasText:'浏览器纯自动下载核对'}).waitFor();
  await page.locator('[data-interface-view="permissions"]').click();
  await fileType.fill('E2UP');
  await page.getByRole('option',{name:'E2UP',exact:true}).click();
  for (const id of permissionIds) await page.locator('#interface-records tr').filter({hasText:id}).waitFor();

  // The B is still published. Its own interface IDs must not block its inclusion in an SP.
  await page.goto('/#/merge', {waitUntil:'networkidle'});
  await page.locator('#merge-batches').getByRole('button').filter({hasText:batch}).click();
  await page.locator('#merge-chain input[data-version-id="'+record.id+'"]').check();
  await page.locator('#merge-version').fill('T-BPS_V02.0D_SP'+major);
  await page.locator('#merge-run').click();
  const registration = page.waitForResponse(r => r.request().method() === 'POST' && r.url().endsWith('/api/workstation/versions'));
  await page.locator('#merge-register').click();
  const formal = await result(await registration);
  const patch = await register('T-BPS_V02.0D_PTF'+major,'patch.sql',
    "UPDATE wttfileregexp SET fileregexp='^patch$' WHERE apsysid='UCE2UP';");
  for (const statusOnly of [formal,patch]) {
    await page.goto('/#/versions', {waitUntil:'networkidle'});
    await page.getByRole('button',{name:'查看版本 '+statusOnly.id,exact:true}).click();
    assert.equal(await page.locator('#mark-published').innerText(),'标记已发布');
    await changeStatus('#mark-published','publish',statusOnly.id);
    await page.locator('#revoke-published').waitFor();
    const marked = await summary();
    for (const key of ['entries','forward','permissions']) assert.deepEqual(marked[key],live[key],statusOnly.version+' changed '+key);
    await changeStatus('#revoke-published','revoke',statusOnly.id);
    const revoked = await summary();
    for (const key of ['entries','forward','permissions']) assert.deepEqual(revoked[key],live[key]);
  }
  await page.goto('/#/versions', {waitUntil:'networkidle'});
  await page.getByRole('button',{name:'查看版本 '+record.id,exact:true}).click();
  await page.locator('#revoke-published').waitFor();
  await changeStatus('#revoke-published','revoke');
  publishedRecord = null;
  const reverted = await summary();
  for (const key of ['entries','forward','permissions']) assert.deepEqual(reverted[key],baseline[key], 'Revoke must restore '+key);

  const second = await register(baseVersion+'.1', '02-clash.sql',
    "-- duplicate across two registered versions\nINSERT INTO wttfunction(funcid,funcgrpid,functype,entry) VALUES ('9651','91','4','CONFLICT上传');\n");
  await page.goto('/#/merge', {waitUntil:'networkidle'});
  await page.locator('#merge-batches').getByRole('button').filter({hasText:batch}).click();
  const voidAction = label => page.locator('#merge-chain').getByRole('button',{name:label+' '+second.version,exact:true});
  await voidAction('标记作废').click();
  await voidAction('恢复为未发布').waitFor();
  assert.equal(await page.locator('#merge-chain input[data-version-id="'+second.id+'"]').count(),0);
  const voided = await result(await context.request.get('/api/workstation/versions/'+second.id+'/changes'));
  assert.equal(voided.version.status,'voided');
  await voidAction('恢复为未发布').click();
  await page.locator('#merge-chain input[data-version-id="'+second.id+'"]').waitFor();
  for (const version of [record,second]) await page.locator('#merge-chain input[data-version-id="'+version.id+'"]').check();
  await page.locator('#merge-version').fill('T-BPS_V02.0D_SP'+major+'.1');
  const conflict = page.waitForResponse(r => r.request().method() === 'POST' && r.url().endsWith('/api/release/merge'));
  await page.locator('#merge-run').click();
  assert.equal((await conflict).status(),400);
  const messages = page.locator('#merge-problems');
  await messages.waitFor({state:'visible'});
  const message = await messages.innerText();
  for (const detail of [baseVersion,baseVersion+'.1','01-interfaces.sql','02-clash.sql','9651','wttfunction']) {
    assert.ok(message.includes(detail),message);
  }
  assert.equal(await page.locator('#merge-result').isVisible(),false);
  assert.deepEqual(errors,[]);
  console.log('Verified B publication, SP/PTF status-only publication and revocation, B void/restore and actual merge conflicts.');
} finally {
  try {
    if (publishedRecord) {
      const path = '/api/workstation/versions/' + publishedRecord;
      const plan = await (await context.request.get(path + '/changes')).json();
      if (plan.version.published) {
        const revoked = await context.request.post(path + '/revoke', {data:{revision:plan.revision}});
        assert.ok(revoked.ok(), await revoked.text());
      }
    }
  } finally { await browser.close(); }
}

// Browser regression for the disposable, local verification service.
import assert from 'node:assert/strict';
import { chromium } from 'playwright';

const browser = await chromium.launch({channel:'msedge'});
let context;
const publishedIds = [];
try {
  context = await browser.newContext({baseURL:'http://127.0.0.1:18081', viewport:{width:1440,height:950}});
  const page = await context.newPage();
  page.on('dialog', dialog => dialog.accept());
  const stamp = String(Date.now()).slice(-9);
  const no = 'M-202612-' + stamp, original = '2701', manual = '2702', imported = '2703';
  const tasks = '/api/workstation/tasks', versions = '/api/workstation/versions';
  async function json(response) {
    assert.ok(response.ok(), (await response.text()).slice(0, 900));
    return response.json();
  }
  await json(await context.request.post(tasks, {data:{taskNo:no, name:'任务批次提醒验证', batchNo:original}}));
  async function register(type, publish) {
    const version = 'T-BPS_V02.0D_' + type + stamp;
    const prepared = await json(await context.request.post('/api/release/prepare', {multipart:{
      version, batchNo:original, supplements:{name:'task.sql', mimeType:'text/plain', buffer:Buffer.from('SELECT 1;\n')},
    }}));
    const record = await json(await context.request.post(versions,{data:{token:prepared.token,taskNos:[no]}}));
    if (publish) {
      await json(await context.request.post(versions+'/'+record.id+'/publish',{data:{revision:record.revision}}));
      publishedIds.push(record.id);
    }
    return record;
  }
  const publishedB = await register('B',true), publishedPatch = await register('PTF',true), unpublished = await register('SP',false);
  const affected = [publishedB.id,publishedPatch.id].sort();
  async function checkWarnings(oldBatch,newBatch) {
    const result = await json(await context.request.get(tasks));
    const rows = result.taskBatchWarnings.filter(w => w.taskNo === no);
    assert.deepEqual(rows.map(w => w.versionId).sort(), affected);
    for (const w of rows) {
      assert.equal(w.previousBatchNo,oldBatch);
      assert.equal(w.newBatchNo,newBatch);
      assert.equal(w.versionBatchNo,original);
    }
    const panel = page.locator('#task-batch-warnings');
    await panel.waitFor({state:'visible'});
    const reminders = panel.getByRole('listitem').filter({hasText:no});
    await reminders.filter({hasText:newBatch}).first().waitFor();
    const text = (await reminders.allInnerTexts()).join('\n');
    for (const value of [oldBatch,newBatch,publishedB.version,publishedPatch.version]) assert.ok(text.includes(value),value);
    assert.ok(!text.includes(unpublished.version));
  }
  await page.goto('/#/tasks',{waitUntil:'networkidle'});
  await page.getByRole('button',{name:'编辑任务 '+no,exact:true}).click();
  await page.locator('#task-edit-batch').fill(manual);
  await page.locator('#task-edit-save').click();
  await page.locator('#task-batch-warnings').waitFor({state:'visible'});
  await checkWarnings(original,manual);
  await page.reload({waitUntil:'networkidle'});
  await checkWarnings(original,manual);
  await page.locator('#task-batch-warnings').getByRole('link',{name:'在版本发布清单中查看 '+publishedPatch.version,exact:true}).click();
  const linkedRow = page.locator('#version-records tr[aria-current="location"]');
  await linkedRow.waitFor();
  assert.equal(await linkedRow.getAttribute('data-version-id'),publishedPatch.id);
  await page.goto('/#/tasks',{waitUntil:'networkidle'});

  const sheet = await context.request.post('/api/workstation/export',{data:{
    fileName:'调整任务批次.xlsx',sheet:'任务',headers:['任务编号','批次'],rows:[[no,imported]],
  }});
  assert.ok(sheet.ok());
  const bar = page.locator('#task-bulk');
  await bar.getByRole('button',{name:'导入更新生产任务',exact:true}).click();
  const panel = bar.locator('div[aria-label="导入更新生产任务"]');
  await panel.locator('input[type=file]').setInputFiles({
    name:'调整任务批次.xlsx',mimeType:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',buffer:await sheet.body(),
  });
  await panel.getByRole('button',{name:/预览/}).click();
  const saved = page.waitForResponse(r=>r.url().endsWith(tasks+'/batch') && r.request().method()==='POST');
  await panel.getByRole('button',{name:'确认导入更新生产任务',exact:true}).click();
  await json(await saved);
  await checkWarnings(manual,imported);
  const registered = await json(await context.request.get(versions));
  assert.ok(registered.filter(v => affected.includes(v.id)).every(v => v.batchNo === original));

  for (const version of [publishedPatch,publishedB]) {
    await page.locator('#task-batch-warnings').getByRole('link',{name:'在版本发布清单中查看 '+version.version,exact:true}).click();
    await page.getByRole('checkbox',{name:'选择版本 '+version.version,exact:true}).check();
    await page.getByRole('button',{name:'批量修改版本',exact:true}).click();
    const edit = page.getByRole('form',{name:'批量修改版本',exact:true});
    await edit.getByRole('checkbox',{name:'修改投产批次'}).check();
    await edit.getByLabel('投产批次的新值').fill(imported);
    const [updated] = await Promise.all([
      page.waitForResponse(r=>r.url().endsWith(versions+'/batch') && r.request().method()==='PUT'),
      edit.getByRole('button',{name:'应用到 1 条',exact:true}).click(),
    ]);
    await json(updated);
    await edit.waitFor({state:'hidden'});
    await page.goto('/#/tasks',{waitUntil:'networkidle'});
    await page.locator('#task-batch-warnings').getByRole('link',{name:'在版本发布清单中查看 '+version.version,exact:true}).waitFor({state:'hidden'});
  }
  assert.equal((await json(await context.request.get(tasks))).taskBatchWarnings.filter(w => w.taskNo === no).length,0);
  assert.equal(await page.locator('#task-batch-warnings').getByRole('listitem').filter({hasText:no}).count(),0);
  console.log('Manual and XLSX batch changes, published version selection, persistent reminders and resolution verified.');
} finally {
  try {
    for (const id of publishedIds.reverse()) {
      const versions = await (await context.request.get('/api/workstation/versions')).json();
      const record = versions.find(v => v.id === id);
      if (record?.published) {
        const revoked = await context.request.post('/api/workstation/versions/'+id+'/revoke',{data:{revision:record.revision}});
        assert.ok(revoked.ok(), await revoked.text());
      }
    }
  } finally { await browser.close(); }
}

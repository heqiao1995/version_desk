import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import {chromium} from 'playwright';

// Runs against the isolated test service only; never registers versions.
const origin='http://127.0.0.1:18081';
const browser=await chromium.launch({channel:'msedge',headless:true});
const result={};
try {
  const page=await browser.newPage({viewport:{width:1440,height:1100}}),errors=[];
  page.on('pageerror',error=>errors.push(error.message));
  await page.goto(origin,{waitUntil:'networkidle'});
  const status=page.locator('#pack-status'),cancel=page.locator('#cancel-upload'),kind=page.locator('#preview-kind');
  assert.ok(await cancel.isHidden());

  // 1. Upload can be cancelled; the previous state is kept and no automatic retry starts.
  let release;const held=new Promise(resolve=>{release=resolve;});
  await page.route('**/api/release/prepare',async route=>{await held;await route.abort().catch(()=>{});});
  await page.locator('#version').fill('T-BPS_V02.0D_B30.1');
  await page.waitForFunction(()=>document.getElementById('module-name').textContent==='国内文本上下传');
  await page.locator('#batchNo').fill('27年1月独立批次');
  await page.locator('#code-file').setInputFiles('target/delivery-edit-check/input.zip');
  await cancel.waitFor({state:'visible'});
  await cancel.click();
  await status.filter({hasText:'已取消上传'}).waitFor();
  assert.ok(await cancel.isHidden());assert.equal(await kind.textContent(),'结构示意');
  assert.ok(await page.locator('#preview-package').isEnabled());
  release();await page.unroute('**/api/release/prepare');
  result.cancelUpload=true;

  // 2. A 410 on an edit forgets the expired result instead of still showing "已解析".
  await page.locator('#preview-package').click();
  await page.waitForFunction(()=>document.getElementById('preview-kind').textContent==='真实目录'&&!document.getElementById('preview-package').disabled);
  assert.ok((await page.locator('#code-files').textContent()).includes('已解析，可编辑'));
  await page.route('**/api/release/prepared/*/remove-files',route=>route.fulfill({status:410,contentType:'application/json',body:JSON.stringify({error:'已准备的版本包不存在或已过期，请重新生成'})}));
  await page.locator('#execution-inventory').evaluate(details=>details.open=true);
  await page.locator('#execution-inventory-files input[type=checkbox]').first().check();
  await page.locator('#delete-execution-files').click();
  await status.filter({hasText:'已过期'}).waitFor();
  assert.equal(await kind.textContent(),'结构示意');
  assert.equal(await page.locator('#preview-package').textContent(),'生成真实预览');
  assert.ok(!(await page.locator('#code-files').textContent()).includes('已解析'));
  assert.ok(await page.locator('#execution-inventory').isHidden());
  await page.unroute('**/api/release/prepared/*/remove-files');
  result.expiredResult=true;

  // 3. Switching module drops configuration files with a visible notice.
  const catalog=await (await page.request.get(origin+'/api/configuration/catalog?version=T-BPS_V02.0D_B30.1')).json();
  const spec=catalog.applicationFiles[0];
  await page.locator('#application-config-upload').setInputFiles({name:spec.uploadName,mimeType:'text/yaml',buffer:Buffer.from('a: 1\n')});
  assert.equal(await page.locator('#application-config-files .file-row').count(),1);
  const notice=page.locator('#configuration-reset-notice');assert.ok(await notice.isHidden());
  await page.locator('#version').fill('T-BPS_V02.0H_B30.1');
  await notice.filter({hasText:'已清除之前选择的 1 个参数配置文件'}).waitFor();
  assert.ok((await notice.textContent()).includes('DFILE')&&(await notice.textContent()).includes('OFILE'));
  assert.equal(await page.locator('#application-config-files .file-row').count(),0);
  result.moduleSwitchNotice=true;

  // 4. Navigating while another page load is running queues the load instead of dropping it.
  let interfacesRequested=0;
  await page.route('**/api/workstation/interfaces/*',async route=>{interfacesRequested++;await new Promise(r=>setTimeout(r,1500));await route.continue();});
  await page.evaluate(()=>{location.hash='#/interfaces';});
  await page.waitForFunction(()=>!document.getElementById('interfaces-workspace').hidden);
  await page.evaluate(()=>{location.hash='#/versions';});
  await page.locator('#version-list-note').filter({hasText:'暂无版本记录'}).waitFor({timeout:10000});
  assert.ok(interfacesRequested>=1);
  result.queuedNavigation=true;

  await page.setViewportSize({width:390,height:900});
  await page.evaluate(()=>{location.hash='#/pack';});
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  assert.equal((await (await page.request.get(origin+'/api/workstation/versions')).json()).length,0);
  assert.deepEqual(errors,[]);
  await page.screenshot({path:'target/batch3-frontend.png',fullPage:true});
  await fs.writeFile('target/batch3-frontend-result.json',JSON.stringify(result,null,2));
  console.log('Batch 3 frontend checks passed:',JSON.stringify(result));
} finally {await browser.close();}

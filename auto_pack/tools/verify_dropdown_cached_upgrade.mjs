import http from 'node:http';
import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import {chromium} from 'playwright';
const output=path.resolve('target/dropdown-cache-check');let legacy=true;const legacyRequests=[];
const proxy=http.createServer(async(request,response)=>{
  const url=new URL(request.url,'http://127.0.0.1:18081');
  if(legacy&&(url.pathname==='/'||/\.(js|css|html)$/.test(url.pathname))) {
    const name=url.pathname==='/'?'index.html':url.pathname.slice(1);
    try {
      const bytes=await fs.readFile(path.join(output,'legacy',name));legacyRequests.push(name);
      response.writeHead(200,{'Content-Type':name.endsWith('.js')?'application/javascript':name.endsWith('.css')?'text/css':'text/html','Cache-Control':name==='index.html'?'no-store':'public, max-age=31536000'});response.end(bytes);return;
    }catch(error){response.writeHead(500);response.end(error.message);return;}
  }
  const upstream=http.request({hostname:'127.0.0.1',port:8080,path:request.url,method:request.method,headers:{...request.headers,host:'127.0.0.1:8080'}},source=>{response.writeHead(source.statusCode,source.headers);source.pipe(response);});
  upstream.on('error',error=>{response.writeHead(502);response.end(error.message);});request.pipe(upstream);
});
await new Promise(resolve=>proxy.listen(18081,'127.0.0.1',resolve));
const browser=await chromium.launch({channel:'msedge',headless:true}),page=await browser.newPage({viewport:{width:1440,height:1080}}),errors=[];
page.on('pageerror',error=>errors.push(error.message));
try {
  await page.goto('http://127.0.0.1:18081/#/interfaces',{waitUntil:'networkidle'});
  await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);
  assert.ok(legacyRequests.includes('workstation-ui.js'));legacy=false;
  await page.reload({waitUntil:'networkidle'});
  await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);
  const before={systemOptions:await page.locator('#interface-system-filter option').count(),permissionFieldVisible:await page.locator('#interface-permission-group-field').isVisible()};
  assert.equal(before.systemOptions,1);assert.equal(before.permissionFieldVisible,true);
  await page.screenshot({path:path.join(output,'before.png')});console.log(JSON.stringify({reproducedScreenshot:true,before,waitingForFixedService:true}));
  const deadline=Date.now()+300000;
  while(true){try{await fs.access(path.join(output,'resume'));break;}catch{if(Date.now()>deadline)throw new Error('Timed out waiting for fixed service');await new Promise(resolve=>setTimeout(resolve,500));}}
  await page.reload({waitUntil:'networkidle'});
  await page.waitForFunction(()=>!document.getElementById('refresh-interfaces').disabled);
  const after={systemOptions:await page.locator('#interface-system-filter option').count()-1,codeOptions:await page.locator('#interface-code-filter option').count()-1,typeOptions:await page.locator('#interface-type-filter option').count()-1,permissionFieldVisible:await page.locator('#interface-permission-group-field').isVisible()};
  assert.deepEqual(after,{systemOptions:29,codeOptions:28,typeOptions:332,permissionFieldVisible:false});
  await page.locator('#interface-system-filter').selectOption('UCIF（统一客户信息管理组件）');
  await page.locator('#interface-code-filter').selectOption('UC');await page.locator('#interface-type-filter').fill('CAEC');
  await page.getByRole('option',{name:'CAEC',exact:true}).click();
  assert.equal(await page.locator('#interface-records tr').count(),1);assert.deepEqual(errors,[]);
  await page.screenshot({path:path.join(output,'after.png')});
  const result={reproducedScreenshot:true,before,after,ordinaryReloadFixedCachedSession:true,combinedSelectionVerified:true,pageErrors:errors};
  await fs.writeFile(path.join(output,'result.json'),JSON.stringify(result,null,2));console.log(JSON.stringify(result));
}finally{await browser.close();await new Promise(resolve=>proxy.close(resolve));}

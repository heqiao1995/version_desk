import Vue from '../vendor/vue-2.6.14.esm.js';
import { createWorkspaceView } from '../workspace-view.js';
import { buildPackagePreview } from '../app-core.js';

test('Vue 2.6.14 renders changed versions and frontend batches without stale preview values', async () => {
  expect(Vue.version).toBe('2.6.14');
  document.body.innerHTML = '<div id="version-details"></div><div id="package-tree"></div>';
  const view = createWorkspaceView();
  view.showVersion({ moduleName: '国内文本上下传', moduleCode: '02.0D', moduleEnglishName: 'DFILE', versionTypeName: '功能测试版本', versionType: 'B', versionNumber: '30.1', supplementNumber: '1' });
  view.update(buildPackagePreview('T-BPS_V02.0D_B30.1', '2611', true, 'DFILE'), true, []);
  await Vue.nextTick();
  expect(document.getElementById('module-name').textContent).toBe('国内文本上下传');
  expect(document.getElementById('package-tree').textContent).toContain('version_sql_2611.zip');
  expect(document.getElementById('package-tree').textContent).not.toContain('T-BPS_V02.0D_B30.1/');
  expect(document.getElementById('package-tree').textContent).not.toContain('.json');
  view.update(buildPackagePreview('T-BPS_V02.0D_B30.1', '26年12月独立', true, 'DFILE'), true, ['应用级配置/']);
  view.setBadge('识别中…');
  await Vue.nextTick();
  expect(document.getElementById('package-tree').textContent).toContain('version_sql_26_12.zip');
  expect(document.getElementById('package-tree').textContent).not.toContain('version_sql_2611.zip');
  expect(document.getElementById('package-tree').textContent).toContain('应用级配置/');
  expect(document.getElementById('parse-badge').textContent).toBe('识别中…');
  view.destroy();
});

test('actual delivery paths replace the schematic and only uploaded leaves can be selected', async () => {
  document.body.innerHTML = '<div id="version-details"></div><div id="package-tree"></div>';
  const select = jest.fn(), view = createWorkspaceView({ onSelectFile: select });
  const tree = [{ name:'exe',path:'exe',type:'directory',children:[
    { name:'20261205213010_T-BPS_OFILE_tsf.zip',path:'version/tsf.zip',type:'archive',children:[
      {name:'tbpso-application-cd',path:'version/tsf.zip!/tbpso-application-cd',type:'directory',children:[
        {name:'t20382-online-bootstrap.jar',path:'version/tsf.zip!/tbpso-application-cd/t20382-online-bootstrap.jar',type:'file',sourceName:'t20382-online-bootstrap.jar',children:[]},
      ]},
      {name:'tbpso-application-ol',path:'version/tsf.zip!/tbpso-application-ol',type:'directory',children:[
        {name:'t20382-online-bootstrap.jar',path:'version/tsf.zip!/tbpso-application-ol/t20382-online-bootstrap.jar',type:'file',sourceName:'t20382-online-bootstrap.jar',children:[]},
      ]},
    ]},
    {name:'install.sh',path:'version/install.sh',type:'file',sourceName:null,children:[]},
    {name:'<img src=x>.sql',path:'version/a.sql',type:'file',sourceName:'a.sql',children:[]},
  ]}];
  const preview = buildPackagePreview('T-BPS_V02.0H_B30.1','2612',true,'OFILE');
  view.update(preview,true,[],{tree});await Vue.nextTick();
  const box=document.getElementById('package-tree');expect(box.textContent).toContain('20261205213010_T-BPS_OFILE_tsf');expect(box.textContent).not.toContain('日期_时间');expect(box.querySelector('img')).toBeNull();
  const checks=[...box.querySelectorAll('input[type=checkbox]')];expect(checks.length).toBe(3);expect(checks.some(check=>check.dataset.sourceName==='install.sh')).toBe(false);
  checks[0].checked=true;checks[0].dispatchEvent(new Event('change'));expect(select).toHaveBeenCalledWith('t20382-online-bootstrap.jar',true);
  view.update(preview,true,[],{tree,selected:['t20382-online-bootstrap.jar'],busy:true});await Vue.nextTick();
  expect([...box.querySelectorAll('[data-source-name="t20382-online-bootstrap.jar"]')].every(check=>check.checked&&check.disabled)).toBe(true);
  view.update(preview,true,[]);await Vue.nextTick();expect(box.textContent).not.toContain('20261205213010');expect(box.textContent).toContain('version_sql_2612.zip');view.destroy();
});

"""Verify actual complete release samples and create user-facing per-module bundles."""
from pathlib import Path
from zipfile import ZipFile,ZIP_DEFLATED
from io import BytesIO
import hashlib,json,re,sys
from ooxml_namespaces import assert_compatibility_prefixes_bound
from verify_server_group_samples import cells

ROOT=Path(sys.argv[1]).resolve()
PROJECT=Path.cwd()
catalog=json.loads((PROJECT/'src/main/resources/templates/configuration/catalog.json').read_text(encoding='utf8'))
reports=json.loads((ROOT/'samples.json').read_text(encoding='utf8'))

def xlsx(content):
    with ZipFile(BytesIO(content)) as z:
        assert z.testzip() is None
        for name in z.namelist():
            if name.endswith('.xml'):assert_compatibility_prefixes_bound(z.read(name),name)
        return {name:z.read(name) for name in z.namelist()}

def values(content,number=1):
    with ZipFile(BytesIO(content)) as z:
        root,data=cells(z,f'xl/worksheets/sheet{number}.xml')
        return data

verified=[]
for report in reports:
    module=report['module'];directory=ROOT/module
    inspect=directory/'输入/应用级配置/参数客户化信息.xlsx.inspect.ndjson'
    if inspect.exists():inspect.replace(ROOT/'检查预览'/f'{module}-客户化信息.inspect.ndjson')
    source=directory/'输入/执行码.zip'
    with ZipFile(source) as z:source_files={Path(name).name:z.read(name) for name in z.namelist() if not name.endswith('/')}
    with ZipFile(ROOT/report['release']) as release:
        names=release.namelist();assert release.testzip() is None
        if 'packaging' in report:
            manifest=report['packaging'];prefix=''
            assert not any(n.lower().endswith('.json') for n in names)
        else:
            manifest_path=next(n for n in names if n.endswith('exe/release-info.json'))
            prefix=manifest_path[:-len('exe/release-info.json')]
            manifest=json.loads(release.read(manifest_path))
        assert manifest['batchNo']=='2612全量' and manifest['configuration']['environment']=='生产环境'
        assert manifest['batchFileName']==manifest['batchNo']
        assert manifest['configuration']['softwareVersion']==report['version']
        assert len(manifest['tsfModules'])==len(report['tsfComponents'])
        assert 'legacy_install_parameter' not in manifest['customerParameters']
        sql_bytes=release.read(prefix+'exe/script/version_sql_2612全量.zip')
        with ZipFile(BytesIO(sql_bytes)) as sql:
            for name in source_files:
                if name.endswith('.sql'):
                    path=next(path for path in sql.namelist() if path.endswith('/'+name));assert sql.read(path)==source_files[name]
            assert len([name for name in sql.namelist() if name.startswith('sqls/02_sql_ddl/') and name.endswith('.sql')])==2
            assert len([name for name in sql.namelist() if name.startswith('sqls/03_sql_dml/') and name.endswith('.sql')])==report['sqlFiles']-2
            install=sql.read('sqls/install.sh').decode('utf8')
            assert 'AUTOPACK_SQL_ROOT' not in install and 'printf' not in install and '"' not in install
            assert '-v record_id=${record_id}' in install and 'openssl enc -a -d' in install
            assert 'legacy_install_parameter' not in install
            assert install.count('gsql ')==report['sqlFiles']
            if module in ('DFILE','OFILE'):
                db_prefix='TBPSD_BATCH_GAUSS_' if module=='DFILE' else 'TBPSH_BATCH_GAUSS_'
                assert '${'+db_prefix+'PASSWORD}' in install
                assert '${'+db_prefix+'PASS}' not in install
        tsf_path=manifest.get('tsfArchive') or 'exe/tsf/tsf_'+report['version']+'.zip'
        with ZipFile(BytesIO(release.read(prefix+tsf_path))) as tsf:
            listing=next(name for name in tsf.namelist() if name.endswith('tsf-package-list.txt'))
            tsf_root=listing[:-len('tsf-package-list.txt')]
            for line in tsf.read(listing).decode('utf8').splitlines():
                file,digest=line.rsplit(':',1);data=tsf.read(tsf_root+file)
                assert hashlib.md5(data).hexdigest()==digest
                assert data==source_files[Path(file).name]
                if file.endswith('.jar'):
                    with ZipFile(BytesIO(data)) as jar:
                        klass=jar.read('demo/AutoPackDemo.class');assert klass[:4]==b'\xca\xfe\xba\xbe' and int.from_bytes(klass[6:8],'big')==52
                        assert 'Main-Class: demo.AutoPackDemo' in jar.read('META-INF/MANIFEST.MF').decode()
        for name in names:
            if name.endswith('.xlsx'):xlsx(release.read(name))
            if 'exe/param/' in name and name.endswith('.zip'):
                with ZipFile(BytesIO(release.read(name))) as inner:
                    for path in inner.namelist():
                        if path.endswith('.xlsx'):xlsx(inner.read(path))
        flow_path=prefix+manifest['deployFlowWorkbook']
        with ZipFile(BytesIO(release.read(flow_path))) as flow,ZipFile(PROJECT/f'src/main/resources/templates/deployflow/{module}.xlsx') as template:
            for number in [1,5,6]:assert flow.read(f'xl/worksheets/sheet{number}.xml')==template.read(f'xl/worksheets/sheet{number}.xml')
        report_data=manifest['deployFlowValidation'];assert not report_data['errors']
        assert len(report_data['suggestions'])==(1 if module.startswith('FILEG') else 0)
        group_path=prefix+manifest['serverGroupWorkbook'];groups=release.read(group_path)
        group_cells=values(groups,2);group_names={v for k,v in group_cells.items() if k.startswith('C') and k!='C1'}
        flow_cells=values(release.read(flow_path),4)
        assert all(v in group_names for k,v in flow_cells.items() if k.startswith('B') and k!='B1')
        assert len(group_names)==(8 if module.startswith('FILEG') else 10)
        variable_cells=values(groups,4)
        db_expected=set((('TBPSD_BATCH_GAUSS_' if module=='DFILE' else 'TBPSH_BATCH_GAUSS_')+key for key in ['HOST','PORT','SID','USER','PASSWORD'])) if module in ('DFILE','OFILE') else set((('gd_' if module=='FILEGD' else 'go_')+key for key in ['dbhost','db_port','dbname','db_user','db_passwd']))
        for group in [name for name in group_names if name.endswith(('_指令服务器','_备份服务器'))]:
            keys={v for k,v in variable_cells.items() if k.startswith('D') and variable_cells.get('C'+k[1:])==group}
            database=[key for key in keys if key.startswith(('TBPSD_BATCH_GAUSS_','TBPSH_BATCH_GAUSS_','gd_db','go_db'))]
            assert len(database)==5,(module,group,database)
            assert set(database)==db_expected,(module,group,database)
        customer_cells=values(release.read(prefix+manifest['parameterWorkbook']),2)
        assert db_expected.issubset(set(customer_cells.values()))
        assert not any(value in ['TBPSD_BATCH_GAUSS_PASS','TBPSH_BATCH_GAUSS_PASS'] for value in customer_cells.values())
        for key,value in customer_cells.items():
            if key.startswith('C') and value in db_expected and any(token in value.lower() for token in ['password','passwd']):
                assert customer_cells['E'+key[1:]]=='是'
                assert '密码' in customer_cells['F'+key[1:]]
        for spec in catalog[module]['applicationFiles']:
            package=next(name for name in names if name.endswith('参数客户化模板-应用级.zip'))
            with ZipFile(BytesIO(release.read(package))) as app:
                assert app.read(spec['archivePath'])==(directory/'输入/应用级配置'/spec['uploadName']).read_bytes()
                assert app.read('参数客户化信息.xlsx')==(directory/'输入/应用级配置/参数客户化信息.xlsx').read_bytes()
                rows=values(app.read('应用级配置参数信息.xlsx'))
                assert all(v=='生产环境' for k,v in rows.items() if k.startswith('I') and k!='I1')
                assert all(v==manifest['batchNo'] for k,v in rows.items() if k.startswith('F') and k!='F1')
                assert all(v==report['version'] for k,v in rows.items() if k.startswith('G') and k!='G1')
        for spec in catalog[module]['fileFiles']:
            short_name=spec.get('publicationConfigName',spec['configName'])
            assert not short_name.lower().endswith('.xml')
            release_sheet=next(name for name in names if f'/文件级配置/T-BPS+{spec["node"]}+文件级配置参数批量发布信息_' in name)
            published=values(release.read(release_sheet))
            assert short_name in [v for k,v in published.items() if k.startswith('A') and k!='A1']
            package=next(name for name in names if f'/文件级配置/T-BPS+nm+{spec["node"]}_' in name and name.endswith('.zip'))
            with ZipFile(BytesIO(release.read(package))) as file:
                assert file.read(spec['archivePath'])==(directory/'输入/文件级配置'/spec['uploadName']).read_bytes()
                rows=values(file.read(next(name for name in file.namelist() if name.endswith('.xlsx'))))
                assert short_name in [v for k,v in rows.items() if k.startswith('A') and k!='A1']
                assert all(v==manifest['batchNo'] for k,v in rows.items() if k.startswith('G') and k!='G1')
                assert all(v==report['version'] for k,v in rows.items() if k.startswith('H') and k!='H1')
        if module.startswith('FILEG'):assert not any('/文件级配置/' in name for name in names)
    result={**report,'verified':True,'moduleBundle':module+'_完整样例.zip'}
    verified.append(result)
    (directory/'检查结果.json').write_text(json.dumps({'verified':True,'sqlClassification':True,'tsfMd5':True,'jarJava8':True,'rawConfigurationsPreserved':True,'fixedFlowSheetsPreserved':True,'groupsJoined':True,'databaseFiveParameters':True,'flowSuggestions':report['flowValidation']['suggestions']},ensure_ascii=False,indent=2),encoding='utf8')
    with ZipFile(ROOT/result['moduleBundle'],'w',ZIP_DEFLATED) as bundle:
        for file in sorted(directory.rglob('*')):
            if file.is_file() and not file.name.endswith('.ndjson'):bundle.write(file,Path(module)/file.relative_to(directory))
    print(module+': complete release verified; module bundle created.')
(ROOT/'verification.json').write_text(json.dumps(verified,ensure_ascii=False,indent=2),encoding='utf8')
readme=['# 四模块完整样例','','每个模块包含输入文件、真实接口生成的完整版本包、展开审核目录和检查结果。所有参数均为演示值，JAR 为最小 Java 8 演示制品，不是业务应用。','',
        '统一批次：2612全量；页面环境：T3；参数配置环境：生产环境；配置版本号：v2612.1.0。','',
        '| 模块 | SQL | TSF组件 | 两节点YML | 两节点XML | 下载 |','|---|---:|---:|---:|---:|---|']
for report in verified:
    readme.append(f'| {report["module"]} {report["name"]} | {report["sqlFiles"]} | {len(report["tsfComponents"])} | {report["applicationFiles"]} | {report["xmlFiles"]} | [{report["moduleBundle"]}]({report["moduleBundle"]}) |')
readme.extend(['','每份均演示 SQL 分类、重新生成 install.sh、普通/加密参数、备份及回退参数、两机房建目录、四台批量服务器、成对脚本及无回退脚本、客户化参数表、服务器分组、自动流程编排和全部组件配置。文本模块还含独立启停服务器；网关保留停服映射待完善提示。','',
               '前端复现：填写各模块 README 中的版本信息；上传“输入/执行码.zip”；文件级入口一次选择“输入/文件级配置”下全部 XML（网关无此项）；应用级入口一次选择“输入/应用级配置”下全部 YML 和客户化 XLSX；填写配置版本号，点击打包。',''])
(ROOT/'README.md').write_text('\n'.join(readme),encoding='utf8')
with ZipFile(ROOT/'四模块_完整样例合集.zip','w',ZIP_DEFLATED) as bundle:
    bundle.write(ROOT/'README.md','README.md')
    for report in verified:bundle.write(ROOT/report['moduleBundle'],report['moduleBundle'])
print('Bundle:',ROOT/'四模块_完整样例合集.zip')

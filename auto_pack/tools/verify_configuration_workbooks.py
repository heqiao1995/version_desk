"""Check actual browser downloads, preserve-upload bytes, and stage generated metadata for rendering."""
from pathlib import Path
from io import BytesIO
from zipfile import ZipFile,ZIP_DEFLATED
import json
import re
from ooxml_namespaces import assert_compatibility_prefixes_bound
from verify_server_group_samples import cells

import sys
ROOT=Path(sys.argv[1]) if len(sys.argv)>1 else Path('examples/generated/20261118_configuration')
INPUT=Path('target/configuration-browser-inputs')
catalog=json.loads(Path('src/main/resources/templates/configuration/catalog.json').read_text(encoding='utf8'))
verification=json.loads((ROOT/'browser-verification.json').read_text(encoding='utf8'))
results=[]
for report in verification['results']:
    module=report['module'];component=report['component'];review=ROOT/'review'/module;review.mkdir(parents=True,exist_ok=True)
    selected=report.get('components',[component])
    staged=[]
    with ZipFile(ROOT/report['file']) as release:
        names=release.namelist()
        parameter=[name for name in names if 'exe/param/参数配置/' in name and not name.endswith('/')]
        appzip=next(name for name in parameter if name.endswith('参数客户化模板-应用级.zip'))
        with ZipFile(BytesIO(release.read(appzip))) as application:
            assert application.read('参数客户化信息.xlsx')==(INPUT/'customization.xlsx').read_bytes()
            for spec in catalog[module]['applicationFiles']:
                if spec['componentCode'] in selected:
                    assert application.read(spec['archivePath'])==(INPUT/f"node-{spec['node']}.yml").read_bytes()
            target=review/'application-info.xlsx';target.write_bytes(application.read('应用级配置参数信息.xlsx'));staged.append((target,9,8))
        for node in ['fj','fk']:
            path=next(name for name in parameter if f'/应用级配置/T-BPS+{node}+生产环境+' in name and name.endswith('.xlsx'))
            target=review/f'application-release-{node}.xlsx';target.write_bytes(release.read(path));staged.append((target,8,7))
            if report['fileLevel']:
                path=next(name for name in parameter if f'/文件级配置/T-BPS+nm+{node}_' in name and name.endswith('.zip'))
                with ZipFile(BytesIO(release.read(path))) as file:
                    specs=[spec for spec in catalog[module]['fileFiles'] if spec['componentCode'] in selected and spec['node']==node]
                    assert len([name for name in file.namelist() if name.endswith('.xml')])==len(specs)
                    for spec in specs:assert file.read(spec['archivePath'])==(INPUT/f'node-{node}.xml').read_bytes()
                    info=next(name for name in file.namelist() if name.endswith('.xlsx'))
                    target=review/f'file-info-{node}.xlsx';target.write_bytes(file.read(info));staged.append((target,10,9))
                path=next(name for name in parameter if f'/文件级配置/T-BPS+{node}+' in name and name.endswith('.xlsx'))
                target=review/f'file-release-{node}.xlsx';target.write_bytes(release.read(path));staged.append((target,7,5))
        assert len(parameter)==(7 if report['fileLevel'] else 3)
        if not report['fileLevel']:assert not any('/文件级配置/' in name for name in names)
        manifest=json.loads(release.read(next(name for name in names if name.endswith('exe/release-info.json'))))
        expected_batch=report.get('batch','2612全量')
        assert manifest['batchNo']==expected_batch
        independent=re.fullmatch(r'([0-9]{2})年(0?[1-9]|1[0-2])月独立(?:批次)?',expected_batch.strip())
        expected_sql_batch=independent[1]+'_'+str(int(independent[2])) if independent else expected_batch
        assert any(name.endswith('exe/script/version_sql_'+expected_sql_batch+'.zip') for name in names)
        assert manifest['environment']=='T3' and manifest['configuration']['environment']=='生产环境'
        assert manifest['configuration']['softwareVersion']==manifest['version']['version']
        assert not any('/tsf/tsf_' in name and name.endswith('.zip') for name in names)
    for path,width,environment_column in staged:
        with ZipFile(path) as archive:
            for name in archive.namelist():
                if name.endswith('.xml'):assert_compatibility_prefixes_bound(archive.read(name),str(path)+'!'+name)
            sheet,values=cells(archive,'xl/worksheets/sheet1.xml')
            info_batch_column='G' if path.name.startswith('file-info') else 'F' if path.name=='application-info.xlsx' else None
            info_version_column='H' if path.name.startswith('file-info') else 'G' if path.name=='application-info.xlsx' else None
            for row in sheet.findall('{*}sheetData/{*}row'):
                number=int(row.get('r'))
                if number==1:continue
                assert values.get(chr(65+environment_column)+str(number))=='生产环境'
                assert values.get('B'+str(number))=='v2612.1.0'
                if info_batch_column:
                    assert values.get(info_batch_column+str(number))==expected_batch
                    assert values.get(info_version_column+str(number))=='T-BPS_V'+report['code']+'_B30.1'
        (path.with_suffix('.render.json')).write_text(json.dumps({'lastColumn':chr(64+width)},ensure_ascii=False),encoding='utf8')
    results.append({'module':module,'workbooks':len(staged),'rawUploadsPreserved':True,'productionMetadata':True,'officeNamespacesValidated':True})
(ROOT/'workbook-verification.json').write_text(json.dumps(results,ensure_ascii=False,indent=2),encoding='utf8')
with ZipFile(ROOT/'四模块_参数配置版本样例.zip','w',ZIP_DEFLATED) as bundle:
    for report in verification['results']:bundle.write(ROOT/report['file'],report['file'])
print('Verified original XML/YML/customer bytes, production metadata, complete software versions and Office namespaces.')

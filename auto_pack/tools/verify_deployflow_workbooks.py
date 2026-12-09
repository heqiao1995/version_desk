"""Inspect actual browser downloads and stage the exported XLSX files for visual review."""
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED
from io import BytesIO
import json
import xml.etree.ElementTree as E
from ooxml_namespaces import assert_compatibility_prefixes_bound
from verify_server_group_samples import cells

root = Path('examples/generated/20261118_deployflow')
reports = []
for release in sorted(root.glob('T-BPS_V*.zip')):
    with ZipFile(release) as archive:
        paths = archive.namelist()
        manifest = json.loads(archive.read(next(p for p in paths if p.endswith('exe/release-info.json'))))
        module = manifest['version']['moduleEnglishName']
        flow_path = next(p for p in paths if 'exe/deployflow/' in p and p.endswith('.xlsx'))
        server_path = next(p for p in paths if 'reldoc/脚本服务器分组__' in p)
        review = root/'review'/module
        review.mkdir(parents=True, exist_ok=True)
        (review/'flow.xlsx').write_bytes(archive.read(flow_path))
        (review/'server-groups.xlsx').write_bytes(archive.read(server_path))
        for filename, template in [('flow.xlsx',f'templates/deployflow/{module}.xlsx'),('server-groups.xlsx',f'templates/server-groups/{module}.xlsx')]:
            with ZipFile(review/filename) as workbook, ZipFile(Path('src/main/resources')/template) as reference:
                assert workbook.testzip() is None
                for name in workbook.namelist():
                    if name.endswith('.xml'): assert_compatibility_prefixes_bound(workbook.read(name),str(review/filename)+'!'+name)
                fixed = [1,5,6] if filename=='flow.xlsx' else [1]
                for sheet in fixed:
                    part=f'xl/worksheets/sheet{sheet}.xml'
                    assert workbook.read(part)==reference.read(part),part
                assert workbook.read('xl/styles.xml')==reference.read('xl/styles.xml')
                if filename=='flow.xlsx':
                    _,stages=cells(workbook,'xl/worksheets/sheet2.xml')
                    _,jobs=cells(workbook,'xl/worksheets/sheet3.xml')
                    _,scripts=cells(workbook,'xl/worksheets/sheet4.xml')
                    stages_set={v for k,v in stages.items() if k.startswith('B') and k!='B1'}
                    used={v for k,v in jobs.items() if k.startswith('A') and k!='A1'}
                    assert stages_set==used
        report=manifest['deployFlowValidation']
        assert report['packAllowed'] and not report['errors'],report
        reports.append({'module':module,'flowPath':flow_path,'fixedSheetsAndStylesPreserved':True,'officeNamespacesValid':True,'rules':report})
with ZipFile(root/'manual-advisory.zip') as archive:
    flow_path=next(p for p in archive.namelist() if '/deployflow/' in p and p.endswith('.xlsx'))
    assert archive.read(flow_path)==Path('target/deployflow-browser-inputs/broken.xlsx').read_bytes()
(root/'workbook-verification.json').write_text(json.dumps(reports,ensure_ascii=False,indent=2),encoding='utf8')
with ZipFile(root/'四模块_流程编排完整版本样例.zip','w',ZIP_DEFLATED) as bundle:
    for release in sorted(root.glob('T-BPS_V*.zip')):bundle.write(release,release.name)
print('Verified four releases, fixed sheets/styles, Office namespaces, phase references and original manual bytes.')

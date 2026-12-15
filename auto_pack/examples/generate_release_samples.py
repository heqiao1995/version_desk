"""Generate and verify four complete releases through the multipart upload API.

Requires Python 3.10+, JDK and the built backend JAR. Demo JARs only print labels.
"""
import argparse
import base64
from datetime import datetime
import io
import json
from pathlib import Path
import shutil
import urllib.error
import urllib.request
import uuid
import zipfile
import xml.etree.ElementTree as ET

from generate_samples import PROJECT, PRODUCTS, compile_demo, create_request, local_service, save_json, archive_entries


def multipart(version, batch, environment, archive):
    boundary = 'auto-pack-' + uuid.uuid4().hex
    parts = []
    for name, value in {'version': version, 'batchNo': batch, 'environment': environment}.items():
        parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n').encode('utf-8'))
    parts.extend([(f'--{boundary}\r\nContent-Disposition: form-data; name="executionArchive"; filename="execution.zip"\r\nContent-Type: application/zip\r\n\r\n').encode(),
                  archive, f'\r\n--{boundary}--\r\n'.encode()])
    return b''.join(parts), 'multipart/form-data; boundary=' + boundary


def generate(url, output, requests):
    reports = []
    for product, directory, request, runs in requests:
        batch, environment = '26年12月独立', 'T3'
        source_bytes = io.BytesIO()
        with zipfile.ZipFile(source_bytes, 'w', zipfile.ZIP_DEFLATED) as source:
            for item in request['sqlFiles'] + request['customScripts']:
                source.writestr('uploaded/' + item['name'], item['content'].encode('utf-8'))
            source.writestr('uploaded/install.sh', b'echo OBSOLETE_INSTALL_SCRIPT\n')
            for name, value in request['tsfModuleFiles'].items():
                source.writestr('uploaded/lib/' + name, base64.b64decode(value))
        archive = source_bytes.getvalue()
        (directory / 'input-execution.zip').write_bytes(archive)
        payload, content_type = multipart(request['version'], batch, environment, archive)
        http_request = urllib.request.Request(url + '/api/release/pack', data=payload,
                                              headers={'Content-Type': content_type, 'Accept': 'application/zip, application/json'})
        with urllib.request.urlopen(http_request, timeout=60) as response:
            assert response.status == 200
            assert response.headers.get_content_type() == 'application/zip'
            assert request['version'] + '.zip' in response.headers['Content-Disposition']
            content = response.read()
        filename = request['version'] + '.zip'
        (directory / filename).write_bytes(content)
        entries = archive_entries(content)
        root = request['version'] + '/'
        workbook_path = root + 'reldoc/环境参数_T-BPS_' + product['suffix'] + '_' + environment + '_红字客户化.xlsx'
        expected = {root, root + 'exe/', root + 'exe/script/', root + 'exe/tsf/', root + 'reldoc/', workbook_path,
                    root + 'exe/release-info.json', root + 'exe/script/version_sql_' + batch + '.zip',
                    root + 'exe/tsf/tsf_' + request['version'] + '.zip'}
        assert set(entries) == expected
        with zipfile.ZipFile(io.BytesIO(content)) as release:
            assert release.getinfo(root + 'reldoc/').is_dir()
        workbook = archive_entries(entries[workbook_path])
        sheet = ET.fromstring(workbook['xl/worksheets/sheet2.xml'])
        namespaces = {'m': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
        values = {cell.get('r'): ''.join(cell.itertext()) for cell in sheet.findall('m:sheetData/m:row/m:c', namespaces)}
        parameter_keys = [value for reference, value in values.items() if reference.startswith('C') and reference != 'C1']
        assert 'record_id' in parameter_keys and 'ftp_password' in parameter_keys
        for reference, value in values.items():
            if reference.startswith('D') and reference != 'D1': assert value == ''
            if reference.startswith('C') and value == 'ftp_password': assert values['E' + reference[1:]] == '是'
        sql = archive_entries(entries[root + 'exe/script/version_sql_' + batch + '.zip'])
        assert 'sqls/02_sql_ddl/001_create_demo_table.sql' in sql
        assert 'sqls/03_sql_dml/002_insert_demo_data.sql' in sql
        install = sql['sqls/install.sh'].decode('utf-8')
        assert 'OBSOLETE_INSTALL_SCRIPT' not in install
        assert '-v record_id=${record_id}' in install
        assert 'AUTOPACK_SQL_ROOT' not in install and 'printf' not in install and '"' not in install
        tsf = archive_entries(entries[root + 'exe/tsf/tsf_' + request['version'] + '.zip'])
        assert len(tsf) == len(product['modules']) + 1
        for _, folder, artifact, _ in product['modules']:
            name = next(name for name in tsf if name.endswith('/' + folder + '/' + artifact))
            assert tsf[name] == base64.b64decode(request['tsfModuleFiles'][artifact])
        manifest = json.loads(entries[root + 'exe/release-info.json'])
        assert manifest['batchNo'] == batch and manifest['environment'] == environment
        assert manifest['tsfModules'] == request['tsfModules']
        save_json(directory / 'release-fields.json', {'version': request['version'], 'batchNo': batch, 'environment': environment})
        # All archive entries were validated above; materialize a reviewable preview.
        for name, value in entries.items():
            target = directory / 'unpacked' / name
            if name.endswith('/'):
                target.mkdir(parents=True, exist_ok=True)
            else:
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(value)
        report = {'module': product['code'], 'status': 200, 'verified': True, 'fileName': filename,
                  'entries': list(entries), 'tsfModules': manifest['tsfModules'], 'customerParameters': parameter_keys, 'demoJarRuns': runs}
        save_json(directory / 'verification.json', report)
        reports.append(report)
        print(product['code'] + ': mixed ZIP -> version release verified', flush=True)
    save_json(output / 'verification.json', reports)
    lines = ['# 完整版本交付包样例', '', '通过 POST /api/release/pack 上传混合执行码 ZIP 生成；批次为 26年12月独立，环境为 T3。', '',
             'JAR 为可执行演示程序，SQL 未执行；reldoc 中自动生成本次客户化参数表，VALUE 留空。上传的 install.sh 被系统重新生成。', '',
             '| 模块 | 上传文件 | 完整交付包 | 客户化参数表 |', '|---|---|---|---|']
    for item in reports:
        code = item['module']
        root = item['fileName'][:-4]
        workbook = next(path for path in item['entries'] if path.endswith('.xlsx'))
        lines.append(f"| {code} | [混合执行码 ZIP]({code}/input-execution.zip) | [完整版本 ZIP]({code}/{item['fileName']}) | [参数表]({code}/unpacked/{workbook}) |")
    (output / 'README.md').write_text('\n'.join(lines) + '\n', encoding='utf-8')
    return reports


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=PROJECT / 'examples/generated' / ('release_' + datetime.now().strftime('%Y%m%d_%H%M%S')))
    parser.add_argument('--base-url')
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    java = shutil.which('java')
    if not java:
        raise RuntimeError('java is required')
    classes = compile_demo(output)
    requests = []
    for product in PRODUCTS:
        directory = output / product['code']
        directory.mkdir()
        request, runs = create_request(product, directory, classes, java, 'BATCH_DEMO')
        requests.append((product, directory, request, runs))
    if args.base_url:
        generate(args.base_url.rstrip('/'), output, requests)
    else:
        with local_service(output, java, PROJECT / 'target/versiondesk-1.0.0-SNAPSHOT.jar') as url:
            generate(url, output, requests)
    print('Output:', output, flush=True)


if __name__ == '__main__':
    main()

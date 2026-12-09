"""Check the four exported server-group review workbooks without editing them."""
from copy import deepcopy
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as E
from zipfile import ZipFile, ZIP_DEFLATED
from ooxml_namespaces import assert_compatibility_prefixes_bound

NS = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'
N = {'m': NS}


def cells(archive, sheet_name):
    strings = []
    if 'xl/sharedStrings.xml' in archive.namelist():
        strings = [''.join(node.itertext()) for node in E.fromstring(archive.read('xl/sharedStrings.xml'))]
    root = E.fromstring(archive.read(sheet_name))
    result = {}
    for cell in root.findall('.//m:c', N):
        value = cell.find('m:v', N)
        value = value.text if value is not None else ''
        if cell.get('t') == 's': value = strings[int(value)]
        elif cell.get('t') == 'inlineStr': value = ''.join(cell.find('m:is', N).itertext())
        result[cell.get('r')] = value or ''
    return root, result


def normalize_instruction(archive):
    root, values = cells(archive, 'xl/worksheets/sheet1.xml')
    styles = E.fromstring(archive.read('xl/styles.xml'))
    effective_styles = {}
    for cell in root.findall('.//m:c', N):
        xf = deepcopy(styles.find('m:cellXfs', N)[int(cell.get('s', '0'))])
        resolved = {}
        for collection, field in [('fonts','fontId'),('fills','fillId'),('borders','borderId')]:
            resolved[field] = E.tostring(styles.find('m:' + collection, N)[int(xf.get(field,'0'))], encoding='unicode')
            xf.attrib.pop(field, None)
        resolved['xf'] = E.tostring(xf, encoding='unicode')
        effective_styles[cell.get('r')] = resolved
        cell.attrib.pop('s', None)
        cell.attrib.pop('t', None)
        for child in list(cell): cell.remove(child)
        cell.set('value', values[cell.get('r')])
    for phonetic in root.findall('m:phoneticPr', N):
        font = styles.find('m:fonts', N)[int(phonetic.get('fontId'))]
        effective_styles['phonetic'] = E.tostring(font, encoding='unicode')
        phonetic.attrib.pop('fontId', None)
    return E.tostring(root, encoding='unicode'), effective_styles


def main():
    directory, reference = map(Path, sys.argv[1:3])
    with ZipFile(reference) as source:
        expected_instruction = normalize_instruction(source)
    reports = json.loads((directory / 'verification.json').read_text(encoding='utf-8'))
    validated = []
    for report in reports:
        module = directory / report['module']
        path = module / report['fileName']
        model = json.loads((module / 'sample-model.json').read_text(encoding='utf-8'))
        assert re.fullmatch(r'脚本服务器分组__T-BPS_(D-FILE|O-FILE|国内网关|海外网关)_\d{6}_\d{6}\.xlsx', path.name)
        with ZipFile(path) as archive:
            assert archive.testzip() is None
            for name in archive.namelist():
                if name.endswith('.xml'):
                    assert_compatibility_prefixes_bound(archive.read(name),path.name + '!' + name)
            assert normalize_instruction(archive) == expected_instruction, 'Reference instructions changed'
            for sheet_number, key, width in [(2,'sheet2',10),(3,'sheet3',4),(4,'sheet4',4)]:
                sheet, values = cells(archive, f'xl/worksheets/sheet{sheet_number}.xml')
                rows = model[key]
                assert len(sheet.findall('m:sheetData/m:row', N)) == len(rows) + 1
                for i, row in enumerate(rows, 2):
                    for j in range(width):
                        assert values.get(chr(65+j)+str(i),'') == str(row[j])
                assert not sheet.findall('.//m:f',N)
            groups = set(row[2] for row in model['sheet2'])
            assert groups == set(row[2] for row in model['sheet3'])
            has_lifecycle_servers = report['moduleEnglishName'] in ['DFILE','OFILE'] and report['hasTsf']
            assert report['hasLifecycleServers'] == has_lifecycle_servers
            assert len(groups) == (10 if has_lifecycle_servers else 8)
            assert len(model['sheet2']) == (14 if has_lifecycle_servers else 12)
            assert len(set(row[2] for row in model['sheet3'])) == len(model['sheet3'])
            assert all(row[3] == 'XXX.XXX.XXX.XXX' for row in model['sheet3'])
            assert all(row[2] in groups for row in model['sheet4'])
            assert len(set((row[2], row[3]) for row in model['sheet4'])) == len(model['sheet4'])
            database_parameters = {key.lower() for key in report['databaseParameters']}
            assert len(database_parameters) == 5
            for group in groups:
                script_names = set()
                for row in model['sheet2']:
                    if row[2] != group: continue
                    for command in [row[6],row[7]]:
                        match = re.fullmatch(r'sh ([A-Za-z0-9_.-]+\.sh)',command)
                        if match: script_names.add(match.group(1))
                expected_keys = set()
                for script_name in script_names:
                    content = (module / 'sample-scripts' / script_name).read_text(encoding='utf-8')
                    expected_keys.update(key.lower() for key in re.findall(r'\$\{([A-Za-z_][A-Za-z0-9_]*)\}',content))
                actual_keys = {row[3].lower() for row in model['sheet4'] if row[2] == group}
                assert actual_keys & database_parameters == expected_keys & database_parameters
            for suffix in ['_指令服务器','_备份服务器']:
                group = next(group for group in groups if group.endswith(suffix))
                assert database_parameters <= {row[3].lower() for row in model['sheet4'] if row[2]==group}
            assert any(row[3] == 'ftp_host' for row in model['sheet4'])
            assert any(row[3] == 'ftp_port' for row in model['sheet4'])
            assert any(row[3] == 'ftp_password' for row in model['sheet4'])
            assert any(row[3] == 'batch_ftp_password' for row in model['sheet4'])
            assert all(row[7] == '#echo' for row in model['sheet2'] if row[6] in ['sh pre_install.sh','sh mkdir_share.sh','sh post_install.sh'])
            assert sum(row[2].endswith('_备份服务器') for row in model['sheet2']) == 1
            assert sum('建目录服务器' in row[2] for row in model['sheet2']) == 2
            pending = [row for row in model['sheet2'] if '【待提供' in row[6]]
            assert len(pending) == 0
            assert report['pendingCommands'] == []
            lifecycle_groups = {group for group in groups if group.endswith(('_停服服务器','_启服服务器'))}
            if has_lifecycle_servers:
                assert len(lifecycle_groups) == 2
                stop = next(row for row in model['sheet2'] if row[2].endswith('_停服服务器'))
                start = next(row for row in model['sheet2'] if row[2].endswith('_启服服务器'))
                stop_command = 'cd /appuser/batch-dbse/ap/encrypt\necho -e "1" | ./support.sh'
                start_command = 'cd /appuser/batch-dbse/ap/encrypt\n./encryption.sh\necho -e "2" | ./support.sh'
                start_rollback = 'cd /appuser/batch-dbse/ap/encrypt\necho -e "2" | ./support.sh'
                assert stop[6] == stop_command and stop[7] == stop_command
                assert start[6] == start_command and start[7] == start_rollback
                assert report['pendingCommands'] == []
            else:
                assert not lifecycle_groups
                assert report['lifecycleMode'] == 'sql-stop-auto-start'
                assert not any(row[2].endswith(('_停服服务器','_启服服务器')) for row in model['sheet3'] + model['sheet4'])
            group_module_name = {'DFILE':'D-FILE','OFILE':'O-FILE','FILEGD':'国内网关','FILEGO':'海外网关'}[report['moduleEnglishName']]
            assert report['serverGroupModuleName'] == group_module_name
            assert all(row[2].startswith('T-BPS_' + group_module_name + '_')
                       for row in model['sheet2'] + model['sheet3'] + model['sheet4'])
        validated.append({'fileName':path.name,'verified':True,'instructionTemplatePreserved':True,
                          'groupJoinVerified':True,'scriptPairingVerified':True,'databaseReferencesMappedToExecutingGroups':True,'officeCompatibilityNamespacesValidated':True})
        print(report['module'] + ': exported rows, instructions/styles, group joins, database reference routing and rollback markers verified')
    (directory / 'export-verification.json').write_text(json.dumps(validated,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    bundle = directory / ('脚本服务器分组_四模块_T3_' + reports[0]['fileName'].split('_')[-2] + '_' + reports[0]['fileName'].split('_')[-1].replace('.xlsx','.zip'))
    with ZipFile(bundle,'w',ZIP_DEFLATED) as archive:
        for report in reports:
            path = directory / report['module'] / report['fileName']
            archive.write(path,path.name)
    print('Bundle:', bundle)


if __name__ == '__main__':
    main()

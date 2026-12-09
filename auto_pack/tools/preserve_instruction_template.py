"""Capture only the reference instruction sheet and preserve it in generated XLSX files.

Capture once: python tools/preserve_instruction_template.py --reference reference.xlsx
Reapply saved template: python tools/preserve_instruction_template.py [workbook.xlsx ...]
No parameter VALUE cells are read or copied.
"""
import argparse
from copy import deepcopy
import json
from pathlib import Path
import xml.etree.ElementTree as ET
from zipfile import ZipFile, ZIP_DEFLATED

NS = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'
N = {'m': NS}
ET.register_namespace('', NS)
RESOURCES = Path(__file__).resolve().parents[1] / 'src/main/resources/templates'


def capture(reference):
    with ZipFile(reference) as archive:
        sheet = ET.fromstring(archive.read('xl/worksheets/sheet1.xml'))
        strings = ET.fromstring(archive.read('xl/sharedStrings.xml'))
        styles = ET.fromstring(archive.read('xl/styles.xml'))
        used = set()
        for cell in sheet.findall('.//m:c', N):
            used.add(int(cell.get('s', '0')))
            if cell.get('t') == 's':
                index = int(cell.find('m:v', N).text)
                cell.remove(cell.find('m:v', N))
                cell.set('t', 'inlineStr')
                inline = ET.SubElement(cell, '{' + NS + '}is')
                for child in strings[index]:
                    inline.append(deepcopy(child))
        records = {}
        for style_id in used:
            xf = styles.find('m:cellXfs', N)[style_id]
            record = {'xf': ET.tostring(xf, encoding='unicode')}
            for collection, field in [('fonts', 'fontId'), ('fills', 'fillId'), ('borders', 'borderId')]:
                record[collection] = ET.tostring(styles.find('m:' + collection, N)[int(xf.get(field, '0'))], encoding='unicode')
            records[str(style_id)] = record
    (RESOURCES / 'instructions-sheet.xml').write_bytes(ET.tostring(sheet, encoding='utf-8', xml_declaration=True))
    (RESOURCES / 'instructions-styles.json').write_text(json.dumps(records, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


def preserve(path):
    with ZipFile(path) as archive:
        entries = {name: archive.read(name) for name in archive.namelist()}
    sheet = ET.parse(RESOURCES / 'instructions-sheet.xml').getroot()
    records = json.loads((RESOURCES / 'instructions-styles.json').read_text(encoding='utf-8'))
    styles = ET.fromstring(entries['xl/styles.xml'])
    xfs = styles.find('m:cellXfs', N)
    mapping = {}
    for original_id, record in records.items():
        xf = ET.fromstring(record['xf'])
        for collection, field in [('fonts', 'fontId'), ('fills', 'fillId'), ('borders', 'borderId')]:
            parent = styles.find('m:' + collection, N)
            xf.set(field, str(len(parent)))
            parent.append(ET.fromstring(record[collection]))
            parent.set('count', str(len(parent)))
        xf.set('xfId', '0')
        mapping[original_id] = str(len(xfs))
        xfs.append(xf)
    xfs.set('count', str(len(xfs)))
    for cell in sheet.findall('.//m:c', N):
        cell.set('s', mapping[cell.get('s', '0')])
    entries['xl/worksheets/sheet1.xml'] = ET.tostring(sheet, encoding='utf-8', xml_declaration=True)
    entries['xl/styles.xml'] = ET.tostring(styles, encoding='utf-8', xml_declaration=True)
    with ZipFile(path, 'w', ZIP_DEFLATED) as archive:
        for name, content in entries.items():
            archive.writestr(name, content)
    print('Preserved original instruction template:', path.name)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reference', type=Path)
    parser.add_argument('workbooks', nargs='*', type=Path)
    args = parser.parse_args()
    if args.reference:
        capture(args.reference)
    for path in args.workbooks or [RESOURCES / 'customer-parameters.xlsx']:
        preserve(path)

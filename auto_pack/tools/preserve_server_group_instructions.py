"""Preserve the server-group reference instruction sheet, including original styles.

Only the instruction sheet and the styles it uses are copied. Other reference
sample rows are not carried into the new workbook.
"""
from copy import deepcopy
from pathlib import Path
import io
import sys
import xml.etree.ElementTree as E
from zipfile import ZipFile, ZIP_DEFLATED
from ooxml_namespaces import serialize_preserving_namespaces

NS = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'
N = {'m': NS}
E.register_namespace('', NS)


def preserve(reference, output):
    with ZipFile(reference) as source:
        original_sheet_xml = source.read('xl/worksheets/sheet1.xml')
        sheet = E.fromstring(original_sheet_xml)
        source_styles = E.fromstring(source.read('xl/styles.xml'))
        strings = E.fromstring(source.read('xl/sharedStrings.xml'))
    with ZipFile(output) as target:
        entries = {name: target.read(name) for name in target.namelist()}
    styles = E.fromstring(entries['xl/styles.xml'])
    xfs = styles.find('m:cellXfs', N)
    style_map, font_map = {}, {}

    def copy_part(collection, index):
        parent = styles.find('m:' + collection, N)
        new_index = len(parent)
        parent.append(deepcopy(source_styles.find('m:' + collection, N)[index]))
        parent.set('count', str(len(parent)))
        return new_index

    for cell in sheet.findall('.//m:c', N):
        original = int(cell.get('s', '0'))
        if original not in style_map:
            xf = deepcopy(source_styles.find('m:cellXfs', N)[original])
            for collection, attribute in [('fonts', 'fontId'), ('fills', 'fillId'), ('borders', 'borderId')]:
                index = int(xf.get(attribute, '0'))
                new_index = copy_part(collection, index)
                xf.set(attribute, str(new_index))
                if collection == 'fonts': font_map[index] = new_index
            xf.set('xfId', '0')
            style_map[original] = len(xfs)
            xfs.append(xf)
        cell.set('s', str(style_map[original]))
        if cell.get('t') == 's':
            index = int(cell.find('m:v', N).text)
            cell.remove(cell.find('m:v', N))
            cell.set('t', 'inlineStr')
            inline = E.SubElement(cell, '{' + NS + '}is')
            for child in strings[index]: inline.append(deepcopy(child))
    for phonetic in sheet.findall('m:phoneticPr', N):
        old_font = int(phonetic.get('fontId'))
        if old_font not in font_map: font_map[old_font] = copy_part('fonts', old_font)
        phonetic.set('fontId', str(font_map[old_font]))
    xfs.set('count', str(len(xfs)))
    entries['xl/styles.xml'] = E.tostring(styles, encoding='utf-8', xml_declaration=True)
    entries['xl/worksheets/sheet1.xml'] = serialize_preserving_namespaces(sheet, original_sheet_xml)
    result = io.BytesIO()
    with ZipFile(result, 'w', ZIP_DEFLATED) as archive:
        for name, value in entries.items(): archive.writestr(name, value)
    Path(output).write_bytes(result.getvalue())


if __name__ == '__main__':
    preserve(sys.argv[1], sys.argv[2])

"""Preserve lexical namespace references used by Office Markup Compatibility.

ElementTree retains namespaces used by element/attribute names, but drops unused
declarations and renames prefixes. mc:Ignorable contains prefix *values*, so a
plain parse/tostring round-trip can produce a file Excel has to repair.
"""
import io
import xml.etree.ElementTree as E

MC = 'http://schemas.openxmlformats.org/markup-compatibility/2006'


def root_namespaces(xml_bytes):
    bindings = {}
    for event, value in E.iterparse(io.BytesIO(xml_bytes), events=('start-ns','start')):
        if event == 'start': break
        prefix, uri = value
        bindings[prefix] = uri
    return bindings


def assert_compatibility_prefixes_bound(xml_bytes, label='XML'):
    scopes = [{'xml':'http://www.w3.org/XML/1998/namespace'}]
    pending = {}
    for event, value in E.iterparse(io.BytesIO(xml_bytes), events=('start-ns','start','end')):
        if event == 'start-ns':
            pending[value[0]] = value[1]
        elif event == 'start':
            bindings = dict(scopes[-1])
            bindings.update(pending)
            pending.clear()
            scopes.append(bindings)
            for attribute in ['Ignorable','MustUnderstand']:
                for prefix in value.get('{' + MC + '}' + attribute,'').split():
                    if prefix not in bindings:
                        raise ValueError(f'{label}: mc:{attribute} references undeclared namespace prefix {prefix}')
            for attribute in ['ProcessContent','PreserveElements','PreserveAttributes']:
                for name in value.get('{' + MC + '}' + attribute,'').split():
                    if ':' in name and name.split(':',1)[0] not in bindings:
                        raise ValueError(f'{label}: mc:{attribute} references undeclared QName {name}')
        else:
            scopes.pop()


def serialize_preserving_namespaces(root, reference_xml):
    original = root_namespaces(reference_xml)
    for prefix, uri in original.items(): E.register_namespace(prefix,uri)
    emitted = root_namespaces(E.tostring(root,encoding='utf-8'))
    for prefix, uri in original.items():
        if prefix not in emitted:
            root.set('xmlns' + (':' + prefix if prefix else ''),uri)
    result = E.tostring(root,encoding='utf-8',xml_declaration=True)
    assert_compatibility_prefixes_bound(result)
    return result

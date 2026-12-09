import unittest
import xml.etree.ElementTree as E
from ooxml_namespaces import assert_compatibility_prefixes_bound, serialize_preserving_namespaces, root_namespaces


class OfficeNamespaceRegressionTest(unittest.TestCase):
    SOURCE = b'''<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
      xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"
      xmlns:x14ac="http://schemas.microsoft.com/office/spreadsheetml/2009/9/ac"
      xmlns:xr2="http://schemas.microsoft.com/office/spreadsheetml/2015/revision2"
      mc:Ignorable="x14ac xr2"><sheetFormatPr x14ac:dyDescent="0.25"/></worksheet>'''

    def test_plain_elementtree_roundtrip_reproduces_excel_compatibility_defect(self):
        assert_compatibility_prefixes_bound(self.SOURCE)
        plain = E.tostring(E.fromstring(self.SOURCE),encoding='utf-8')
        with self.assertRaisesRegex(ValueError,'undeclared namespace prefix'):
            assert_compatibility_prefixes_bound(plain)

    def test_preserves_used_and_value_only_namespace_declarations(self):
        fixed = serialize_preserving_namespaces(E.fromstring(self.SOURCE),self.SOURCE)
        assert_compatibility_prefixes_bound(fixed)
        self.assertEqual(root_namespaces(self.SOURCE),root_namespaces(fixed))

    def test_validates_nested_namespace_scopes(self):
        xml = b'<root xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"><child xmlns:a="urn:example" mc:Ignorable="a"/></root>'
        assert_compatibility_prefixes_bound(xml)
        with self.assertRaises(ValueError):
            assert_compatibility_prefixes_bound(xml.replace(b'<child xmlns:a="urn:example"',b'<child'))


if __name__ == '__main__': unittest.main()

"""Extract only table/column/primary-key metadata from the supplied Gauss DDL.

Usage: python tools/import_backup_schema.py <directory containing the four .sql files>
No grants, accounts, comments, defaults or database data are copied into the catalog.
"""
import hashlib
import json
import re
import sys
from pathlib import Path


def extract(directory):
    result = {}
    for module, schema in [('DFILE', 'tbpscn'), ('OFILE', 'tbpsos'), ('FILEGD', 'filegd'), ('FILEGO', 'filego')]:
        raw = (directory / (schema + '.sql')).read_bytes()
        sql = raw.decode('utf-8-sig')
        keys = dict(re.findall(r'ALTER TABLE(?: ONLY)? (\w+)\s+ADD CONSTRAINT \w+ PRIMARY KEY \(([^)]+)\)', sql))
        tables = {}
        for match in re.finditer(r'^CREATE TABLE (\w+) \((.*?)^\)', sql, re.M | re.S):
            name, body = match.groups()
            columns = []
            for line in body.strip().splitlines():
                column = re.fullmatch(r'\s*(\w+)\s+(.+?)\s*,?\s*', line)
                if not column:
                    raise ValueError('Unrecognized column in ' + schema + '.' + name)
                kind = re.split(r'\s+(?:DEFAULT|NOT NULL|NULL|CONSTRAINT|COLLATE)\b', column[2])[0].rstrip(',')
                columns.append({'name': column[1], 'type': kind})
            pk = [part.strip() for part in keys.get(name, '').split(',') if part.strip()]
            assert set(pk).issubset({c['name'] for c in columns})
            tables[name] = {'columns': columns, 'primaryKey': pk}
        assert len(tables) == len(re.findall(r'^CREATE TABLE ', sql, re.M))
        result[module] = {'schema': schema, 'sourceSha256': hashlib.sha256(raw).hexdigest(), 'tables': tables}
    return result


if __name__ == '__main__':
    destination = Path(__file__).resolve().parents[1] / 'src/main/resources/backup/schema-catalog.json'
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(json.dumps(extract(Path(sys.argv[1])), ensure_ascii=False, indent=2) + '\n', encoding='utf-8')

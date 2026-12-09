from pathlib import Path
from zipfile import ZipFile
from io import BytesIO
import json,hashlib,sys
root=Path(sys.argv[1]);modules=json.loads((root/'modules.json').read_text())
for module,(code,jar) in modules.items():
    with ZipFile(root/module/'download.zip') as release:
        prefix='T-BPS_V'+code+'_B30.1/'
        info=json.loads(release.read(prefix+'exe/release-info.json'))
        assert 'obsolete' not in info['customerParameters']
        assert {'changed','added','sql_backup_dir'}.issubset(info['customerParameters'])
        with ZipFile(BytesIO(release.read(prefix+'exe/script/version_sql_27_1.zip'))) as sql:
            assert sql.read(next(n for n in sql.namelist() if n.endswith('/A.SQL')))==b'SELECT :changed;'
            assert sql.read(next(n for n in sql.namelist() if n.endswith('/b.sql')))==b'SELECT :added;'
        with ZipFile(BytesIO(release.read(prefix+'exe/tsf/tsf_'+prefix[:-1]+'.zip'))) as tsf:
            listing=next(n for n in tsf.namelist() if n.endswith('tsf-package-list.txt'));folder=listing[:-len('tsf-package-list.txt')]
            rows=tsf.read(listing).decode().splitlines();assert len(rows)==(2 if module=='OFILE' else 1)
            for row in rows:
                name,md5=row.rsplit(':',1);content=tsf.read(folder+name)
                assert content==('replacement-'+module).encode();assert hashlib.md5(content).hexdigest()==md5
    print(module+': merged SQL, variables, component bytes and MD5 verified.')

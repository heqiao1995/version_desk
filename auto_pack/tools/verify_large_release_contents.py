from pathlib import Path
from zipfile import ZipFile
from io import BytesIO
import hashlib,json,shutil,sys
root=Path(sys.argv[1]);fixture=json.loads((root/'fixture.json').read_text())
with ZipFile(root/'download.zip') as release:
    assert release.testzip() is None
    assert any(n.endswith('exe/script/version_sql_27_1.zip') for n in release.namelist())
    manifest=json.loads(release.read(next(n for n in release.namelist() if n.endswith('exe/release-info.json'))))
    assert manifest['batchNo']=='27年1月独立批次'
    assert set(manifest['tsfModules'])=={'tbpso_cd','tbpso_ol'}
    tsf_name=next(n for n in release.namelist() if 'exe/tsf/' in n and n.endswith('.zip'))
    with release.open(tsf_name) as source,(root/'tsf.zip').open('wb') as output:shutil.copyfileobj(source,output,1024*1024)
with ZipFile(root/'tsf.zip') as tsf:
    listing=next(n for n in tsf.namelist() if n.endswith('tsf-package-list.txt'))
    prefix=listing[:-len('tsf-package-list.txt')]
    lines=tsf.read(listing).decode().splitlines();assert len(lines)==2
    for line in lines:
        name,expected=line.rsplit(':',1);digest=hashlib.md5();size=0
        with tsf.open(prefix+name) as stream:
            for block in iter(lambda:stream.read(1024*1024),b''):digest.update(block);size+=len(block)
        assert size==fixture['artifactBytes'];assert digest.hexdigest()==expected==fixture['artifactMd5']
result={'uploadAt500MiBBoundary':True,'twoOverseasComponentsVerified':True,'md5AndBytesVerified':True,'rawBatchPreserved':True}
browser=json.loads((root/'browser-result.json').read_text())
if browser.get('supplementUploads'):
    with ZipFile(root/'download.zip') as release:
        prefix=next(n for n in release.namelist() if n.endswith('exe/release-info.json'))[:-len('exe/release-info.json')]
        info=json.loads(release.read(prefix+'exe/release-info.json'))
        assert info['supplementChanges']['added']==['delta.sql']
        assert 'record_id' in info['customerParameters']
        with ZipFile(BytesIO(release.read(prefix+'exe/script/version_sql_27_1.zip'))) as sql:
            assert sql.read(next(n for n in sql.namelist() if n.endswith('/delta.sql')))==b'SELECT :record_id;\n'
            assert b'-v record_id=${record_id}' in sql.read('sqls/install.sh')
    result['supplementSqlAndVariablesVerified']=True
(root/'contents-result.json').write_text(json.dumps(result,indent=2),encoding='utf8');print(json.dumps(result))

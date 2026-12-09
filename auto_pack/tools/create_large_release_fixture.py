"""Generate a valid, almost incompressible JAR in an execution ZIP exactly 500 MiB."""
from pathlib import Path
from zipfile import ZipFile,ZIP_STORED
import os,json,hashlib,sys
root=Path(sys.argv[1]);root.mkdir(parents=True,exist_ok=True)
name='t20382-online-bootstrap.jar'
size=500*1024*1024
outer_overhead=98+2*len(name.encode())
jar_size=size-outer_overhead
payload_name='payload.bin'
payload_size=jar_size-(98+2*len(payload_name.encode()))
jar=root/name
with ZipFile(jar,'w',ZIP_STORED) as z:
    with z.open(payload_name,'w') as target:
        left=payload_size
        while left:
            block=os.urandom(min(left,1024*1024));target.write(block);left-=len(block)
assert jar.stat().st_size==jar_size
archive=root/'execution-500MiB.zip'
with ZipFile(archive,'w',ZIP_STORED) as z:z.write(jar,name)
assert archive.stat().st_size==size
digest=hashlib.md5()
with jar.open('rb') as stream:
    for block in iter(lambda:stream.read(1024*1024),b''):digest.update(block)
report={'uploadBytes':size,'artifactBytes':jar_size,'artifactName':name,'artifactMd5':digest.hexdigest()}
(root/'fixture.json').write_text(json.dumps(report,indent=2),encoding='utf8')
print(json.dumps(report))

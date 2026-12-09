"""Real HTTP limit checks without holding large expanded files in RAM."""
import http.client,json,sys
from pathlib import Path
from zipfile import ZipFile,ZIP_DEFLATED
root=Path(sys.argv[1]);temporary=Path(sys.argv[2]);port=int(sys.argv[3]) if len(sys.argv)>3 else 18080
root.mkdir(parents=True,exist_ok=True)
before=set(temporary.glob('auto-pack-release-*'))

def compressed_file(name,expanded):
    path=root/(name+'.zip')
    with ZipFile(path,'w',ZIP_DEFLATED) as z:
        with z.open(name,'w') as output:
            block=b'0'*(1024*1024)
            while expanded:
                n=min(expanded,len(block));output.write(block[:n]);expanded-=n
    return path

def send(path):
    boundary='large-limit-fixture'
    body=bytearray()
    for key,value in {'version':'T-BPS_V02.0H_B30.1','batchNo':'2611','environment':'T3'}.items():
        body.extend(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode())
    body.extend(f'--{boundary}\r\nContent-Disposition: form-data; name="executionArchive"; filename="code.zip"\r\nContent-Type: application/zip\r\n\r\n'.encode())
    body.extend(path.read_bytes());body.extend(f'\r\n--{boundary}--\r\n'.encode())
    connection=http.client.HTTPConnection('127.0.0.1',port,timeout=60)
    connection.request('POST','/api/release/prepare',body,{'Content-Type':'multipart/form-data; boundary='+boundary})
    response=connection.getresponse();data=response.read().decode();status=response.status;connection.close()
    return status,data

status,body=send(compressed_file('t20382-online-bootstrap.jar',1024*1024*1024+1))
assert status==400 and '1 GB' in body,(status,body)
status,body=send(compressed_file('large.sql',50*1024*1024+1))
assert status==400 and '50 MB' in body,(status,body)
connection=http.client.HTTPConnection('127.0.0.1',port,timeout=15)
connection.putrequest('POST','/api/release/prepare')
connection.putheader('Content-Type','multipart/form-data; boundary=size-limit')
connection.putheader('Content-Length',str(600*1024*1024+1));connection.endheaders()
response=connection.getresponse();status=response.status;body=response.read().decode();connection.close()
assert status==413,(status,body)
after=set(temporary.glob('auto-pack-release-*'));assert after==before,(before,after)
result={'expandedOver1GiBRejected':True,'textOver50MiBRejected':True,'requestOver600MiBRejected':True,'failedWorkspaceCleanup':True}
(root/'limits-result.json').write_text(json.dumps(result,indent=2),encoding='utf8');print(json.dumps(result))

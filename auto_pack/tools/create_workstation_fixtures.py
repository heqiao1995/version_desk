from pathlib import Path
from zipfile import ZipFile,ZIP_DEFLATED
import json
import openpyxl
root=Path('target/workstation-browser');root.mkdir(parents=True,exist_ok=True)
modules=json.loads(Path('target/supplement-browser/modules.json').read_text())
sql="""-- declaration only; never executed by the workstation
UPDATE wttfileregexp SET fileregexp='^changed$', reserved2='09-17' WHERE apsysid='01OLD';
DELETE FROM wttfileregexp WHERE apsysid='01FORWARD';
INSERT INTO wttfileregexp(apsysid,fileregexp,reserved2) VALUES('01NEW','^new$','全天');
INSERT INTO wttfunction(funcid,funcgrpid,entry) VALUES('0740','91','NEW上传');
INSERT INTO bpsftpconf(srvcde,ftpuser,ftppasswd,remark) VALUES('GET_01NEW','fixture-user','fixture-private-password','NEW服务');
"""
with ZipFile(root/'execution.zip','w',ZIP_DEFLATED) as archive:
    archive.writestr('schema.sql',sql);archive.writestr(modules['DFILE'][1],'workstation-DFILE')
for module,(code,jar) in modules.items():
    with ZipFile(root/(module+'-jar.zip'),'w',ZIP_DEFLATED) as archive:archive.writestr(jar,'workstation-'+module)
print('Created synthetic workstation SQL and four-module artifacts.')
source=Path('outputs/file_columns_20261127/BPS国内接口汇总_文本权限清单已移除仅自动转发.xlsx')
workbook=openpyxl.load_workbook(source,read_only=True,data_only=True);system=filetype=None;permissions=[]
for row in list(workbook['文本权限清单'].iter_rows(values_only=True))[1:]:
    if row[0] is not None:system=str(row[0]).strip()
    if row[1] is not None:filetype=str(row[1]).strip()
    if row[3] is not None:permissions.append([system,filetype,str(row[3]).strip()])
workbook.close();(root/'expected-permissions.json').write_text(json.dumps(permissions,ensure_ascii=False),encoding='utf8')

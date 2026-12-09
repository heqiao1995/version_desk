from pathlib import Path
from zipfile import ZipFile,ZIP_DEFLATED
import json,sys
root=Path(sys.argv[1]);root.mkdir(parents=True,exist_ok=True)
modules={'DFILE':('02.0D','t20382-linecn-bootstrap.jar'),'OFILE':('02.0H','t20382-online-bootstrap.jar'),'FILEGD':('02.1D','t20382-filegd-bootstrap-1.0.0.jar'),'FILEGO':('02.1H','t20382-filego-bootstrap-1.0.0.jar')}
for module,(code,jar) in modules.items():
    directory=root/module;directory.mkdir(exist_ok=True)
    with ZipFile(directory/'base.zip','w',ZIP_DEFLATED) as z:
        z.writestr('a.sql','SELECT :obsolete;');z.writestr(jar,'original-'+module)
    with ZipFile(directory/'patch.zip','w',ZIP_DEFLATED) as z:
        z.writestr('other/A.SQL','SELECT :changed;');z.writestr('b.sql','SELECT :added;')
    (directory/'pre_install.sh').write_text('echo ${sql_backup_dir}\n',encoding='utf8')
    (directory/jar.upper()).write_text('replacement-'+module,encoding='utf8')
    (directory/'wrong.jar').write_text('unsupported',encoding='utf8')
(root/'modules.json').write_text(json.dumps(modules),encoding='utf8')
print('Created mixed supplement inputs for four modules.')

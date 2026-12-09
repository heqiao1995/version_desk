"""Stage metadata workbook templates and a structural catalog; exclude XML/YML and customization values."""
from pathlib import Path
from zipfile import ZipFile
import json
import shutil
from inspect_configuration_references import BASE, inspect

RESOURCE=Path('src/main/resources/templates/configuration')
PREFIXES={'DFILE':'tbpsd','OFILE':'tbpso'}

def component_code(module,application):
    if module in PREFIXES:
        return PREFIXES[module]+'_'+application.rsplit('-',1)[-1]
    return 'filegw_d' if module=='FILEGD' else 'filegw_o'

def prepare():
    references=inspect()
    catalog={}
    for module,reference in references.items():
        directory=RESOURCE/module
        directory.mkdir(parents=True,exist_ok=True)
        source=BASE/('参数配置_'+module)
        app=source/'应用级配置'
        with ZipFile(app/'参数客户化模板-应用级.zip') as archive:
            (directory/'application-info.xlsx').write_bytes(archive.read('应用级配置参数信息.xlsx'))
        application=[];files=[]
        for node in ['fj','fk']:
            shutil.copyfile(next(app.glob('T-BPS+'+node+'+*.xlsx')),directory/('application-release-'+node+'.xlsx'))
            release={row['A']:row for row in reference['appRelease'][node][1:]}
            for row in reference['appInfo'][1:]:
                if row['H']!=node:continue
                application.append({'componentCode':component_code(module,row['D']),'node':node,'configName':row['A'],
                    'uploadName':Path(row['C']).name,'archivePath':row['C'],'applicationName':row['D'],
                    'deployGroup':release[row['A']]['D']})
            if 'fileInfo' not in reference:continue
            file_directory=source/'文件级配置'
            shutil.copyfile(next(file_directory.glob('T-BPS+'+node+'+*.xlsx')),directory/('file-release-'+node+'.xlsx'))
            with ZipFile(next(file_directory.glob('*+'+node+'_*.zip'))) as archive:
                name=next(name for name in archive.namelist() if name.endswith('.xlsx'))
                (directory/('file-info-'+node+'.xlsx')).write_bytes(archive.read(name))
            release={row['A']:row for row in reference['fileRelease'][node][1:]}
            for row in reference['fileInfo'][node][1:]:
                files.append({'componentCode':component_code(module,row['E']),'node':node,'configName':row['A'],
                    'uploadName':row['A']+'+'+row['C'],'archivePath':row['A']+'+'+row['C'],
                    'applicationName':row['E'],'targetFileName':row['C'],'targetDirectory':row['D'],
                    'deployGroup':release[row['A']]['G']})
        catalog[module]={'module':module,'fileLevelEnabled':module in PREFIXES,'nodes':['fj','fk'],
                         'applicationFiles':application,'fileFiles':files}
    (RESOURCE/'catalog.json').write_text(json.dumps(catalog,ensure_ascii=False,indent=2)+'\n',encoding='utf8')
    print('Staged metadata templates and catalog for four modules. XML/YML and customization values were excluded.')

if __name__=='__main__':prepare()

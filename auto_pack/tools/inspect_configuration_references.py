"""Inspect release metadata only; never print or persist customization values or config contents."""
from pathlib import Path
from zipfile import ZipFile
from io import BytesIO
import json
import re
import xml.etree.ElementTree as E

BASE=Path('C:/Users/hp/Desktop/活动ppt(1)')
NS={'m':'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}

def rows(content):
    with ZipFile(BytesIO(content)) as archive:
        strings=[''.join(item.itertext()) for item in E.fromstring(archive.read('xl/sharedStrings.xml'))] if 'xl/sharedStrings.xml' in archive.namelist() else []
        result=[]
        for row in E.fromstring(archive.read('xl/worksheets/sheet1.xml')).findall('m:sheetData/m:row',NS):
            values={}
            for cell in row.findall('m:c',NS):
                value=cell.find('m:v',NS);value=value.text if value is not None else ''
                if cell.get('t')=='s':value=strings[int(value)]
                if cell.get('t')=='inlineStr':value=''.join(cell.find('m:is',NS).itertext())
                if value:values[re.sub(r'\d','',cell.get('r'))]=value
            if values:result.append(values)
        return result

def inspect():
    catalog={}
    for module in ['DFILE','OFILE','FILEGD','FILEGO']:
        folder=BASE/('参数配置_'+module)
        app=folder/'应用级配置'
        with ZipFile(app/'参数客户化模板-应用级.zip') as archive:
            app_info=rows(archive.read('应用级配置参数信息.xlsx'))
            # The customer workbook contains actual environment values. Only inspect its shape and keys.
            customer=rows(archive.read('参数客户化信息.xlsx'))
            customer_summary={'headers':customer[0],'keyCount':len(customer)-1,'keys':[row.get('A','') for row in customer[1:]]}
            encodings={}
            for name in archive.namelist():
                if name.endswith('.yml'):
                    for encoding in ['utf-8-sig','gb18030']:
                        try:archive.read(name).decode(encoding);encodings[name]=encoding;break
                        except UnicodeDecodeError:continue
            info={'appInfo':app_info,'customerShape':customer_summary,'ymlEncoding':encodings,
                  'appRelease':{}}
        for node in ['fj','fk']:
            file=next(app.glob('T-BPS+'+node+'+*.xlsx'))
            info['appRelease'][node]=rows(file.read_bytes())
        # The user's current rule overrides the historical FILEGO file-level samples.
        if module in ['DFILE','OFILE']:
            info['fileInfo']={};info['fileRelease']={};info['xmlNames']={}
            for node in ['fj','fk']:
                directory=folder/'文件级配置'
                file=next(directory.glob('T-BPS+'+node+'+*.xlsx'))
                info['fileRelease'][node]=rows(file.read_bytes())
                with ZipFile(next(directory.glob('*+'+node+'_*.zip'))) as archive:
                    info['xmlNames'][node]=[name for name in archive.namelist() if name.endswith('.xml')]
                    info['fileInfo'][node]=rows(archive.read(next(name for name in archive.namelist() if name.endswith('.xlsx'))))
        catalog[module]=info
    return catalog

if __name__=='__main__':
    catalog=inspect()
    output=Path('outputs/configuration-reference-inspection');output.mkdir(parents=True,exist_ok=True)
    (output/'catalog.json').write_text(json.dumps(catalog,ensure_ascii=False,indent=2),encoding='utf8')
    for module,info in catalog.items():
        print(module)
        print('  APP rows:',json.dumps(info['appInfo'][1:],ensure_ascii=False))
        print('  APP release first:',json.dumps(info['appRelease']['fj'][1:2],ensure_ascii=False))
        print('  Customer header:',json.dumps(info['customerShape']['headers'],ensure_ascii=False),'keys:',info['customerShape']['keyCount'])
        print('  YML encodings:',sorted(set(info['ymlEncoding'].values())))
        if 'fileInfo' in info:
            print('  FILE rows:',json.dumps(info['fileInfo']['fj'][1:],ensure_ascii=False))
            print('  FILE release first:',json.dumps(info['fileRelease']['fj'][1:2],ensure_ascii=False))

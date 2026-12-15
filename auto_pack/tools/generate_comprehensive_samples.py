"""Create complete demo inputs and call the actual release API for all four modules."""
from pathlib import Path
from zipfile import ZipFile,ZIP_DEFLATED
from io import BytesIO
import json,subprocess,sys,uuid,urllib.request

ROOT=Path(sys.argv[1]).resolve()
PROJECT=Path.cwd()
CATALOG=json.loads((PROJECT/'src/main/resources/templates/configuration/catalog.json').read_text(encoding='utf8'))
MODULES={
 'DFILE':('02.0D','国内文本上下传',['t20382-linecn-bootstrap.jar','t20382-csptcn-bootstrap.jar','T-BPS-DBSE.zip']),
 'OFILE':('02.0H','海外文本上下传',['t20382-online-bootstrap.jar','t20382-csptos-bootstrap.jar','T-BPS-DBSE.zip']),
 'FILEGD':('02.1D','国内文件网关',['t20382-filegd-bootstrap-1.0.0.jar']),
 'FILEGO':('02.1H','海外文件网关',['t20382-filego-bootstrap-1.0.0.jar']),
}
DB={
 'DFILE':['TBPSD_BATCH_GAUSS_'+s for s in ['HOST','PORT','SID','USER','PASSWORD']],
 'OFILE':['TBPSH_BATCH_GAUSS_'+s for s in ['HOST','PORT','SID','USER','PASSWORD']],
 'FILEGD':['gd_dbhost','gd_db_port','gd_dbname','gd_db_user','gd_db_passwd'],
 'FILEGO':['go_dbhost','go_db_port','go_dbname','go_db_user','go_db_passwd'],
}

def archive(entries):
    output=BytesIO()
    with ZipFile(output,'w',ZIP_DEFLATED) as z:
        for name,data in entries.items():z.writestr(name,data)
    return output.getvalue()

def post(fields,files):
    boundary=uuid.uuid4().hex;parts=[]
    for name,value in fields.items():parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode('utf8'))
    for name,path in files.items():
        parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"; filename="{path.name}"\r\nContent-Type: application/octet-stream\r\n\r\n'.encode('utf8'))
        parts.extend([path.read_bytes(),b'\r\n'])
    parts.append(f'--{boundary}--\r\n'.encode())
    request=urllib.request.Request('http://localhost:8080/api/release/prepare',data=b''.join(parts),headers={'Content-Type':'multipart/form-data; boundary='+boundary})
    with urllib.request.urlopen(request,timeout=120) as response:
        prepared=json.load(response)
    try:
        with urllib.request.urlopen('http://localhost:8080'+prepared['downloadUrl'],timeout=120) as response:
            assert response.status==200 and 'application/zip' in response.headers['Content-Type']
            return response.read(),prepared['packaging']
    finally:
        with urllib.request.urlopen(urllib.request.Request('http://localhost:8080/api/release/prepared/'+prepared['token'],method='DELETE'),timeout=30):pass

def extract(content,directory):
    with ZipFile(BytesIO(content)) as z:
        assert z.testzip() is None
        for entry in z.infolist():
            destination=(directory/entry.filename).resolve()
            assert destination.is_relative_to(directory.resolve())
            if entry.is_dir():destination.mkdir(parents=True,exist_ok=True)
            else:destination.parent.mkdir(parents=True,exist_ok=True);destination.write_bytes(z.read(entry))

def main():
    build=PROJECT/'target/comprehensive-demo';build.mkdir(exist_ok=True)
    source=build/'AutoPackDemo.java'
    source.write_text('package demo; public class AutoPackDemo { public static void main(String[] args) { System.out.println("Auto Pack demo artifact - packaging review only"); } }',encoding='utf8')
    subprocess.run(['javac','--release','8','-d',str(build),str(source)],check=True,capture_output=True)
    klass=(build/'demo/AutoPackDemo.class').read_bytes()
    reports=[]
    for module,(code,chinese,artifacts) in MODULES.items():
        directory=ROOT/module;inputs=directory/'输入';output=directory/'输出';review=directory/'审核'
        output.mkdir(parents=True,exist_ok=True);inputs.mkdir(parents=True,exist_ok=True)
        version=f'T-BPS_V{code}_B30.1';table='autopack_demo_'+module.lower()
        sql={
          '010_create_table.sql':f'-- DEMO ONLY: table structure\nCREATE TABLE {table} (record_id INTEGER PRIMARY KEY, ftp_host VARCHAR(255), ftp_port INTEGER, ftp_password VARCHAR(255), release_batch VARCHAR(100));\n',
          '011_create_index.sql':f'CREATE INDEX idx_{table}_host ON {table}(ftp_host);\n',
          '020_insert_demo.sql':f"-- Customer parameter references, not real business data\nINSERT INTO {table}(record_id,ftp_host,ftp_port,ftp_password,release_batch) VALUES (:record_id, :'ftp_host', :ftp_port, :'ftp_password', :'release_batch');\n",
          '021_update_demo.sql':f"UPDATE {table} SET release_batch=:'release_batch' WHERE record_id=:record_id;\n",
        }
        if module.startswith('FILEG'):
            sql={'000_stop_transfer_demo.sql':"-- DEMO MARKER ONLY: stop-script mapping remains pending.\nSELECT 'DEMO_STOP_TRANSFER_MAPPING_PENDING' AS demo_step;\n",**sql}
        db=': '+' '.join('${'+name+'}' for name in DB[module])+'\n'
        scripts={
          'install.sh':'#!/bin/bash\n# Replaced by the system; legacy parameter must not leak into output.\n: ${legacy_install_parameter}\n',
          'pre_install.sh':'#!/bin/bash\n# Backup parameter-reference demo only; no actual database backup.\n'+db+': ${sql_backup_dir} ${sql_backup_retention_days}\n',
          'uninstall.sh':'#!/bin/bash\n# SQL rollback parameter-reference demo only; no actual rollback.\n'+db+': ${record_id} ${rollback_record_id}\n',
          'mkdir_share.sh':'#!/bin/bash\n# Demo directory creation script, never executed by the packer.\nmkdir -p ${shared_dir}\n',
          'batch_install.sh':'#!/bin/bash\n# Demonstrates a paired deployment script; no remote deployment.\n: ${batch_ftp_host} ${batch_ftp_port} ${batch_ftp_user} ${batch_ftp_password}\n',
          'batch_uninstall.sh':'#!/bin/bash\n# Paired rollback demonstration.\n: ${batch_rollback_dir}\n',
          'post_install.sh':'#!/bin/bash\n# Unpaired script demonstration.\n: ${audit_endpoint}\n',
        }
        entries={**{'bundle/sql/'+name:value.encode('utf8') for name,value in sql.items()},**{'bundle/scripts/'+name:value.encode('utf8') for name,value in scripts.items()}}
        for artifact in artifacts:
            if artifact.endswith('.jar'):
                entries['bundle/lib/'+artifact]=archive({'META-INF/MANIFEST.MF':f'Manifest-Version: 1.0\r\nMain-Class: demo.AutoPackDemo\r\nImplementation-Title: DEMO-{module}\r\n\r\n','demo/AutoPackDemo.class':klass})
            else:entries['bundle/lib/'+artifact]=archive({'README.txt':f'{module}: demo DBSE artifact, not a business release.\n','bin/demo_batch.sh':'#!/bin/bash\necho DEMO_BATCH_ARTIFACT\n'})
        execution=inputs/'执行码.zip';execution.write_bytes(archive(entries))
        extract(execution.read_bytes(),inputs/'执行码源文件')
        parts={'executionArchive':execution,'parameterCustomization':inputs/'应用级配置/参数客户化信息.xlsx'}
        definition=CATALOG[module]
        for spec in definition['applicationFiles']:
            node=spec['node'];path=inputs/'应用级配置'/spec['uploadName'];path.parent.mkdir(parents=True,exist_ok=True)
            content=(f'# DEMO ONLY: {module} / {spec["componentCode"]} / {node.upper()}\n'
                f'spring:\n  application:\n    name: {spec["applicationName"]}\n'
                '  datasource:\n    url: "jdbc:postgresql://${APP_DB_HOST}:${APP_DB_PORT}/${APP_DB_NAME}"\n'
                '    username: "${APP_DB_USER}"\n    password: "$[APP_DB_PASSWORD]"\n'
                'demo:\n  node: "${APP_NODE}"\n  shared-dir: "${APP_SHARE_DIR}"\n  endpoint: "${APP_API_ENDPOINT}"\n')
            path.write_bytes(content.replace('\n','\r\n').encode('utf-8-sig') if node=='fj' else content.encode('utf8'))
            parts['applicationConfig_'+spec['componentCode']+'_'+node]=path
        for spec in definition['fileFiles']:
            path=inputs/'文件级配置'/spec['uploadName'];path.parent.mkdir(parents=True,exist_ok=True)
            content=f'''<?xml version="1.0" encoding="UTF-8"?>
<Configuration status="WARN">
  <Properties><Property name="demoModule">{module}</Property><Property name="demoNode">{spec['node'].upper()}</Property></Properties>
  <Appenders><Console name="CONSOLE" target="SYSTEM_OUT"><PatternLayout pattern="%d %p %c - %m%n"/></Console></Appenders>
  <Loggers><Root level="info"><AppenderRef ref="CONSOLE"/></Root></Loggers>
</Configuration>
'''
            path.write_bytes(content.encode('utf8'));parts['fileConfig_'+spec['componentCode']+'_'+spec['node']]=path
        release,manifest=post({'version':version,'batchNo':'2612全量','environment':'T3','configurationVersion':'v2612.1.0'},parts)
        release_path=output/(version+'.zip');release_path.write_bytes(release)
        extract(release,output/'展开')
        with ZipFile(BytesIO(release)) as z:
            names=z.namelist();assert not any(n.lower().endswith('.json') for n in names)
            for name in names:
                if name.endswith('.zip'):
                    if 'exe/script/' in name:target=review/'SQL包'
                    elif name==manifest.get('tsfArchive'):target=review/'TSF包'
                    elif name.endswith('参数客户化模板-应用级.zip'):target=review/'应用级配置包'
                    elif '/文件级配置/' in name:target=review/'文件级配置'/('FJ' if '+fj_' in name else 'FK')
                    else:continue
                    extract(z.read(name),target)
        report={'module':module,'code':code,'name':chinese,'version':version,'batch':'2612全量','environment':'T3','configurationEnvironment':'生产环境','configurationVersion':'v2612.1.0',
                'sqlFiles':len(sql),'shellFiles':len(scripts)-1,'tsfComponents':manifest['tsfModules'],'applicationFiles':len(definition['applicationFiles']),'xmlFiles':len(definition['fileFiles']),
                'sourceFiles':{key:str(path.relative_to(directory)) for key,path in parts.items()},'release':str(release_path.relative_to(ROOT)),'flowValidation':manifest['deployFlowValidation'],'packaging':manifest}
        (directory/'sample-info.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf8')
        readme=f'''# {module} / {chinese} 完整样例

版本号：{version}；批次：2612全量；页面环境：T3；参数配置环境：生产环境；配置版本号：v2612.1.0。

## 输入

- 输入/执行码.zip：{len(sql)} 个 SQL、7 个 Shell（含会被系统替换的原 install.sh）、本模块全部已知 JAR/批处理制品。源文件另在“执行码源文件”展开。
- 输入/应用级配置：全部组件 FJ/FK YML 共 {len(definition['applicationFiles'])} 份，以及参数客户化信息.xlsx；页面一个入口可一次全部选择。
- 输入/文件级配置：{len(definition['fileFiles'])} 份两节点 XML，页面一个入口可全部选择。{'本模块为网关，不提供文件级配置。' if not definition['fileLevelEnabled'] else ''}

## 输出和审核

输出/{version}.zip 为实际接口生成的完整发布包；“输出/展开”保留它的原始目录结构。“审核”展开内部 SQL、TSF、应用配置与文件配置 ZIP，便于直接查看 install.sh、清单和客户化表。展开目录不属于正式发布包。

自动生成流程编排、脚本服务器分组及 Shell 客户化参数表；SQL 按 DDL/DML 分类；批量脚本演示正反向配对，post_install.sh 演示无回退；目录脚本覆盖两机房。数据库五参数在实际使用到它们的指令与备份组中保留。

此样例的 JAR 是有效的最小演示 JAR，仅输出演示标记，不是实际业务程序。SQL、备份和回退内容用于核对组包结构及参数引用，不可直接作为业务投产版本。所有参数值均为演示数据，Shell 客户化参数表 VALUE 按既定规则留空。

{'网关停服流程行保留，报告提示“停服脚本映射待完善”；000_stop_transfer_demo.sql 仅为标记，不执行实际停服。' if module.startswith('FILEG') else '含独立启停服务器，命令沿用已确认模板。'}
'''
        (directory/'README.md').write_text(readme,encoding='utf8')
        reports.append(report);print(module+': '+str(release_path))
    (ROOT/'samples.json').write_text(json.dumps(reports,ensure_ascii=False,indent=2),encoding='utf8')

if __name__=='__main__':main()

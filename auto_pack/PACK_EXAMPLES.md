# VersionDesk 请求与下载示例

更新：2026-11-17。端口默认 8080。完整约束及模块映射见 [README.md](README.md)。

## 0. 前端与完整版本上传

启动服务后打开 http://localhost:8080/，填写完整版本号、自由文本投产批次，选择 T1–T5，上传混合执行码 ZIP，点击生成并下载。reldoc 自动生成本次客户化参数 Excel。

真实混合输入、单个完整版本 ZIP 和解压预览见 [完整版本四模块样例](examples/generated/20261117_customer_parameters/README.md)。可用样例中的 input-execution.zip 在页面直接试用，版本号需与样例模块一致。

也可以直接调用新接口：

~~~bash
curl --fail-with-body -X POST http://localhost:8080/api/release/pack \
  -F 'version=T-BPS_V02.0H_B30.1' \
  -F 'batchNo=26年12月独立' \
  -F 'environment=T3' \
  -F 'executionArchive=@examples/generated/20261117_customer_parameters/02.0H/input-execution.zip' \
  -o T-BPS_V02.0H_B30.1.zip
~~~

PowerShell 使用 curl.exe；成功是 application/zip，失败是 JSON error，勿将失败响应当作 ZIP。组件自动识别，无须提交 moduleType 或模块列表；海外 online JAR 同时归入 cd/ol。SQL/Shell 使用 UTF-8，原 install.sh 由系统重建。批次原文与环境保存在服务端打包信息中；当前环境不改写连接配置或制品。

完整归档路径为 `exe/script/version_sql_{安全批次名}.zip`、`exe/{yyyyMMddHHmmss}_T-BPS_{英文模块名}_tsf.zip`、`exe/deployflow/` 和 `reldoc/`。TSF ZIP 随实际应用制品生成。流程表默认生成，也可用可选 multipart 字段 `deployFlow` 上传手工 XLSX，原文件内容随包交付。页面及服务端报告给出业务规则校验建议，用户可继续打包。单独校验使用相同字段 POST `/api/release/deployflow/validate`，详细规则见 [流程编排](DEPLOYFLOW.md)。下文为旧 JSON 接口示例及其限制。

大包页面使用同样的 multipart 字段调用 POST `/api/release/prepare`，返回 JSON 中的 validation 为校验报告，downloadUrl 为直接下载地址；之后校验与下载不再上传文件。GET `/api/release/prepared/{token}` 检查是否可用，DELETE 同地址主动清理。缓存最长 30 分钟、最近两份，过期为 410；组包忙时为 429。原 `/api/release/pack` 仍一次上传直接下载，服务端同样使用磁盘 ZIP 和文件流。执行码上限 500 MB、总请求 600 MB，旧 Base64 JSON 接口不建议用于大包。

独立批次 SQL 包示例：前端批次填 `26年12月独立批次` 或 `26年12月独立`，SQL ZIP 均命名为 `version_sql_26_12.zip`；月份不补零，如 `27年1月独立批次` 对应 `version_sql_27_1.zip`。表格批次及流程文件名继续沿用前端原文，其他批次的 SQL 包命名规则不变。

已生成的四种产品 SQL + JAR 实物包、完整版本号目录和解压预览见 [四模块样例总览](examples/generated/20261116_four_modules_release_version/README.md)，复现方式见 [样例生成说明](examples/README.md)。

前端版本输入调用 `GET /api/version/parse?version=T-BPS_V02.0D_B30.1`，可得到模块编码 02.0D、国内文本上下传/DFILE、类型 B/功能测试版本、编号字符串 30.1，以及基础版本 T-BPS_V02.0D_B30 和补充编号 1。完整规则及返回字段见 [README.md](README.md#版本号规则与前端联动)。moduleType 必须与解析结果一致；TSF 组件必须属于同一模块。

## 1. SQL 包：国内文本上下传

将以下 JSON 保存为 request.json：

~~~json
{
  "version": "T-BPS_V02.0D_SP01",
  "batchNo": "BATCH_20261116",
  "moduleType": "02.0D",
  "sqlFiles": [
    {
      "name": "create_user.sql",
      "content": "CREATE TABLE demo_user (id INT, host VARCHAR(200));"
    },
    {
      "name": "update_user.sql",
      "content": "UPDATE demo_user SET host = :'ftp_host' WHERE id = :record_id;"
    }
  ],
  "customScripts": [
    {
      "name": "pre_install.sh",
      "content": "#!/bin/bash\necho 'Check environment'\n"
    },
    {
      "name": "uninstall.sh",
      "content": "#!/bin/bash\necho 'Provide the approved rollback procedure here'\n"
    }
  ]
}
~~~

~~~bash
curl -X POST http://localhost:8080/api/pack/execute \
  -H "Content-Type: application/json" --data-binary @request.json -o response.json
~~~

PowerShell 中使用 curl.exe，将命令写在一行或使用 PowerShell 换行符。

响应是 JSON，不能直接作为 ZIP 解压。解码成功结果：

~~~python
import base64
import json
from pathlib import Path

response = json.loads(Path("response.json").read_text(encoding="utf-8"))
for result in response.get("results", []):
    if result["status"] == "success":
        Path(result["fileName"]).write_bytes(base64.b64decode(result["base64Content"]))
    else:
        print(result["type"], result["errorMessage"])
~~~

输出结构：

~~~text
T-BPS_V02.0D_SP01_sql_BATCH_20261116.zip
└── exe/script/version_sql_BATCH_20261116.zip
~~~

version_sql_BATCH_20261116.zip 是真实的内层压缩包，解压后内容为：

~~~text
sqls/
├── install.sh
├── 02_sql_ddl/create_user.sql
├── 03_sql_dml/update_user.sql
├── pre_install.sh
└── uninstall.sh
~~~

查看器里的 .zip!/sqls/ 表示压缩包内部路径，! 不属于文件名。install.sh 按请求顺序调用 SQL，不自动调用 pre_install.sh 或 uninstall.sh。

当前 install.sh 不生成 AUTOPACK_SQL_ROOT、不使用 printf、不加双引号，使用 echo 解码及相对 SQL 路径。

普通客户化参数严格生成 -v record_id=${record_id}；需解码的参数生成 -v ftp_password=`echo ${ftp_password} | openssl enc -a -d`。

~~~bash
unzip T-BPS_V02.0D_SP01_sql_BATCH_20261116.zip -d release_demo
unzip release_demo/exe/script/version_sql_BATCH_20261116.zip -d release_demo/sql_payload
cd release_demo/sql_payload
bash sqls/install.sh
~~~

其他 SQL 产品只需更换 moduleType 和版本号：

| 产品 | moduleType | 版本示例 |
|---|---|---|
| 海外文本上下传 | 02.0H | T-BPS_V02.0H_SP01 |
| 国内文件网关 | 02.1D | T-BPS_V02.1D_SP01 |
| 海外文件网关 | 02.1H | T-BPS_V02.1H_SP01 |

所有产品经过完整打包流程后，DDL 和 DML 都会进入相应分类目录。

## 2. 无 SQL 的海外文件网关

~~~json
{
  "version": "T-BPS_V02.1H_SP01",
  "batchNo": "BATCH_20261116",
  "moduleType": "02.1H",
  "sqlFiles": [],
  "customScripts": []
}
~~~

调用 /api/pack/execute，得到 SQL ZIP，其中 sqls/install.sh 加载环境后输出 Nothing to do...，不调用 gsql。

## 3. 单独 TSF 包：真实二进制制品

以国内文本为例，在本地制品所在目录执行：

~~~python
import base64
import json
from pathlib import Path

files = [
    "T-BPS-DBSE.zip",
    "t20382-linecn-bootstrap.jar",
    "t20382-csptcn-bootstrap.jar",
]
request = {
    "version": "T-BPS_V02.0D_SP01",
    "modules": ["tbpsd_batch", "tbpsd_ol", "tbpsd_web"],
    "moduleFiles": {
        name: base64.b64encode(Path(name).read_bytes()).decode("ascii")
        for name in files
    },
}
Path("request-tsf.json").write_text(json.dumps(request), encoding="utf-8")
~~~

~~~bash
curl -X POST http://localhost:8080/api/tsf/pack \
  -H "Content-Type: application/json" --data-binary @request-tsf.json -o 20261205220000_T-BPS_DFILE_tsf.zip
~~~

成功响应才是 ZIP。请求失败时响应为 JSON，不能继续当 ZIP 使用；稳妥的下载与错误处理见第 6 节。

成功包：

~~~text
20261205220000_T-BPS_DFILE_tsf.zip
├── tbpsd-application-batch/T-BPS-DBSE.zip
├── tbpsd-application-ol/t20382-linecn-bootstrap.jar
├── tbpsd-application-web/t20382-csptcn-bootstrap.jar
└── tsf-package-list.txt
~~~

清单内容示意（哈希以实际文件字节为准）：

~~~text
tbpsd-application-batch/T-BPS-DBSE.zip:<32位MD5>
tbpsd-application-ol/t20382-linecn-bootstrap.jar:<32位MD5>
tbpsd-application-web/t20382-csptcn-bootstrap.jar:<32位MD5>
~~~

其余产品的 modules 与制品：

| 产品 | modules | files |
|---|---|---|
| 海外文本上下传 | tbpso_batch, tbpso_cd, tbpso_ol, tbpso_web | T-BPS-DBSE.zip, t20382-online-bootstrap.jar, t20382-csptos-bootstrap.jar |
| 国内文件网关 | filegw_d | t20382-filegd-bootstrap-1.0.0.jar |
| 海外文件网关 | filegw_o | t20382-filego-bootstrap-1.0.0.jar |

海外 cd / ol 共用同一个制品映射，包内分别放在两个模块目录。每次请求可选本产品内的任意模块组合；不可混合产品。

## 4. 同时生成 SQL 和 TSF

在第 1 节请求中加入：

~~~json
{
  "tsfModules": ["tbpsd_batch", "tbpsd_ol", "tbpsd_web"],
  "tsfModuleFiles": {
    "T-BPS-DBSE.zip": "<真实 ZIP 字节的 Base64>",
    "t20382-linecn-bootstrap.jar": "<真实 JAR 字节的 Base64>",
    "t20382-csptcn-bootstrap.jar": "<真实 JAR 字节的 Base64>"
  }
}
~~~

以上是增补字段，需与 version、batchNo、moduleType 等组成同一个 JSON 对象；尖括号内容必须替换。调用 /api/pack/execute。

也可使用 Python 将第 3 节生成的真实映射合并：

~~~python
import json
from pathlib import Path

request = json.loads(Path("request.json").read_text(encoding="utf-8"))
tsf = json.loads(Path("request-tsf.json").read_text(encoding="utf-8"))
request["tsfModules"] = tsf["modules"]
request["tsfModuleFiles"] = tsf["moduleFiles"]
Path("request-combined.json").write_text(json.dumps(request), encoding="utf-8")
~~~

成功响应 results 包含两项，分别为：

- sql：T-BPS_V02.0D_SP01_sql_BATCH_20261116.zip。
- tsf：20261205220000_T-BPS_DFILE_tsf.zip。

每项均包含 fileSize、Base64、status。两个包需要分别解码保存。

文本模拟仅用于验证组包：单独 TSF 可使用 moduleFileContents，组合请求可使用 tsfModuleFileContents。这些字段会直接保存 UTF-8 文本，不会解码 Base64，也不会生成有效 JAR。

## 5. 部分成功与错误

如果选择了 tbpsd_ol，但既没有传入对应制品，服务运行目录也没有该同名文件，则组合接口返回 HTTP 400，内容示意：

~~~json
{
  "results": [
    {
      "type": "sql",
      "fileName": "T-BPS_V02.0D_SP01_sql_BATCH_20261116.zip",
      "fileSize": 1234,
      "base64Content": "<已完成 SQL ZIP 的 Base64>",
      "status": "success",
      "errorMessage": null
    },
    {
      "type": "tsf",
      "fileName": null,
      "fileSize": 0,
      "base64Content": null,
      "status": "error",
      "errorMessage": "Missing or empty module file: t20382-linecn-bootstrap.jar"
    }
  ]
}
~~~

内部故障使用 HTTP 500，errorMessage 为通用提示；详细原因记录在服务日志中。不要仅根据 HTTP 状态丢弃整个响应，否则会丢失成功 SQL 包。

字段校验错误（如缺少 version）返回字段到错误信息的对象；JSON 无效、单独 TSF 的业务错误返回 {"error":"..."}。这些情况没有 results。

## 6. 同时处理成功下载与失败响应

以下客户端只使用 Python 标准库。默认读取组合请求；可切换到独立 TSF 接口：

~~~python
import base64
import json
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

url = "http://localhost:8080/api/pack/execute"
request_file = "request-combined.json"
# 独立 TSF：
# url = "http://localhost:8080/api/tsf/pack"
# request_file = "request-tsf.json"

request = Request(
    url,
    data=Path(request_file).read_bytes(),
    headers={"Content-Type": "application/json"},
    method="POST",
)
try:
    with urlopen(request) as response:
        status = response.status
        content_type = response.headers.get_content_type()
        body = response.read()
except HTTPError as error:
    status = error.code
    content_type = error.headers.get_content_type()
    body = error.read()

if status == 200 and content_type == "application/octet-stream":
    version = json.loads(Path(request_file).read_text(encoding="utf-8"))["version"]
    Path("tsf_download.zip").write_bytes(body)  # 自定义保存名；服务端附件名使用生成时间_T-BPS_英文模块名_tsf.zip
else:
    response = json.loads(body)
    if "results" not in response:
        print(response)
    for result in response.get("results", []):
        if result["status"] == "success":
            Path(result["fileName"]).write_bytes(base64.b64decode(result["base64Content"]))
            print("已保存", result["fileName"])
        else:
            print("失败", result["type"], result["errorMessage"])

if status >= 400:
    raise SystemExit(1)
~~~

# 文件级和应用级参数配置

页面“04 参数配置”提供文件级和应用级两个批量上传入口。文件级选择 XML，应用级选择 YML/YAML 及一份客户化 XLSX，系统识别组件和 FJ/FK。可继续追加或逐项移除文件。参数配置可随执行码交付，也可凭版本号、批次及有效配置文件单独打包。仅参数配置的包交付参数发布物和流程编排，可登记到版本发布清单。

## 已确认规则

在「系统配置 › 系统配置」按模块、组件和节点维护上传文件名。T-BPS 文件级每个槽位只接受配置指定的一个 `前缀+log4j2.xml`，页面和 multipart 接口均执行该校验。文件级另维护不带扩展名的「配置名称」，供两张参数表使用。文件名大小写不敏感，应用级 YML 与 YAML 后缀等效。参数客户化表可指定 XLSX 文件名；应用级显式槽位调用可用 `validateConfigurationNames=true` 校验文件名。

- DFILE、OFILE 支持文件级；FILEGD、FILEGO 均禁用文件级，忽略 FILEGO 目录中的历史文件级样例。
- 文件级只上传 XML；应用级上传 YML/YAML 和一份两节点共用的参数客户化信息.xlsx。其他清单、文件名、目录和 ZIP 自动生成，仅包含实际上传的组件。
- 配置版本号由前端独立填写，如 v2612.1.0，同时写入“配置版本号”和“发布版本号”。
- 文件级、应用级配置参数信息表的批次取页面原文；“应用软件版本号”取页面完整版本号，如 T-BPS_V02.1D_B30.1，保留版本类型、版本数字和补充版本号。
- 参数配置表及文件名的环境全部为“生产环境”，部署组名沿用各模块附件；页面 T1–T5 仍作为原执行码、Shell 参数表和服务器分组的环境记录。
- XML、YML/YAML、客户化表按原始字节交付，保留 BOM、换行、原编码及占位符。组包不替换 $[xxx]/${xxx}，由发布平台按客户化表处理。
- 每个涉及的组件必须同时上传 FJ、FK。以国内文本联机组件为例，FJ 上传 `tbpsd_log4j2_ol_fj+log4j2.xml`，FK 上传 `tbpsd_log4j2_ol_fk+log4j2.xml`。前缀必须对应已配置的组件和节点。应用级示例为 `tbpsd_application_ol_fj.yml`，客户化表与 YML 一起选择，至多一份 XLSX。

## 交付结构

```text
完整版本号/
└─ exe/
   └─ param/
      └─ 参数配置/
         ├─ 文件级配置/                    # 仅 DFILE/OFILE，上传时生成
         │  ├─ T-BPS+nm+fj_日期_时间.zip
         │  ├─ T-BPS+nm+fk_日期_时间.zip
         │  ├─ T-BPS+fj+文件级配置参数批量发布信息_时间戳.xlsx
         │  └─ T-BPS+fk+文件级配置参数批量发布信息_时间戳.xlsx
         └─ 应用级配置/                    # 上传时生成
            ├─ 参数客户化模板-应用级.zip
            ├─ T-BPS+fj+生产环境+时间戳.xlsx
            └─ T-BPS+fk+生产环境+时间戳.xlsx
```

时间取生成时的北京时间。文件级 ZIP 日期时间为 yyyy-MM-dd_HHmmss，Excel 时间戳为 yyyyMMddHHmmss；同一次生成共用时间戳。

文件级每节点 ZIP 交付模板规定的 `…+log4j2.xml` 和《文件级配置参数信息》。其「配置名称」与 ZIP 外同节点的《文件级配置参数批量发布信息》一致。例如国内文本联机 FJ 两张表都填 `tbpsd_log4j2_ol_fj`。下发文件名为 `log4j2.xml`，下发路径为 `/appuser/logconfig/`。

应用级 ZIP 内包含 g02-fj/、g02-fk/ 两目录及其组件 YML，以及原样上传的参数客户化信息.xlsx、自动生成的应用级配置参数信息.xlsx。客户化表首行 B/C 列分别为 g02-fj、g02-fk，A 列为参数引用，D 列可为备注；参数值不写入清单或日志。

生成 Excel 沿用附件表头、样式，仅替换数据行并按内容扩列。外部发布表的 sheet 名同步改为真实 fj/fk 节点，避免保留附件的 ej/e1 占位符。

## 组件与流程编排

DFILE：batch/ol/web；OFILE：batch/cd/ol/web；FILEGD/FILEGO：各自 filegw。允许文件级与应用级选择不同组件。

参数发布涉及的实际部署组会纳入流程编排的“应用发布”及 TSF 部署组作业；相同部署组去重。即使执行码没有对应 JAR，仍保留参数发布作业。是否生成二进制 TSF 包、文本模块独立启停服务器，仍只按实际执行码制品判断，不因上传参数配置而虚构 JAR 或启停命令。

## 接口

GET /api/configuration/catalog?version=完整版本号：返回当前模块的组件、节点、配置名、文件名及部署组映射；不含客户化值。

POST /api/release/pack 和 POST /api/release/deployflow/validate 均接受可选配置字段：

| multipart 字段 | 内容 |
|---|---|
| configurationVersion | 共用配置版本号 |
| fileConfig_组件编码_fj / fileConfig_组件编码_fk | 文件级 XML，两节点成对 |
| applicationConfig_组件编码_fj / applicationConfig_组件编码_fk | 应用级 YML/YAML，两节点成对 |
| parameterCustomization | 参数客户化信息 XLSX，应用级必传 |

组件编码沿用现有 TSF 枚举，如 tbpsd_ol、tbpso_cd、filegw_d、filegw_o。例如国内网关的字段为 applicationConfig_filegw_d_fj 和 applicationConfig_filegw_d_fk。缺少对应节点、客户化表、配置版本号，或文件类型/模块不符时返回 400。XML 要求可解析并禁止 DOCTYPE/外部实体，YML 不转换编码、不执行内容。

每个配置文件和客户化表非空且最多 10 MB，配置总计最多 50 MB。执行码仍限 500 MB，手工流程表最多 10 MB，总 multipart 上限为 600 MB。重复提交相同配置位置会报错，避免覆盖。上述输入完整性错误与流程表的“不阻断建议”是不同的处理范围。

## 验证

后端完整回归 87 项通过。批量入口调整后前端 12 项测试通过，新增文件名自动识别、节点重复和多客户化表提示验证。接口覆盖四模块、两节点配对、仅上传组件的清单、生产环境、前端完整版本号和原始批次一致、原始文件字节保留、XML 安全读取及重复上传等边界；覆盖 B、SP、PTF 版本及整数、补充版本号。

浏览器完成四模块的组件选择、上传、缺节点提示、流程核对及下载；网关文件级禁用和移动端无横向溢出检查通过。实际下载包已逐字节核对 XML、YML 和客户化表，验证清单环境/版本、Office XML 命名空间，并渲染生成表检查布局。演示输出位于 examples/generated/20261118_configuration/，不含附件中的真实客户化值。

批量入口另完成四模块全组件、多文件的一次选择和追加验证，确认每项仅一个上传入口且没有勾选框。下载内容逐字节及元数据验证通过，结果位于 examples/generated/20261118_configuration_bulk/；后端打包接口保持不变。

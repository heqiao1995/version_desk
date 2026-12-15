# VersionDesk — 版本工作站

办理打包、登记、生产任务和接口汇总，请查阅 [VersionDesk 用户手册](USER_GUIDE.md)。

基于 Java 8、Spring Boot 2.7.18、Maven 和 Apache Commons Compress 的版本交付工具。包含前端打包工作台，上传混合执行码 ZIP，生成包含 exe 和 reldoc 的完整版本发布包；同时保留 JSON SQL/TSF 打包接口。

服务不编译业务应用，不执行 SQL，不连接数据库，不自动部署。完成包、发布标记和生产接口汇总保存在本地工作站数据目录；大包使用磁盘文件和流式下载。临时准备结果继续短暂缓存，用于校验及补充执行码。

## 版本工作站

版本交付区提供版本打包、发布清单、版本比对和版本合并。「版本打包」生成的包自动登记为未发布。「版本比对」可将上传的交付 ZIP 与已登记的 B 版（含补充版）或系统合并的 SP 比对，逐文件选用并下载新的交付包，也可以核对补充 B 版相对前版的整包差异。B 功能测试版及其补充版核对 SQL 后标记已发布，同步生产接口汇总。SP 正式版与 PTF 补丁版只记录发布状态。功能测试版可标记为已作废，合并时自动排除。

接口汇总按模块导入初版 XLSX，统一维护生产台账；T1–T5 仅记录打包环境。以 `wttfileregexp.apsysid` 判断文件类型增删，关联 FTP、权限信息，提供明细、自动转发、权限视图。复杂 SQL 提供文件/行号提示，未确认前不自动应用。

接口汇总也支持再次导入 XLSX 更新：先预览差异、确认后按 apsysid 合并，缺失的原记录保留，删除线表示删除。保留已发布记录、更新历史及原表；撤销旧版本时保留后续导入覆盖的数据。文件类型支持输入联想筛选。

默认持久化目录为启动工作目录下 `data/workstation`。迁移时须连同该目录复制；建议设置 `AUTOPACK_WORKSTATION_DIRECTORY` 为固定绝对路径。完整操作、解析范围、存储和 API 见 [版本管理员工作站](WORKSTATION.md)。

## 构建与运行

构建固定使用 JDK 1.8、Maven 3.3.9。先将 JAVA_HOME 指向 JDK 1.8，再使用项目自带 Maven Wrapper；首次运行需要下载 Maven 和依赖。IDEA 的项目 SDK、Maven 导入器和 Maven Runner 也应使用 JDK 1.8。

~~~bash
./mvnw test
./mvnw package
java -jar target/versiondesk-1.0.0-SNAPSHOT.jar
~~~

默认端口为 8080，配置见 src/main/resources/application.yml。默认 `com.autopack` 日志级别为 INFO；排查问题时可加启动参数 `--spring.profiles.active=dev` 改为 DEBUG。`server.tomcat.connection-timeout` 保持 600 秒，用于慢速网络上传 500 MB 执行码时不被中途断开。

Windows PowerShell 使用 `./mvnw.cmd test`、`./mvnw.cmd package`。Wrapper 固定 Maven 3.3.9；构建会检查 Maven 必须为 3.3.9、Java 必须为 1.8。直接使用已安装 Maven 时同样需要满足这两个版本。

前端使用 Vue 2.6.14 渲染交付包预览，使用 Jest 24.9.0 执行前端测试。Vue 浏览器资源位于 frontend/vendor，随 JAR 交付。开发前端时执行 `npm --prefix frontend ci` 和 `npm --prefix frontend test`。依赖版本由 package-lock.json 锁定。

启动后打开 **http://localhost:8080/** 即可使用前端。前端模块位于 [frontend](frontend/README.md)，随 Maven 一起打入 JAR，无需 npm install 或单独启动前端服务。

## 前端完整版本打包

执行码上传后可生成真实交付目录，展开系统生成的 ZIP，勾选删除上传的 SQL、Shell、JAR 等文件。删除后重新生成相关脚本、参数表、服务器分组与自动流程，历史登记包保持不变。详见 [真实目录与执行码编辑](DELIVERY_EDITING.md)。

未上传 `pre_install.sh` 时，系统可根据最终 SQL 与四模块表结构生成 UPDATE / DELETE 的安装前备份脚本，并配套生成 `uninstall.sh`，同步更新参数表、服务器分组和流程编排。已上传的备份、回退脚本优先保留。回退默认使用当前批次和版本唯一的完整备份，多份时停止并要求指定目录；不支持的语句提示人工处理。规则、执行方法及恢复限制见 [SQL 自动备份与回退](SQL_BACKUP.md)。

输入完整版本号、自由文本投产批次（如 2611、26年12月独立），上传执行码、参数配置或两者，再点击“生成并下载版本包”。测试环境可选 T1–T5，选择“不指定”可清除。页面提供版本自动识别、打包结构预览、上传进度、错误提示和再次下载。

以 T-BPS_V02.0H_B30.1 为例：

~~~text
T-BPS_V02.0H_B30.1.zip
├── exe/
│   ├── script/
│   │   └── version_sql_26_12.zip
│   ├── 20261205220000_T-BPS_OFILE_tsf.zip
│   └── deployflow/
│       └── T-BPS_O-FILE_26年12月独立_流程编排.xlsx
└── reldoc/
    ├── 环境参数_T-BPS_OFILE_T3_红字客户化.xlsx
    └── 脚本服务器分组__T-BPS_O-FILE_日期_时间.xlsx
~~~

所有系统生成 ZIP 都直接包含下一级内容，不增加与压缩包同名的包装目录：版本包根目录为 `exe/`、`reldoc/`，SQL 包根目录为 `sqls/`，TSF 包根目录为组件目录及清单；参数配置包直接包含配置文件、业务目录及相应表格。版本交付包不包含系统 JSON 日志、SQL 备份分析报告、流程校验报告或 release-info.json；打包信息与报告仅保存在服务端，页面通过准备接口的 packaging / validation 查看。使用解压软件的“解压到同名文件夹”功能时，软件仍可能自行创建同名目录，该目录不是包内条目。上传的 JAR、T-BPS-DBSE.zip 等制品原样交付。

- `.sql` 按现有规则整文件归入 DDL/DML，按上传 ZIP 中的文件顺序生成 gsql；不会重排为 DDL 先执行。
- `.sh` 放入脚本包的 sqls/；系统重新生成 install.sh，上传的同名安装脚本不交付。其他 Shell 仅随包交付，不自动执行。SQL/Shell 必须为 UTF-8，Shell 统一 LF、0755 权限。
- JAR 与 T-BPS-DBSE.zip 按当前模块枚举中的准确制品名自动匹配。海外 t20382-online-bootstrap.jar 同时匹配 cd 和 ol，分别交付；源字节不改变，清单按实际内容生成 MD5。
- 允许上传 ZIP 中有包装目录，归档时取文件基本名；不同目录中存在同名文件（忽略大小写）会报错，避免覆盖。不递归展开制品内层 ZIP。
- 中文 Windows 压缩工具常用 GBK 保存文件名且不设置 UTF-8 标志。条目未设置该标志、且名称不是合法 UTF-8 时按 GBK 解码；设置了 UTF-8 标志或本身是合法 UTF-8 的名称保持不变。
- 无法识别或不属于当前版本模块的文件明确报错；不会静默丢弃。只有原 install.sh、没有其他有效执行码时也会报错。
- 有执行码时生成 SQL 包及脚本下发文档。有 JAR 或批处理制品时，TSF ZIP 直接放在 `exe/` 根目录。仅有参数配置时交付配置发布物、流程编排和空 `reldoc/` 目录。
- 批次原文与测试环境记录在服务端打包信息中；用于 ZIP 文件名的批次去除首尾空格，将斜杠、反斜杠、冒号及其他 Windows 非法文件名字符替换为 `_`，末尾点或空格也替换为 `_`。批次最多 100 个字符，禁止换行和控制字符。
- 测试环境作为交付标识记录。留空时，版本登记及客户化参数、脚本服务器分组表的环境列留空，客户化参数表文件名省略环境段。
- 执行码 ZIP 最大 500 MB，展开内容最多 1 GB、最多 2000 个文件和目录。SQL/Shell 文本内容合计最多 50 MB；JAR 和批处理制品落盘处理，不转换为 Base64。拒绝损坏、加密、不安全路径、符号链接和重复文件。ZIP 本身无法打开或读取时返回 400“无法读取执行码 ZIP”；服务端写临时文件失败（磁盘满、权限）属于服务器错误，返回 500。

真实四模块混合输入与完整输出见 [完整版本样例](examples/generated/20261117_customer_parameters/README.md)。

流程编排支持按版本自动生成，或上传手工 XLSX 核对后原样交付。页面给出问题位置、原因及修改建议，报告保存在服务端，不写入交付 ZIP；表格业务问题均不阻止打包。规则、接口及网关停服映射说明见 [流程编排](DEPLOYFLOW.md)。

页面“04 参数配置”中文件级、应用级各提供一个批量上传入口，无需勾选，按文件名自动识别组件和两节点。文件级选择 XML，应用级同时选择 YML/YAML 和客户化 XLSX，生成清单及 ZIP，交付至 `exe/param/参数配置/`。网关禁用文件级；参数配置环境统一为生产环境，上传内容原样保留。规则、目录及接口见 [参数配置](CONFIGURATION.md)。

### 客户化参数 Excel

完整版本上传接口自动生成 `reldoc/环境参数_T-BPS_{英文模块名}_{环境}_红字客户化.xlsx`，与 exe 同级；目录名称按最新规范为 reldoc。

参数以最终交付的 Shell 为准：扫描系统生成 install.sh 及随包 Shell 的 `${参数名}`，包括数据库连接变量，按首次出现顺序去重；忽略注释、单引号字面量、转义引用及引用前已赋值的普通局部变量（包括 `then X=1`、`do X=1`、`a && X=1`、`a || X=1` 这类前缀后的赋值，以及 `read -r x`、`while read a b`、`... | while read line` 读入的变量）。各脚本独立识别局部变量；已被替换的原 install.sh 不参与。支持普通引用及 `${name:-default}` 等带默认值的引用，不执行脚本，也不进行动态间接变量名求值。

保留附件的“填写说明”和“环境变量参数”两个工作表、六个正式列及密码行右侧说明。产品为 T-BPS，环境为页面所选值，参数 VALUE 全部留空；数据行 B 列（环境）和 D 列（VALUE）字体为红色，其他正式列为黑色。无参数时仍生成只有表头的参数表。

“填写说明”是原附件的固定模板，包含原有文字、示例、合并单元格和格式，组包时原样带入，不按本次环境或模块改写；仅“环境变量参数”按本次脚本生成。

“是否隐藏VALUE”按 KEY 不区分大小写判断，含 pass（包括 passwd、password）或 pwd 则为“是”，其余为“否”。这是填写表中的隐藏标记，不代表已经写入密码或设置 Excel 文件加密。密码行保留附件的 OpenSSL 编码填写示例；运行时原有 SQL 解码规则不因此改变。

备注优先使用附件中同名参数的中文说明（仅保留 KEY/备注，不带入历史 VALUE）；新参数按词典翻译。无法确定的业务缩写保留原文并标注“含义待确认”。词典在 `src/main/resources/templates/parameter-remarks.json`，模板在同目录 customer-parameters.xlsx。

~~~bash
curl http://localhost:8080/api/pack/health
~~~

Windows PowerShell 中使用 curl.exe，避免旧版 PowerShell 的 curl 别名。若本机 Maven 配置指定了其他 Java 编译版本，需要使用与项目兼容的设置。测试详情见 [KNOWLEDGE_BASE.md](KNOWLEDGE_BASE.md)。

## API

JSON 接口使用 Content-Type: application/json；完整版本上传接口使用 multipart/form-data。

| 方法和路径 | 用途 | 成功响应 |
|---|---|---|
| GET /api/pack/health | 健康检查 | 文本 |
| POST /api/release/pack | 上传混合执行码，生成完整版本包 | application/zip，附件名 {version}.zip |
| POST /api/release/prepare | 上传一次，核对流程并在磁盘准备版本包 | JSON：token、fileName、size、expiresAt、downloadUrl、validation、inputs、changes |
| POST /api/release/prepared/{token}/supplement | 补充 ZIP/SQL/Shell/JAR，沿用原上下文生成新结果 | JSON：新 token、inputs 执行码清单、changes 新增/覆盖清单及校验结果 |
| GET /api/release/prepared/{token} | 检查准备结果是否可用 | 同上；不存在或过期返回 410 |
| GET /api/release/prepared/{token}/download | 从磁盘下载已准备的版本包 | application/zip；不重新上传和组包 |
| DELETE /api/release/prepared/{token} | 删除准备结果及临时文件 | 204，可重复调用 |
| POST /api/release/deployflow/validate | 按执行码核对自动/手工流程表，问题不阻断打包 | JSON：errors、suggestions、packAllowed |
| GET /api/configuration/catalog?version=完整版本号 | 当前模块的配置组件、节点及命名映射 | JSON，不含客户化值 |
| GET /api/version/parse?version=完整版本号 | 解析版本，供前端识别模块和版本类型 | JSON |
| POST /api/pack/execute | SQL 打包，可附带 TSF 打包 | JSON，results 中为各 ZIP 的 Base64 |
| POST /api/tsf/pack | 单独生成 TSF 包 | application/octet-stream，附件名 {yyyyMMddHHmmss}_T-BPS_{英文模块名}_tsf.zip |

完整版本上传提供 `version`、`batchNo`，执行码和参数配置至少提供一类。`environment` 可省略，填写时须为 T1–T5。`executionArchive` 接收 ZIP，`/prepare` 支持重复的 `supplements` 文件字段。`deployFlow` 可选，接收最大 10 MB 的手工 XLSX，按原字节交付。系统识别模块及 TSF 组件。表格业务问题给出建议并允许打包。文件大小、类型或执行码读取失败返回 400/413，服务异常返回 500 和 JSON error。完整上传示例见 [接口示例](PACK_EXAMPLES.md)。

参数配置另支持 configurationVersion、fileConfig_组件编码_节点、applicationConfig_组件编码_节点、parameterCustomization。每个涉及的组件必须同时上传 fj/fk，应用级必须附客户化 XLSX；配置总计最多 50 MB，单文件最多 10 MB，总请求上限为 600 MB。参数环境固定为生产环境；上方 T1–T5 的原有用途保持不变。

页面的流程校验与打包共用 `/api/release/prepare` 的准备结果。同一组输入只上传、解析、组包一次；点击打包或再次下载直接读取磁盘结果。修改版本信息、主 ZIP、参数配置或手工流程表会废弃旧结果，下一次操作重新准备；补充执行码使用下述接口复用原输入。结果最多保留 30 分钟、最多两份；到期或被新结果淘汰后返回 410，需要重新生成。每个服务实例同时只执行一个完整版本组包或校验任务，忙时返回 429。旧 `/pack` 与 `/deployflow/validate` 接口保留，但客户端分别调用它们仍是两次独立请求。

### 合并为正式版本（SP）

“版本合并”页的“合并为正式版本（SP）”把同一模块、同一投产批次下已登记的功能测试（B）版本，包括 B30.1 这类补充版本，合并成一个 SP 版本。选择投产批次后默认勾选该批次全部 B 版本，可取消勾选，再填写完整 SP 版本号（如 `T-BPS_V02.0D_SP30`），点击“合并并生成正式版本”。接口为 `POST /api/release/merge`（`{"version":"…","versionIds":["…"]}`），返回内容与 `/api/release/prepare` 相同并增加 `merge` 摘要，可下载，也可登记到版本发布清单（登记后为未发布）。

- 合并已登记版本时，按各版本的 `sourceFiles` 清单恢复源文件。SQL、Shell 来自 `exe/script/` 下的 SQL ZIP，JAR 和批处理制品来自 `exe/` 根目录的 TSF ZIP。合并时也支持读取旧包的 `exe/tsf/` 路径。
- 按版本号顺序（B30、B30.1、B30.2…）依次合并，同名文件（忽略大小写）后者覆盖前者，保留原来的位置；覆盖明细在页面和包内 `release-info.json` 的 `mergeOverrides` 中列出，来源版本记录在 `mergedFrom`。
- 安装脚本、自动备份与回退脚本、客户化参数表、服务器分组表、流程编排均按合并后的内容重新生成；人工上传的 `pre_install.sh`、`uninstall.sh` 作为源文件保留。参数配置（exe/param）和手工上传的流程编排不会合并。
- 打包环境取参与合并的最后一个版本。参与合并的版本必须全部是 B 类型、同模块、同批次；SP 版本号必须是 SP 类型且不能与已登记版本重复。合并期间所选版本不能被删除。

### 执行码上传、追加与覆盖

“03 执行码”只有一个上传入口，可多选、可多次追加 ZIP 或单独的 `.sql`、`.sh`、`.jar`，不再要求先上传 ZIP。首次选择时，若第一个文件是普通 ZIP，则作为主 ZIP（`executionArchive`），其余文件按顺序作为补充；否则全部作为补充，在空的基础上合并（此时 `/api/release/prepare` 可不带 `executionArchive`，`sourceArchive` 记为 null）。之后再选择的文件一律追加。直接补充名为 `T-BPS-DBSE.zip` 的文件时按批处理组件制品交付；名为 `dist.zip` 的文件是版本的前端代码，其他 ZIP 按执行码压缩包解析。

前端代码只适用于 DFILE、OFILE：上传打好的 `dist.zip`（直接选择，或放在执行码 ZIP 的任意目录下），系统不展开，原样放进 SQL 包的 `static/dist.zip`，与 `sqls/` 平级；install.sh 不处理它。系统同时在 SQL 包根目录生成 `static_install.sh`（备份 `/appuser/web-front/bps/dist.zip` 到 `/appuser/install_backup/{批次}_backup/dist.zip_{批次}_backup`，再复制并解压新包）和 `static_uninstall.sh`（恢复备份并解压），在 SQL 包根目录执行；批次与 `version_sql_{批次}.zip` 相同，含空格等特殊字符时路径加单引号。用户不能上传同名脚本。脚本服务器分组表增加 `T-BPS_D-FILE_FJ静态服务器1/2`、`…FK静态服务器1/2`（OFILE 为 `T-BPS_O-FILE_`），正向 `sh static_install.sh`、回退 `sh static_uninstall.sh`；流程编排在正向 SQL 部署（OFILE 为正向SQL安装）之前增加“版本部署 › 静态资源部署”阶段，作业为机房1节点1至机房2节点2静态资源部署。可以只上传 dist.zip，此时仍生成 SQL 包（含 `sqls/install.sh`、两个前端脚本与 `static/dist.zip`）。FILEGD、FILEGO 上传 dist.zip 返回 400；单个 dist.zip 不能为空、不超过 100 MB。合并 SP 时取版本顺序中最后一份 dist.zip。普通 ZIP 内部仍不允许重复文件名、不安全路径、符号链接或未知类型文件。

主 ZIP 与各次补充按页面列表顺序合并，依据文件名（忽略目录和大小写）识别同一文件，后上传的覆盖之前的内容，其他文件保留。已有 SQL 的执行位置保持不变，新增 SQL 放到后面；安装脚本仍由系统重新生成。JAR 的模块归属仍须与版本匹配，制品输出名称使用模块规范名称。

校验或打包后显示本次新增、覆盖文件及合并后的执行码清单。已经有有效准备结果时，前端只将待合并文件发往 `POST /api/release/prepared/{token}/supplement`，不会再上传原大 JAR、配置或手工流程表；服务端从私有源文件快照重新生成 ZIP、校验报告及文档，并返回新 token。旧版内容在补充失败时保留，失败文件可从待合并列表移除后重试。成功合并的列表行只读；如需整体重置，请移除主 ZIP 再重新选择。

补充接口沿用原版本号、批次、环境、参数配置、客户化表和手工流程表。修改这些表单输入会使旧准备结果失效，下一次重新上传主 ZIP 及当前选择的补充内容。刷新页面或缓存过期后同样需要重新准备。补充输入每份最多 500 MB、单次请求合计最多 600 MB（页面为表单头预留约 1 MB）；超过时先校验主包，再分批补充。一次补充展开累计最多 1 GB、2000 条目，合并后的执行码也最多 1 GB、2000 个文件，SQL/Shell 合计仍限 50 MB。合并上限在解压补充文件时就按“已合并内容 + 正在解压的文件”累计判断（同名覆盖扣除被覆盖文件），超出即停止，不必等全部解压完。

完整版本的源文件、TSF 内层 ZIP 和最终 ZIP 不再整包读入 Java 堆。准备结果临时保留最终 ZIP 和用于继续补充的私有源文件/配置快照；中间 TSF ZIP 与被覆盖的源文件副本会被清理。快照不进入交付版本包，不会通过下载接口公开。未修改的大文件优先通过硬链接复用，不支持时流式复制。补充采用独立工作目录，成功后才公布新结果；失败、主动废弃、缓存过期/淘汰和正常退出会清理相应文件，正在被补充或下载使用的文件延后到操作结束再清理。程序被强制结束时可能遗留临时目录；服务启动时及之后每小时自动删除 `java.io.tmpdir` 下修改时间超过 6 小时、且不属于当前缓存的 `auto-pack-release-*` 和 `auto-pack-upload-*`。源快照会增加临时磁盘用量；海外同一 JAR 会同时交付 cd/ol，输出可能超过上传大小。可用 Java 启动参数 `-Djava.io.tmpdir=已有临时目录` 指定磁盘位置。

前端准备请求超时为 10 分钟，Tomcat 连接超时为 600 秒。若经反向代理访问，还应同步调整代理的上传大小和超时。这里的 MB/GB 按二进制容量计算，500 MB 为 524288000 字节。

原 JSON 组合接口始终先生成 SQL 包，再按需生成 TSF 包。只需要 TSF 时使用 /api/tsf/pack。

### 版本号规则与前端联动

version 必须填写完整版本号：`T-BPS_V{模块编码}_{版本类型}{数字}`，例如 `T-BPS_V02.0D_B30`、`T-BPS_V02.0D_B30.1`。当前支持产品 T-BPS，字母大小写固定。

| 模块编码 | 中文名 | 英文名 |
|---|---|---|
| 02.0D | 国内文本上下传 | DFILE |
| 02.0H | 海外文本上下传 | OFILE |
| 02.1D | 国内文件网关 | FILEGD |
| 02.1H | 海外文件网关 | FILEGO |

| 版本类型 | 含义 |
|---|---|
| B | 功能测试版本 |
| SP | 正式版本 |
| PTF | BUG修复版本/补丁版本 |

数字允许非负整数或一个小数点分隔的数字段，例如 30、30.1、01；不支持正负号、多级数字段或空白。按字符串保留原始编号：SP01 不会变成 SP1，30.10 不会变成 30.1。B30.1 表示 B30 的第 1 个功能测试补充版本；其他类型也支持相同的小数格式。系统不自动递增、不校验基础版本是否已存在、不比较版本先后。

前端在版本号填写完整后调用 `GET /api/version/parse?version=T-BPS_V02.0D_B30.1`，成功返回：

~~~json
{
  "version": "T-BPS_V02.0D_B30.1",
  "productName": "T-BPS",
  "moduleCode": "02.0D",
  "moduleName": "国内文本上下传",
  "moduleEnglishName": "DFILE",
  "versionType": "B",
  "versionTypeName": "功能测试版本",
  "versionNumber": "30.1",
  "baseVersion": "T-BPS_V02.0D_B30",
  "supplementNumber": "1"
}
~~~

整数版本的 baseVersion 为自身，supplementNumber 为 null。非法或缺失版本返回 HTTP 400 和 `{"error":"..."}`。前端用 moduleCode、moduleName、versionType 等显示识别结果；输入变化时清除旧结果并取消过期解析请求。完整组包时组件由服务端自动识别，无须用户勾选。

JSON SQL 打包的 moduleType 仍必填，必须与版本号的模块一致；TSF 所选组件也必须属于该模块。完整版本上传接口自动解析 moduleType 和 TSF 组件。原来的 V02.0D_SP01 等不含产品名的版本号不再接受。JSON 组合请求中 SQL 成功后 TSF 模块不匹配，仍保留 SQL 包并返回 HTTP 400。

### SQL / 组合请求

~~~json
{
  "version": "T-BPS_V02.0D_SP01",
  "batchNo": "BATCH_20261116",
  "moduleType": "02.0D",
  "sqlFiles": [
    {
      "name": "create_table.sql",
      "content": "CREATE TABLE demo (id INT, host VARCHAR(200));"
    },
    {
      "name": "update_config.sql",
      "content": "UPDATE demo SET host = :'ftp_host' WHERE id = :record_id;"
    }
  ],
  "customScripts": [
    {
      "name": "pre_install.sh",
      "content": "#!/bin/bash\necho 'Pre-install checks'\n"
    }
  ]
}
~~~

要同时打 TSF 包，再加入 tsfModules 和 tsfModuleFiles（Base64）或 tsfModuleFileContents（UTF-8 文本），格式见 [PACK_EXAMPLES.md](PACK_EXAMPLES.md)。

成功返回：

~~~json
{
  "results": [
    {
      "type": "sql",
      "fileName": "T-BPS_V02.0D_SP01_sql_BATCH_20261116.zip",
      "fileSize": 1234,
      "base64Content": "<ZIP 的 Base64，需客户端解码保存>",
      "status": "success",
      "errorMessage": null
    }
  ]
}
~~~

fileSize 为解码后 ZIP 的字节数，示例数字仅用于说明。不要把 JSON 响应直接存成 ZIP。

## SQL 包规则

~~~text
{version}_sql_{batchNo}.zip
└── exe/
    └── script/
        └── version_sql_{batchNo}.zip   ← 实际的内层 ZIP 文件
~~~

内层 version_sql_{batchNo}.zip 解压后的内容：

~~~text
sqls/
├── install.sh
├── 02_sql_ddl/
│   └── create_table.sql
├── 03_sql_dml/
│   └── update_config.sql
└── pre_install.sh
~~~

**SQL 发布包为双层 ZIP。version_sql_批次号.zip!/sqls/ 里的 ! 只是压缩包查看器展示内部路径的标记，包内文件名不带 !。自定义脚本仅随包交付，由发布平台或人工调用，install.sh 不自动执行前置、后置或卸载脚本。**

SQL ZIP 的批次取本次前端输入：`26年12月独立批次` 或 `26年12月独立` 生成 `version_sql_26_12.zip`，月份不补零（如 `27年1月独立批次` 对应 `version_sql_27_1.zip`）。其他批次沿用原命名，例如 `2612全量` 对应 `version_sql_2612全量.zip`；非法文件名字符仍做安全替换。该转换仅作用于 SQL ZIP 名称及前端预览；流程编排文件名、文件级和应用级配置参数信息表的批次仍保留前端输入原文（文件名另做安全替换）。应用软件版本号使用前端完整版本号，例如 `T-BPS_V02.0D_B30.1`。清单 `batchNo` 保留原文，`sqlBatchFileName` 记录 SQL ZIP 实际批次后缀。

SQL 分类规则：

- 文件名包含 02_sql_ddl / sql_ddl 或 03_sql_dml / sql_dml 时，优先按文件名分类。
- 否则跳过注释、引号区域和 BOM，按第一个可识别语句关键词分类。
- CREATE / ALTER / DROP / TRUNCATE / RENAME / COMMENT / GRANT / REVOKE 归 DDL。
- INSERT / UPDATE / DELETE / SELECT 归 DML；空内容或不能识别时归 DML。
- 一个文件不拆分；混合 DDL/DML 文件保持整体，按上述规则分类。
- 执行顺序严格沿用 sqlFiles 数组顺序，不会自动把 DDL 排在 DML 前。
- targetSubDir 为服务端分类结果；即使客户端传入，也会重新计算。

install.sh 使用 Bash，按要求使用 sqls/... 相对路径，不生成 AUTOPACK_SQL_ROOT。先解压外层 ZIP，再解压 exe/script/version_sql_{batchNo}.zip；进入内层解压结果中包含 sqls/ 的目录，执行 bash sqls/install.sh。gsql 的 -L 日志写入当前工作目录，因此该目录需要可写。SQL 和文件名保持 UTF-8；内层 ZIP 中的 .sh 脚本统一 LF 换行，并设置 0755 权限；其他条目设置 0644。

### 产品与数据库参数

| moduleType | 产品 | DB 变量 | 用户名处理 | 密码处理 |
|---|---|---|---|---|
| 02.0D | 国内文本上下传 | TBPSD_BATCH_GAUSS_HOST/PORT/SID/USER/PASSWORD | Base64 解码 | Base64 解码 |
| 02.0H | 海外文本上下传 | TBPSH_BATCH_GAUSS_HOST/PORT/SID/USER/PASSWORD | Base64 解码 | Base64 解码 |
| 02.1D | 国内文件网关 | gd_dbhost / gd_db_port / gd_dbname / gd_db_user / gd_db_passwd | 明文 | Base64 解码 |
| 02.1H | 海外文件网关 | go_dbhost / go_db_port / go_dbname / go_db_user / go_db_passwd | 明文 | Base64 解码 |

02.0D 会 source /appuser/batch-dbse/ap/config/bpsBIConfig.Conf；02.0H 会 source /appuser/batch-dbse/ap/config/custom_init_Params.Conf。所有模块都会 source /etc/profile。

02.0D、02.0H 的数据库五参数由发布平台后台维护：install.sh 等脚本照常使用，但红字客户化参数表和脚本服务器分组的“引用环境变量”页不再列出。网关模块的数据库参数仍然列出。

变量支持 :name 和 :'name'，名称需符合 [A-Za-z_][A-Za-z0-9_]*，重复变量按首次出现去重。跳过注释、字符串、双引号标识符、美元引用正文及 :: 类型转换；保留 ftp_host、ftp_port 等业务变量。数据库变量按当前模块完整名称匹配过滤，保留原有 gd_db_user 例外：SQL 中引用时仍通过 -v 传入。

_PASSWORD / _PASSWD / _FTPPASSWD 后缀（不区分大小写）的业务变量使用 -v ftp_password=`echo ${ftp_password} | openssl enc -a -d` 格式，解码后传入；数据库中需解码的用户名、密码同样处理。其余客户化参数严格使用 -v record_id=${record_id} 格式，变量名与大括号内名称一致。生成命令不加双引号、不使用 printf；普通文件路径直接输出，特殊文件名使用单引号转义。变量值按 Shell 未引用展开规则处理，不保证包含空格、通配符的值能作为单个参数传递。Base64 是编码，不是密码加密。

目标服务器需要 Bash、gsql、OpenSSL、对应配置文件及环境变量。当前沿用原有 SQL 执行策略，没有额外加入 ON_ERROR_STOP、事务封装或自动回滚，也不执行 SQL 语法校验。

## TSF 包规则

~~~text
{yyyyMMddHHmmss}_T-BPS_{英文模块名}_tsf.zip
├── {模块目录}/{制品文件}
└── tsf-package-list.txt
~~~

时间戳取生成时的 Asia/Shanghai 时间，共 14 位（年月日时分秒），只出现在 ZIP 文件名中；ZIP 内不再有时间目录，直接放各组件目录及 tsf-package-list.txt。例如 20261205220000_T-BPS_DFILE_tsf.zip。完整版本、单独 TSF 下载和组合打包接口使用同一命名规则；重新生成的包才应用新规则，历史登记包不改写。准备响应 packaging 的 tsfArchive 指向实际 TSF 包路径，无 TSF 时为 null。清单每行格式为 模块目录/制品文件:32位小写MD5，按所选模块顺序生成，摘要对应包内实际字节。

| 模块代码 | 模块目录 | 制品文件 | 产品后缀 |
|---|---|---|---|
| tbpsd_batch | tbpsd-application-batch | T-BPS-DBSE.zip | DFILE |
| tbpsd_ol | tbpsd-application-ol | t20382-linecn-bootstrap.jar | DFILE |
| tbpsd_web | tbpsd-application-web | t20382-csptcn-bootstrap.jar | DFILE |
| tbpso_batch | tbpso-application-batch | T-BPS-DBSE.zip | OFILE |
| tbpso_cd | tbpso-application-cd | t20382-online-bootstrap.jar | OFILE |
| tbpso_ol | tbpso-application-ol | t20382-online-bootstrap.jar | OFILE |
| tbpso_web | tbpso-application-web | t20382-csptos-bootstrap.jar | OFILE |
| filegw_d | tbpsd-service-filegw | t20382-filegd-bootstrap-1.0.0.jar | FILEGD |
| filegw_o | tbpso-service-filegw | t20382-filego-bootstrap-1.0.0.jar | FILEGO |

同一次 TSF 打包的模块必须属于同一产品变体，且不能重复。batch / ol / web 简写不是有效模块代码。

制品来源优先级：

1. moduleFiles：文件名 → 文件原始字节的 Base64，真实 JAR/ZIP 应使用此字段。
2. moduleFileContents：文件名 → UTF-8 文本，不能把 Base64 放在此字段期待自动解码。

制品只能来自请求本身。服务不再回退读取运行目录下的同名文件，两个字段都没有提供时按“制品缺失”返回 400。

组合接口对应字段为 tsfModuleFiles 和 tsfModuleFileContents。高优先级字段存在但无效时直接报错，不回退。已选模块的制品缺失、为空、Base64 非法时返回 400；未选择的模块不打包。不会检查制品内部是不是有效 JAR/ZIP。

## 校验与失败处理

version 遵循上面的完整业务版本规则。旧 JSON 接口的 batchNo 必须以 ASCII 字母或数字开头，且只允许字母、数字、点、下划线和横线；新 multipart 完整版本接口接受上述自由文本批次。旧 JSON 接口的文件名必须为单个名称，不能包含 /、\、冒号、控制字符或是 . / ..。SQL 名称不能重复；自定义脚本不能重复，也不能使用保留名称 install.sh。列表中的元素、文件内容不能为 null；SQL 文件允许空字符串。

- 成功返回 200。
- 字段校验、无效 JSON、非法模块、缺失制品等请求问题返回 400。
- 服务内部组包失败返回 500，对外不暴露内部路径和异常详情。
- 错误方法、请求 Content-Type 和 Accept 分别保留 405、415、406。

**组合请求中 SQL 已成功而 TSF 失败时，HTTP 返回 400 或 500，results 仍保留成功 SQL 包，并追加 type=tsf、status=error。客户端需要在非 2xx 时也读取响应 JSON，才能保存成功包。**

业务执行阶段错误使用 results 格式；在进入控制器前发生的字段校验返回字段名到错误消息的 JSON 对象，无效 JSON 返回 {"error":"..."}。单独 TSF 接口错误也返回 JSON，即使成功响应是二进制。

## 当前限制

完整版本采用文件处理和流式下载；SQL/Shell 文本、Excel 和参数配置仍在限定大小内使用内存。旧 JSON SQL/TSF 接口（`/api/pack/execute`、`/api/tsf/pack`）保留内存及 Base64 行为，不适用于大制品。它们不受 multipart 上传限制控制，改由请求体上限约束：超过 50 MB 返回 413，不带 Content-Length 返回 411。两者与页面组包共用同一把组包锁，有任务在执行时返回 429。旧 SQL 接口的 SQL 文件名、Shell 脚本名同样忽略大小写判断重复，报错文案为中文。准备结果为临时缓存；工作站登记的完成包独立持久化，不随缓存失效清理。

## 开发文档

- [PACK_EXAMPLES.md](PACK_EXAMPLES.md)：实际请求、下载和部分失败处理示例。
- [KNOWLEDGE_BASE.md](KNOWLEDGE_BASE.md)：代码入口、测试、扩展约束。
- [PROJECT_SUMMARY.md](PROJECT_SUMMARY.md)：当前功能和本轮修复概览。

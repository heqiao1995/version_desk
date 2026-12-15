# VersionDesk（原 auto_pack）项目概览与模型交接

更新日期：2026-12-11。本文供下一个模型接手；先阅读本文，再按任务查阅专项文档。本文记录当前实现和用户已确认规则，避免根据较早对话或旧样例恢复已废弃行为。

## 1. 接手状态与用户偏好

- 项目目录：`D:\git repo\auto_pack`，Windows / PowerShell。
- 项目目标：版本工作站（VersionDesk），提供版本打包、版本发布清单、版本合并和生产接口汇总维护。
- 版本交付支持用已登记的 B 版（含补充版）或系统合并的 SP 作为基准，与上传的完整交付 ZIP 比对后逐文件选用并生成下载包，也可核对补充 B 版和上一有效版本的差异。此前已接入功能测试版本的接口更新与作废、SP 合并冲突校验，以及生产任务改批后的已发布版本提醒。操作步骤见《用户手册》第 2 至 4 节。
- 8080 服务的进程号记录在 `target/service.pid`。停进程前先核对 8080 监听进程的命令行包含 `versiondesk-1.0.0-SNAPSHOT.jar`。
- git：分支 `feature/versiondesk`，仓库根目录是上一级 `D:\git repo`（含其他项目），提交时只添加 `auto_pack/` 下的文件。2026-12-15 已提交到 35556d9（含截至 12-11 的全部功能），尚未推送。用户要求时才提交或推送。`outputs/`、`.ppt-work/`、`.media-work/`、`examples/generated/` 已加入 .gitignore。
- 用户的固定要求：用中文回复；测试全部通过后直接停 8080、重新打包、重启，不用再问；测试不通过不能部署。
- 运行 JAR：`target/versiondesk-1.0.0-SNAPSHOT.jar`。
- 注意：本机服务进程曾几次在没有关闭日志的情况下消失（2026-12-07、12-08），原因未查明。操作前先确认 8080 是否在监听。
- 页面：<http://localhost:8080/>。健康检查：`GET /api/pack/health`，不是 `/api/health`。
- 用户偏好中文、直接完成工作；业务规则不明确时先确认，不擅自推断。修改功能时同步文档及适当测试。
- 用户曾要求回退“独立更新参数配置”的一版方案；当前没有持久化的可编辑草稿/独立参数版本管理。不要未经确认重新引入该方案。
- 本系统不执行真实发布、不连接业务数据库、不执行上传的 SQL / Shell，也不编译用户业务应用。发布标记不等于真实部署。

- 进行中（2026-12-15）：列表“推送到云文档”。用户要求接口和版本等列表改为推送到原始金山文档、去掉导出，且**推送不得改变原始文档结构**。WPS 365 企业应用暂不确定能否使用，先用 AirScript 脚本令牌（webhook + AirScript-Token）。第一步只接通了生产任务（见 WORKSTATION.md“推送到云文档”），尚未用真实金山文档验证，等用户配置脚本后反馈。第二步待做：版本发布清单（用户说在产品管理表的某个工作表里，工作表名和表头待用户提供）、接口汇总 DFILE/OFILE（按系统分的工作表，删除用文件类型单元格加删除线表示）、网关 FILEGD/FILEGO，接入后去掉这几页的导出。已确认的规则：按主键更新行，手动推送，文档中没有的记录追加到末尾，接口汇总的删除按原表加删除线，网关和任务不处理删除。

## 2. 固定技术栈、启动与测试

| 项目 | 约定 |
|---|---|
| JDK | 1.8，本机 `C:\Program Files\Java\jdk1.8.0_321` |
| Maven | Wrapper 固定 3.3.9，构建有 Enforcer 检查 |
| 后端 | Spring Boot 2.7.18，入口 `src/main/java/com/autopack/AutoPackApplication.java` |
| 前端 | Vue 2.6.14 + 原生 JS/CSS，位于 `frontend/`，随 Maven 打进 JAR |
| 前端测试 | Jest 24.9.0 |
| Vuex / Router | 当前未使用；如引入，用户指定 Vuex 3.6.2、Vue Router 3.2.0 |
| 持久化 | 本地文件 `data/workstation`，没有另行配置业务数据库 |

本机 PowerShell 构建：

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk1.8.0_321'
$env:Path=$env:JAVA_HOME+'\bin;'+$env:Path
& .\mvnw.cmd -o '-Dmaven.repo.local=D:/git repo/auto_pack/.m2/repository' test
& .\mvnw.cmd -o '-Dmaven.repo.local=D:/git repo/auto_pack/.m2/repository' package
```

实际在本机 PowerShell 工具中这样调用最稳（mvnw 的输出写到日志，结果从 surefire 报告统计）：

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk1.8.0_321'
cmd /c '.\mvnw.cmd -o -q "-Dmaven.repo.local=D:/git repo/auto_pack/.m2/repository" process-resources test > target\x.log 2>&1'
# 打包：把 process-resources test 换成 package -DskipTests
```

**新增前端文件必须加进 pom.xml 的 `<includes>` 清单**（frontend 资源按文件名逐个列出），否则打包后浏览器 404、整个页面不渲染，而 Jest 照样通过。

`-o` 和上述本地依赖缓存路径仅适用于本机已有缓存；迁移到其他机器首次构建应去掉 `-o`，按实际缓存位置配置。Windows 中 `-D...` 参数建议整体加引号。

当前运行方式：

```powershell
& 'C:\Program Files\Java\jdk1.8.0_321\bin\java.exe' -Xms128m -Xmx512m `
  '-Dfile.encoding=UTF-8' '-Djava.io.tmpdir=D:/git repo/auto_pack/target/service-temp' `
  -jar 'D:\git repo\auto_pack\target\versiondesk-1.0.0-SNAPSHOT.jar' `
  '--autopack.workstation-directory=D:/git repo/auto_pack/data/workstation'
```

- 本次启动日志：`target/service-start-versions-20261215233157.log`（2026-12-15 23:32 启动，PID 12164；推送协议升为 versiondesk-push/2、生产任务推送增加“版本号”列之后，文档中的脚本须重新粘贴）。其他旧日志不能代替当前进程日志。
- Windows 正在运行的 JAR 可能阻止 Maven repackage 替换文件；需要重新打包时，核对并停止本项目进程后构建，再启动并验证页面。
- 不要递归删除整个 `target`，其中包含测试工具依赖、历史检查结果；也不要删除 `.m2`、`data/workstation` 或用户交付文件。
- 前端开发验证：`npm --prefix frontend test -- --watch=false`、`npm --prefix frontend run check`。本机 npm 为 `C:\Program Files\nodejs\npm.cmd`。
- 前端依赖已锁定，Vue 本地资源在 `frontend/vendor`，运行 JAR 无需单独启动前端或安装 Node。
- 静态资源采用 Maven 生成的构建时间戳及 no-store，ES 模块导入保留 `?v=@frontend.asset.version@`，避免浏览器混用旧代码。

## 3. 版本、模块与批次规则

完整版本格式：`T-BPS_V模块编码_版本类型数字`，例如 `T-BPS_V02.0D_B30.1`。前端根据版本号识别产品模块、类型和补充编号。

| 编码 | 中文模块 | 英文模块 | 服务器分组中的模块名称 |
|---|---|---|---|
| 02.0D | 国内文本上下传 | DFILE | D-FILE |
| 02.0H | 海外文本上下传 | OFILE | O-FILE |
| 02.1D | 国内文件网关 | FILEGD | 国内网关 |
| 02.1H | 海外文件网关 | FILEGO | 海外网关 |

- B：功能测试版本；SP：正式版本；PTF：BUG 修复/补丁版本。数字支持整数或小数，B30.1 表示补充版本。
- 测试环境 T1–T5，记录打包环境；接口汇总始终维护生产台账。
- 批次自由填写，原文用于业务表格和服务端信息。文件名中非法路径字符替换为下划线。
- SQL ZIP 独立批次特例：`26年12月独立批次` / `26年12月独立` → `version_sql_26_12.zip`；`27年1月独立批次` → `version_sql_27_1.zip`，月份不补零。
- `2612全量` 等其他批次仍使用对应原文，不得硬编码旧模板批次。
- 文件级/应用级配置参数信息表的批次、应用软件版本号都使用前端输入的批次和完整版本号，不能退回模块前缀或模板值。

## 4. 当前交付 ZIP 结构（重点）

```text
T-BPS_V02.0D_B30.1.zip
├── exe/
│   ├── script/
│   │   └── version_sql_27_1.zip
│   │       └── sqls/                  # 此处表示 ZIP 内部，不是普通目录
│   │           ├── install.sh
│   │           ├── pre_install.sh    # 满足自动备份条件，或人工上传
│   │           ├── uninstall.sh      # 配套自动回退，或人工上传
│   │           ├── 02_sql_ddl/*.sql
│   │           ├── 03_sql_dml/*.sql
│   │           └── 其他随包 Shell
│   ├── 20261205220000_T-BPS_DFILE_tsf.zip
│   │   ├── tbpsd-application-ol/制品.jar
│   │   └── tsf-package-list.txt
│   ├── deployflow/流程编排.xlsx
│   └── param/参数配置/               # 可选
│       ├── 文件级配置/...
│       └── 应用级配置/...
└── reldoc/
    ├── 环境参数_T-BPS_DFILE_T3_红字客户化.xlsx
    └── 脚本服务器分组__T-BPS_D-FILE_日期_时间.xlsx
```

- 完整版本 ZIP 根目录直接是 `exe/`、`reldoc/`，没有同名版本目录。
- 所有系统生成 ZIP 直接包含下一级内容，不增加与压缩包同名的包装目录。解压软件自身“解压到同名文件夹”的行为不属于包内结构。
- SQL 内包是真 ZIP。`zip!/` 仅是查看器/目录树标识，`!` 不属于实际文件名。
- TSF ZIP 在 `exe/` 根目录，名称为 `{yyyyMMddHHmmss}_T-BPS_{英文模块名}_tsf.zip`。时间取生成时的上海时间，ZIP 内直接是组件目录和清单。合并时也能读取旧的 `exe/tsf/` 路径。
- **新交付 ZIP 不含系统 JSON 日志、SQL 备份报告、流程校验报告，也不含 release-info.json。不要把这些文件重新加回交付包。**
- `release-info.json` 单独保存在服务端临时工作目录；登记时复制到 `data/workstation/versions/记录ID/`，与 `release.zip` 并列。准备、补充和删除响应通过 `packaging` 返回信息，通过 `validation` 返回建议。
- `WorkstationPackageReader` 同时支持新包+私有元数据，以及旧包内元数据/旧版本目录；历史登记 ZIP 不原地重写。
- 前端代码 `dist.zip`（仅 DFILE、OFILE，可单独上传）原样放在 SQL 包的 `static/dist.zip`，与 `sqls/` 平级，install.sh 不处理；FILEGD、FILEGO 拒绝。SQL 包根目录同时生成 static_install.sh / static_uninstall.sh（FrontendScripts，按用户截图模板，只替换批次 = SqlArchiveNames.batchSuffix；上传同名脚本拒绝）。服务器分组加 FJ/FK 静态服务器1/2（ServerGroupWorkbookService，依据 ReleaseContent.frontend），流程编排在“正向SQL…”阶段前插入“版本部署 › 静态资源部署”，作业名 机房{1,2}节点{1,2}静态资源部署（DeployFlowService）。模板里没有建目录和批量作业的文本模块（OFILE）补出的阶段和作业按 DFILE 模板命名（2026-12-15 用户要求）：阶段“前置任务 › 提前建立共享目录”“版本部署 › 批量配置更新”，作业 FJ/FK机房建共享目录、机房{1,2}节点{1,2}参数更新。网关模块仍为“提前建立目录”“批量脚本部署”“FJ批量服务器1作业”。识别在 ReleasePackService，写入在 PackService.FRONTEND_PATH，测试 FrontendArchiveTest 与 ReleaseMergeTest.mergedSpCarriesTheLatestFrontendDistZip。
- 上传 JAR、T-BPS-DBSE.zip 作为原始制品交付，不能为清理包装目录或日志擅自改写其内部字节。

## 5. 执行码上传、预览、覆盖与删除

- 完整版本号和投产批次必填，测试环境可留空。执行码和参数配置至少提供一类，手工流程可选。前端流程编排在第 02 项。
- 混合 ZIP 允许包含 SQL、Shell、当前模块已知 JAR/批处理制品；不要求用户按文件类型分类。
- 上传的包装目录会被去掉，按基本文件名归档；一个 ZIP 内同名文件（忽略大小写）报错，不静默覆盖。
- 主 ZIP 后支持多次补充 ZIP/SQL/SH/JAR，后上传的同名文件忽略大小写覆盖，合并时保留规则确定的 SQL 顺序。
- SQL 整文件归类到 DDL/DML，安装执行顺序沿上传/合并结果，不能擅自调整为 DDL 全部优先。
- 自动预览只产生临时结果，不登记版本。目录来自真实 ZIP 中央目录，不解压大 JAR。
- 在目录或合并清单中勾选删除上传源文件；生成文件只读。一个 OFILE online JAR 对应 CD/OL 两处，按同一源文件删除。
- 删除/覆盖后，脚本、参数表、服务器分组和自动流程同步重建；手工流程保留原字节，只重新提示差异。
- 删除记录按补充上传的操作顺序重放；修改版本信息/缓存过期后重建也不能让已删除文件复活。之后补充上传允许重新加入文件。
- 失败保留原结果，至少保留一份有效执行码；历史已登记包不变。
- 500 MiB 单执行码、600 MiB 请求、1 GiB 展开、2000 文件、SQL/Shell 文本合计 50 MiB。参数配置每文件 10 MiB、合计 50 MiB。
- 最多缓存两份准备结果、30 分钟；过期 410；组包锁冲突 429。大 JAR 与 TSF 使用磁盘和流式处理，新完整版本流程不走大 Base64/Blob。

## 6. SQL 安装、自动备份及回退

### 安装和数据库参数

- 上传的 install.sh 始终由系统重建；其他人工 Shell 优先保留，仅由发布平台或人工执行。
- install.sh 不使用 AUTOPACK_SQL_ROOT、printf 或双引号。普通业务变量严格为 `-v record_id=${record_id}`；敏感变量沿现有 echo / OpenSSL Base64 解码方式。
- 解压 SQL ZIP 后从包含 `sqls/` 的目录执行 `bash sqls/install.sh`。数据库配置与业务参数由外部环境提供。

| 模块 | 数据库五参数 |
|---|---|
| DFILE | TBPSD_BATCH_GAUSS_HOST / PORT / SID / USER / PASSWORD |
| OFILE | TBPSH_BATCH_GAUSS_HOST / PORT / SID / USER / PASSWORD |
| FILEGD | gd_dbhost / gd_db_port / gd_dbname / gd_db_user / gd_db_passwd |
| FILEGO | go_dbhost / go_db_port / go_dbname / go_db_user / go_db_passwd |

文本模块用户名、密码均解码；网关用户名明文、密码解码。不要把文本 PASSWORD 改回 PASS，也不要把网关变量替换成文本模块变量。上表文本前缀对每个后缀均适用。

### 自动备份与 uninstall.sh

- 结构目录来自四模块 DDL：DFILE 50、OFILE 54、两个网关各 12 张表，共 128 张表；只保留结构元数据。
- UPDATE 导出被修改字段的旧值，以完整主键生成恢复 UPDATE；DELETE 导出完整旧记录生成恢复 INSERT。
- **纯 INSERT 不生成自动 DELETE 回退**。DDL、主键变更、无主键、复杂/不可靠 SQL 提示人工处理，允许打包。
- 未上传 pre_install.sh 且至少有支持语句时生成自动备份；没有人工 uninstall.sh 时配套生成回退脚本。
- 人工 pre_install.sh 无法推断输出目录：保留人工脚本，不凭空生成回退；缺少人工 uninstall.sh 时给建议。
- 运行备份生成 `/appuser/install_backup/前端批次_backup/完整版本号_执行时间_唯一后缀/`，其中有 restore_源文件.sql、BACKUP_PLAN、COMPLETE；失败生成 FAILED。路径批次不是 SQL ZIP 的 year_month 特例。
- 默认 `bash uninstall.sh`：当前批次及版本恰好一份完整备份才使用；零份或多份报错，多份时需 `bash uninstall.sh /绝对备份目录`。不能自动取最新一份。
- 指定目录仍校验批次、版本、COMPLETE、无 FAILED、BACKUP_PLAN 与当前生成计划一致；执行前先检查全部恢复文件，再逐个 gsql 执行，失败立即停止。
- 恢复文件逐个提交，不保证跨文件事务或重复执行幂等；INSERT、DDL、外键/触发器及未支持部分仍需人工核对。没有在真实业务数据库执行过这些测试。
- 具体语法限制、分析上限及执行说明见 [SQL_BACKUP.md](SQL_BACKUP.md)。

## 7. 参数表、服务器分组、流程及配置

### 客户化参数表

- 扫描最终生成和随包 Shell 中的 `${参数名}`，去重，排除注释和已赋值局部变量。网关模块包含数据库连接参数；DFILE、OFILE 的数据库五参数已在发布平台后台维护，2026-12-15 起不再列入（ModuleType.backendDatabaseParameters）。install.sh 仍照常使用这些变量。
- 参数 VALUE 留空，密码类参数（pass/password/passwd/pwd 等）隐藏标记为“是”，其余为“否”。
- 备注优先沿用附件同名中文说明，新变量按名称翻译，无法确认业务含义保留缩写并标待确认。
- 填写说明沿原模板，标红列沿附件，不得使用模板中的历史 VALUE。

### 脚本服务器分组

- 分组名称用第 3 节的显示模块名；文件名同样使用该映射。
- 指令服务器：install.sh / uninstall.sh；备份服务器：pre_install.sh，无回退。二者均不分节点。
- DFILE/OFILE 只有含 TSF 时才有启停服务器，沿用户提供的 support.sh / encryption.sh 命令；FILEGD/FILEGO 没有独立启停服务器，停服通过 SQL、安装后自启动。
- 实际执行 mkdir 的建目录脚本需 FJ、FK 两节点运行，无回退（注释、引号内文字不算）；其他普通脚本分 FJ1/FJ2/FK1/FK2 四个批量服务器，识别成对回退脚本，缺失则 #echo。
- sheet1 填写说明保留原样；服务器 IP 表分组与作业分组去重一致。
- 最后一张“引用环境变量”表：网关模块保留数据库五参数，归属实际使用的指令/备份服务器。DFILE、OFILE 的五参数在后台维护，用户 2026-12-15 要求不再引用（此前曾要求保留，以本条为准）；备份服务器因此可能没有引用行。

### 流程编排

- 放在 `exe/deployflow`，与 script 同级。文件名模块用 D-FILE、O-FILE、FILEGD、FILEGO；与服务器分组的网关中文命名用途不同。
- 按实际组件/脚本/参数配置调整阶段、作业及映射；TSF 只保留实际组件及原模板 FJ/FK 部署组，DBSE 才有批量作业。
- 作业类型是参考范围，不是严格下拉枚举。结构、引用或内容不符都只给建议，允许打包。
- 原模板 sheet1、sheet5、sheet6 保持；手工表原样交付。JSON 校验报告只在服务端/API，不进入版本 ZIP。
- 网关独立“停止文件收发进程”脚本映射尚未明确：用户确认先保留流程行并提示“映射待完善”；所有上传 SQL 仍由 install.sh 统一执行，不拆分或删除停服 SQL。

### 文件级和应用级参数配置

- 每类一个批量上传入口，不用勾选或逐组件上传；根据名称自动识别组件及 FJ/FK，实际涉及组件必须双节点齐全。
- 两个网关没有文件级发布。文本文件级只需上传 XML，其余按模板生成。
- 应用级上传双节点 YML/YAML 和参数客户化信息.xlsx；原文件交付，不替换其中 $[xxx]/${xxx} 占位符。
- 目录为 `exe/param/参数配置/文件级配置`、`应用级配置`。
- 新增配置版本号由用户填写，用于配置/发布版本号；信息表批次和软件版本取前端原值。
- 参数配置内环境统一“生产环境”，部署组沿附件，不能用页面 T1–T5 替换配置环境。

## 8. 版本登记和生产接口汇总

- 页面生成并下载后登记为“未发布”；准备/删除/补充本身不登记，旧 `/api/release/pack` 也不自动登记。
- 相同准备 token 重复登记幂等；相同版本号重新组包可形成不同记录，历史包不能原地修改。
- 在外部实际发布后标记已发布。B 及其补充版按包内 SQL 更新接口台账，SP、PTF 只记录发布状态。撤销按该记录发布时的规则处理。已作废的 B 版从合并候选中排除。
- 台账按四模块分别维护，统一生产范围；以 wttfileregexp.apsysid 为主键，关联 bpsftpconf、wttfunction 等信息。
- 初版/更新均可导入 XLSX；先预览后确认。同 apsysid 更新、新记录新增、未出现的旧记录保留，删除线表示删除。
- 导入与发布按操作顺序重放；撤销旧版本保留后续导入覆盖的数据。依赖冲突不能强行忽略。
- 页面隐藏删除记录，系统显示英文大写，BOCS-D(TRICKLE FEED) 显示 BOCS-D；保留共享 apsysid 的不同来源行和系统关联。
- 明细、自动转发、权限三视图；系统→系统标识→文件类型联动，文件类型输入联想、文件中文名模糊筛选，权限按系统/文件类型/权限组。没有通用搜索框。
- 分页默认 20，支持 50/100 和页码跳转。明细按具体字段展示，已移除“接口公共描述”“接口文档名称”，不是堆在“更多信息”。
- 迁移或备份必须保留实际工作站数据目录；不能仅复制源码或 JAR 后期待历史台账仍在。

## 9. 最近按钮置灰问题的处理

- 原提示“等待解析归档”只表示没有当前准备结果，不能据此判断 ZIP 损坏或服务器正在解压。
- `frontend/app-core.js` 的 `packBlockers` 汇总实际阻断原因；`frontend/app.js` 用同一结果决定按钮禁用与提示，不再各自判断。
- 覆盖版本未填/识别中/失败、批次、环境、执行码、补充文件、手工流程格式错误、参数配置缺少版本/节点/客户化表、模块不匹配。
- 没上传可选配置就不增加必填要求。配置目录加载失败也明确展示，不能因为版本已识别就悄悄启用按钮。
- 按钮上方实时列表；执行码区区分等待补全、即将解析、处理中、待手动解析、解析失败和已解析。失败仍可重试。
- 本地 UI 调试不要声称已看到用户当前表单。此前读取用户 Edge 窗口被工具以无法确认网址阻止；独立自动化测试不等于读取当前用户页面。

## 10. 代码入口和文档索引

| 入口 | 作用 |
|---|---|
| ReleasePackService / PackService / TsfPackService / TsfArchiveNames | 完整组包、SQL 内包、TSF 制品与命名 |
| ExecutionArchiveReader / ReleaseInputSnapshot / PreparedReleaseStore | 安全读取、磁盘源快照、临时缓存与租约 |
| DeliveryTreeService | 真实 ZIP 目录和上传源文件关联 |
| InstallScriptGenerator / SqlTypeClassifier / SqlVariableUtils | 安装脚本、SQL 分类和变量 |
| BackupSchemaCatalog / SqlBackupParser / SqlBackupService | DDL 元数据、保守备份分析、备份和回退脚本 |
| ParameterWorkbookService / ServerGroupWorkbookService | 客户化和服务器分组表 |
| DeployFlowService / DeployFlowValidator / DeployFlowTemplateService | 流程生成、校验和模板 |
| ConfigurationPackService / ConfigurationCatalogService | 双节点参数配置及信息表 |
| WorkstationStore / WorkstationPackageReader / InterfaceSqlParser | 登记持久化、私有元数据/旧包读取、接口变更 |
| InterfaceCatalogService / XlsxWorkbook | 接口 Excel 导入、合并与 OOXML 保真 |
| frontend/app.js / app-core.js / workspace-view.js | 上传交互、阻断原因和校验、Vue 预览 |
| frontend/configuration-*.js / workstation-ui.js | 可选配置、版本登记和接口台账 UI |
| GatewayListService / GatewayBook / GatewayModel / GatewayController | FILEGD / FILEGO 文件网关接口清单（每模块一份 state.json） |
| DocumentSettings / DocumentFetcher / DocumentSyncService | 文档路径配置、获取（git / url / file / 金山文档）、对比与按文档更新、产品管理表写回 |
| frontend/bulk.js / pickers.js / gateway-ui.js / table-columns.js | 列表工具栏（导出、导入更新、批量修改、新增、分页）、下拉与日期选择、网关页签、列表列宽 |

源码在 `src/main/java/com/autopack/`，模板在 `src/main/resources/templates/`，结构目录为 `src/main/resources/backup/schema-catalog.json`。TSF 当前枚举为 9 个组件（国内 3、海外 4、网关各 1，海外 CD/OL 共用制品）。

专项文档：[README](README.md)、[WORKSTATION](WORKSTATION.md)、[DELIVERY_EDITING](DELIVERY_EDITING.md)、[SQL_BACKUP](SQL_BACKUP.md)、[DEPLOYFLOW](DEPLOYFLOW.md)、[CONFIGURATION](CONFIGURATION.md)、[PACK_EXAMPLES](PACK_EXAMPLES.md)、[KNOWLEDGE_BASE](KNOWLEDGE_BASE.md)、[前端说明](frontend/README.md)。

## 11. 已有验证与下一步工作方式

- 最近一次全量结果（2026-12-10）：后端 232 项（按 `target/surefire-reports/*.txt` 汇总）、Jest 84 项、`npm --prefix frontend run check` 10 个模块。不要把 target 里残留的旧报告当作最新结果。
- 浏览器脚本（Playwright + Edge headless，必须在 `tools/` 目录下运行才能找到 node_modules），每个都要求一个全新的 18081 测试服务（空工作站目录）：
  - `node verify_gateway.mjs "C:\Users\hp\Desktop\优化\BPS文件网关文件清单-汇总.xlsx"`
  - `node verify_task_maintenance.mjs <产品管理表副本>`，然后在同一服务上 `node verify_bulk_tools.mjs "C:\Users\hp\Desktop\优化\BPS国内接口汇总_文本权限清单已移除仅自动转发.xlsx"`。该脚本会写回表格，**每次都从干净原件 `target/task-input/T-BPS产品管理.xlsx` 复制一份新副本**；用写回过的副本会在“对比/新增任务”一步超时。
  - `node verify_release_merge.mjs`（无参数）
  - `node verify_table_columns.mjs`：要有数据的服务。做法是把 `data/workstation` 复制到 `target/e2e-ws-*` 再起 18081；也可以 `AUTOPACK_ORIGIN=http://127.0.0.1:8080` 对 8080 只读运行（只改浏览器 localStorage）。
  - 截图在 `tools/target/design-review/`。
- 测试服务启动：`AUTOPACK_WORKSTATION_DIRECTORY=<target\e2e-ws-时间>`，`java -cp "target/classes;target/delivery-preview-libs/*" com.autopack.AutoPackApplication --server.port=18081`，PID 写到 `target/e2e.pid`。先 `process-resources`，前端改动才会进 target/classes。
- 较老的脚本（verify_interface_filters、verify_source_row_alignment 等）还引用已删除的控件，已过时，不用于回归。
- 浏览器工具使用独立测试服务和空工作站目录，默认端口 18081。不要在用户 8080 生产台账上做发布、撤销、导入或测试登记；也不要重用已含记录的测试目录后误判初始记录应为零。
- 测试服务可使用 target/classes 与 `target/delivery-preview-libs/*` 类路径，避免运行中的主 JAR 锁；准备好静态资源后再启动。不要在服务运行中反复改写其类文件。
- 本机 Python：`C:\Users\hp\.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe`，中文脚本建议 `-X utf8`。Playwright 由 tools/node_modules 提供，测试使用 Edge headless。
- 样例输入：`outputs/samples/20261205_delivery_editing/DFILE_真实目录与勾选删除_执行码样例_20261205.zip`，8 文件平铺，含 SQL、成对 Shell、两个 Java 8 演示 JAR；仅用于组包核对，不能发布到生产。
- 原始人工脚本曾位于 `C:\Users\hp\Desktop\活动ppt(1)\` 和 `D:\迅雷下载\活动ppt(1)\`。原始表结构曾位于 `C:\Users\hp\Desktop\优化\`；附件路径不是可移植依赖，迁移后先核对是否存在。
- `examples/`、`outputs/`、`target/` 中有历史示例；不能据此认为当前代码仍应生成旧版本目录或包内 JSON。继续开发以现行规则和源码为准。
- 用户若再次报告无法打包，先取得按钮上方具体原因、版本识别错误及当前日志，再复现；不要无依据把业务 SQL 建议当作阻止打包的错误。

## 12. 2026-12-07 优化（第一至四批已完成）

已完成，2026-12-07 后端全量测试 165 项通过（含 Bash 执行测试，无跳过）：

- 工作站索引及登记文件刷盘后再替换；每次提交前保存 `index.json.bak`。启动时索引损坏改用备份恢复，损坏文件保留为 `index.json.corrupt-时间`；两份都坏拒绝启动。详见 [WORKSTATION](WORKSTATION.md)。
- 启动时不在索引中的版本目录移到 `data/workstation/orphans/`，不再直接删除。
- 旧 JSON TSF 接口不再回退读取服务运行目录下的同名制品文件。
- `java.io.tmpdir` 下超过 6 小时的 `auto-pack-release-*`、`auto-pack-upload-*` 残留，在启动时及每小时自动清理（`PreparedReleaseStore.sweepStale`）。
- 备份分析：匿名块/过程块（`BEGIN UPDATE…`、`END IF`、`END LOOP`）改为提示人工补充，不再静默跳过；单独的 `/` 不再吞掉下一条语句。
- `pre_install.sh` 在建备份目录前校验 WHERE 用到的业务变量非空；install.sh 未改。详见 [SQL_BACKUP](SQL_BACKUP.md)。

第二批（2026-12-07，后端全量 167 项通过），按用户逐项确认：
- 已改：服务器分组只把实际执行的 mkdir 判为建目录脚本（`ShellParameterUtils.runsCommand`），注释和引号内文字不再命中。详见 [DEPLOYFLOW](DEPLOYFLOW.md)。
- 已改：发布时 wttfunction / bpsftpconf 的 UPDATE 目标不存在，汇总不变并警告；INSERT 目标已存在时警告并覆盖。都不阻止发布。详见 [WORKSTATION](WORKSTATION.md)。
- **用户确认保持现状，不要再改**：install.sh 不加 `ON_ERROR_STOP` 或失败退出；敏感参数口径不统一（install.sh 只解码 `_PASSWORD/_PASSWD/_FTPPASSWD` 后缀，参数表按含 pass/pwd 提示加密，文本模块 `*_GAUSS_USER` 解码但不提示）。
- 未决：是否需要登录认证。

第三批（2026-12-07，后端 168 项、前端 40 项通过，浏览器 `tools/verify_batch3_frontend.mjs` 及原有 `verify_pack_blockers.mjs`、`verify_delivery_editing.mjs` 通过）：
- 旧 JSON 接口保留：请求体超过 50 MB 返回 413，无 Content-Length 返回 411（`LegacyJsonLimitFilter`）；与页面组包共用 `ReleasePackService.exclusive` 组包锁，忙时 429。用户选择保留接口，不要下线。
- TSF 写入时边复制边算 MD5（`FileUtils.copyWithMD5`），ZIP 结构和压缩方式不变。用户确认不改为 STORED。
- 前端：上传可取消；410 后丢弃过期结果；切换模块清空参数配置时提示；导航加载排队，不再丢弃。

第四批（2026-12-07 21:54 部署，后端 190 项、前端 54 项通过；浏览器 verify_batch3_frontend / pack_blockers / sql_backup_browser / delivery_editing 通过；用真实数据副本在 18081 试启动并跑只读的 linked_interface_filters、source_row_alignment 通过）：
- 台账：按模块失效缓存；XLSX 解析移到锁外；权限正则与逻辑分组缓存；XlsxWorkbook 每个 part 只解析一次、缺 `r` 属性按顺序推算、删除线合并区展开上限 20 万单元格、忽略拼音 rPh；overrides 值为 null 返回 400；版本按时间排序；删除后清目录失败只记 WARN；启动时同模块参与重放的事件序号重复则拒绝启动（已用真实数据副本验证可正常启动）。
- 组包：补充文件解压时累计主 ZIP 用量提前拒绝；无 UTF-8 标志且非合法 UTF-8 的条目名按 GBK 解码；只有 ZIP 读取阶段的 IOException 返回 400；删除内存版 ZIP 读取等死代码（安全测试改测 readToDisk）；install.sh 只解压一次；报错与 RequestChecks 文案中文化；默认日志级别 INFO（dev profile 保留 DEBUG）。
- SQL/Shell：词法错误报告实际行号；`SET client_encoding` 等会话参数不再让后续 UPDATE/DELETE 转人工（白名单另含 idle_in_transaction_session_timeout、intervalstyle、escape_string_warning、extra_float_digits、application_name）；备份 mktemp 中版本号转义、ERR trap 判空；参数扫描识别 then/do/&&/|| 后的赋值和 while read 变量。
- 前端：上传进度节流且只在阶段变化时播报；补充上传进度文案；参数配置目录超时文案；失焦不重复请求；配置文件可重复选择同一文件；下载不再绕路；接口台账中文名筛选 150 ms 防抖、列宽按数据缓存；busy 结束恢复控件原状态；下载地址只接受 `/api/` 开头并对路径参数编码；公共 DOM/请求函数并入 app-core.js（pom 显式列出前端文件，未新建模块）；新增 app.js jsdom 测试。
- 用户已确认保持现状（2026-12-07）：SET 会话参数白名单共 12 项（含后加的 idle_in_transaction_session_timeout、intervalstyle、escape_string_warning、extra_float_digits、application_name）；事件序号重复检查只覆盖同模块实际参与重放的事件，不检查已撤销版本的旧序号。
- 已修复（2026-12-07）：`verify_interface_filters`、`verify_interface_columns`、`verify_type_autocomplete` 改为点击清单页签（`[data-interface-view]`），去掉已删除的通用搜索框，系统名按英文显示名，筛选期望数据改用 `target/source-row-check/expected.json`（逐来源行），并等待中文名筛选防抖。三个脚本支持 `AUTOPACK_ORIGIN` 环境变量指定服务地址，默认仍为 8080；它们只读，用真实数据副本在 18081 上验证通过。未做：整体代码格式化、拆分 buildInWorkspace、DDL/DML 归类规则、纯 SELECT 放行、PGPASSWORD、bytea 输出格式。

其余可选项：大量单行代码格式化；拆分 buildInWorkspace；`GlobalExceptionHandler` 其余英文文案及 `ModuleType.fromCode` 英文报错；`DeployFlowValidator`、`ParameterWorkbookService` 的超过 26 列写法。

### 界面字号与对比度调整（2026-12-07）
- `frontend/styles.css`：原 9/10/11px 字号分别提高到 11/12/12px，`--muted` 与正文区浅灰文字统一加深为 `#5f6e83`（侧栏颜色未动）。修改前备份在 `target/styles.css.before-font`。
- 前端 Jest 54 项通过，已重新打包并重启 8080（PID 12916，日志 `target/service-restart-20261207-font.log`）。
- 待定：统一上传控件与下载链接（建议第 2 条）、精简打包页和整理接口汇总页（第 3、4 条）。

### 统一文件选择控件与下载链接（2026-12-07）
- `frontend/styles.css` 末尾追加纯 CSS：所有 `input[type=file]` 的“选择文件”按钮改为与次要按钮一致；“下载”“下载初版”“再次下载”和导入记录里的下载链接改为带边框按钮。HTML 和 JS 未改。
- Jest 54 项通过，已重新打包并重启 8080（PID 15516，日志 `target/service-restart-20261207-upload.log`）。

### 去掉三处多余说明（2026-12-07）
- `frontend/index.html`：删除版本号下的“产品名_V模块编码_版本类型及编号”、投产批次下的“填写本次投产的大批次或独立小批次”、02 流程编排标题下的说明，并移除两个输入框对应的 `aria-describedby` 引用。
- Jest 54 项通过，已重启 8080（PID 23652，日志 `target/service-restart-20261207-hints.log`）。

### 删除其余静态说明文字（2026-12-07）
- `frontend/index.html`：删除页面副标题、01/03/04/05 卡片说明、执行码上传区的格式说明、补充执行码与合并清单的规则说明、参数配置各级说明、预览栏的缓存说明与下载提示、版本发布页和接口汇总页的副标题、导入说明及导入记录说明，共约 1.1 KB。原文件备份在 `target/index.html.before-strip`。
- 保留：随状态变化的提示（`file-config-notice`、`preview-description`、模块/版本识别提示、`interface-column-hint`、空状态）和 `.upload-explanation`（SQL 备份规则，`verify_sql_backup_browser.mjs` 依赖它）。
- Jest 54 项通过，页面无 JS 错误，8080 已重启（PID 1852，日志 `target/service-restart-20261207-strip.log`）。

### 删除版本编号说明、页面口号（2026-12-07）
- frontend/index.html：删除右栏“关于版本编号”卡片和页脚口号，打包页标题改为“发布前打包”。备份 target/index.html.before-guide。Jest 54 项通过，8080 已重启（PID 23736）。
### 删除空分组与英文小字（2026-12-07）
- frontend/index.html：删除侧栏空的“工作空间”分组标签和三个页面标题上方的英文小字。备份 target/index.html.before-eyebrow。Jest 54 项通过，8080 已重启（PID 2436）。
### 精简打包页：移除“04 下发文档”卡片（2026-12-07）
- `frontend/index.html` 删除该卡片（文件名已在右侧预览树的 reldoc 下显示），“05 参数配置”改为“04 参数配置”；`app.js` 删除对应的 `parameter-workbook-name` 更新；README 同步。备份 `target/index.html.before-card04`、`target/app.js.before-card04`。
- 打包页高度由约 2300px 降到约 1900px。Jest 54 项通过，页面无 JS 错误，8080 已重启（PID 23992）。

### 整理接口汇总页（2026-12-07）
- `frontend/index.html`：两个导入 `<details>` 放进 `.ws-import-bar`，`#interface-summary` 由 `<p>` 改为 `<div class="ws-stats">`。
- `frontend/workstation-ui.js`：台账概况渲染为“有效接口 / 初版文件 / 导入时间”三张卡片；明细表单元格设置 `title` 显示全文。
- `frontend/styles.css`：导入入口改为按钮样式，展开时占满整行；明细表单元格单行截断。备份在 `target/*.before-iface`。
- Jest 54 项通过；对 8080（只读）运行 verify_interface_filters、verify_interface_columns、verify_type_autocomplete 全部通过。8080 已重启（PID 6920）。

### 浏览器回归（2026-12-07，界面调整后）
- 在 18081 上用全新空目录运行：verify_batch3_frontend、verify_pack_blockers、verify_sql_backup_browser 全部通过；verify_delivery_editing 与前三者共用目录时会因“预览不得登记版本”断言（已有 2 个版本）失败，换空目录单独运行通过。测试服务已停止，8080 未受影响。

### 8080 第三次无声退出（2026-12-08 发现）
- PID 6920（2026-12-07 23:42 启动）退出时日志无任何关闭记录，与前两次相同。本次改用 WMI `Win32_Process.Create` 启动（进程不再挂在调用方 PowerShell 会话下），日志 `target/service-start-20261208.log`，当前 PID 1900。若仍会消失，需排查是否被系统或其他程序结束。

### 卡片标题标签对齐规则统一（2026-12-08）
- 规则：“必选 / 可选”紧跟在卡片标题后（靠左，`.optional`，必选另加 `.required-tag` 红色），右侧只放文件类型标签（XLSX / ZIP）。
- `frontend/index.html`：01 版本信息、03 执行码的 `.required-note`（“* 必选”）移入 h2；`styles.css` 追加 `.required-tag` 和 `.required-note + .file-type-label` 规则。备份 `target/index.html.before-tags`。
- 用脚本检查了三个页面在 1440/1100/390 宽度下，flex 行内没有两个自动外边距元素互相挤占的情况。Jest 54 项通过，8080 已重启（PID 19764）。
- 2026-12-08 补充：WMI 启动默认会弹出可见的 cmd 窗口，已改为传入 `Win32_ProcessStartup.ShowWindow=0` 隐藏窗口启动（当前 PID 7656，日志 `target/service-start-20261208d.log`）。

### 执行码统一上传入口（2026-12-08）
- 前端：03 执行码只保留一个上传区（`#code-file`，multiple，ZIP/SQL/SH/JAR），去掉“补充执行码”独立输入框。首次选择时第一个普通 ZIP 作为主 ZIP，其余及之后追加的文件进入原补充列表；没有 ZIP 时全部作为补充。移除主 ZIP 时保留其余文件。`packBlockers` 新增 `hasLoose`。
- 后端：`/api/release/prepare` 的 `executionArchive` 改为可选；无主 ZIP 但有补充文件时在空基础上按顺序合并，`sourceArchive` 为 null；两者都没有时仍报“请上传执行码 ZIP 压缩包”。旧接口 `/api/pack/*`、`validate-flow` 不变。
- 新增测试：SupplementReleaseTest 3 项（仅散文件、ZIP 作为补充、无任何上传）；浏览器脚本 `tools/verify_unified_upload.mjs`。已有浏览器脚本中的 `#code-supplements` 改为 `#code-file`（原文件备份在 `target/tools-before-unified/`）。
- 验证：后端 197 项、Jest 54 项通过；18081 上 verify_batch3_frontend、verify_pack_blockers、verify_sql_backup_browser、verify_supplement_browser（参数 `target/supplement-browser`）、verify_delivery_editing（空目录）、verify_unified_upload 通过。8080 已重启（PID 1672）。

### 删除执行码 SQL 备份说明（2026-12-08）
- frontend/index.html 删除 .upload-explanation 段落；verify_sql_backup_browser.mjs 第 13 行改为断言该段落不存在（备份 target/*.before-backup-hint）。Jest 54 项、verify_sql_backup_browser 通过，8080 已重启（PID 19632）。

### 正式版本（SP）合并（2026-12-08）
- 后端：新增 `ReleaseMergeService`、`POST /api/release/merge`；`WorkstationStore.withVersions`（合并期间保护所选版本不被删除）、`versionExists`；`ReleasePackService.prepareMerged` 与 `extraInfo`（写入 `mergedFrom`、`mergeOverrides`）。源文件按每个已登记版本旁路的 `release-info.json`（旧包为包内同名文件）中的 `sourceFiles` 从包内 SQL ZIP、TSF ZIP 还原。
- 前端：版本发布页新增“合并为正式版本（SP）”卡片（`workstation-ui.js`、`index.html`、`styles.css`）。
- 用户确认的规则：从成品包拆源文件重组；同名文件后者覆盖前者；SP 版本号由用户填写；按批次自动列出全部 B 版本并可取消勾选。未合并参数配置和手工流程编排；环境取最后一个版本。
- 测试：后端 `ReleaseMergeTest` 2 项（全量 199 项通过）；Jest 55 项；浏览器 `tools/verify_release_merge.mjs`，以及 batch3、pack_blockers、sql_backup、unified_upload、delivery_editing 全部通过。备份 `target/*.before-merge`。8080 已重启（PID 9316，日志 target/service-start-20261208j.log）。

### 模块改名与版本合并独立成页（2026-12-08）
- 侧栏与页面标题：“发布前打包”改为“版本打包”，“版本发布”改为“版本发布清单”，新增独立页面“版本合并”（路由 `#/merge`，原来在版本发布页里的合并卡片移到这里）。界面和后端提示里的“版本发布列表”统一为“版本发布清单”。路由 `#/pack`、`#/versions` 不变，浏览器脚本无需改动，`verify_release_merge.mjs` 改为访问 `#/merge`。备份 `target/*.before-rename`。
- Jest 55 项、ReleaseMergeTest / WorkstationApiTest、verify_release_merge、batch3、pack_blockers 通过（在空数据目录上分别运行；与 verify_release_merge 共用同一目录时后两者会因已有版本而失败）。8080 已重启（PID 5748）。

### 更名为 VersionDesk（2026-12-08）
- 界面与文档：品牌改为 VersionDesk / 版本工作站；侧栏分为“版本交付”（版本打包、版本发布清单、版本合并）和“生产台账”（接口汇总）两组。
- 构建：Maven artifactId 由 auto-pack 改为 versiondesk，运行 JAR 变为 `target/versiondesk-1.0.0-SNAPSHOT.jar`；之前的命令和脚本中的旧 JAR 名已替换。
- 刻意未改：项目目录 `D:\git repo\auto_pack`、Java 包名 `com.autopack`、类名 `AutoPackApplication`、配置项 `autopack.*`（含 `--autopack.workstation-directory`、`AUTOPACK_WORKSTATION_DIRECTORY`）、临时目录前缀 `auto-pack-release-` / `auto-pack-upload-`（启动清理依赖它），因此现有数据和启动参数不受影响。
- 产品标识“T-BPS 产品”等固定文字暂时保留，接入其他产品时再做成可配置。
- 部署：8080 已改用 `versiondesk-1.0.0-SNAPSHOT.jar` 启动（PID 1848，日志 `target/service-start-20261208i.log`）；全量后端 199 项、Jest 55 项通过。旧的 `target/auto-pack-1.0.0-SNAPSHOT.jar` 仍留在 target 中未删。

### 界面主题：柔和卡片（2026-12-08）
- 用户从四套样稿（`target/ui-templates/`，A 简洁浅色、B 深色专业、C 企业后台、D 柔和卡片）中选了 D。
- 实现方式：不改 HTML/JS，在 `frontend/styles.css` 末尾追加主题层（同内容备份为 `target/theme-d.css`）：浅灰底 `#eef1f6`、大圆角卡片加阴影、紫蓝强调色 `#6d5cff`、透明侧栏加白色高亮菜单、无边框灰底输入框、渐变主按钮。主题层只覆盖颜色、圆角、阴影、字重，不改宽度和间距布局，原有响应式规则继续生效。改前样式表备份 `target/styles.css.before-themeD`。
- 验证：后端 199 项、Jest 55 项通过；浏览器 batch3、pack_blockers、sql_backup、unified_upload、release_merge、delivery_editing 通过（delivery_editing 用空目录单独跑）；手机宽度无横向溢出。8080 已重启（PID 9316，日志 target/service-start-20261208j.log）。

### 版本发布清单筛选与标记（2026-12-08）
- 筛选：版本号（模糊匹配）、投产批次（输入框 + datalist 联想，包含匹配）、测试环境（下拉，原“打包环境”改名）、产品模块、版本状态，另有“清除筛选”。批次和环境选项来自已登记版本。
- 标记：每行“标记”下拉可选未发布 / 已发布 / 已作废。选“已发布”或从已发布改回未发布会打开变更核对面板，由面板按钮完成发布 / 撤销；作废只允许未发布版本（已发布须先撤销），作废版本不能发布、不参与版本合并，可恢复为未发布。
- 后端：`Version.voidedAt`，`POST /api/workstation/versions/{id}/void|restore`（body `{revision}`），版本记录新增 `status`（unpublished / published / voided）、`voidedAt`。测试：`WorkstationStoreTest` 新增 1 项（后端共 200）。脚本：`tools/verify_version_filters.mjs`（需先跑 verify_release_merge）。

### 批次、生产任务与版本关系（2026-12-08）
- 业务规则：生产任务按批次实施，一个版本可挂多个任务；正式版本（SP）前有功能测试版本（B）和补充版本（B30.1…）。B 版本只部署测试环境，SP 才部署生产，B 版本本就是要合并成 SP 的，所以已发布的 B 版本也可参与合并。补充版本与上一版的关系：增量（两个都部署）或覆盖（上一版不部署，补充版本是完整内容）。
- 关系判定（ReleaseBatchService）：版本链按版本号顺序（B30、B30.1、B30.2…），作废版本不入链。补充版本与上一版逐个比对同名源文件：无差异或仅格式差异（SQL 忽略注释、空白，按语句比较）自动判为增量；有内容差异则为“待复核”，页面列出差异（SQL 显示删除、新增的语句，Shell 按行，JAR 等显示大小与摘要），由用户标记为增量或覆盖，可改标或恢复自动判断。被覆盖的版本在合并时跳过。
- 合并校验：存在待复核版本时不能合并；被覆盖的版本不能参与合并；后端同样校验。合并结果的 summary 带 taskNos。
- 批次数据（State.batches，键为 模块|批次号）：计划发布日期（可空）、任务清单（任务号 + 名称，名称可空，每批次最多 500 个）。版本上有 taskNos 和 relation（increment、override，空为自动）。
- 任务导入（TaskListParser）：支持 .xlsx（第一个工作表）、CSV、TXT、粘贴文本；表头含任务号/任务名称等时按列名识别，否则第一列任务号、第二列名称；重复任务号合并，已有任务只补充名称。
- 接口：GET /api/workstation/batches；PUT /api/workstation/batches/{module}/{batchNo}（plannedDate）；POST …/tasks/import（multipart file 或 text）；DELETE …/tasks/{no}；PUT /api/workstation/versions/{id}/tasks；PUT /api/workstation/versions/{id}/relation。
- 页面：版本发布清单增加“生产任务”“与上一版关系”两列和任务号筛选；版本合并页左侧为批次列表（计划日期、版本数、任务数、待复核 / 待合并 / 已合并），右侧为批次信息与任务、版本链（勾选、关联任务、差异复核）、生成正式版本。
- 新增类：ReleaseSourceReader（从版本包还原源文件）、SourceDiff、TaskListParser、ReleaseBatchService；测试 ReleaseBatchTest（3 项），后端共 203，前端 Jest 56。脚本 tools/verify_release_merge.mjs 已按新页面改写（含冲突复核、任务导入、计划日期）。
- 运行测试服务时数据目录参数含空格必须加引号，否则目录会被拆开，数据落到 D:\git。

### 生产任务页（2026-12-09）
- 侧栏“生产台账”下新增“生产任务”（#/tasks）。上传产品管理表（.xlsx），读取“已排期”工作表（实际文件里拼作“己排期”，两种都认；只有一个工作表时直接读）。按表头识别列：批次、任务编号、任务名称、B包时间、SP包时间、改造内容，其余列忽略；任务编号和任务名称都为空的行（如“合计”）跳过。
- 日期：Excel 日期序号和 yyyy-M-d、yyyy/M/d、yyyy年M月d日等文本转为 yyyy-MM-dd；其他文字（如“待定”）原样保留并给出提示，按时间筛选时不命中。数字批次 2609.0 记为 2609。
- 每次导入整体替换（State.productionTasks：fileName、sheet、importedAt、tasks）。接口：GET /api/workstation/tasks，POST /api/workstation/tasks/import（multipart file）。
- 页面筛选在浏览器端完成：批次（输入框 + 联想）、任务编号、任务名称（包含匹配），B包时间、SP包时间各自起止日期（日历控件，可只填一端）；改造内容只显示，最多 3 行，悬停看全文。
- 这份任务台账与版本合并页的“批次任务清单”目前相互独立。
- 测试：ProductionTaskTest（3 项，其中 1 项在本机存在 C:\Users\hp\Desktop\优化\T-BPS产品管理.xlsx 时用真实文件校验 27 条），后端共 206；Jest 57；脚本 tools/verify_production_tasks.mjs <xlsx>（需空数据目录）。

### 生产任务 git 同步、日期范围与批次下拉（2026-12-09）
- git 同步（TaskSyncService）：服务器上放一个产品管理表仓库的克隆，配置 `autopack.task-sync.repository`（克隆目录，环境变量 AUTOPACK_TASK_REPOSITORY）和 `autopack.task-sync.file`（表格在仓库内的相对路径，默认 `T-BPS产品管理.xlsx`，环境变量 AUTOPACK_TASK_FILE）。未配置仓库时不启用，页面不显示同步条。
- 定时：`autopack.task-sync.cron`，默认 `0 0 10,16 * * *`（每天 10:00、16:00，服务器本地时区）。每次执行 `git -C <克隆> pull --ff-only`（不经 shell，禁止交互输入凭据，超时 120 秒），表格内容的 SHA-256 与上次从 git 导入的不同才重新导入。克隆必须能免密拉取（SSH key 或已保存的凭据）。
- 页面“立即同步”（POST /api/workstation/tasks/sync）总是拉取并重新导入。手动上传保留为备用：它不改记录的 git 哈希，所以 git 没变时定时同步不会覆盖，git 有新提交时会替换。同步失败不改动现有列表，原因显示在同步条上。
- TaskLedger 新增 source（git / upload）、commit（短哈希和提交时间）、gitHash。GET /api/workstation/tasks 多返回 sync（configured、file、next、last）。
- 前端新增 frontend/pickers.js（pom 已列入）：attachDateRange 单个日历先选开始再选结束（早于开始日的点击重新开始，同一天点两次只选一天，✕ 清除），结果写回隐藏的 task-*-from/to；attachCombobox 替换原 datalist，选中后再展开仍列出全部批次，输入时才过滤。版本发布清单的投产批次筛选也改用它。
- 修过的两个坑：日历悬停时不能重建格子（否则鼠标下的格子被替换，第二次点击落空）；下拉选项在 <label> 内，点击要阻止冒泡，否则 label 把焦点送回输入框又打开列表。
- 测试：TaskSyncTest 2 项（真实 git 仓库 + 克隆，覆盖拉取、未变化跳过、手动上传保留、强制同步、路径越界、非仓库），后端共 208；Jest 58。

### 系统配置 › 文档路径（2026-12-09）
- 侧栏新增分组“系统配置”，第一项“文档路径”（#/settings）。文档清单在 DocumentSettings.DOCUMENTS 中定义：产品管理表（tasks）、接口汇总 DFILE / OFILE / FILEGD / FILEGO（interfaces-*）；以后新增文档在这里加一项并在 DocumentSyncService 的 compare/apply 中按 kind 处理。
- 获取方式（DocumentSettings.Source.type）：none、git（repository 绝对路径 + path 仓库内相对路径 + pull）、url（http/https，headerName 默认 Authorization，token）、file（xlsx 绝对路径）。保存到工作站目录 document-sources.json；令牌只写不读，接口只返回 tokenSet，留空保存保持原令牌，clearToken 清除。
- DocumentFetcher：git 不经 shell、禁止交互凭据、120 秒超时；url 最多 5 次跳转、只允许 http(s)，主机变化后不再发送令牌，10 MB 上限，非 PK 开头的响应报“不是 xlsx”（网页时提示可能要登录）；file 读服务器路径。
- DocumentSyncService：compare 只读，产品管理表按任务编号比对（无规范编号的行按编号+名称），返回 added / removed / changed（字段 before→after）和 10 分钟有效的 token；apply 写入，若对比之后任务列表已变化（定时同步或手动上传）返回 409 要求重新对比。接口汇总 compare 调用 WorkstationStore.prepareImport(module,fileName,bytes) 生成导入预览，确认走原有 /interfaces/{module}/imports/{token}/confirm。定时任务（cron autopack.task-sync.cron，默认 10:00、16:00）只处理勾选自动更新的产品管理表。
- 原 TaskSyncService 和 TaskSyncTest 已并入 DocumentSyncService / DocumentSourcesTest；旧启动参数 autopack.task-sync.* 作为产品管理表的默认配置，页面保存后以 document-sources.json 为准。
- 接口：GET /api/settings/documents，PUT /api/settings/documents/{id}，POST …/{id}/compare，POST …/{id}/apply（{token}）。生产任务页同步条读取该配置，“立即同步”= 对比 + 应用。
- 测试：DocumentSourcesTest 5 项（git 克隆、本地 HTTP 服务带令牌、服务器文件、过期与并发保护、配置校验与重启），后端共 213；Jest 59；浏览器脚本 tools/verify_document_sources.mjs（需空数据目录）。

### 生产任务维护、写回与版本关联（2026-12-09）
- 生产任务成为唯一的任务来源：版本合并页的“批次任务清单”及其导入（TaskListParser、POST/DELETE …/batches/{m}/{b}/tasks…）已删除，批次的任务 = 生产任务中批次列等于该批次的任务，再加上本批次版本关联的其他批次任务、已删除的编号（标“已删除”）。Batch 只剩 plannedDate（旧数据中的 tasks 字段读取时忽略）。
- 打包页投产批次：attachCombobox 挂在 #batchNo 上，候选为生产任务的批次（附任务数），输入不在候选中时提示但允许打包。pickers.js 新增 fuzzyScore（忽略大小写和空格；前缀 3、包含 2、按顺序包含各字符 1），批次下拉、所有 combobox 和任务选择器的搜索都按它过滤和排序。
- 版本关联：打包页“版本信息”卡片新增“关联生产任务”选择器（attachTaskPicker，pickers.js；打包页传 filterBatch，填写投产批次后只列该批次任务，列表底部可切换全部批次，换批次后重新按批次筛选；发布清单和合并页只把本批次排在前面），登记时 POST /api/workstation/versions 带 taskNos；版本发布清单的生产任务列显示“编号 名称”，可“编辑”；合并页版本链“修改关联任务”用同一个选择器；合并出的 SP 登记时带上所有源版本的 taskNos。编号须在生产任务中存在，已关联过的编号（含已删除任务）仍有效；修改任务编号会同步改到已关联的版本。
- 任务维护（WorkstationStore）：TaskLedger 新增 base（文档中的任务）、baseHash（对应文档的 SHA-256，手动上传为 null）、editedAt；ProductionTask 新增 id 和 row（在“已排期”中的行号）。tasks 与 base 按 id 比对得出待写回修改（TaskEdits.diff）。接口：POST /api/workstation/tasks，PUT/DELETE /api/workstation/tasks/{id}，POST /tasks/discard，POST /tasks/write-back；GET /tasks 返回 pending、writable。旧数据启动时补 id，base 设为当前列表、baseHash 为空（需先对比并按文档更新才能写回）。
- 写回（DocumentSyncService.writeBack + TaskWorkbookWriter + XlsxWorkbook.editRows）：先读最新文档，哈希与 baseHash 不同则 409 拒绝（“请先对比”）；只改“已排期”：修改的字段写入原单元格（保留样式，日期写 Excel 序号、数字批次写数字），新增行插在最后一条任务之后并沿用其样式，删除的行移除、下方行上移，合并区域 / dimension / autoFilter 跟着调整，合并区域首行被删时值移到下一行；含公式的工作表只允许改单元格不允许增删行。写完重新解析核对每行与页面一致，再上传：服务器文件先校验哈希再原子替换；金山文档上传前再比一次文件 version。写回后 base = 新文档，写回期间页面的新修改继续保留为待写回。定时同步遇到未写回的修改时跳过；对比结果返回 localEdits、documentChanged，“按文档更新”会提示丢弃未写回的修改。
- 金山文档（WpsDriveClient，type=wps，WPS 365 开放平台 v7，企业自建应用）：apiBase（默认 https://openapi.wps.cn，私有化填内网地址）、appId、appSecret（只写不读，同 appId 留空保存保留）、driveId、fileId、signed（KSO-1 签名）。读取：POST /oauth2/token（client_credentials，令牌缓存到过期前 60 秒）→ GET /v7/drives/{d}/files/{f}/meta（version、parent_id）→ GET …/download 返回的 url。写回：POST /v7/drives/{d}/files/{parent}/request_upload（file_id、size、sha256）→ 按返回的 store_request PUT 文件 → POST …/commit_upload（upload_id）。应用需 kso.file.readwrite 权限。接口资料取自 open.wps.cn 文档（文件上传三步、下载、元信息、KSO-1 签名说明），签名用文档示例做了单测；未连真实租户验证。
- 写回只支持金山文档和服务器文件；git 仓库和下载链接只读。
- 测试：TaskWriteBackTest 6 项（服务器文件写回与并发拒绝、手动上传不可写回与校验、模拟金山开放平台含 KSO-1 验签和版本冲突、真实产品管理表副本写回、签名示例），ReleaseBatchTest 改为 4 项；后端共 217；Jest 60；浏览器脚本 tools/verify_task_maintenance.mjs <可写的产品管理表副本>（需空数据目录），tools/verify_release_merge.mjs 去掉了任务导入步骤。

### 版本合并页布局与生产任务分页（2026-12-09）
- 版本合并页改为单栏：投产批次横排在顶部（卡片网格，超过约三行在区域内滚动），批次详情占满宽度，计划发布日期放在批次标题行右侧；批次任务为两列列表（编号 + 名称，默认 6 个，可展开）。版本链带序号时间线，与“合并为正式版本（SP）”左右两栏（合并卡 380px，随滚动固定），窄于 1100px 时上下排列。
- 生产任务页分页与接口汇总一致（每页 20/50/100、页码、跳页）；筛选回到第 1 页，编辑删除停留当前页，新增后跳到最后一页。

### 清单筛选导出、导入更新与批量修改（2026-12-09）
- 版本发布清单、生产任务、接口汇总（接口明细）的表格首列可勾选（表头勾选本页），表格上方工具栏：导出筛选结果、导入更新、批量修改（frontend/bulk.js：attachBulkTools、planImport）。
- 导出：POST /api/workstation/export `{fileName, sheet, headers, rows}` 生成单表 XLSX（XlsxTables.build，表头加粗冻结、自动筛选），“导出全部”导出当前筛选的全部行（不只当前页），勾选了行时另有“导出勾选”只导出勾选的行（exportTable(records) 按传入的记录生成）；接口清单首列加 apsysid 便于再导入。
- 导入更新：POST /api/workstation/sheet?key=列名（multipart file）读出表头和数据行（XlsxTables.read，表头须在前 10 行），页面按关键列匹配（任务编号 / 版本号 / apsysid，同一接口多个来源系统时再按“系统”列区分），只更新表中有的可修改列，预览列出原值 → 新值、未匹配行、重复行和忽略的列，确认后提交。空单元格默认保留原值，可勾选“空单元格清空字段”。日期列接受 Excel 日期序号和 2027/1/8 等写法。
- 批量修改：范围为已勾选或筛选结果全部，勾选要改的字段后填写新值（留空即清空），未勾选的字段保持不变，后端只校验和写入提交的字段；生产任务字段可追加 / 替换为 / 移除。
- 提交接口（全部一次性校验，任一行无效则都不保存）：PUT /versions/batch `{revision, updates:[{id, batchNo, environment, note, taskNos}]}`（null 表示不改；Version 新增 note，清单新增“备注”列；已发布版本可改，页面先弹窗说明影响并建议先撤销发布：批次会改变接口汇总中该版本新增接口的投产批次和版本合并归属，版本包内文件名和流程编排不会重新生成）；POST /tasks/batch `{updates:[{id, fields:{batchNo,name,featureDate,spDate,content}}]}`（任务编号不可批量改，修改仍需写回文档）；POST /interfaces/{module}/edits `{revision, edits:[{apsysid, sheet, fields}]}`。
- 接口字段修改只保存在系统里：记为 InterfaceEdit 事件（State.interfaceEdits，与导入、已发布版本按 sequence 一起重放），可改接口明细中除系统、系统标识、文件类型外的字段，文本正则 / 营业时间同时更新 sql；之后的导入或版本涉及这些字段时覆盖它们；“最近更新来源”显示“页面修改：时间”（Entry.lastEditedAt）。自动转发清单、权限清单只能导出。
- 版本清单的下载、删除记录移到工具栏，对勾选的行操作：POST /versions/download `{ids}`（1 个原样返回，多个合成一个 ZIP，下载期间持有版本租约）、POST /versions/delete `{revision, ids}`（一次提交，含发布历史的版本整体拒绝）；行内只剩“查看变更”，版本表收窄短字段列，1440px 下不再横向滚动。
- 测试：BulkEditTest 6 项（含任务只改勾选字段、版本批量下载与删除）（导出读回、接口修改的重放 / 重启 / 被导入覆盖、版本批量修改含已发布版本与整体回滚、任务批量修改）；Jest tests/bulk.test.js 4 项；后端共 223，Jest 70；浏览器脚本 tools/verify_bulk_tools.mjs <接口初版.xlsx>（在 verify_task_maintenance.mjs 之后、同一服务上运行）。

### 版本合并：先勾选版本再带出任务、分批合并、模块提示（2026-12-10）
- 批次列表按批次号合并各模块（data-batch-key 为批次号），版本链按模块分组；打开批次时不勾选任何版本，每个模块有“勾选 N 个未合并的版本”。
- 合并卡改为三步：1. 勾选测试版本（左栏）→ 2. 带出的生产任务（所选版本关联的任务及来源版本，另列本批次未带出的任务）→ 3. 合并为正式版本（SP 号占位按所选版本建议）。登记后清空勾选，便于继续合并本批次其他版本。
- 一个批次可拆成多个 SP：Version.mergedFrom 记录 SP 包的来源版本（登记时从打包信息读取，旧记录读 versions/{id}/release-info.json），批次接口每个版本节点返回 mergedInto；批次标签显示“部分合并 / 已合并”。待复核版本只是不能勾选，不再阻止其他版本合并。
- 不同模块：页面勾选了多个模块的版本时提示并禁用合并；ReleaseMergeService 先按 Version.module 分组，多于一个模块时返回 400“所选版本属于不同产品模块（…），正式版本需按模块分开合并”。计划发布日期保存到批次下的每个模块。
- 测试：ReleaseMergeTest 增加分批合并（mergedInto）、跨模块拒绝；Jest 合并页两项（先勾选再带出任务、多模块提示与分批）；verify_release_merge.mjs 增加同批次第二个 SP。
- 标题改为“1. 对应功能测试版本”“2. 涉及生产任务”；2 移到 1 下方（左栏 .ws-merge-left），3 单独在右栏，两栏 align-items:stretch、任务卡 flex:1 使下沿对齐；SP 版本号下显示所选模块（未勾选时为批次各模块）上一次合并的正式版本（按登记时间，跳过已作废）。

### 文件网关接口清单（2026-12-10）
- 位置：接口汇总页选择 FILEGD / FILEGO 时显示（不再有独立页面 #/gateway），没有自动转发和权限。页签：FILEGD 为“批转联订阅清单”“申请明细”“涉及系统”，FILEGO 为“申请明细”“涉及系统”；页签标题不带数量。后端 GatewayListService（按模块分发）→ GatewayBook（每模块一份 gateway/{module}/state.json），GatewayController /api/workstation/gateway/{module}，GatewayModel；前端 frontend/gateway-ui.js 的 load(module)；attachPager 移到 bulk.js 共用，批量修改新增 select 字段类型。
- 规则：FILEGD 读“申请明细-国内”“涉及系统-国内”，FILEGO 读“申请明细-海外-系统订阅”“涉及系统-海外”，按名称精确匹配；表头行为前 10 行中含“订阅系统”的行；只含公式结果的行跳过，只含错误值的列和无表头空列去掉，重名列加“（X列）”；日期格式或“日期/时间”列中的序列号转为日期。行内非公式非空单元格多半带删除线即为已删除（真实表：FILEGD 接口明细 152 行 41 删，涉及系统 41 行 5 删；FILEGO 97 行、29 行，无删除线）。
- 文档路径：interfaces-FILEGD / FILEGO 属网关文档，DocumentSyncService.compare 走 GatewayListService.preview（result.gateway=true），确认走 /api/workstation/gateway/{module}/imports/{token}/confirm；接口汇总页的“同步文档”按钮调用同一 compare。
- 接口汇总页四个模块去掉刷新、下载初版、手动导入、导入记录和统计卡片，只保留“同步文档”（bulk.js 的 actions.always）；新增走 bulk.js 的 create 表单，删除是标记已删除；接口台账的 FieldEdit 增加 create / deleted，InterfaceCatalogService.create 新建条目，网关 Edit 增加 create。表格没有行号列。
- 导入预览令牌 10 分钟、每模块最多 2 个待确认；按键顺序配对保留 ID，覆盖页面修改，每模块保留 50 条导入记录。
- 测试：GatewayListTest 4 项（含本地真实表 target/gw-input/gateway.xlsx）、XlsxWorkbook.dateCells；Jest tests/gateway.test.js 5 项；浏览器脚本 tools/verify_gateway.mjs <汇总.xlsx>（需全新服务）。
- 2026-12-10 补充：
  - FILEGD 新增“批转联订阅清单”（第三个 sheet“批转联订阅清单-国内”，312 行 26 列），关键列“批转联接口id”，筛选为订阅系统（批转联接口订阅系统）、发布系统、订阅批次、发布批次、是否当天回盘。其他页签的筛选是订阅系统、批次、状态。筛选按 Sheet.filters 动态生成（`#gateway-filter-N`），旧 state.json 加载时由 GatewayBook.ensure 补上。用户还没确认这五个筛选字段，可能要求增加“传输协议”或“编码”。
  - 已删除 = 多半单元格带删除线，或“状态”含“删除”（FILEGO 有 3 行写“己删除”无删除线）。Excel 错误值（#N/A 等）显示为空，单元格前后的不间断空格去掉。涉及系统页签的系统筛选用本表的“接口订阅系统”列。
  - 导出只含真实列加“已删除”，不再有记录ID / 行号。导入更新按 Sheet.matchColumn 匹配（订阅清单为接口 id，申请明细为英文名称，涉及系统为订阅系统），英文名重复时再按其他关键列区分，完全相同的按顺序配对；关键列本身不当作更新字段。
  - 数据本身的问题（未修改，已告诉用户）：FILEGO 功能版本日期 / 投产生效日期为空；FILEGD 申请时间格式混杂（如 20250225）；有重复关键列组合，如 FILEGO (14, OTHB, 2511)、FILEGD (83, FACT, 2511) 各 2 行。
  - 测试：GatewayListTest 7 项，Jest gateway.test.js 9 项。

### 列表列宽：单行固定行高、可拖动列宽（2026-12-10）
- 需求原话：“所有列表按行高固定，列宽可拖动修改，除接口编号、生产任务编号、批次、版本标识等重要信息，页面不必显示全部完整信息”。
- 实现在 frontend/table-columns.js，由 createWorkstationUi 调用 enableTableColumns()：MutationObserver 监视页面上所有 `table.ws-table`，表头或行变化时重新布局；ResizeObserver 监视外层 `.ws-table-scroll`，隐藏页面的表格在显示后重新测量。表格加 `ws-columns` 类：table-layout:fixed、单行（nowrap + 省略号）、td 高 42px（带下拉或按钮的版本清单行为 49px）。被截断单元格的 title 是全文。
- 列宽：先加 `ws-measuring` 让表格自由排版，用 scrollWidth 测内容宽度；页面隐藏或 jsdom 中按文字估算（textWidth：中文 12px、其他 6.7px）。标题匹配 KEY_COLUMN（`编号|单号|批次|版本|^生产任务$|标识|接口id|apsysid|英文名称`）的列、“操作 / 标记”列和含按钮、下拉、标签的列按内容全宽显示；其他列最多 COLUMN_CAP = 200px，最小 56px。同一组表头下翻页或筛选只会加宽、不会收窄。表格比容器窄时，多余宽度分给没被拖动过的受限列。
- 拖动：每个表头右侧有 `.ws-col-resize` 手柄，拖动后的宽度按“表格（tbody id）+ 列标题”存到 localStorage `versiondesk.columns.<tbody id>`，刷新后保留；双击手柄恢复自动宽度。
- 接口汇总的文本台账表（DFILE/OFILE）仍由 workstation-ui.js 的 sizeInterfaceTable 按全部行计算列宽（`data-columns="preset"`，前三列固定），table-columns 只在其上应用拖动宽度并同步固定列偏移；其中关键列（系统标识、投产批次）改为按最长值、不设上限。
- 导入预览里带“字段差异”折叠块的单元格（td:has(details)）不受单行限制，展开后正常换行。
- 测试：Jest tests/table-columns.test.js 4 项；浏览器 tools/verify_table_columns.mjs 检查版本清单、生产任务、DFILE 接口、FILEGD 三个页签、FILEGO 两个页签：行高一致、关键列不截断、手柄齐全、窄表填满容器、拖动 +80px 刷新后保留、双击恢复。

### 任务改批与已发布版本（2026-12-11）

已有任务的批次发生变化时，工作站将每个关联且批次仍不同的已发布版本记录为待核对项。单条编辑、批量修改、Excel 导入和文档同步共用这一规则。任务页列出双方批次，点击版本号定位发布清单。处理后的提醒随版本改批、撤销发布或解除关联自动清除。浏览器回归脚本为 `tools/verify_task_batch_reminders.mjs`。

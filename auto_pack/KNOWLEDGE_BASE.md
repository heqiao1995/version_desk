# VersionDesk 开发知识库

更新：2026-12-03。接口和业务规则以 [README.md](README.md) 为统一说明，调用示例见 [PACK_EXAMPLES.md](PACK_EXAMPLES.md)。版本工作站的业务与存储规则见 [WORKSTATION.md](WORKSTATION.md)。

## 结构与职责

| 文件（相对于 src/main/java/com/autopack） | 职责 |
|---|---|
| AutoPackApplication.java | Spring Boot 入口 |
| controller/WorkstationController.java | 完成包登记、发布/撤销、初版导入及生产汇总查询 |
| service/WorkstationStore.java | 本地台账、原子索引、文件锁、持久化包、发布顺序重放和下载引用计数 |
| service/InterfaceSqlParser.java | 有界静态 DML 解析，不执行 SQL，保留白名单字段 |
| service/WorkstationPackageReader.java | 从完成包清单按执行顺序读取 SQL，制品仍为磁盘文件 |
| service/InterfaceCatalogService.java | XLSX 初版、共享主键来源、权限分组、差异和变更应用 |
| service/WorkstationModel.java | 持久化状态、初版、版本、预览及请求模型 |
| controller/PackController.java | SQL 与组合打包；成功包 Base64；部分成功保留；400/500 区分 |
| controller/TsfPackController.java | 单独 TSF 组包；二进制附件下载 |
| controller/VersionController.java | GET /api/version/parse，前端版本字段解析 |
| controller/ReleaseController.java | multipart 完整版本上传，返回单个版本 ZIP |
| service/ExecutionArchiveReader.java | 临时 ZIP 读取、路径/重复/CRC/链接/容量校验；不解压到磁盘 |
| service/ReleasePackService.java | 自由批次与环境、混合文件分类、自动组件匹配、SQL/TSF 复用、完整发布包 |
| enums/TestEnvironment.java | 测试环境 T1–T5 |
| service/ParameterWorkbookService.java | 使用无历史值模板生成参数 Excel；VALUE 留空、红字、隐藏标志及中文备注 |
| util/ShellParameterUtils.java | 最终 Shell 的静态外部参数识别；排除注释、字面量及普通已赋值局部变量 |
| service/SqlBackupService.java、SqlBackupParser.java、BackupSchemaCatalog.java | 最终合并 SQL 的安装前备份分析、只读导出脚本、四模块表与联合主键清单；保留人工脚本，提示未覆盖范围，详见 SQL_BACKUP.md |
| service/DeliveryTreeService.java、dto/SourceRemoval.java | 从生成 ZIP 的中央目录读取真实交付树，不解压大 JAR；临时源文件删除与按补充上传位置重放，详见 DELIVERY_EDITING.md |
| util/TsfArchiveNames.java | TSF 名称为上海生成时间（14 位）_T-BPS_英文模块名_tsf.zip；ZIP 内直接放组件目录及清单，无时间目录。完整版本清单 tsfArchive 保存实际包路径 |
| util/ReleaseVersion.java | 完整版本号统一正则与解析；输出模块、类型、原始数字和基础版本 |
| dto/VersionInfo.java | 前端可使用的版本解析结果；数字字段为字符串 |
| enums/VersionType.java | B/SP/PTF 及中文含义 |
| config/GlobalExceptionHandler.java | Bean Validation、JSON、业务参数、内部错误、HTTP 协议异常 |
| dto/PackRequest.java | SQL/组合请求，嵌套文件校验 |
| dto/TsfPackRequest.java | TSF 请求；Base64 与文本映射分开 |
| dto/PackResponse.java | results 列表；每项 sql/tsf，success/error |
| service/PackService.java | 服务层校验、一次分类、生成脚本、双层 SQL ZIP 及内层条目权限 |
| service/InstallScriptGenerator.java | 模块配置、gsql、相对 SQL 路径、echo 解码，无双引号；不执行自定义脚本 |
| service/SqlTypeClassifier.java | 文件名优先、内容关键词分类；保持文件整体 |
| service/TsfPackService.java | 模块校验、制品读取、TSF ZIP、MD5 清单 |
| enums/ModuleType.java | 四种 SQL 产品及数据库连接约定 |
| enums/TsfModuleType.java | 九种 TSF 模块、目录/制品/后缀映射，同产品校验 |
| util/RequestChecks.java | 服务层通用必填、标识符、单文件名校验 |
| util/SqlTextUtils.java | SQL 注释与引号区域屏蔽，保持字符位置和换行 |
| util/SqlVariableUtils.java | 变量按首次出现提取、精确 DB 过滤、敏感后缀 |
| util/FileUtils.java | 文件名、读取、MD5 等辅助方法 |

应用配置在 src/main/resources/application.yml。服务无数据库；output-dir、temp-dir 未被使用，已移除配置及无效字段。旧接口接收 JSON，新 /api/release/pack 接收 multipart。上传临时文件在请求后清理，执行码单文件 500 MB、手工流程表 10 MB、参数配置单文件 10 MB/总计 50 MB、请求 600 MB，执行码解析后总容量上限为 1 GB、2000 条目。

frontend/ 为独立维护的原生前端模块，pom.xml 按公开资源白名单复制 HTML、CSS、JS 及 vendor/ 到 classpath:/static；README、package.json 和测试不会公开。workstation-ui.js 提供 hash 导航及台账界面，不引入路由库。Java 构建不要求 Node.js。

前端白名单资源启用 Maven 的 `@...@` 过滤，`@frontend.asset.version@` 取构建时间，HTML 引用及所有本地 ES Module imports 均携带相同 `?v=`。默认 `${...}` 过滤关闭，避免替换 JavaScript 模板字符串；业务 XLSX/XML 模板不启用过滤。Spring 静态资源使用 no-store，避免重启后新 HTML 搭配旧 JS/CSS 导致筛选只显示“全部”或隐藏字段错乱。Jest 的 moduleNameMapper 在源码测试时移除构建版本占位后缀。

工作站数据目录通过 `autopack.workstation-directory` / `AUTOPACK_WORKSTATION_DIRECTORY` 配置，默认 `./data/workstation`，已被 Git 和源码交付排除。Spring 测试使用随机临时目录，不读取生产台账。登记基于 PreparedReleaseStore 的下载租约，优先硬链接、回退复制；仅持久化完成包，不持久化编辑中的表单及原始执行码快照。

导入更新使用 `State.imports` 保存 InterfaceImport，和版本共用递增操作序号；`current()` 按顺序重放已发布版本及确认导入。旧 schemaVersion=1 数据缺少 imports 时自动使用空集合，无需重置数据。InterfaceCatalogService.applyImport 根据导入列合并、保留缺失记录与 SQL 专用关联；含权限清单时按覆盖接口设置权限排除集合，后续权限 SQL 可再次覆盖该状态。预览只暂存两份、10 分钟；确认以预览 revision 检查并原子提交，XLSX 存入 imports/，原始初版不替换。摘要 imports 仅返回记录元数据，不返回完整历史 catalog。

大文件路径：页面 POST /api/release/prepare → ExecutionArchiveReader.readToDisk（上传 500 MB、展开 1 GB、文本合计 50 MB、2000 条目）→ 制品 Path 映射 → TsfPackService.writeTsfFiles → 磁盘 release.zip → PreparedReleaseStore（最近两份、30 分钟、定期清理）→ GET /api/release/prepared/{token}/download 文件流输出。Service 内 ReentrantLock 只允许一个组包/校验任务，忙时 429；过期/淘汰结果 410。完整版本不再经过 Base64，旧 JSON TSF 路径保留 Base64 行为。

ReleasePackService.packToFile 服务直接 `/pack`，不保留编辑快照。页面 `/prepare` 使用 prepare 方法，保留私有 ReleaseInputSnapshot（inputs.json、源文件、配置）及仅含名称/大小/新增覆盖摘要的 input-view.json。旧 byte[] pack 方法仅用于兼容小包 Java 调用，不应用于大包。缓存删除/淘汰/过期及正常关闭回收文件；异常强制退出可能遗留 auto-pack-release-*。不要将制品或完整 ZIP 改回 getBytes、Base64、ByteArrayOutputStream 或浏览器 Blob 下载。

`/prepared/{token}/supplement` 在 PreparedReleaseStore.use 租约内克隆源快照，未变化文件优先硬链接，后续覆盖只写新文件；失败删除新工作区，旧结果不变。按 basename.toLowerCase(Locale.ROOT) 合并，已有键位置不变、新键追加；一次补充使用共享 ReadBudget，防止多 ZIP 绕过展开/条目限制，合并后再次校验总量。页面 appliedCount 区分已提交与待提交补充，仅发送后者；表单上下文改变后重新完整提交。源快照会增加临时磁盘占用，但不进入正式发布 ZIP。

## 处理流程

完整版本：前端解析版本 → 填写批次/环境并上传 ZIP → 安全读取所有文件 → SQL/Shell 分类、按模块枚举准确制品名自动识别 → 复用 PackService.executeSqlArchive 和 TsfPackService → 生成服务器分组及流程编排，或核对手工表 → {version}.zip。exe 下有 script、tsf、deployflow；reldoc 下有参数表及服务器分组。流程业务问题只给出建议，不阻止打包，报告保存在服务端，准备响应通过 packaging / validation 提供，ZIP 不含系统 JSON；其他请求读取或生成失败返回 JSON 错误。详细规则见 DEPLOYFLOW.md。

executeSqlArchive 只输出 sqls/ 内层 ZIP，不依赖批次名；旧 executePack 仍校验标识符批次并生成原双层 SQL 包。避免将中文批次传入旧接口或为新接口引入多余 SQL 外包装。

SQL：校验 → 按名称/内容分类 → 设置服务端 targetSubDir → 按输入顺序生成 gsql → 将 sqls/ 下文件写入内层 version_sql_批次号.zip → 将内层 ZIP 以普通文件条目写入外层 exe/script/。

TSF：校验版本、模块 → 检查重复及产品组 → 按模块读取制品（Base64 > 文本 > 运行目录同名文件）→ 非空校验 → 写入文件 → 根据实际字节生成 MD5 清单。

组合：先 SQL 后 TSF。任何执行阶段失败停止后续操作；先前完成的 SQL 结果保留。参数错误为 400，内部异常为 500。控制器前的 Bean Validation 错误不执行打包。

## 已确认业务规则

- 完整版本号为 T-BPS_V{模块编码}_{B/SP/PTF}{整数或小数}；模块中英文映射见 README。解析与组包共用 ReleaseVersion，不接受旧的短版本号。
- SQL moduleType、TSF 组件必须匹配版本模块；SQL 外层 ZIP 中的目录为 exe/script/。
- 新完整版本批次为自由文本，原文保存在服务端私有打包信息中；仅文件名批次做非法字符替换。环境写入打包信息及参数表，不改写 SQL/制品。
- 混合 ZIP 的 install.sh 由系统重新生成；其他 Shell 只交付。海外 online JAR 自动同时加入 cd、ol。未知文件报错，reldoc 自动生成客户化参数 Excel。

- version_sql_{batchNo}.zip 是真实的内层压缩包；! 仅用于压缩包查看器展示内部路径，不能写入 ZIP 条目名称。
- 独立批次 SQL ZIP 单独采用年_月后缀：26年12月独立批次、26年12月独立均生成 version_sql_26_12.zip；月份不补零。转换仅影响 SQL ZIP 与页面预览，表格中的原始批次和流程文件名保持原规则。ReleasePackService 调用 SqlArchiveNames，清单新增 sqlBatchFileName；前端 app-core.sqlBatchFileName 保持一致。
- version_sql 后的批次来自本次前端输入，独立年月批次按上一条转换为年_月，其他批次沿用原文及安全替换；不补加 BATCH 等前缀、不替换为配置版本号。配置参数信息表中的批次保持原文，应用软件版本号使用前端完整版本号（含 B/SP/PTF 和补充号）。
- 文本模块的数据库连接固定使用 TBPSD_BATCH_GAUSS_HOST/PORT/SID/USER/PASSWORD（DFILE）及 TBPSH_BATCH_GAUSS_HOST/PORT/SID/USER/PASSWORD（OFILE）；密码不再使用 PASS 后缀。客户化参数表与脚本服务器分组表按最终交付脚本中的固定变量生成，数据库变量对应实际使用它们的指令或备份等服务器分组。
- 自定义脚本仅随包交付，不加入 install.sh 调用流程。
- TSF 失败时保留已成功 SQL 包，并返回失败 HTTP 状态。
- SQL 排序、混合文件分类、空 SQL 行为沿用现有实现。
- 保留 gd_db_user 在 02.1D 中通过 -v 传入的历史例外。
- 不新增 SQL 事务、错误即停或自动回滚策略；这类规则变更须先确认。
- install.sh 不生成 AUTOPACK_SQL_ROOT、不使用 printf、不加双引号；外层和内层 ZIP 都解压后，从包含 sqls/ 的目录执行。变量采用未引用展开，普通路径不引用，特殊文件名单引号转义。
- 普通客户化参数严格使用 -v record_id=${record_id} 格式；需解码的参数使用 -v ftp_password=`echo ${ftp_password} | openssl enc -a -d`，不直接透传编码值。

## 测试与构建

~~~bash
./mvnw test
./mvnw package
~~~

测试源码在 src/test/java/com/autopack：

| 测试 | 覆盖 |
|---|---|
| ReleaseVersionTest | 四模块×三类型×整数/小数/前导零、非法格式、SQL 模块冲突及全部 TSF 组件版本匹配 |
| ExecutionArchiveReaderTest | ZIP 完整性和 CRC、路径穿越、重复基本名、符号链接、过多条目 |
| ReleaseApiTest | 四模块完整版本、自动组件、原安装脚本替换、DDL/DML、reldoc 参数表、自由批次、环境与错误请求、前端公开资源 |
| ParameterWorkbookTest | 四模块×五环境文件名，空参数、空 VALUE、隐藏标志、原附件备注及红色样式 |
| ShellParameterUtilsTest | 引用去重、注释、字面量、转义、已赋值变量、跨脚本作用范围、密码名称 |
| InstallScriptGeneratorTest | 四模块连接参数、空 SQL、变量、分类路径、普通客户化参数大括号及敏感参数解码格式 |
| SqlVariableUtilsTest | 注释、美元引用、字符串、转义、::、变量顺序、精确 DB 过滤、BOM 分类 |
| PackServiceTest | 打开外层与真实内层 ZIP、四产品空 SQL、SQL 内容、输入顺序、内层 0755/0644、LF、文件名和重复校验 |
| TsfPackServiceTest | 国内/海外 batch/ol/web/cd/网关及根目录 |
| TsfPackValidationTest | 缺失/空/非法 Base64、重复和跨产品模块、二进制不变、MD5 实值 |
| PackApiTest | Spring 上下文与 MockMvc：双层 SQL ZIP、嵌套字段校验、JSON、400/500 部分成功、附件、405/415/406 |
| InstallScriptExecutionTest | Bash 从包根目录执行实际脚本，gsql 用记录函数替代；相对路径、特殊文件名、echo 解码、无根变量/printf/双引号 |

Bash 测试需要 /bin/bash 或 Windows Git Bash，以及可用的 OpenSSL，支持 AUTOPACK_TEST_BASH 指定 Bash 可执行文件。没有 Bash 时仅该测试跳过。测试不连接数据库、不调用真实 gsql、不部署应用。运行明细在 target/surefire-reports，避免引用过期的固定测试计数。

若依赖不能解析，先核对本机 Maven settings.xml 的仓库地址、代理及编译版本；不要把个人绝对路径、凭据或缓存提交到项目。target 和 .m2 已列入忽略规则。

## 扩展时的约束

客户化表格模板仅含结构和样式，不保存附件历史 VALUE。模板重建工具为 tools/build_parameter_template.mjs，使用工作区捆绑的 @oai/artifact-tool；Java 运行时无需 Node/Excel 或额外 Maven 依赖。新增术语修改 ParameterWorkbookService 的通用词典，新增业务精确说明修改 templates/parameter-remarks.json。模板内第二张表的第 2 行是运行时复制的样式原型，修改模板时需要保留。

填写说明按原附件整张固定模板保留，保存于 templates/instructions-sheet.xml 和 instructions-styles.json；重建工具最终调用 tools/preserve_instruction_template.py 恢复原有文字、示例、合并与样式。捕获过程仅读取原附件第一张表，不导入第二张表的历史参数 VALUE。运行时不改写第一张表。

前端检查：npm --prefix frontend run check、npm --prefix frontend test。真实完整版本校验：python examples/generate_release_samples.py；其启动独立本机后端，完成四模块混合 ZIP 上传和嵌套归档验证后清理进程，支持 --base-url 和 --output。浏览器还需验证版本识别、上传、下载及失败后恢复，不能用单元测试替代。

- 新增 SQL 产品修改 ModuleType 及 InstallScriptGenerator 的数据库命名映射，并补连接参数测试。
- 新增 TSF 模块修改 TsfModuleType，验证目录、制品文件名、产品组和清单。
- 文件名写 ZIP 前验证；install.sh 保留名称不可被自定义脚本覆盖。
- 对 JAR/ZIP 使用 Base64 字节映射；文本映射不会自动解码。
- 混合 TSF 产品不得取第一个模块后缀伪装成单一产品包。
- SQL 的 targetSubDir 由服务端覆盖，不能信任客户端路径。
- 不把打包成功等同于部署成功，目标环境的配置、Bash/gsql/OpenSSL 仍需单独验证。

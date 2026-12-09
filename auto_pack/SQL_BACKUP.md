# SQL 自动备份

完整版本打包、上传校验和补充上传使用最终合并后的 SQL 生成备份及回退脚本。四个模块均支持；当前项目不会连接业务数据库。备份在发布平台或人工执行 `sqls/pre_install.sh` 时发生，须在执行安装 SQL 前完成。需要回退时单独执行 `sqls/uninstall.sh`。

## 已确认的业务规则

|操作|生成内容|
|---|---|
|UPDATE|查询安装前的旧值，导出仅恢复被修改字段的 UPDATE，以表的完整主键定位|
|DELETE|查询安装前的旧记录，导出含全部原始字段的 INSERT|
|纯 INSERT|不备份旧数据，不生成删除新增数据的回退语句|
|DDL、修改主键、无主键表、不能可靠解析的语句|在页面及服务端报告中提示人工补充，允许打包|
|已上传 pre_install.sh（文件名不区分大小写）|保留上传脚本，不自动改写，也不声称已检查其覆盖范围|

仅当至少一条 UPDATE/DELETE 能够自动覆盖且没有上传 `pre_install.sh` 时生成该脚本。仅有 INSERT、JAR 或全为未支持语句时，不生成空备份脚本或备份服务器。`install.sh` 的生成方式与 SQL 执行顺序不变，也不在其中自动调用备份脚本。

## 模块结构与数据库参数

结构清单来自用户提供的四份 DDL，仅保存 schema、表名、字段及类型、主键和源文件 SHA-256，不包含授权账号、默认值和业务数据。共有 128 张表，其中 20 张表未声明主键，按人工补充处理。

|模块|schema|表数 / 有主键表数|数据库变量|
|---|---|---|---|
|DFILE|tbpscn|50 / 44|TBPSD_BATCH_GAUSS_HOST、PORT、SID、USER、PASSWORD|
|OFILE|tbpsos|54 / 48|TBPSH_BATCH_GAUSS_HOST、PORT、SID、USER、PASSWORD|
|FILEGD|filegd|12 / 10|gd_dbhost、gd_db_port、gd_dbname、gd_db_user、gd_db_passwd|
|FILEGO|filego|12 / 10|go_dbhost、go_db_port、go_dbname、go_db_user、go_db_passwd|

文本模块的用户、密码按现有规则用 `openssl enc -a -d` 解码；网关用户为明文、密码解码。配置文件路径与现有 install.sh 一致。DFILE 的 `wttfileregexp` 主键为 `apsysid`，OFILE 则为 `apsysid + filetype`，不会混用。

结构清单：`src/main/resources/backup/schema-catalog.json`。表结构变更后可重新导入：

```powershell
python tools/import_backup_schema.py "包含 tbpscn.sql、tbpsos.sql、filegd.sql、filego.sql 的目录"
```

## 文件与执行结果

版本中新增：

```text
exe/script/
└── version_sql_前端批次对应后缀.zip
    └── sqls/
        ├── pre_install.sh              # 有自动备份内容时生成；或保留上传脚本
        └── uninstall.sh                # 配套自动备份生成；已上传的同名脚本优先保留
```

服务端打包信息的 `sqlBackup` 记录脚本来源（auto/manual/none）、结构指纹、覆盖语句数量、忽略的 INSERT 数量、恢复文件名及提示位置，可通过准备接口响应的 `packaging.sqlBackup` 查看。提示同步进入页面 `validation.suggestions`；报告不写入 SQL 字面量或密码，也不写入交付 ZIP。`source=auto` 不代表所有 SQL 均已覆盖，须同时检查 issues。

脚本实际执行后，备份目录为：

```text
/appuser/install_backup/前端批次号_backup/版本号_执行日期时间_唯一后缀/
├── restore_原SQL文件名.sql
├── BACKUP_PLAN                        # 当前生成计划的 SHA-256 标识
└── COMPLETE
```

批次取前端原文，路径中的非法字符替换为下划线；SQL ZIP 的独立批次命名规则仍为 `27年1月独立批次 → version_sql_27_1.zip`。目录时间以服务器实际运行脚本的时间为准，唯一后缀避免同一秒运行相互覆盖。备份目录及文件使用严格的默认权限（umask 077）；不自动清理历史备份。

每个有支持语句的源 SQL 对应一个恢复文件。查询在只读、可重复读事务中执行，输出先写入 `.sql.tmp`，成功后改为 `.sql`；全部成功才写 COMPLETE。连接、解码或查询失败时脚本返回非零状态；建立运行目录后的失败写入 FAILED（写入前确认运行目录变量非空），保留临时文件用于排查，不把该次备份标记为完成。各源文件分别建立数据库快照，执行备份期间应暂停业务写入并保持数据库结构稳定。

恢复文件只保存原始数据对应的恢复 SQL，不会自动执行。由于 INSERT 不生成回退，若版本进行了删除后重新插入等替换操作，恢复前需人工清理本版本新增或替换的记录，并核对外键、触发器及各文件执行顺序。自动回退仅覆盖报告中支持的 UPDATE / DELETE 数据，不能视为完整版本的一键回退。

## uninstall.sh 回退规则

当系统生成 `pre_install.sh` 且未上传 `uninstall.sh` 时，同时生成配套 `uninstall.sh`，位置为 `version_sql_批次.zip!/sqls/uninstall.sh`。只含 INSERT、DDL、JAR 或其他无法自动备份的内容时，不生成空回退脚本。上传的 `uninstall.sh` 不区分文件名大小写，原样保留（Shell 换行统一为 LF）；上传人工 `pre_install.sh` 时无法确认其输出目录和文件，不凭空生成回退脚本，缺少人工 `uninstall.sh` 时给出补充建议。

默认执行：

```bash
bash uninstall.sh
```

脚本只查找当前批次备份父目录下、以完整版本号加下划线开头的直接子目录。具备 COMPLETE 且没有 FAILED 的目录才算完整备份；不自动选择其他版本，不选择失败或尚未完成的备份。恰好一份时使用该目录；零份则失败；多份则失败并提示手动指定，不按时间选择最新目录。

存在多份时，执行平台或人工需指定本次安装前使用的备份目录：

```bash
bash uninstall.sh /appuser/install_backup/27年1月独立批次_backup/T-BPS_V02.0D_B30.1_20261205_223000_ABC123
```

显式指定的目录仍须属于当前批次和版本且备份完整。执行前校验 BACKUP_PLAN 与当前包的生成计划一致，并一次性检查清单中全部恢复文件存在、可读、非空；同一版本修改 SQL 后旧计划的备份不能误用。旧版或人工备份缺少计划标识时须人工核对恢复，不补写标识绕过检查。备份目录需在回退执行服务器上可访问，回退期间保持备份文件不变。

校验通过后按备份清单顺序逐一执行 `gsql -X -v ON_ERROR_STOP=1 ... -f 恢复文件`，不执行目录中的额外 SQL。数据库五个参数及用户、密码解码规则与同模块备份脚本一致；恢复 SQL 已包含备份时的旧值，不重复传入客户化业务变量。任一文件执行失败立即返回非零，不执行后续文件；已经成功提交的前序文件不会跨文件回滚，需核查后人工处理，不能直接假定重新执行是幂等的。回退不删除备份，也不改写原备份的 COMPLETE / FAILED 标识。

## 自动分析范围

- 支持单表 UPDATE、DELETE，可带当前 schema、表别名及双引号标识符；SET 需要是普通逐字段赋值。
- WHERE 支持字段与字面量 / gsql 变量比较、AND/OR/NOT、括号、IN、BETWEEN、LIKE/ILIKE、IS NULL / IS NOT NULL。变量沿用 `-v record_id=${record_id}`；敏感变量沿用既有解码规则。
- 无 WHERE 时会备份整表受影响数据，并单独提示核对范围。
- 备份脚本在建立备份目录前校验 WHERE 中用到的每个业务变量非空（`: "${record_id:?Missing parameter record_id}"`），缺少时直接失败，不会生成匹配 0 行却标记 COMPLETE 的备份。install.sh 的变量传递方式不变。
- 只有纯事务边界（`BEGIN`、`BEGIN WORK`、`START TRANSACTION ...`、`COMMIT`、`END`）被忽略。匿名块或过程块（如 `BEGIN UPDATE ...;`、`END IF;`、`END LOOP;`）按行号提示人工补充备份；单独一行的 `/` 视为块结束符，不会吞掉其后的语句。
- 子查询条件、UPDATE FROM、DELETE USING、RETURNING、MERGE、冲突更新、客户端指令及不匹配的 schema 等转人工处理。改变或无法确认 `search_path` 后不再自动分析后续未确认上下文的写入。`SET [SESSION|LOCAL] 名称 TO|= 值` 形式的常见会话参数（client_encoding、statement_timeout、lock_timeout、idle_in_transaction_session_timeout、datestyle、intervalstyle、timezone、client_min_messages、standard_conforming_strings、escape_string_warning、extra_float_digits、application_name），值为普通文字时不影响后续分析；其他 SET（如 role、SESSION AUTHORIZATION、带变量的值）仍按上下文无法确认处理。
- 同表多条写入若 WHERE 使用了该表本次被修改的字段，无法从安装前状态可靠推导后续命中记录，该表全部转人工处理。
- 多条 DELETE 命中同一旧记录时去重；也被 DELETE 覆盖的旧记录用完整 INSERT 保存，不重复生成该记录的字段恢复 UPDATE。重复 UPDATE 的恢复值始终取安装前旧值。
- 单文件最多分析 2 MB、500 条语句；全包分析文本最多 8 MB、支持的写入最多 500 条，单表合并条件最多 16,000 字符。超过全包上限时不保留部分自动计划，整包提示人工补充；超过单文件或单表上限时相应部分提示人工补充。单文件超过 500 条语句时，该文件已累计的“纯 INSERT 跳过”计数一并撤回。引号、注释或客户端命令无法解析时，提示的行号为出错位置所在行。
- 备份只覆盖明确修改的目标表；不会自动推断触发器、函数、动态 SQL 或隐式关联表的副作用。结构清单与实际数据库不一致时，查询可能失败，应更新结构并复核。

所有生成查询使用 `quote_nullable` 序列化字段，避免原手工 CONCAT 写法对 NULL、单引号和反斜杠的处理问题。实现依据 [openGauss 字符处理函数文档](https://docs.opengauss.org/zh/docs/latest-lite/sql_reference/character_processing_functions_and_operators.html)；错误停止和批量执行参数参考 [gsql 官方文档](https://docs.opengauss.org/en/docs/latest/tool_and_commandreference/gsql.html)。

## 与其他交付物联动

生成脚本先加入最终 Shell 清单，再生成客户化参数表、服务器分组和流程编排。数据库五个固定参数进入客户化参数表，并进入备份服务器及实际使用参数的指令服务器的“引用环境变量”；业务变量沿用现有指令服务器归属规则。指令服务器正向脚本为 `sh install.sh`，存在回退脚本时“回退脚本”为 `sh uninstall.sh`（人工脚本保留原文件名）；备份服务器不分 FJ/FK、无需回退。流程自动加入对应备份作业，并引用包含安装和回退命令的指令服务器；多份备份时需在实际回退执行时补充目录参数。手工上传的流程编排仍原样交付，差异只提示建议。

自动脚本不会存入用户上传源文件快照。补充上传覆盖 SQL、勾选删除 SQL 后，备份、回退脚本及表格和自动流程均根据剩余内容重新生成；删除最后一份可备份 SQL 时，两个自动脚本一起移除。后续上传人工 `pre_install.sh` / `uninstall.sh` 即按人工脚本优先处理；删除人工回退脚本后，如仍有自动备份计划则重新生成回退脚本。历史登记的版本不变。服务端打包信息的 sqlBackup 包含 rollbackSource（none / manual / auto）及 rollbackScriptName。

## 验证

`SqlBackupServiceTest` 校验四模块结构、联合主键、条件和变量解析、未支持语句提示、删除去重、回退计划及参数范围。`SqlBackupApiTest` 覆盖完整 ZIP、参数表、服务器分组的回退命令、流程引用、人工脚本保留及补充上传重建。`DeliveryEditingTest` 覆盖删除 SQL / 人工回退脚本后的同步重建和生成文件只读。`SqlBackupExecutionTest` 与 `SqlUninstallExecutionTest` 在 Bash 中以 gsql 替身验证解码、备份输出、唯一 / 多份 / 零份备份选择、显式路径的批次版本校验、计划不匹配、恢复文件缺失、文件名注入隔离及失败停止；测试不会连接业务数据库。交付前仍需在目标 Gauss 环境验证实际表、数据类型及 gsql 版本。

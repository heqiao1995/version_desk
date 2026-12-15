# 四种产品组包实物样例

最新全功能样例：[四模块完整样例](generated/20261119_rules_update/README.md)。已按 2026-11-19 规则更新：配置参数信息表使用前端完整版本号和原始批次；SQL 包名使用当前批次；文本模块密码固定为 PASSWORD，网关保留 gd_/go_。每模块提供输入材料、真实完整版本包及展开审核目录，包含 SQL、Shell、全部 TSF 组件、全部两节点参数配置、流程编排、服务器分组和客户化参数表；网关按要求不含文件级配置。

前端完整版本包：[四种产品混合执行码输入及完整版本输出](generated/20261117_customer_parameters/README.md)。每组 input-execution.zip 可直接在新前端上传，版本号请使用对应模块的 T-BPS_V模块编码_B30.1。页面截图在该目录的 workspace-preview.jpg。

复现完整版本上传流程：`python examples/generate_release_samples.py`，或通过 `--base-url http://127.0.0.1:8080` 使用已启动服务。支持 `--output` 指定新的输出目录；会验证 exe/script、exe/tsf、reldoc 参数表、批次环境记录及四模块自动匹配。

旧 JSON 接口的独立 SQL/TSF 包样例：[四种产品 SQL + JAR 发布包（完整版本号目录）](generated/20261116_four_modules_release_version/README.md)。四组版本号分别为 T-BPS_V02.0D_B30.1、T-BPS_V02.0H_B30.1、T-BPS_V02.1D_B30.1、T-BPS_V02.1H_B30.1。

[上一版双层 ZIP 样例](generated/20261116_four_modules_nested_sql/README.md) 保留作历史对照，尚未包含完整版本号目录，其旧版本号不适用于当前接口。

以下旧版样例仅作历史对照，其中 SQL 包曾错误地使用 .zip! 目录结构，已被最新双层 ZIP 版本替代，不应作为当前交付包使用：[大括号参数版](generated/20261116_four_modules_braced_params/README.md)。

上一次相对路径、echo 解码版本保留在 [上版样例目录](generated/20261116_four_modules_plain_install/README.md)，供对比。

此前的脚本引用版样例保留在 [原样例目录](generated/20261116_four_modules/README.md)，供对比。

每种产品都有完整请求、输入 SQL/脚本/演示制品、真实接口返回的 SQL ZIP 和 TSF ZIP、解压预览、校验记录。

JAR 是使用 Java 8 目标字节码编译的可执行演示程序，只打印产品与组件标识，不是 T-BPS 业务应用。batch 制品为包含演示 JAR 的 ZIP。SQL 仅用于检查组包，没有执行。

SQL 包外层 完整版本号/exe/script/ 下存放真实的 version_sql_批次号.zip 文件，内层 ZIP 包含 sqls/。! 只是压缩包查看器的内部路径展示标记，不是实际文件名。

当前 install.sh 不生成 AUTOPACK_SQL_ROOT、不使用 printf、不加双引号。先解压外层及内层 ZIP，再进入内层解压结果中含 sqls/ 的目录，运行 bash sqls/install.sh。

普通客户化参数严格使用 -v record_id=${record_id}；需解码的参数使用 -v ftp_password=`echo ${ftp_password} | openssl enc -a -d`。

## 重新生成

先在项目根目录构建后端：

~~~bash
mvn package
python examples/generate_samples.py
~~~

需要 Python 3.10+、JDK（java 和 javac 在 PATH 中）。生成器会启动一个仅监听本机的临时服务，调用 /api/pack/execute，完成后停止自己启动的进程。默认生成到 examples/generated/当前时间/。

指定新的空目录：

~~~bash
python examples/generate_samples.py --output examples/generated/my_samples
~~~

使用已启动的服务：

~~~bash
python examples/generate_samples.py --base-url http://127.0.0.1:8080
~~~

生成器会校验 HTTP 状态、外层及内层 ZIP 完整性、真实嵌套 ZIP、SQL 分类与内容、变量透传、制品字节、MD5 清单，以及每个演示 JAR 的 java -jar 运行结果。运行结果记录在生成目录的 verification.json。unpacked/sql/ 保存外层解压出的内层 ZIP，unpacked/sql-inner/ 保存内层 ZIP 的解压预览。

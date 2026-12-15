"""Create four real API-generated release examples using executable demo JARs.

Run from any directory: python examples/generate_samples.py
Only this script's temporary localhost Java process is stopped on completion.
No SQL or deployment script is executed.
"""

import argparse
import base64
from contextlib import contextmanager
from datetime import datetime
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import re
import shutil
import socket
import subprocess
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
import zipfile


PROJECT = Path(__file__).resolve().parents[1]
PRODUCTS = [
    {
        "code": "02.0D", "name": "国内文本上下传", "suffix": "DFILE", "table": "demo_domestic_text",
        "modules": [
            ("tbpsd_batch", "tbpsd-application-batch", "T-BPS-DBSE.zip", "batch"),
            ("tbpsd_ol", "tbpsd-application-ol", "t20382-linecn-bootstrap.jar", "ol"),
            ("tbpsd_web", "tbpsd-application-web", "t20382-csptcn-bootstrap.jar", "web"),
        ],
    },
    {
        "code": "02.0H", "name": "海外文本上下传", "suffix": "OFILE", "table": "demo_overseas_text",
        "modules": [
            ("tbpso_batch", "tbpso-application-batch", "T-BPS-DBSE.zip", "batch"),
            ("tbpso_cd", "tbpso-application-cd", "t20382-online-bootstrap.jar", "cd-and-ol"),
            ("tbpso_ol", "tbpso-application-ol", "t20382-online-bootstrap.jar", "cd-and-ol"),
            ("tbpso_web", "tbpso-application-web", "t20382-csptos-bootstrap.jar", "web"),
        ],
    },
    {
        "code": "02.1D", "name": "国内文件网关", "suffix": "FILEGD", "table": "demo_domestic_gateway",
        "modules": [
            ("filegw_d", "tbpsd-service-filegw", "t20382-filegd-bootstrap-1.0.0.jar", "filegw"),
        ],
    },
    {
        "code": "02.1H", "name": "海外文件网关", "suffix": "FILEGO", "table": "demo_overseas_gateway",
        "modules": [
            ("filegw_o", "tbpso-service-filegw", "t20382-filego-bootstrap-1.0.0.jar", "filegw"),
        ],
    },
]

DEMO_SOURCE = '''package com.autopack.sample;
import java.util.Properties;
public final class DemoApplication {
    public static void main(String[] args) throws Exception {
        Properties properties = new Properties();
        try (java.io.InputStream input = DemoApplication.class.getResourceAsStream("/sample.properties")) {
            properties.load(input);
        }
        System.out.println("AUTO_PACK_DEMO_ONLY product=" + properties.getProperty("product")
            + " component=" + properties.getProperty("component"));
    }
}
'''


def text(path, content):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8", newline="\n")


def save_json(path, value):
    text(path, json.dumps(value, ensure_ascii=False, indent=2) + "\n")


def zip_bytes(entries):
    result = io.BytesIO()
    with zipfile.ZipFile(result, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, content in entries.items():
            archive.writestr(name, content)
    return result.getvalue()


def compile_demo(output):
    javac = shutil.which("javac")
    if not javac:
        raise RuntimeError("A JDK with javac is required to create executable sample JARs")
    source = output / "demo-source/com/autopack/sample/DemoApplication.java"
    text(source, DEMO_SOURCE)
    classes = output / "demo-classes"
    classes.mkdir(parents=True, exist_ok=True)
    version = subprocess.run([javac, "-version"], capture_output=True, text=True, check=True)
    match = re.search(r"javac (?:1\.)?(\d+)", version.stdout + version.stderr)
    flags = ["--release", "8"] if match and int(match.group(1)) >= 9 else ["-source", "8", "-target", "8"]
    subprocess.run([javac, *flags, "-encoding", "UTF-8", "-d", str(classes), str(source)], check=True)
    return (classes / "com/autopack/sample/DemoApplication.class").read_bytes()


def make_jar(class_bytes, product, component):
    return zip_bytes({
        "META-INF/MANIFEST.MF": (
            "Manifest-Version: 1.0\r\n"
            "Main-Class: com.autopack.sample.DemoApplication\r\n"
            "Implementation-Title: AUTO_PACK_DEMO_ONLY\r\n\r\n"
        ),
        "com/autopack/sample/DemoApplication.class": class_bytes,
        "sample.properties": "product=" + product + "\ncomponent=" + component + "\ndemo.only=true\n",
        "README-DEMO.txt": "Executable packaging demonstration only. Not a real T-BPS business application.\n",
    })


@contextmanager
def local_service(output, java, jar):
    if not jar.is_file():
        raise RuntimeError("Build the backend first with mvn package: " + str(jar))
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        port = probe.getsockname()[1]
    with (output / "service.log").open("w", encoding="utf-8") as log:
        process = subprocess.Popen(
            [java, "-jar", str(jar), "--server.address=127.0.0.1", "--server.port=" + str(port),
             "--spring.main.banner-mode=off", "--logging.level.com.autopack=INFO"],
            cwd=PROJECT, stdout=log, stderr=subprocess.STDOUT,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        base_url = "http://127.0.0.1:" + str(port)
        try:
            deadline = time.monotonic() + 45
            while True:
                if process.poll() is not None:
                    raise RuntimeError("Backend exited; inspect " + str(output / "service.log"))
                try:
                    with urlopen(base_url + "/api/pack/health", timeout=1) as response:
                        if response.status == 200:
                            break
                except (OSError, URLError):
                    if time.monotonic() >= deadline:
                        raise RuntimeError("Backend startup timed out; inspect service.log")
                    time.sleep(0.2)
            print("Backend healthy:", base_url, flush=True)
            yield base_url
        finally:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=10)


def create_request(product, directory, class_bytes, java, batch):
    inputs = directory / "inputs"
    artifacts = inputs / "artifacts"
    artifacts.mkdir(parents=True, exist_ok=True)
    table = product["table"]
    sql_files = [
        {"name": "001_create_demo_table.sql", "content": (
            "-- AUTO_PACK_DEMO_ONLY: DDL packaging sample, not executed by the generator.\n"
            f"CREATE TABLE IF NOT EXISTS {table} (\n"
            "    id INTEGER PRIMARY KEY,\n    ftp_host VARCHAR(200),\n"
            "    ftp_port INTEGER,\n    ftp_password VARCHAR(200)\n);\n"
        )},
        {"name": "002_insert_demo_data.sql", "content": (
            "-- AUTO_PACK_DEMO_ONLY: values are supplied by the target environment.\n"
            f"INSERT INTO {table} (id, ftp_host, ftp_port, ftp_password)\n"
            "VALUES (:record_id, :'ftp_host', :ftp_port, :'ftp_password');\n"
        )},
    ]
    scripts = [
        {"name": "pre_install.sh", "content": "#!/bin/bash\necho 'AUTO_PACK_DEMO_ONLY: pre-install example; invoked separately.'\n"},
        {"name": "post_install.sh", "content": "#!/bin/bash\necho 'AUTO_PACK_DEMO_ONLY: post-install example; invoked separately.'\n"},
        {"name": "uninstall.sh", "content": "#!/bin/bash\necho 'AUTO_PACK_DEMO_ONLY: no rollback executed by this demonstration.'\n"},
    ]
    for file in sql_files:
        text(inputs / "sql" / file["name"], file["content"])
    for file in scripts:
        text(inputs / "scripts" / file["name"], file["content"])
    mapping = {}
    executions = []
    for _, _, name, component in product["modules"]:
        if name in mapping:
            continue
        jar = make_jar(class_bytes, product["code"], component)
        if name.endswith(".zip"):
            content = zip_bytes({
                "demo-batch.jar": jar,
                "README-DEMO.txt": "This is a batch module archive containing a runnable demo JAR only.\n",
            })
            demo_jar = inputs / "demo-batch.jar"
            demo_jar.write_bytes(jar)
        else:
            content = jar
            demo_jar = artifacts / name
        (artifacts / name).write_bytes(content)
        # Validate that every distinct demo application really runs.
        result = subprocess.run([java, "-jar", str(demo_jar)], capture_output=True, text=True, timeout=10, check=True)
        expected = "AUTO_PACK_DEMO_ONLY product=" + product["code"] + " component=" + component
        if result.stdout.strip() != expected:
            raise AssertionError(result.stdout + result.stderr)
        executions.append({"artifact": name, "stdout": result.stdout.strip()})
        mapping[name] = base64.b64encode(content).decode("ascii")
    request = {
        "version": "T-BPS_V" + product["code"] + "_B30.1", "batchNo": batch,
        "moduleType": product["code"], "sqlFiles": sql_files, "customScripts": scripts,
        "tsfModules": [item[0] for item in product["modules"]], "tsfModuleFiles": mapping,
    }
    save_json(directory / "request.json", request)
    return request, executions


def archive_entries(content):
    with zipfile.ZipFile(io.BytesIO(content)) as archive:
        bad = archive.testzip()
        if bad:
            raise AssertionError("Corrupt ZIP member: " + bad)
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise AssertionError("Duplicate ZIP entries")
        return {name: archive.read(name) for name in names}


def verify_sql(content, request):
    outer_entries = archive_entries(content)
    inner_name = request["version"] + "/exe/script/version_sql_" + request["batchNo"] + ".zip"
    if set(outer_entries) != {inner_name}:
        raise AssertionError("Expected a single real ZIP file in {version}/exe/script/")
    entries = archive_entries(outer_entries[inner_name])
    root = "sqls/"
    expected = {root + "install.sh"}
    for file, subdir in zip(request["sqlFiles"], ["02_sql_ddl/", "03_sql_dml/"]):
        name = root + subdir + file["name"]
        expected.add(name)
        if entries[name] != file["content"].encode("utf-8"):
            raise AssertionError("SQL content differs: " + name)
    for script in request["customScripts"]:
        name = root + script["name"]
        expected.add(name)
        if entries[name] != script["content"].encode("utf-8"):
            raise AssertionError("Custom script differs: " + name)
    if set(entries) != expected:
        raise AssertionError("Unexpected SQL layout")
    install = entries[root + "install.sh"].decode("utf-8")
    for name in ["record_id", "ftp_host", "ftp_port", "ftp_password"]:
        if '-v ' + name + '=' not in install:
            raise AssertionError("Missing SQL parameter: " + name)
    for name in ["record_id", "ftp_host", "ftp_port"]:
        if '-v ' + name + '=${' + name + '}' not in install:
            raise AssertionError("Expected braced customer parameter: " + name)
    if '-v ftp_password=`echo ${ftp_password} | openssl enc -a -d`' not in install:
        raise AssertionError("Expected decoded sensitive customer parameter")
    if 'AUTOPACK_SQL_ROOT' in install or 'printf' in install or '"' in install:
        raise AssertionError("Unexpected root parameter, printf or double quotes in install.sh")
    if '-f sqls/02_sql_ddl/' not in install or '-f sqls/03_sql_dml/' not in install:
        raise AssertionError("Expected relative SQL paths")
    if '`echo ${' not in install:
        raise AssertionError("Expected echo-based Base64 decoding")
    if "pre_install.sh" in install or "post_install.sh" in install:
        raise AssertionError("Unexpected automatic custom script invocation")
    return outer_entries, entries, install


def verify_tsf(content, request, product):
    entries = archive_entries(content)
    roots = {name.split("/", 1)[0] for name in entries}
    if len(roots) != 1:
        raise AssertionError("Multiple TSF roots")
    root = roots.pop()
    if not re.fullmatch(r"\d{14}_T-BPS_" + product["suffix"] + "_tsf", root):
        raise AssertionError("Incorrect TSF root: " + root)
    expected = {root + "/tsf-package-list.txt"}
    lines = []
    for _, folder, artifact, _ in product["modules"]:
        path = folder + "/" + artifact
        expected.add(root + "/" + path)
        original = base64.b64decode(request["tsfModuleFiles"][artifact])
        if entries[root + "/" + path] != original:
            raise AssertionError("Artifact bytes differ: " + path)
        lines.append(path + ":" + hashlib.md5(original).hexdigest())
    manifest = entries[root + "/tsf-package-list.txt"].decode("utf-8")
    if manifest != "\n".join(lines) + "\n" or set(entries) != expected:
        raise AssertionError("Incorrect TSF manifest or entries")
    return entries, manifest


def tree(entries, heading):
    root = {}
    for entry in sorted(entries):
        node = root
        for segment in PurePosixPath(entry).parts:
            node = node.setdefault(segment, {})
    lines = [heading]
    def walk(node, prefix):
        items = list(node.items())
        for index, (name, children) in enumerate(items):
            last = index == len(items) - 1
            lines.append(prefix + ("└── " if last else "├── ") + name + ("/" if children else ""))
            walk(children, prefix + ("    " if last else "│   "))
    walk(root, "")
    return "\n".join(lines)


def extract_preview(entries, destination):
    for name, content in entries.items():
        relative = PurePosixPath(name)
        if relative.is_absolute() or ".." in relative.parts or ":" in name or "\\" in name:
            raise AssertionError("Unsafe output entry: " + name)
        path = destination.joinpath(*relative.parts)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)


def run_product(base_url, product, directory, request, executions):
    call = Request(base_url + "/api/pack/execute", data=json.dumps(request).encode("utf-8"),
                   headers={"Content-Type": "application/json"}, method="POST")
    try:
        with urlopen(call, timeout=30) as response:
            status = response.status
            result = json.load(response)
    except HTTPError as error:
        raise RuntimeError("API failed: " + str(error.code) + " " + error.read().decode("utf-8")) from error
    save_json(directory / "response.json", result)
    if status != 200 or len(result["results"]) != 2:
        raise AssertionError("Expected two successful packages")
    outputs = directory / "output"
    outputs.mkdir(parents=True, exist_ok=True)
    summaries = []
    report = ["# " + product["code"] + " " + product["name"] + "组包样例", "",
              "本目录由现有 /api/pack/execute 接口实际生成。SQL 未执行，JAR 为可运行演示程序，仅输出产品与组件标识，不是业务应用。", "",
              "输入在 inputs/，完整请求为 request.json，原始响应为 response.json，交付 ZIP 在 output/，解压预览在 unpacked/。", "",
              "一次请求返回两个独立 ZIP：SQL 发布包和 TSF 应用包。", "",
              "SQL 包是双层 ZIP：外层 完整版本号/exe/script/ 中存放真实 version_sql_批次号.zip 文件，内层 ZIP 才包含 sqls/。压缩包查看器中的 ! 只是内部路径展示标记。", "",
              "install.sh 使用 sqls/... 相对路径；普通客户化参数严格使用 -v record_id=${record_id} 格式，需解码参数使用 -v ftp_password=`echo ${ftp_password} | openssl enc -a -d` 格式；不含 AUTOPACK_SQL_ROOT、printf 或双引号。先解压外层及内层 ZIP，再进入内层解压结果中包含 sqls/ 的目录，执行 bash sqls/install.sh。", ""]
    for packed in result["results"]:
        if packed["status"] != "success":
            raise AssertionError(packed)
        content = base64.b64decode(packed["base64Content"], validate=True)
        if len(content) != packed["fileSize"]:
            raise AssertionError("Response file size mismatch")
        if packed["type"] == "sql":
            entries, inner_entries, script = verify_sql(content, request)
            inner_name = next(iter(entries))
            extract_preview(inner_entries, directory / "unpacked" / "sql-inner")
            text(directory / "install.sh.preview", script)
            detail = "\n[单独查看内层 ZIP](unpacked/sql/" + inner_name + ")；内层解压预览在 unpacked/sql-inner/。\n"
            detail += "\n生成的 install.sh：\n\n~~~bash\n" + script.rstrip() + "\n~~~\n"
        elif packed["type"] == "tsf":
            entries, manifest = verify_tsf(content, request, product)
            text(directory / "tsf-package-list.txt.preview", manifest)
            detail = "\nMD5 清单：\n\n~~~text\n" + manifest.rstrip() + "\n~~~\n"
        else:
            raise AssertionError("Unexpected package type")
        (outputs / packed["fileName"]).write_bytes(content)
        extract_preview(entries, directory / "unpacked" / packed["type"])
        output_tree = tree(entries, packed["fileName"])
        if packed["type"] == "sql":
            output_tree += "\n\n内层 ZIP 解压后的内容：\n" + tree(inner_entries, PurePosixPath(inner_name).name + "（解压后）")
        text(directory / (packed["type"] + "-tree.txt"), output_tree + "\n")
        report += ["## " + packed["type"].upper() + " 包", "", "[下载 ZIP](output/" + packed["fileName"] + ")", "",
                   "~~~text", output_tree, "~~~", detail]
        summary = {"type": packed["type"], "fileName": packed["fileName"], "fileSize": len(content),
                   "entries": list(entries), "sha256": hashlib.sha256(content).hexdigest()}
        if packed["type"] == "sql":
            summary["innerArchive"] = {"path": inner_name, "fileSize": len(entries[inner_name]),
                                       "entries": list(inner_entries),
                                       "sha256": hashlib.sha256(entries[inner_name]).hexdigest()}
        summaries.append(summary)
    checks = {"moduleType": product["code"], "httpStatus": status, "verified": True,
              "checks": ["actual HTTP API", "outer and inner ZIP integrity", "SQL layout and bytes", "real nested SQL ZIP",
                         "SQL variable forwarding", "braced customer parameters", "sensitive customer parameter decoding",
                         "relative SQL paths", "echo decoding without double quotes or root variable",
                         "artifact byte equality", "exact MD5 manifest", "executable demo JARs"],
              "demoJarRuns": executions, "packages": summaries}
    save_json(directory / "verification.json", checks)
    text(directory / "README.md", "\n".join(report))
    print(product["code"] + ": HTTP 200; SQL + TSF verified; " + str(len(product["modules"])) + " TSF modules", flush=True)
    return checks


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=PROJECT / "examples/generated" / datetime.now().strftime("%Y%m%d_%H%M%S"))
    parser.add_argument("--base-url", help="Use an existing backend instead of starting a temporary localhost process")
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    java = shutil.which("java")
    if not java:
        raise RuntimeError("java is required")
    classes = compile_demo(output)
    batch = "BATCH_" + datetime.now().strftime("%Y%m%d")
    requests = []
    for product in PRODUCTS:
        directory = output / product["code"]
        directory.mkdir()
        request, executions = create_request(product, directory, classes, java, batch)
        requests.append((product, directory, request, executions))
    def generate(url):
        return [run_product(url, *item) for item in requests]
    if args.base_url:
        checks = generate(args.base_url.rstrip("/"))
    else:
        with local_service(output, java, PROJECT / "target/versiondesk-1.0.0-SNAPSHOT.jar") as url:
            checks = generate(url)
    save_json(output / "verification.json", checks)
    overview = ["# 四种产品 SQL + JAR 组包实物样例", "", "生成日期：" + datetime.now().strftime("%Y-%m-%d %H:%M:%S"), "",
                "四组均通过项目真实 HTTP 接口生成，每组交付两个独立 ZIP。SQL 未执行；演示 JAR 已通过 java -jar 运行验证，只打印标识，不是 T-BPS 业务应用。", "",
                "| 产品 | 内容与目录结构 | SQL ZIP | TSF ZIP |", "|---|---|---|---|"]
    for product, check in zip(PRODUCTS, checks):
        code = product["code"]
        sql, tsf = check["packages"]
        overview.append("| " + code + " " + product["name"] + " | [完整样例](" + code + "/README.md) | [SQL](" + code + "/output/" + sql["fileName"] + ") | [TSF](" + code + "/output/" + tsf["fileName"] + ") |")
    overview += ["", "## SQL 包共同结构", "", "~~~text", (output / "02.0D/sql-tree.txt").read_text(encoding="utf-8").rstrip(), "~~~", "",
                 "外层 完整版本号/exe/script/ 下是实际的 version_sql_批次号.zip 文件，内层 ZIP 才包含 sqls/；! 只是压缩包查看器展示内部路径的标记。四组均包含建表示例、数据写入示例及安装/前置/后置/卸载脚本；后三者仅随包交付，不由 install.sh 自动调用。", "",
                 "install.sh 使用 sqls/... 相对路径；普通客户化参数严格使用 -v record_id=${record_id} 格式，需解码参数使用 -v ftp_password=`echo ${ftp_password} | openssl enc -a -d` 格式；不含 AUTOPACK_SQL_ROOT、printf 或双引号。先解压外层及内层 ZIP，再进入内层解压结果中包含 sqls/ 的目录，执行 bash sqls/install.sh。", "",
                 "## 四组 TSF 包实物结构", ""]
    for product in PRODUCTS:
        overview += ["### " + product["code"] + " " + product["name"], "", "~~~text",
                     (output / product["code"] / "tsf-tree.txt").read_text(encoding="utf-8").rstrip(), "~~~", ""]
    overview += ["batch 模块的 T-BPS-DBSE.zip 内含 demo-batch.jar；其他应用制品本身为可执行演示 JAR。海外 cd/ol 按现有映射共用一份源 JAR，分别交付到两个模块目录。", "",
                 "每组 verification.json 保存双层 ZIP 校验结果、制品字节数、SHA-256 及 JAR 运行输出；unpacked/sql/ 保留外层解压出的内层 ZIP，unpacked/sql-inner/ 是内层 ZIP 解压预览。", "",
                 "复现方式：在项目根目录运行 python examples/generate_samples.py；需要已构建的后端 JAR、JDK 和 Python。"]
    text(output / "README.md", "\n".join(overview) + "\n")
    bundle = output / "auto-pack-four-modules-demo.zip"
    with zipfile.ZipFile(bundle, "w", zipfile.ZIP_DEFLATED) as archive:
        for path in sorted(output.rglob("*")):
            if path.is_file() and path != bundle and path.name != "service.log":
                archive.write(path, path.relative_to(output).as_posix())
    print("All four products verified. Output:", output, flush=True)
    print("Bundle:", bundle, flush=True)


if __name__ == "__main__":
    main()

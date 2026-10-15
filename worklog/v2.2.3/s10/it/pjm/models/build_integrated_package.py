"""Build a PJM import candidate from committed business/ODS ZIPs using existing images."""
from __future__ import annotations

import hashlib
import json
import re
import subprocess
import tempfile
import time
import zipfile
from pathlib import Path

import yaml

INPUTS = {
    "pjm-dbt-model-20261014.zip": "0ce54d5f6e9288fa19a5d0a381cc9c8c3e4218f26f1199dfc9bef058b25ab8f7",
    "ods/pjm-ods-model.zip": "e17b017da378e7183743c3693a56e49b4d537637c949f65526ad6d21dd42886f",
}
DBT_IMAGE = "sha256:75f1a4cd1f4da3a4b7d706afd417ac700998213be29be48d1e6a5d5447b8ef75"
PG_IMAGE = "sha256:fd0bfa08287c27c8dc5187c93e041d60e6dac623a65117d3ac7f7e7988e01608"
SOURCE_CALL = re.compile(r"\{\{\s*source\(\s*(['\"])([^'\"]+)\1\s*,\s*(['\"])([^'\"]+)\3\s*\)\s*\}\}")
OUTPUT_NAME = "pjm-dbt-model-20261015-integrated.zip"


def run(*args: str, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def rewrite_refs(value, source_map):
    if isinstance(value, list):
        return [rewrite_refs(item, source_map) for item in value]
    if isinstance(value, dict):
        result = {key: rewrite_refs(item, source_map) for key, item in value.items()}
        ref = value.get("ref")
        if ref in source_map:
            result.update(kind="DBT_MODEL", ref="model.pm_analytics_v3." + source_map[ref])
        return result
    return value


def build():
    base = Path(__file__).resolve().parent
    repo = next(path for path in base.parents if (path / ".git").exists())
    if repo != Path("/opt/prod/s10/v2.2.3") and Path("/opt/prod/s10/v2.2.3") not in repo.parents:
        raise RuntimeError("Build inside the authorized development directory")
    if subprocess.check_output(["git", "branch", "--show-current"], cwd=repo, text=True).strip() != "v2.2.3":
        raise RuntimeError("Build branch must be v2.2.3")
    if subprocess.check_output(["git", "status", "--porcelain"], cwd=repo, text=True).strip():
        raise RuntimeError("Build inputs must be committed and worktree clean")
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=repo, text=True).strip()
    for name, expected in INPUTS.items():
        if sha((base / name).read_bytes()) != expected:
            raise RuntimeError("Base ZIP checksum changed: " + name)
    with tempfile.TemporaryDirectory(prefix="pjm-integrated-", dir=repo / "builds/offline") as tmp:
        work = Path(tmp)
        project = work / "project"
        project.mkdir()
        with zipfile.ZipFile(base / "pjm-dbt-model-20261014.zip") as business, zipfile.ZipFile(base / "ods/pjm-ods-model.zip") as ods:
            original = json.loads(business.read("target/manifest.json"))
            source_map = {key: value["identifier"] for key, value in original["sources"].items()}
            lookup = {(value["source_name"], value["name"]): value["identifier"] for value in original["sources"].values()}
            if len(source_map) != 13:
                raise RuntimeError("Expected 13 external ODS sources")
            changed_sql = []
            for name in business.namelist():
                if name.endswith("/") or not (name.startswith(("models/", "macros/", "tests/", "docs/")) or name == "dbt_project.yml"):
                    continue
                data = business.read(name)
                if name.endswith((".yml", ".yaml")):
                    document = yaml.safe_load(data)
                    if isinstance(document, dict) and "sources" in document:
                        document.pop("sources")
                        if set(document) <= {"version"}:
                            continue
                    data = yaml.safe_dump(rewrite_refs(document, source_map), allow_unicode=True, sort_keys=False).encode()
                elif name.endswith(".sql"):
                    text = data.decode()
                    replaced = SOURCE_CALL.sub(lambda match: "{{ ref('" + lookup[(match[2], match[4])] + "') }}", text)
                    if text != replaced:
                        changed_sql.append(name)
                    data = replaced.encode()
                dest = project / name
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(data)
            for name in ods.namelist():
                if name.startswith("models/") and not name.endswith("/"):
                    dest = project / "models/ods" / Path(name).name
                elif name == "macros/dts_schema_only.sql" or name == "ods-tables.json":
                    dest = project / name
                else:
                    continue
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(ods.read(name))
            contract = yaml.safe_load(business.read("package-contract.yml"))
        profiles = work / "profiles"
        profiles.mkdir()
        (profiles / "profiles.yml").write_text("dts:\n  target: qa\n  outputs:\n    qa:\n      type: postgres\n      host: 127.0.0.1\n      port: 5432\n      user: postgres\n      password: isolated_package_qa\n      dbname: biadmin\n      schema: public\n      threads: 4\n")
        pg_name = "s10-pjm-package-qa-" + str(time.time_ns())
        commands = []
        evidence = {"sourceCommit": commit, "inputs": INPUTS, "dbtImageId": DBT_IMAGE, "postgresImageId": PG_IMAGE,
                    "databaseIsolation": "temporary network-none PostgreSQL; no deployment database connection", "changedBusinessSql": changed_sql}
        try:
            run("docker", "run", "--detach", "--name", pg_name, "--network", "none", "--security-opt", "seccomp=unconfined", "--tmpfs", "/var/lib/postgresql/data", "-e", "POSTGRES_DB=biadmin", "-e", "POSTGRES_PASSWORD=isolated_package_qa", PG_IMAGE, stdout=subprocess.DEVNULL)
            for attempt in range(30):
                ready = subprocess.run(["docker", "exec", pg_name, "pg_isready", "-h", "127.0.0.1", "-U", "postgres", "-d", "biadmin"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                if ready.returncode == 0:
                    break
                time.sleep(1)
            else:
                raise RuntimeError("Isolated QA database not ready")
            for args in [("parse", "--no-partial-parse"), ("build",), ("run", "--select", "path:models/ods"), ("docs", "generate")]:
                label = "-".join(args).replace(":", "-").replace("/", "-")
                log = work / (label + ".log")
                with log.open("w") as stream:
                    result = subprocess.run(["docker", "run", "--rm", "--network", "container:" + pg_name, "--security-opt", "seccomp=unconfined", "-e", "DBT_SEND_ANONYMOUS_USAGE_STATS=false", "-v", str(project) + ":/workspace", "-v", str(profiles) + ":/profiles:ro", "-w", "/workspace", "--entrypoint", "dbt", DBT_IMAGE, *args, "--project-dir", "/workspace", "--profiles-dir", "/profiles", "--no-use-colors"], stdout=stream, stderr=subprocess.STDOUT)
                commands.append({"command": "dbt " + " ".join(args), "exitCode": result.returncode})
                print(log.read_text()[-3500:], flush=True)
                if args[0] == "build" and (project / "target/run_results.json").exists():
                    results = json.loads((project / "target/run_results.json").read_text())["results"]
                    evidence["buildResults"] = {status: sum(item["status"] == status for item in results) for status in sorted({item["status"] for item in results})}
                if result.returncode:
                    raise RuntimeError("QA command failed: " + " ".join(args))
            manifest = json.loads((project / "target/manifest.json").read_text())
            catalog = json.loads((project / "target/catalog.json").read_text())
            models = {key: node for key, node in manifest["nodes"].items() if node["resource_type"] == "model"}
            canonical = {key: node for key, node in models.items() if node.get("meta", {}).get("dts", {}).get("modelType") and not node.get("meta", {}).get("dts", {}).get("technicalOnly", False)}
            assert manifest["metadata"]["dbt_version"] == "1.10.22"
            assert len(models) == 90 and len(canonical) == 67 and not manifest["sources"]
            assert set(models) == set(catalog["nodes"]) and not catalog["sources"]
            assert set(key for key, node in original["nodes"].items() if node["resource_type"] == "model") <= set(models)
            assert all(not node["config"].get("schema") and not node["config"].get("database") for node in models.values())
            assert all(dep in models for node in models.values() for dep in node["depends_on"]["nodes"])
            assert not any(SOURCE_CALL.search(path.read_text()) for path in project.rglob("*.sql") if "target" not in path.parts)
            evidence.update(models=90, canonicalModels=67, technicalModels=23, externalSources=0, catalogModels=len(catalog["nodes"]), commands=commands)
            contract["package"].update(name="pjm-dbt-model-integrated", sourceCommit=commit, purpose="EXISTING_IMAGE_IMPORT_TEST", inputPackages=INPUTS)
            contract["inventory"].update(sources=0, sourceColumns=0, models=90, modelColumns=sum(len(node["columns"]) for node in models.values()), dbtTests=sum(node["resource_type"] == "test" for node in manifest["nodes"].values()), odsModels=13)
            contract["reverseModeling"].update(modelSpecs=67, domainCodePolicy="BUSINESS_HINT_NO_TARGET_RECORD_IDS", planningBindingPolicy="OPERATOR_MAPPING_SUBJECT_TO_INSTALLED_RUNTIME_CAPABILITY")
            contract["reverseModeling"].pop("requiresTargetPlanningMapping", None)
            (project / "package-contract.yml").write_text(yaml.safe_dump(contract, allow_unicode=True, sort_keys=False))
            (project / "package-build-evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n")
            (project / "README.md").write_text("# PJM 一体化导入测试包\n\n包含 13 张 SOURCE/ODS 结构模型、54 个业务模型和 23 个技术节点；无外部 source() 依赖。原有业务模型名称、业务计算和指标定义保留，ODS 通过包内 ref() 关联。ODS 构建只创建空表或核验复用兼容表，不删除数据、不灌测试数据。\n\n数据域代码仅保留业务分类建议，未携带任何现场规划记录 ID；目标数据库和 schema 由运行 profile 决定。manifest/catalog 是隔离 PostgreSQL（biadmin/public）运行的构建快照，不是客户目标规划或运行状态声明。导入时仍须由操作者按当前平台能力确认规划映射和发布密级。当前镜像无法仅靠 ZIP 保证无规划导入；这项限制交由程序变更处理，不伪造规划或发布状态。\n\n仅为现有镜像的导入测试候选。请通过“逆向建模”上传此 ZIP，确认整包发布密级“秘密”，检查包内模型依赖并生成预览；应用只生成/更新草稿，不会发布、建表、灌数或替换镜像。新旧 SOURCE 模型的 unique_id 不同，已有 ODS 模型冲突须在界面确认，不应静默覆盖。\n\n离线验证包括真实 dbt parse、空 ODS 数据下的 build/tests、ODS 重复构建复用以及 docs catalog，详见 package-build-evidence.json；这不等于真实客户数据的业务数值验收，也不等于平台运行时认证。\n")
            output = base / OUTPUT_NAME
            with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
                for path in sorted(project.rglob("*")):
                    if not path.is_file():
                        continue
                    rel = path.relative_to(project)
                    if rel.parts[0] in {"logs", "dbt_packages"} or (rel.parts[0] == "target" and str(rel) not in {"target/manifest.json", "target/catalog.json"}):
                        continue
                    archive.write(path, str(rel))
            output.with_name(output.name + ".sha256").write_text(sha(output.read_bytes()) + "  " + output.name + "\n")
            output.with_name("pjm-integrated-build-evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n")
            print(json.dumps({"output": str(output), "sha256": sha(output.read_bytes()), "evidence": evidence}, ensure_ascii=False), flush=True)
        except Exception:
            subprocess.run(["docker", "logs", "--tail", "50", pg_name])
            raise
        finally:
            run("docker", "rm", "--force", pg_name, stdout=subprocess.DEVNULL)


if __name__ == "__main__":
    build()

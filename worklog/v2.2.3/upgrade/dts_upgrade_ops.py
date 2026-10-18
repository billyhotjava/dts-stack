#!/usr/bin/env python3
"""DTS 06patch upgrade support. Python 3.6+, standard library, Docker 18.09+."""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile

SCHEMA = 1
RUNTIME_KEYS = {"IMAGE_DBT", "IMAGE_ADDAX", "IMAGE_OPENMETADATA_INGESTION",
                "DTS_DBT_DOCKER_IMAGE", "ADDAX_DOCKER_IMAGE", "DBT_DOCKER_IMAGE",
                "OPENMETADATA_INGEST_IMAGE"}
ID_PATTERN = re.compile(r"^sha256:[0-9a-f]{64}$")
REF_PATTERN = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._/:@+-]*$")


class OpsError(Exception):
    pass


def require(condition, message):
    if not condition:
        raise OpsError(message)


def now():
    return datetime.datetime.utcnow().strftime("%Y-%m-%dT%H:%M:%SZ")


def digest(path):
    result = hashlib.sha256()
    with Path(path).open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            result.update(chunk)
    return result.hexdigest()


def absolute(path, exists=True):
    path = Path(path)
    require(path.is_absolute(), "必须使用绝对路径")
    for part in [path] + list(path.parents):
        require(not part.is_symlink(), "拒绝符号链接路径: " + str(part))
    if exists:
        require(path.exists(), "路径不存在: " + str(path))
    return path.resolve()


def within(path, root):
    try:
        Path(path).resolve().relative_to(Path(root).resolve())
        return True
    except ValueError:
        return False


def overlap(first, second):
    return within(first, second) or within(second, first)


def write_json(path, data):
    path = Path(path)
    require(not path.exists(), "拒绝覆盖已有记录: " + str(path))
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    temporary = path.with_name(path.name + ".part")
    require(not temporary.exists(), "已有未完成记录: " + str(temporary))
    with temporary.open("x", encoding="utf-8") as handle:
        os.chmod(str(temporary), 0o600)
        json.dump(data, handle, ensure_ascii=False, indent=2)
        handle.write("\n")
    os.replace(str(temporary), str(path))


def read_json(path):
    path = absolute(path)
    require(path.stat().st_size < 32 * 1024 * 1024, "JSON 记录过大")
    with path.open(encoding="utf-8") as handle:
        value = json.load(handle)
    require(value.get("schema") == SCHEMA, "不支持的记录格式")
    return value


def external(command, cwd=None):
    completed = subprocess.run(command, cwd=cwd, stdout=subprocess.PIPE,
                               stderr=subprocess.PIPE, universal_newlines=True)
    require(completed.returncode == 0,
            "命令失败: {} (exit={})；未输出可能含凭据的错误内容".format(
                command[0], completed.returncode))
    return completed.stdout


class Docker:
    def image(self, reference, optional=False):
        completed = subprocess.run(["docker", "image", "inspect", reference],
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                   universal_newlines=True)
        if completed.returncode and optional:
            return None
        require(completed.returncode == 0, "本地镜像不可读取: " + reference)
        values = json.loads(completed.stdout)
        require(len(values) == 1, "镜像识别不唯一: " + reference)
        return values[0]

    def containers(self, project=None, running=False):
        command = ["docker", "ps", "-q"]
        if not running:
            command.append("-a")
        if project:
            command += ["--filter", "label=com.docker.compose.project=" + project]
        ids = external(command).split()
        result = []
        for position in range(0, len(ids), 64):
            result += json.loads(external(["docker", "inspect"] + ids[position:position + 64]))
        return result

    def anchor(self, name):
        values = json.loads(external(["docker", "inspect", name]))
        require(len(values) == 1, "锚定容器不唯一")
        return values[0]

    def daemon(self):
        value = external(["docker", "info", "--format", "{{.ID}}"]).strip()
        require(bool(value), "无法识别 Docker daemon")
        return value

    def compose(self, target, project, files):
        command = ["docker-compose"] if shutil.which("docker-compose") else ["docker", "compose"]
        command += ["-p", project]
        for name in files:
            command += ["-f", str(target / name)]
        return external(command + ["config"], cwd=str(target))

    def tag(self, image_id, reference):
        external(["docker", "tag", image_id, reference])

    def save(self, path, references):
        external(["docker", "save", "--output", str(path)] + references)

    def load(self, path):
        external(["docker", "load", "--input", str(path)])


def configuration_images(rendered):
    """Read image scalars from canonical Compose config, not arbitrary YAML."""
    services = {}
    inside = False
    service = None
    for line in rendered.splitlines():
        if line == "services:":
            inside = True
            continue
        if line and not line[0].isspace():
            inside = False
            service = None
        if not inside:
            continue
        match = re.match(r"^  ([A-Za-z0-9_.-]+):\s*$", line)
        if match:
            service = match.group(1)
            services[service] = None
        match = re.match(r"^    image:\s*(.*?)\s*$", line)
        if match and service:
            value = match.group(1)
            if value.startswith('"'):
                value = json.loads(value)
            elif value.startswith("'") and value.endswith("'"):
                value = value[1:-1].replace("''", "'")
            require(bool(REF_PATTERN.fullmatch(value)), "镜像引用格式不支持: " + service)
            services[service] = value
    require(bool(services), "未识别到 Compose 服务")
    require(all(services.values()), "正式 Compose 服务必须逐项声明 image")
    return services


def runtime_references(target, containers, extra):
    values = {}
    for name in ["imgversion.conf", ".env"]:
        path = target / name
        if path.is_file():
            for line in path.read_text(encoding="utf-8").splitlines():
                match = re.match(r"^(?:export\s+)?([A-Z0-9_]+)=(.*)$", line.strip())
                if match and match.group(1) in RUNTIME_KEYS:
                    values[match.group(1)] = match.group(2).strip().strip("'\"")
    for container in containers:
        for line in container.get("Config", {}).get("Env", []) or []:
            key, separator, value = line.partition("=")
            if separator and key in RUNTIME_KEYS and value:
                values["container:" + container["Id"] + ":" + key] = value
    references = set(extra)
    for value in values.values():
        if value:
            require(bool(REF_PATTERN.fullmatch(value)),
                    "运行时镜像含未解析表达式，请用 --runtime-image 明确补充")
            references.add(value)
    return sorted(references)


def sanitized(container):
    config = container.get("Config", {})
    labels = config.get("Labels") or {}
    state = container.get("State", {})
    return {"id": container["Id"], "name": container.get("Name", "").lstrip("/"),
            "service": labels.get("com.docker.compose.service"),
            "project": labels.get("com.docker.compose.project"),
            "working_dir": labels.get("com.docker.compose.project.working_dir"),
            "oneoff": labels.get("com.docker.compose.oneoff", "").lower() == "true",
            "reference": config.get("Image"), "image_id": container.get("Image"),
            "running": bool(state.get("Running")), "exit_code": state.get("ExitCode"),
            "health": (state.get("Health") or {}).get("Status"),
            "mounts": [{key: mount.get(key) for key in
                        ["Type", "Source", "Destination", "Name", "RW"]}
                       for mount in container.get("Mounts", [])]}


def pg_mapping(containers, service):
    candidates = [value for value in containers
                  if (value.get("Config", {}).get("Labels") or {}).get(
                      "com.docker.compose.service") == service]
    live = [value for value in candidates if value.get("State", {}).get("Running")]
    if live:
        candidates = live
    if not candidates:
        return None
    mappings = []
    for container in candidates:
        environment = dict(line.split("=", 1) for line in
                           container.get("Config", {}).get("Env", []) or [] if "=" in line)
        pgdata = environment.get("PGDATA")
        require(bool(pgdata) and pgdata.startswith("/"), "PGDATA 未明确声明")
        pgdata = os.path.normpath(pgdata)
        for mount in container.get("Mounts", []):
            nested = os.path.normpath(mount["Destination"])
            require(not nested.startswith(pgdata.rstrip("/") + "/"),
                    "PGDATA 内存在独立子挂载，需完整备份方案: " + nested)
        mounts = sorted(container.get("Mounts", []),
                        key=lambda value: len(value["Destination"]), reverse=True)
        for mount in mounts:
            destination = mount["Destination"].rstrip("/")
            if pgdata == destination or pgdata.startswith(destination + "/"):
                source = absolute(mount["Source"])
                host_data = absolute(source / os.path.relpath(pgdata, destination))
                require((host_data / "PG_VERSION").is_file(), "未找到实际 PG_VERSION")
                mappings.append({"mount_root": str(source), "pgdata": str(host_data),
                                 "relative_pgdata": os.path.relpath(host_data, source),
                                 "image_id": container["Image"],
                                 "version": (host_data / "PG_VERSION").read_text(encoding="utf-8").strip(),
                                 "mount_type": mount["Type"]})
                break
        else:
            raise OpsError("PGDATA 没有可核对的宿主机挂载")
    require(all(item == mappings[0] for item in mappings), "存在不同的 PostgreSQL 数据挂载")
    return mappings[0]


def inventory(args, docker):
    target = absolute(args.target)
    require(target.is_dir(), "target 必须是部署目录")
    output = absolute(args.output, exists=False)
    require(not within(output, target), "盘点输出必须放在部署目录之外")
    require(not output.exists(), "盘点目录必须是新目录")
    project = args.project
    if args.anchor:
        anchor = docker.anchor(args.anchor)
        actual = (anchor.get("Config", {}).get("Labels") or {}).get("com.docker.compose.project")
        require(bool(actual), "锚定容器没有 Compose 项目标识")
        require(not project or project == actual, "项目名与锚定容器不一致")
        project = actual
    require(bool(project), "必须指定 --anchor 或实际 --project")
    files = args.compose_file or ["docker-compose.legacy.yml"]
    for name in files:
        require(not Path(name).is_absolute(), "Compose 文件使用 target 内相对路径")
        require(within(absolute(target / name), target), "Compose 文件越出部署目录")
    raw = docker.containers(project=project)
    containers = [sanitized(value) for value in raw]
    for container in containers:
        if container["working_dir"]:
            require(Path(container["working_dir"]).resolve() == target,
                    "项目包含其他部署目录的容器，需先核对")
    rendered = docker.compose(target, project, files)
    configured = configuration_images(rendered)
    selected = {}
    warnings = []

    def select(reference, image_id, origin):
        require(bool(REF_PATTERN.fullmatch(reference)), "镜像引用格式不支持")
        require(bool(ID_PATTERN.fullmatch(image_id)), "镜像 ID 必须是完整 sha256")
        require(reference not in selected or selected[reference]["image_id"] == image_id,
                "同一引用对应不同在役版本，拒绝自动选择: " + reference)
        if reference in selected:
            selected[reference]["origins"].append(origin)
            return
        info = docker.image(image_id)
        require(info["Id"] == image_id, "镜像实际 ID 不一致")
        require(info.get("Os") + "/" + info.get("Architecture") == args.platform,
                "镜像平台不符合现场: " + reference)
        pointer = docker.image(reference, optional=True)
        if not pointer or pointer["Id"] != image_id:
            warnings.append("原标签与实际旧容器不同，已按实际 Image ID 记录: " + reference)
        selected[reference] = {"original_ref": reference, "image_id": image_id,
                               "platform": args.platform, "repo_digests": info.get("RepoDigests") or [],
                               "origins": [origin]}

    for service, reference in configured.items():
        matches = [value for value in containers if value["service"] == service and not value["oneoff"]]
        live = [value for value in matches if value["running"]]
        choice = live or matches
        ids = set(value["image_id"] for value in choice)
        require(len(ids) <= 1, "服务有多个不同镜像版本: " + service)
        image_id = next(iter(ids)) if ids else docker.image(reference)["Id"]
        select(reference, image_id, "service:" + service)
        for container in live:
            if container["reference"] != reference:
                warnings.append("配置与实际容器引用不同，请现场确认: " + service)
                select(container["reference"], image_id, "container:" + container["name"])
    for container in containers:
        if container["running"] and container["service"] not in configured:
            select(container["reference"], container["image_id"], "orphan:" + container["name"])
    for reference in runtime_references(target, raw, args.runtime_image):
        if reference not in selected:
            select(reference, docker.image(reference)["Id"], "runtime")
    snapshot = {"schema": SCHEMA, "created_at": now(), "daemon_id": docker.daemon(),
                "source_root": str(target), "project": project, "compose_files": files,
                "services": configured, "containers": containers,
                "images": [selected[key] for key in sorted(selected)],
                "pg": pg_mapping(raw, args.pg_service), "warnings": warnings}
    output.mkdir(parents=True, mode=0o700)
    write_json(output / "baseline.json", snapshot)
    config_dir = output / "private-config"
    config_dir.mkdir(mode=0o700)
    (config_dir / "compose.rendered.yml").write_text(rendered, encoding="utf-8")
    for name in set(files + [".env", "imgversion.conf"]):
        source = target / name
        if source.is_file():
            destination = config_dir / name
            destination.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
            destination.write_bytes(source.read_bytes())
            os.chmod(str(destination), 0o600)
    print("盘点完成: {}，镜像引用 {}，需人工确认警告 {}".format(
        output, len(selected), len(warnings)))


def check_archive(path, entries):
    expected = {entry["backup_ref"]: entry["image_id"] for entry in entries}
    actual = {}
    with tarfile.open(str(path), "r:*") as archive:
        info = archive.getmember("manifest.json")
        require(info.isfile() and info.size < 4 * 1024 * 1024, "非法镜像归档清单")
        manifest = json.load(archive.extractfile(info))
        require(isinstance(manifest, list) and bool(manifest), "镜像归档为空")
        for item in manifest:
            name = item["Config"]
            require(not Path(name).is_absolute() and ".." not in Path(name).parts,
                    "镜像配置路径不安全")
            config = archive.getmember(name)
            require(config.isfile() and config.size < 4 * 1024 * 1024, "镜像配置非法")
            image_id = "sha256:" + hashlib.sha256(archive.extractfile(config).read()).hexdigest()
            for reference in item.get("RepoTags") or []:
                require(reference not in actual, "归档中有重复标签")
                actual[reference] = image_id
    require(actual == expected, "归档含非备份标签或镜像 ID 不一致，拒绝 load")


def checksums(directory):
    names = ["baseline.json", "backup.json", "old-images.tar"]
    (directory / "SHA256SUMS").write_text(
        "".join("{}  {}\n".format(digest(directory / name), name) for name in names))


def bundle(directory):
    directory = absolute(directory)
    expected_names = {"baseline.json", "backup.json", "old-images.tar"}
    records = {}
    for line in (directory / "SHA256SUMS").read_text(encoding="utf-8").splitlines():
        value, name = line.split("  ", 1)
        require(name in expected_names and name not in records
                and re.fullmatch(r"[0-9a-f]{64}", value), "校验清单非法")
        records[name] = value
    require(set(records) == expected_names, "校验清单不完整")
    for name, value in records.items():
        path = absolute(directory / name)
        require(path.is_file() and digest(path) == value, "文件校验失败: " + name)
    metadata = read_json(directory / "backup.json")
    snapshot = read_json(directory / "baseline.json")
    require(metadata["baseline_sha256"] == digest(directory / "baseline.json"),
            "备份与盘点不一致")
    entries = metadata["entries"]
    require(bool(entries), "镜像备份清单为空")
    require({(item["original_ref"], item["image_id"]) for item in entries}
            == {(item["original_ref"], item["image_id"]) for item in snapshot["images"]},
            "备份遗漏或添加了盘点镜像")
    check_archive(directory / "old-images.tar", entries)
    return metadata, snapshot


def backup_images(args, docker):
    require(args.yes, "创建备份标签需要 --yes")
    source = absolute(args.snapshot)
    snapshot = read_json(source / "baseline.json")
    require(snapshot["daemon_id"] == docker.daemon(), "备份必须在盘点的 Docker 节点执行")
    destination = source / "images"
    require(not destination.exists(), "镜像备份目录已存在，拒绝覆盖")
    for item in snapshot["images"]:
        require(docker.image(item["image_id"])["Id"] == item["image_id"], "旧镜像已不可用")
    stage = Path(tempfile.mkdtemp(prefix=".images-", dir=str(source)))
    run_id = datetime.datetime.utcnow().strftime("%Y%m%d%H%M%S") + "-" + stage.name[-6:]
    references = {}
    entries = []
    for item in snapshot["images"]:
        image_id = item["image_id"]
        if image_id not in references:
            reference = "dts-rollback/06patch:{}-{}".format(run_id, len(references) + 1)
            require(docker.image(reference, optional=True) is None, "备份标签已存在")
            docker.tag(image_id, reference)
            references[image_id] = reference
        entry = dict(item)
        entry["backup_ref"] = references[image_id]
        entries.append(entry)
    docker.save(stage / "old-images.tar", sorted(references.values()))
    check_archive(stage / "old-images.tar", entries)
    (stage / "baseline.json").write_bytes((source / "baseline.json").read_bytes())
    write_json(stage / "backup.json", {"schema": SCHEMA, "created_at": now(),
               "baseline_sha256": digest(stage / "baseline.json"), "entries": entries})
    checksums(stage)
    os.rename(str(stage), str(destination))
    print("旧镜像归档完成: " + str(destination))


def verify_images(args, docker):
    directory = absolute(args.backup)
    metadata, _ = bundle(directory)
    if args.load:
        require(args.yes, "加载备份标签需要 --yes")
        docker.load(directory / "old-images.tar")
        for item in metadata["entries"]:
            require(docker.image(item["backup_ref"])["Id"] == item["image_id"],
                    "加载后的旧镜像 ID 不一致")
    print("镜像归档校验通过；实际 load: " + ("已执行" if args.load else "未执行"))


def restore_images(args, docker):
    require(args.yes, "恢复原镜像标签需要 --yes")
    directory = absolute(args.backup)
    metadata, snapshot = bundle(directory)
    require(args.allow_other_daemon or snapshot["daemon_id"] == docker.daemon(),
            "Docker 节点与备份不同；隔离演练需显式 --allow-other-daemon")
    projects = set(args.stopped_project + [snapshot["project"]])
    changed = set()
    changed_ids = set()
    for item in metadata["entries"]:
        pointer = docker.image(item["original_ref"], optional=True)
        if not pointer or pointer["Id"] != item["image_id"]:
            changed.add(item["original_ref"])
            if pointer:
                changed_ids.add(pointer["Id"])
    for raw in docker.containers(running=True):
        container = sanitized(raw)
        require(container["project"] not in projects and container["reference"] not in changed
                and container["image_id"] not in changed_ids,
                "仍有受影响容器运行，先由正式 Compose 停止: " + container["name"])
    docker.load(directory / "old-images.tar")
    for item in metadata["entries"]:
        require(docker.image(item["backup_ref"])["Id"] == item["image_id"], "备份镜像 ID 不一致")
        if "@" in item["original_ref"] or ID_PATTERN.fullmatch(item["original_ref"]):
            pointer = docker.image(item["original_ref"], optional=True)
            require(pointer and pointer["Id"] == item["image_id"],
                    "摘要引用无法自动重建，需正式回退配置明确本地引用: " + item["original_ref"])
    for item in metadata["entries"]:
        if "@" not in item["original_ref"] and not ID_PATTERN.fullmatch(item["original_ref"]):
            docker.tag(item["backup_ref"], item["original_ref"])
        require(docker.image(item["original_ref"])["Id"] == item["image_id"], "原标签恢复失败")
    write_json(directory / ("restore-" + datetime.datetime.utcnow().strftime("%Y%m%d%H%M%S") + ".json"),
               {"schema": SCHEMA, "created_at": now(), "daemon_id": docker.daemon(),
                "restored_references": len(metadata["entries"]), "services_started": False})
    print("旧镜像与原引用已恢复；未启动任何服务")


def stopped_data(docker, source, destination):
    for raw in docker.containers(running=True):
        for mount in raw.get("Mounts", []):
            if mount.get("Source") and (overlap(mount["Source"], source)
                                       or overlap(mount["Source"], destination)):
                raise OpsError("仍有运行容器挂载数据路径: " + raw.get("Name", "unknown"))


def tree_state(root, full_hash=False):
    root_info = Path(root).stat()
    result = {".": [True, None, root_info.st_mode & 0o7777, root_info.st_uid,
                    root_info.st_gid, root_info.st_mtime_ns]}
    for current, directories, files in os.walk(str(root), followlinks=False):
        for name in directories + files:
            path = Path(current) / name
            require(not path.is_symlink(), "存在符号链接/外部表空间，拒绝普通目录复制: " + str(path))
            info = path.stat()
            require(path.is_dir() or path.is_file(), "数据目录包含特殊文件")
            row = [path.is_dir(), info.st_size if path.is_file() else None,
                   info.st_mode & 0o7777, info.st_uid, info.st_gid, info.st_mtime_ns]
            if full_hash and path.is_file():
                row.append(digest(path))
            result[str(path.relative_to(root))] = row
    return result


def copy_pg(args, docker):
    require(args.yes, "复制数据库副本需要 --yes")
    snapshot = read_json(absolute(args.snapshot) / "baseline.json")
    require(snapshot["daemon_id"] == docker.daemon(), "数据库复制必须在盘点节点执行")
    pg = snapshot.get("pg")
    require(bool(pg), "盘点未识别实际 PostgreSQL 数据挂载")
    source = absolute(pg["mount_root"])
    pgdata = absolute(pg["pgdata"])
    destination = absolute(args.destination, exists=False)
    receipt = absolute(args.receipt, exists=False)
    require(not receipt.exists() and not within(receipt, source)
            and not within(receipt, destination), "复制回执必须是数据目录外的新文件")
    require(not overlap(source, destination), "源与目标数据目录不能重叠")
    require(not within(destination, snapshot["source_root"]), "副本不能写入原部署目录")
    require(not destination.exists() or (destination.is_dir() and not list(destination.iterdir())),
            "目标数据目录必须不存在或为空，拒绝合并/覆盖")
    require(not (pgdata / "postmaster.pid").exists(), "存在 postmaster.pid，必须先确认正常停库")
    require(docker.image(args.target_image)["Id"] == pg["image_id"], "目标 PG 镜像与原镜像 ID 不一致")
    stopped_data(docker, source, destination)
    require((pgdata / "PG_VERSION").read_text(encoding="utf-8").strip() == pg["version"], "PG_VERSION 与盘点不一致")
    control = pgdata / "global" / "pg_control"
    require(control.is_file(), "缺少 pg_control")
    control_hash = digest(control)
    before = tree_state(source, args.verify_sha256)
    disk_parent = next(parent for parent in [destination.parent] + list(destination.parents)
                       if parent.exists())
    require(shutil.disk_usage(str(disk_parent)).free >
            sum(row[1] or 0 for row in before.values()), "可用空间不足")
    destination.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    stage = Path(tempfile.mkdtemp(prefix=".pg-copy-", dir=str(destination.parent)))
    external(["cp", "-a", "--", str(source) + "/.", str(stage)])
    stopped_data(docker, source, destination)
    require(not (pgdata / "postmaster.pid").exists(), "复制期间 PostgreSQL 被启动")
    require(tree_state(source, args.verify_sha256) == before and digest(control) == control_hash,
            "源数据在复制期间变化，副本未发布")
    require(tree_state(stage, args.verify_sha256) == before, "数据副本核对失败")
    require((stage / pg["relative_pgdata"] / "global" / "pg_control").is_file()
            and digest(stage / pg["relative_pgdata"] / "global" / "pg_control") == control_hash,
            "副本 pg_control 不一致")
    if destination.exists():
        destination.rmdir()
    os.rename(str(stage), str(destination))
    write_json(receipt, {
        "schema": SCHEMA, "created_at": now(), "source": str(source),
        "destination": str(destination), "pg_image_id": pg["image_id"], "pg_version": pg["version"],
        "relative_pgdata": pg["relative_pgdata"],
        "verification": "all_sha256" if args.verify_sha256 else "metadata_and_pg_control",
        "files": sum(not row[0] for row in before.values()),
        "source_pg_control_sha256": control_hash, "database_started": False})
    print("独立数据库副本已复制；未启动 PostgreSQL")


def verify_runtime(args, docker):
    snapshot = read_json(absolute(args.snapshot) / "baseline.json")
    target = absolute(args.target or snapshot["source_root"])
    project = args.project or snapshot["project"]
    previous = read_json(absolute(args.previous) / "baseline.json") if args.previous else None
    raw_containers = docker.containers(project=project)
    containers = [sanitized(value) for value in raw_containers]
    expected = {item["original_ref"]: item["image_id"] for item in snapshot["images"]}
    failures = []
    one_shots = set(args.one_shot)
    expected_pg = snapshot.get("pg")
    receipt_path = getattr(args, "pg_receipt", None)
    if receipt_path:
        receipt = read_json(absolute(receipt_path))
        if previous and previous.get("pg"):
            if (receipt["source"] != previous["pg"]["mount_root"]
                    or receipt["pg_image_id"] != previous["pg"]["image_id"]
                    or receipt["pg_version"] != previous["pg"]["version"]
                    or receipt.get("relative_pgdata", previous["pg"]["relative_pgdata"])
                    != previous["pg"]["relative_pgdata"]):
                failures.append("PG 复制回执不属于原恢复点")
        relative_pgdata = receipt.get("relative_pgdata")
        if relative_pgdata is None and previous and previous.get("pg"):
            relative_pgdata = previous["pg"]["relative_pgdata"]
        expected_pg = {"mount_root": receipt["destination"], "relative_pgdata": relative_pgdata,
                       "image_id": receipt["pg_image_id"], "version": receipt["pg_version"]}
    elif previous and previous.get("pg"):
        failures.append("新副本核验必须提供 --pg-receipt")
    actual_pg = None
    if getattr(args, "pg_service", "dts-pg") in snapshot["services"]:
        try:
            actual_pg = pg_mapping(raw_containers, getattr(args, "pg_service", "dts-pg"))
            if not expected_pg or not actual_pg:
                failures.append("缺少 PG 实际或预期挂载")
            elif any(actual_pg[key] != expected_pg.get(key)
                     for key in ["mount_root", "relative_pgdata", "image_id", "version"]):
                failures.append("PG 挂载/PGDATA/镜像/版本与恢复点不一致")
        except OpsError as error:
            failures.append("PG 挂载检查失败: " + str(error))
    for service, reference in snapshot["services"].items():
        members = [item for item in containers if item["service"] == service and not item["oneoff"]]
        if not members:
            failures.append("缺少服务容器: " + service)
        for item in members:
            if item["image_id"] != expected[reference]:
                failures.append("实际 Image ID 不符: " + item["name"])
            if service in one_shots:
                if not item["running"] and item["exit_code"] != 0:
                    failures.append("一次性服务退出失败: " + item["name"])
                if item["running"]:
                    failures.append("一次性服务尚未结束: " + item["name"])
            elif not item["running"] or item["health"] not in [None, "healthy"]:
                failures.append("服务未运行或未健康: " + item["name"])
            if item["working_dir"] and Path(item["working_dir"]).resolve() != target:
                failures.append("Compose 工作目录不符: " + item["name"])
    old_volumes = set()
    if previous:
        old_volumes = {mount["Name"] for item in previous["containers"]
                       for mount in item["mounts"] if mount["Type"] == "volume" and mount["Name"]}
    for item in containers:
        for mount in item["mounts"]:
            if previous and mount["Source"] and within(mount["Source"], previous["source_root"]):
                failures.append("误挂载另一版本目录: " + item["name"])
            if (previous and mount["RW"] and mount["Type"] == "volume"
                    and mount["Name"] in old_volumes and mount["Name"] not in args.allow_shared_volume):
                failures.append("复用旧可写命名卷，需明确恢复方案: " + mount["Name"])
    require(not previous or target != Path(previous["source_root"]).resolve(),
            "新旧运行目录必须明确区分")
    report = {"schema": SCHEMA, "created_at": now(), "project": project,
              "target": str(target), "failures": failures,
              "containers": containers, "pg": actual_pg, "runtime_pass": not failures,
              "real_api_acceptance": "NOT_RUN", "browser_acceptance": "NOT_RUN"}
    write_json(absolute(args.output, exists=False), report)
    require(not failures, "运行核验未通过，详见受限报告: " + args.output)
    print("容器镜像/状态/挂载核验通过；真实接口与页面仍需单独验收")



def compare_screens(args, docker):
    """Compare restricted SQL inventories; this does not query or migrate the application."""
    before_path, after_path = absolute(args.before), absolute(args.after)
    require(before_path != after_path, "升级前后必须使用独立清单文件")
    before, after = read_json(before_path), read_json(after_path)
    require(before.get("kind") == after.get("kind") == "dts-screen-inventory",
            "必须使用 screen-inventory.sql 生成的大屏清单")
    fields = {
        "screens": {"id", "name", "creator_id", "archived", "content_md5"},
        "versions": {"id", "screen_id", "version_no", "status", "current_published", "content_md5"},
        "access": {"id", "screen_id", "grantee_type", "grantee_id", "permission", "level_override"}}
    differences = {}
    counts = {}
    for section, required in fields.items():
        indexed = []
        for snapshot in [before, after]:
            rows = snapshot.get(section)
            require(isinstance(rows, list), "清单缺少完整分组: " + section)
            lookup = {}
            for row in rows:
                require(isinstance(row, dict) and required <= set(row),
                        "大屏清单字段不完整: " + section)
                identity = str(row["id"])
                require(re.fullmatch(r"[0-9]+", identity) is not None and identity not in lookup,
                        "大屏清单 ID 非法或重复: " + section)
                if "content_md5" in required:
                    require(isinstance(row["content_md5"], str) and
                            re.fullmatch(r"[0-9a-f]{32}", row["content_md5"]) is not None,
                            "大屏内容指纹缺失或无效")
                lookup[identity] = row
            indexed.append(lookup)
        old, new = indexed
        counts[section] = {"before": len(old), "after": len(new)}
        differences[section] = {
            "missing": sorted(set(old) - set(new)),
            "added": sorted(set(new) - set(old)),
            "changed": sorted(key for key in set(old) & set(new) if old[key] != new[key])}
    passed = not any(values for group in differences.values() for values in group.values())
    write_json(absolute(args.output, exists=False), {
        "schema": SCHEMA, "created_at": now(), "before": str(before_path), "after": str(after_path),
        "before_sha256": digest(before_path), "after_sha256": digest(after_path),
        "counts": counts, "differences": differences, "asset_compare_pass": passed,
        "real_api_acceptance": "NOT_RUN", "browser_acceptance": "NOT_RUN"})
    require(passed, "大屏定义/发布/授权存在差异，需人工复核，详见: " + args.output)
    print("大屏清单对账一致；真实查询、资源与页面仍需验收")


def parser():
    result = argparse.ArgumentParser(description="DTS 现场升级补充工具；不自动停服、启动或执行迁移")
    commands = result.add_subparsers(dest="command")
    item = commands.add_parser("inventory", help="只读盘点并保存受限备份")
    item.add_argument("--target", required=True)
    item.add_argument("--output", required=True)
    item.add_argument("--project")
    item.add_argument("--anchor")
    item.add_argument("--compose-file", action="append", default=[])
    item.add_argument("--runtime-image", action="append", default=[])
    item.add_argument("--platform", default="linux/arm64")
    item.add_argument("--pg-service", default="dts-pg")
    item.set_defaults(action=inventory)
    item = commands.add_parser("backup-images", help="按实际 Image ID 归档旧镜像")
    item.add_argument("--snapshot", required=True)
    item.add_argument("--yes", action="store_true")
    item.set_defaults(action=backup_images)
    item = commands.add_parser("verify-images", help="校验归档，可选择加载专用备份标签")
    item.add_argument("--backup", required=True)
    item.add_argument("--load", action="store_true")
    item.add_argument("--yes", action="store_true")
    item.set_defaults(action=verify_images)
    item = commands.add_parser("restore-images", help="维护窗口恢复旧镜像与原标签，不启动服务")
    item.add_argument("--backup", required=True)
    item.add_argument("--stopped-project", action="append", default=[])
    item.add_argument("--allow-other-daemon", action="store_true")
    item.add_argument("--yes", action="store_true")
    item.set_defaults(action=restore_images)
    item = commands.add_parser("copy-pg", help="校验停库条件并创建独立 PG 副本")
    item.add_argument("--snapshot", required=True)
    item.add_argument("--destination", required=True)
    item.add_argument("--target-image", required=True)
    item.add_argument("--receipt", required=True)
    item.add_argument("--verify-sha256", action="store_true")
    item.add_argument("--yes", action="store_true")
    item.set_defaults(action=copy_pg)
    item = commands.add_parser("verify-runtime", help="核对实际镜像、容器状态和新旧挂载")
    item.add_argument("--snapshot", required=True)
    item.add_argument("--project")
    item.add_argument("--target")
    item.add_argument("--previous")
    item.add_argument("--pg-receipt")
    item.add_argument("--pg-service", default="dts-pg")
    item.add_argument("--one-shot", action="append", default=[])
    item.add_argument("--allow-shared-volume", action="append", default=[])
    item.add_argument("--output", required=True)
    item.set_defaults(action=verify_runtime)
    item = commands.add_parser("compare-screens", help="只读对账升级前后的大屏定义/发布/授权清单")
    item.add_argument("--before", required=True)
    item.add_argument("--after", required=True)
    item.add_argument("--output", required=True)
    item.set_defaults(action=compare_screens)
    return result


def main():
    os.umask(0o077)
    arguments = parser()
    args = arguments.parse_args()
    if not args.command:
        arguments.print_help()
        return 2
    try:
        args.action(args, Docker())
        return 0
    except (OpsError, OSError, ValueError, KeyError, tarfile.TarError) as error:
        print("STOP: " + str(error), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())

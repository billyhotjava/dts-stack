#!/usr/bin/env python3
"""DTS Lightweight Compute Node Agent (dts-node-agent).

Replaces exposed Docker 2376 mTLS daemons with a minimal, token-authenticated HTTP agent
that runs directly on each compute host (or as a sidecar container mounting host /proc,
/sys, /etc/os-release, and /var/run/docker.sock).

Zero third-party Python dependencies (standard library only).
"""

from __future__ import annotations

import hmac
import http.client
import ipaddress
import json
import logging
import os
import platform
import re
import secrets
import shutil
import socket
import subprocess
import urllib.parse
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any

AGENT_VERSION = "1.0.0"

logging.basicConfig(
    level=os.environ.get("DTS_NODE_AGENT_LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s %(levelname)s [dts-node-agent] %(message)s",
)
log = logging.getLogger("dts-node-agent")


class DockerUnixConnection(http.client.HTTPConnection):
    """HTTPConnection over a local Unix domain socket (e.g. /var/run/docker.sock)."""

    def __init__(self, socket_path: str, timeout: float = 10.0):
        super().__init__("localhost", timeout=timeout)
        self.socket_path = socket_path

    def connect(self) -> None:
        sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        sock.settimeout(self.timeout)
        sock.connect(self.socket_path)
        self.sock = sock


class LocalDockerClient:
    """Minimal Docker Engine API client over local Unix socket."""

    def __init__(self, socket_path: str = "/var/run/docker.sock"):
        self.socket_path = socket_path

    def available(self) -> bool:
        return bool(self.socket_path) and os.path.exists(self.socket_path)

    def request(
        self,
        method: str,
        path: str,
        payload: dict[str, Any] | None = None,
        timeout: float = 15.0,
    ) -> tuple[int, Any]:
        if not self.available():
            raise RuntimeError(f"Docker socket not found: {self.socket_path}")
        conn = DockerUnixConnection(self.socket_path, timeout=timeout)
        headers: dict[str, str] = {"Host": "localhost"}
        body: bytes | None = None
        if payload is not None:
            body = json.dumps(payload).encode("utf-8")
            headers["Content-Type"] = "application/json"
            headers["Content-Length"] = str(len(body))
        try:
            conn.request(method, path, body=body, headers=headers)
            resp = conn.getresponse()
            raw = resp.read()
            if not raw:
                return resp.status, None
            text = raw.decode("utf-8", errors="replace")
            try:
                return resp.status, json.loads(text)
            except json.JSONDecodeError:
                return resp.status, text
        finally:
            conn.close()

    def info(self) -> dict[str, Any]:
        status, data = self.request("GET", "/info", timeout=5.0)
        if 200 <= status < 300 and isinstance(data, dict):
            return data
        return {}

    def list_managed_containers(self, session_id: str | None = None, include_stopped: bool = False) -> list[dict[str, Any]]:
        labels = ["dts.session-id"]
        if session_id:
            labels.append(f"dts.session-id={session_id}")
        filters = urllib.parse.quote(json.dumps({"label": labels}))
        all_flag = "true" if include_stopped else "false"
        status, data = self.request("GET", f"/containers/json?all={all_flag}&filters={filters}", timeout=8.0)
        if status < 200 or status >= 300 or not isinstance(data, list):
            return []
        result: list[dict[str, Any]] = []
        for item in data:
            cid = str(item.get("Id") or "")
            names = item.get("Names") or []
            name = str(names[0]) if names else ""
            item_labels = item.get("Labels") or {}
            result.append(
                {
                    "containerId": cid,
                    "name": name,
                    "state": str(item.get("State") or ""),
                    "status": str(item.get("Status") or ""),
                    "sessionIdLabel": str(item_labels.get("dts.session-id") or ""),
                    "usernameLabel": str(item_labels.get("dts.username") or ""),
                    "nodeCodeLabel": str(item_labels.get("dts.node-code") or ""),
                    "managed": str(item_labels.get("dts.managed") or "").lower() == "true",
                }
            )
        return result

    def launch_workspace(self, spec: dict[str, Any]) -> dict[str, Any]:
        container_name = spec["containerName"]
        create_body = spec["dockerCreateBody"]
        query = urllib.parse.urlencode({"name": container_name})
        status, data = self.request("POST", f"/containers/create?{query}", payload=create_body, timeout=20.0)
        if status < 200 or status >= 300 or not isinstance(data, dict) or not data.get("Id"):
            msg = data.get("message") if isinstance(data, dict) else str(data)
            raise RuntimeError(f"Docker create container failed (HTTP {status}): {msg}")
        cid = str(data["Id"])
        start_status, start_data = self.request("POST", f"/containers/{cid}/start", timeout=20.0)
        if start_status not in (200, 204, 304):
            self.request("DELETE", f"/containers/{cid}?force=1&v=1", timeout=10.0)
            msg = start_data.get("message") if isinstance(start_data, dict) else str(start_data)
            raise RuntimeError(f"Docker start container failed (HTTP {start_status}): {msg}")
        return {"containerId": cid, "name": container_name, "status": "RUNNING"}

    def get_workspace_status(self, session_id: str) -> dict[str, Any]:
        matches = self.list_managed_containers(session_id=session_id, include_stopped=True)
        if not matches:
            return {"exists": False, "running": False, "containerId": None, "state": "missing"}
        target = matches[0]
        running = target["state"].lower() == "running"
        return {
            "exists": True,
            "running": running,
            "containerId": target["containerId"],
            "name": target["name"],
            "state": target["state"],
        }

    def stop_workspace(self, session_id: str) -> dict[str, Any]:
        matches = self.list_managed_containers(session_id=session_id, include_stopped=True)
        removed = 0
        for item in matches:
            cid = item["containerId"]
            if not cid:
                continue
            self.request("POST", f"/containers/{cid}/stop?t=10", timeout=15.0)
            status, _ = self.request("DELETE", f"/containers/{cid}?force=1&v=1", timeout=15.0)
            if status in (200, 204, 404):
                removed += 1
        return {"stopped": True, "removed": removed}


def _run_cmd(args: list[str], timeout: float = 4.0) -> str | None:
    if not shutil.which(args[0]):
        return None
    try:
        proc = subprocess.run(
            args,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=timeout,
            check=False,
        )
        if proc.returncode == 0 and proc.stdout.strip():
            return proc.stdout.strip()
    except (OSError, subprocess.SubprocessError):
        return None
    return None


def parse_cpuinfo(content: str) -> tuple[str | None, int | None, int | None]:
    model: str | None = None
    physical_ids: set[str] = set()
    logical_count = 0
    for line in content.splitlines():
        if ":" not in line:
            continue
        key, val = [p.strip() for p in line.split(":", 1)]
        low = key.lower()
        if low == "processor":
            logical_count += 1
        elif low in ("model name", "hardware", "cpu model") and not model and val:
            model = re.sub(r"\s+", " ", val)
        elif low == "physical id" and val:
            physical_ids.add(val)
    sockets = len(physical_ids) if physical_ids else (1 if logical_count > 0 else None)
    return model, sockets, (logical_count if logical_count > 0 else None)


def parse_meminfo_gb(content: str) -> int | None:
    for line in content.splitlines():
        if line.startswith("MemTotal:"):
            parts = line.split()
            if len(parts) >= 2 and parts[1].isdigit():
                kb = int(parts[1])
                return max(1, int(round(kb / (1024.0 * 1024.0))))
    return None


def parse_os_release(content: str) -> str | None:
    pretty = None
    name = None
    version = None
    for line in content.splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        v = v.strip().strip('"').strip("'")
        if k == "PRETTY_NAME":
            pretty = v
        elif k == "NAME":
            name = v
        elif k == "VERSION":
            version = v
    if pretty:
        return pretty
    if name and version:
        return f"{name} {version}"
    return name


def normalize_arch(raw: str | None) -> str:
    val = (raw or platform.machine() or "x86_64").strip().lower()
    if val in ("aarch64", "arm64"):
        return "arm64"
    return "x86_64"


def collect_storage_desc() -> str | None:
    out = _run_cmd(["lsblk", "-dn", "-o", "NAME,SIZE,TYPE,TRAN,ROTA,MODEL"])
    if not out:
        return None
    disks: list[str] = []
    for line in out.splitlines():
        parts = line.split(None, 5)
        if len(parts) < 3:
            continue
        name, size, dev_type = parts[0], parts[1], parts[2]
        if dev_type != "disk" or name.startswith(("zram", "loop", "ram", "sr")):
            continue
        tran = parts[3] if len(parts) > 3 else ""
        rota = parts[4] if len(parts) > 4 else ""
        model = parts[5].strip() if len(parts) > 5 else ""
        media = "NVMe" if tran.lower() == "nvme" or name.startswith("nvme") else ("SSD" if rota == "0" else "HDD")
        label = f"{name} {size} {media}"
        if model:
            label += f" ({model[:32]})"
        disks.append(label)
    return " / ".join(disks[:6]) if disks else None


def collect_network_desc(sys_root: str = "/sys") -> str | None:
    out = _run_cmd(["ip", "-o", "-4", "addr", "show"])
    if not out:
        return None
    nics: list[str] = []
    seen: set[str] = set()
    for line in out.splitlines():
        parts = line.split()
        if len(parts) < 4:
            continue
        iface = parts[1]
        if iface == "lo" or iface.startswith(("docker", "br-", "veth", "virbr", "cni", "flannel")):
            continue
        ip_cidr = parts[3]
        if iface in seen:
            continue
        seen.add(iface)
        speed_txt = ""
        speed_file = Path(sys_root) / "class" / "net" / iface / "speed"
        try:
            if speed_file.is_file():
                spd = int(speed_file.read_text(encoding="utf-8").strip())
                if spd >= 1000:
                    speed_txt = f" {spd // 1000}GbE"
                elif spd > 0:
                    speed_txt = f" {spd}MbE"
        except (OSError, ValueError):
            pass
        nics.append(f"{iface} {ip_cidr}{speed_txt}")
    return ", ".join(nics[:6]) if nics else None


def parse_nvidia_smi_csv(csv_text: str) -> tuple[str | None, list[dict[str, Any]]]:
    accelerators: list[dict[str, Any]] = []
    driver: str | None = None
    for line in csv_text.splitlines():
        line = line.strip()
        if not line:
            continue
        cols = [c.strip() for c in line.split(",")]
        if len(cols) < 9:
            continue
        try:
            idx = int(cols[0])
        except ValueError:
            continue
        model = cols[1] or None
        bus_id = cols[2].lower() if cols[2] else None
        if cols[3] and not driver:
            driver = cols[3]
        vram_total = _parse_int(cols[4])
        vram_used = _parse_int(cols[5])
        util = _parse_int(cols[6])
        temp = _parse_int(cols[7])
        power = _parse_int(cols[8])
        accelerators.append(
            {
                "deviceIndex": idx,
                "busId": bus_id,
                "cardDevice": f"/dev/nvidia{idx}",
                "renderDevice": "/dev/nvidiactl",
                "topologyGroup": None,
                "model": model,
                "vramTotalMb": vram_total,
                "healthStatus": "HEALTHY",
                "vramUsedMb": vram_used,
                "utilizationPct": util,
                "temperatureC": temp,
                "powerWatts": power,
            }
        )
    return driver, accelerators


def _parse_int(val: str | None) -> int | None:
    if not val:
        return None
    m = re.search(r"-?\d+(?:\.\d+)?", val)
    if not m:
        return None
    try:
        return int(round(float(m.group(0))))
    except ValueError:
        return None


def collect_drm_bus_mapping(sys_root: str = "/sys") -> dict[str, tuple[str, str]]:
    """Maps normalized PCI bus id -> (cardDevice, renderDevice) from /sys/class/drm."""
    drm_root = Path(sys_root) / "class" / "drm"
    by_bus: dict[str, dict[str, str]] = {}
    if not drm_root.is_dir():
        return {}
    for entry in sorted(drm_root.iterdir()):
        name = entry.name
        if not re.fullmatch(r"(card|renderD)\d+", name):
            continue
        dev_link = entry / "device"
        if not dev_link.exists():
            continue
        try:
            bus = dev_link.resolve().name.lower()
        except OSError:
            continue
        if not re.fullmatch(r"[0-9a-f]{4}:[0-9a-f]{2}:[0-9a-f]{2}\.[0-7]", bus):
            continue
        slot = by_bus.setdefault(bus, {})
        if name.startswith("card"):
            slot["card"] = f"/dev/dri/{name}"
        else:
            slot["render"] = f"/dev/dri/{name}"
    return {
        bus: (vals["card"], vals["render"])
        for bus, vals in by_bus.items()
        if "card" in vals and "render" in vals
    }


def collect_hygon_accelerators(sys_root: str = "/sys") -> tuple[str | None, str | None, list[dict[str, Any]]]:
    """Collects Hygon DCU accelerators via hy-smi JSON output paired with /sys/class/drm."""
    out = _run_cmd(["hy-smi", "--showallinfo", "--json"], timeout=6.0)
    if not out:
        return None, None, []
    try:
        payload = json.loads(out)
    except json.JSONDecodeError:
        return None, None, []
    if not isinstance(payload, dict):
        return None, None, []
    drm_map = collect_drm_bus_mapping(sys_root)
    driver_ver: str | None = None
    dtk_ver: str | None = None
    cards: list[dict[str, Any]] = []
    for key, entry in payload.items():
        if not isinstance(entry, dict):
            continue
        if not driver_ver:
            for dk in ("Driver version", "Driver Version", "driver_version"):
                if entry.get(dk):
                    driver_ver = str(entry[dk]).strip()
                    break
        if not dtk_ver:
            for tk in ("DTK Version", "ROCm Version", "dtk_version"):
                if entry.get(tk):
                    dtk_ver = str(entry[tk]).strip()
                    break
        m = re.search(r"(\d+)", str(key))
        if not m:
            continue
        idx = int(m.group(1))
        bus = str(entry.get("PCI Bus") or entry.get("PCI Bus ID") or entry.get("bus_id") or "").strip().lower()
        card_dev, render_dev = drm_map.get(bus, (None, None))
        model = str(entry.get("Card series") or entry.get("Card model") or entry.get("Product Name") or "").strip() or None
        vram_total = _parse_int(str(entry.get("VRAM Total Memory (B)") or entry.get("VRAM Total Memory (MB)") or ""))
        if vram_total and vram_total > 1024 * 1024:
            vram_total = int(round(vram_total / (1024.0 * 1024.0)))
        vram_used = _parse_int(str(entry.get("VRAM Total Used Memory (B)") or entry.get("VRAM Used Memory (MB)") or ""))
        if vram_used and vram_used > 1024 * 1024:
            vram_used = int(round(vram_used / (1024.0 * 1024.0)))
        util = _parse_int(str(entry.get("DCU use (%)") or entry.get("GPU use (%)") or ""))
        temp = _parse_int(str(entry.get("Temperature (Sensor edge) (C)") or entry.get("Temperature (C)") or ""))
        power = _parse_int(str(entry.get("Average Graphics Package Power (W)") or entry.get("Power (W)") or ""))
        cards.append(
            {
                "deviceIndex": idx,
                "busId": bus or None,
                "cardDevice": card_dev,
                "renderDevice": render_dev,
                "topologyGroup": None,
                "model": model,
                "vramTotalMb": vram_total,
                "healthStatus": "HEALTHY",
                "vramUsedMb": vram_used,
                "utilizationPct": util,
                "temperatureC": temp,
                "powerWatts": power,
            }
        )
    cards.sort(key=lambda c: c["deviceIndex"])
    return driver_ver, dtk_ver, cards


def collect_nvidia_accelerators() -> tuple[str | None, list[dict[str, Any]]]:
    out = _run_cmd(
        [
            "nvidia-smi",
            "--query-gpu=index,name,pci.bus_id,driver_version,memory.total,memory.used,utilization.gpu,temperature.gpu,power.draw",
            "--format=csv,noheader,nounits",
        ],
        timeout=5.0,
    )
    if not out:
        return None, []
    return parse_nvidia_smi_csv(out)


def collect_hardware_snapshot(
    docker_client: LocalDockerClient,
    proc_root: str = "/proc",
    sys_root: str = "/sys",
    etc_root: str = "/etc",
    shared_mount_path: str = "/mnt/dts-shared",
) -> dict[str, Any]:
    cpu_model: str | None = None
    cpu_sockets: int | None = None
    cpu_cores: int | None = None
    mem_gb: int | None = None
    os_ver: str | None = None
    docker_ver: str | None = None

    cpuinfo_file = Path(proc_root) / "cpuinfo"
    if cpuinfo_file.is_file():
        try:
            cpu_model, cpu_sockets, cpu_cores = parse_cpuinfo(cpuinfo_file.read_text(encoding="utf-8", errors="replace"))
        except OSError:
            pass

    meminfo_file = Path(proc_root) / "meminfo"
    if meminfo_file.is_file():
        try:
            mem_gb = parse_meminfo_gb(meminfo_file.read_text(encoding="utf-8", errors="replace"))
        except OSError:
            pass

    os_release_file = Path(etc_root) / "os-release"
    if os_release_file.is_file():
        try:
            os_ver = parse_os_release(os_release_file.read_text(encoding="utf-8", errors="replace"))
        except OSError:
            pass

    if docker_client.available():
        try:
            dinfo = docker_client.info()
            if dinfo:
                docker_ver = str(dinfo.get("ServerVersion") or "").strip() or None
                if not cpu_cores and isinstance(dinfo.get("NCPU"), int):
                    cpu_cores = dinfo["NCPU"]
                if not mem_gb and isinstance(dinfo.get("MemTotal"), (int, float)) and dinfo["MemTotal"] > 0:
                    mem_gb = max(1, int(round(dinfo["MemTotal"] / (1024.0**3))))
                if not os_ver and dinfo.get("OperatingSystem"):
                    os_ver = str(dinfo["OperatingSystem"]).strip()
        except Exception as exc:
            log.debug("Docker /info unavailable: %s", exc)

    if not cpu_cores:
        cpu_cores = os.cpu_count()

    driver_ver, dtk_ver, accelerators = collect_hygon_accelerators(sys_root)
    if not accelerators:
        nv_driver, nv_cards = collect_nvidia_accelerators()
        if nv_cards:
            driver_ver = driver_ver or nv_driver
            accelerators = nv_cards

    shared_ok = os.path.isdir(shared_mount_path) if shared_mount_path else True
    return {
        "agentVersion": AGENT_VERSION,
        "hostname": socket.gethostname(),
        "arch": normalize_arch(platform.machine()),
        "cpuModel": cpu_model,
        "cpuSockets": cpu_sockets,
        "cpuCoresTotal": cpu_cores,
        "memoryTotalGb": mem_gb,
        "osVersion": os_ver,
        "dockerVersion": docker_ver,
        "driverVersion": driver_ver,
        "dtkVersion": dtk_ver,
        "localStorageDesc": collect_storage_desc(),
        "networkDesc": collect_network_desc(sys_root),
        "sharedMountPath": shared_mount_path,
        "sharedMountOk": shared_ok,
        "accelerators": accelerators,
        "collectedAt": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
    }


def validate_and_build_workspace_spec(payload: dict[str, Any], allowed_images: set[str] | None = None) -> dict[str, Any]:
    session_id = str(payload.get("sessionId") or "").strip()
    username = str(payload.get("username") or "").strip()
    node_code = str(payload.get("nodeCode") or "").strip()
    image = str(payload.get("image") or "").strip()
    if not session_id or not re.fullmatch(r"[A-Za-z0-9_-]{4,64}", session_id):
        raise ValueError("invalid sessionId")
    if not username or not re.fullmatch(r"[\w@-][\w@.\-]*", username):
        raise ValueError("invalid username")
    if not node_code or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}", node_code):
        raise ValueError("invalid nodeCode")
    if not image:
        raise ValueError("missing image")
    if allowed_images and image not in allowed_images:
        raise ValueError(f"image not in allowlist: {image}")

    node_port = payload.get("nodePort")
    node_data_ip = str(payload.get("nodeDataIp") or "127.0.0.1").strip()
    if not isinstance(node_port, int) or not (1024 <= node_port <= 65535):
        raise ValueError("invalid nodePort")
    ip_obj = ipaddress.ip_address(node_data_ip)
    if ip_obj.is_unspecified:
        raise ValueError("nodeDataIp must not be unspecified (0.0.0.0)")

    shared_mount = str(payload.get("sharedMountPath") or "/mnt/dts-shared").rstrip("/")
    if not shared_mount.startswith("/") or os.path.normpath(shared_mount) != shared_mount or ":" in shared_mount:
        raise ValueError("unsafe sharedMountPath")

    raw_devices = list(payload.get("devices") or [])
    validated_devices: list[dict[str, str]] = []
    for dev in raw_devices:
        dev_str = str(dev).strip()
        if not re.fullmatch(r"(/dev/kfd|/dev/dri/card[0-9]+|/dev/dri/renderD[0-9]+|/dev/nvidia[0-9]+|/dev/nvidiactl|/dev/nvidia-uvm)", dev_str):
            raise ValueError(f"unsupported or unsafe device path: {dev_str}")
        validated_devices.append({"PathOnHost": dev_str, "PathInContainer": dev_str, "CgroupPermissions": "rwm"})

    cpu_limit = max(1, int(payload.get("cpuLimit") or 4))
    mem_gb = max(1, int(payload.get("memoryLimitGb") or 16))
    shm_gb = max(1, int(payload.get("shmSizeGb") or 8))
    debug_caps = payload.get("debugCapabilities") is True

    user_work_dir = f"{shared_mount}/jupyter/users/{username}"
    datasets_dir = f"{shared_mount}/datasets"
    try:
        os.makedirs(user_work_dir, mode=0o755, exist_ok=True)
    except OSError:
        # Leave directory creation errors to Docker mount validation if read-only in container
        pass

    env_map = dict(payload.get("env") or {})
    env_map.setdefault("JUPYTER_ENABLE_LAB", "yes")
    env_map.setdefault("DTS_WORK_DIR", "/home/jovyan/work")
    env_map.setdefault("DTS_DATASETS_DIR", "/home/jovyan/datasets")
    env_list = [f"{k}={v}" for k, v in env_map.items()]

    host_config: dict[str, Any] = {
        "NanoCpus": cpu_limit * 1_000_000_000,
        "Memory": mem_gb * 1024 * 1024 * 1024,
        "ShmSize": shm_gb * 1024 * 1024 * 1024,
        "IpcMode": "private",
        "SecurityOpt": ["seccomp=unconfined"] if debug_caps else ["no-new-privileges"],
        "PortBindings": {"8888/tcp": [{"HostIp": node_data_ip, "HostPort": str(node_port)}]},
        "Binds": [
            f"{user_work_dir}:/home/jovyan/work:rw",
            f"{datasets_dir}:/home/jovyan/datasets:ro",
        ],
    }
    if debug_caps:
        host_config["CapAdd"] = ["SYS_PTRACE"]
    if validated_devices:
        host_config["Devices"] = validated_devices
        host_config["GroupAdd"] = [g.strip() for g in os.environ.get("DTS_DCU_DEVICE_GROUPS", "video,render").split(",") if g.strip()]

    labels = {
        "dts.managed": "true",
        "dts.session-id": session_id,
        "dts.username": username,
        "dts.node-code": node_code,
    }
    safe_user = re.sub(r"[^A-Za-z0-9_.-]", "-", username)[:24]
    container_name = f"dts-nb-{safe_user}-{session_id[:12]}"

    docker_create_body: dict[str, Any] = {
        "Image": image,
        "Env": env_list,
        "ExposedPorts": {"8888/tcp": {}},
        "Labels": labels,
        "HostConfig": host_config,
    }
    if payload.get("cmd") and isinstance(payload["cmd"], list):
        docker_create_body["Cmd"] = [str(c) for c in payload["cmd"]]

    return {
        "containerName": container_name,
        "dockerCreateBody": docker_create_body,
    }


class AgentConfig:
    def __init__(
        self,
        token: str,
        docker_client: LocalDockerClient,
        proc_root: str = "/proc",
        sys_root: str = "/sys",
        etc_root: str = "/etc",
        shared_mount_path: str = "/mnt/dts-shared",
        allowed_images: set[str] | None = None,
    ):
        self.token = token
        self.docker_client = docker_client
        self.proc_root = proc_root
        self.sys_root = sys_root
        self.etc_root = etc_root
        self.shared_mount_path = shared_mount_path
        self.allowed_images = allowed_images or set()


def make_handler(config: AgentConfig):
    class AgentHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, format: str, *args: Any) -> None:
            log.info("%s - %s", self.address_string(), format % args)

        def _send_json(self, status: int, body: dict[str, Any]) -> None:
            raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(raw)

        def _authorized(self) -> bool:
            auth = self.headers.get("Authorization") or ""
            if auth.startswith("Bearer "):
                candidate = auth[7:].strip()
            else:
                candidate = (self.headers.get("X-DTS-Agent-Token") or "").strip()
            if not candidate or not config.token:
                return False
            return hmac.compare_digest(candidate, config.token)

        def _require_auth(self) -> bool:
            if not self._authorized():
                self._send_json(401, {"error": "UNAUTHORIZED", "message": "Invalid or missing agent token"})
                return False
            return True

        def _read_json_body(self) -> dict[str, Any]:
            length = int(self.headers.get("Content-Length") or "0")
            if length <= 0:
                return {}
            if length > 1024 * 1024:
                raise ValueError("request payload too large")
            raw = self.rfile.read(length)
            parsed = json.loads(raw.decode("utf-8"))
            if not isinstance(parsed, dict):
                raise ValueError("JSON object expected")
            return parsed

        def do_GET(self) -> None:
            path = urllib.parse.urlsplit(self.path).path.rstrip("/") or "/"
            if path == "/healthz":
                self._send_json(200, {"status": "ok", "agentVersion": AGENT_VERSION})
                return
            if not self._require_auth():
                return
            if path == "/api/v1/hardware":
                qs = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query)
                req_mount = (qs.get("sharedMountPath") or [None])[0]
                mount_to_check = req_mount.strip() if isinstance(req_mount, str) and req_mount.strip().startswith("/") else config.shared_mount_path
                snapshot = collect_hardware_snapshot(
                    config.docker_client,
                    proc_root=config.proc_root,
                    sys_root=config.sys_root,
                    etc_root=config.etc_root,
                    shared_mount_path=mount_to_check,
                )
                self._send_json(200, snapshot)
                return
            if path == "/api/v1/metrics":
                snapshot = collect_hardware_snapshot(
                    config.docker_client,
                    proc_root=config.proc_root,
                    sys_root=config.sys_root,
                    etc_root=config.etc_root,
                    shared_mount_path=config.shared_mount_path,
                )
                self._send_json(
                    200,
                    {
                        "collectedAt": snapshot["collectedAt"],
                        "accelerators": snapshot["accelerators"],
                    },
                )
                return
            if path == "/api/v1/containers":
                containers = config.docker_client.list_managed_containers(include_stopped=False) if config.docker_client.available() else []
                self._send_json(200, {"containers": containers})
                return
            m = re.fullmatch(r"/api/v1/workspaces/([A-Za-z0-9_-]{4,64})", path)
            if m:
                try:
                    st = config.docker_client.get_workspace_status(m.group(1))
                    self._send_json(200, st)
                except Exception as exc:
                    self._send_json(500, {"error": "DOCKER_ERROR", "message": str(exc)})
                return
            self._send_json(404, {"error": "NOT_FOUND", "message": f"Unknown path: {path}"})

        def do_POST(self) -> None:
            path = urllib.parse.urlsplit(self.path).path.rstrip("/") or "/"
            if not self._require_auth():
                return
            if path == "/api/v1/workspaces":
                try:
                    payload = self._read_json_body()
                    spec = validate_and_build_workspace_spec(payload, config.allowed_images or None)
                    result = config.docker_client.launch_workspace(spec)
                    self._send_json(201, result)
                except ValueError as exc:
                    self._send_json(400, {"error": "INVALID_REQUEST", "message": str(exc)})
                except Exception as exc:
                    self._send_json(502, {"error": "LAUNCH_FAILED", "message": str(exc)})
                return
            self._send_json(404, {"error": "NOT_FOUND", "message": f"Unknown path: {path}"})

        def do_DELETE(self) -> None:
            path = urllib.parse.urlsplit(self.path).path.rstrip("/") or "/"
            if not self._require_auth():
                return
            m = re.fullmatch(r"/api/v1/workspaces/([A-Za-z0-9_-]{4,64})", path)
            if m:
                try:
                    result = config.docker_client.stop_workspace(m.group(1))
                    self._send_json(200, result)
                except Exception as exc:
                    self._send_json(502, {"error": "STOP_FAILED", "message": str(exc)})
                return
            self._send_json(404, {"error": "NOT_FOUND", "message": f"Unknown path: {path}"})

    return AgentHandler


def create_server(host: str, port: int, config: AgentConfig) -> ThreadingHTTPServer:
    class ReusableThreadingHTTPServer(ThreadingHTTPServer):
        allow_reuse_address = True

    return ReusableThreadingHTTPServer((host, port), make_handler(config))


def main() -> None:
    host = os.environ.get("DTS_NODE_AGENT_HOST", "0.0.0.0")
    port = int(os.environ.get("DTS_NODE_AGENT_PORT", "9108"))
    token = os.environ.get("DTS_NODE_AGENT_TOKEN", "").strip()
    if not token:
        token = secrets.token_urlsafe(24)
        log.warning("DTS_NODE_AGENT_TOKEN not set; generated ephemeral token: %s", token)
    docker_sock = os.environ.get("DTS_DOCKER_SOCKET", "/var/run/docker.sock")
    proc_root = os.environ.get("DTS_HOST_PROC", "/proc")
    sys_root = os.environ.get("DTS_HOST_SYS", "/sys")
    etc_root = os.environ.get("DTS_HOST_ETC", "/etc")
    shared_mount = os.environ.get("DTS_SHARED_MOUNT_PATH", "/mnt/dts-shared")
    allowed_raw = os.environ.get("DTS_ALLOWED_IMAGES", "")
    allowed_images = {img.strip() for img in allowed_raw.split(",") if img.strip()}

    config = AgentConfig(
        token=token,
        docker_client=LocalDockerClient(docker_sock),
        proc_root=proc_root,
        sys_root=sys_root,
        etc_root=etc_root,
        shared_mount_path=shared_mount,
        allowed_images=allowed_images,
    )
    server = create_server(host, port, config)
    log.info("Listening on http://%s:%d (docker_sock=%s, proc=%s)", host, port, docker_sock, proc_root)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        log.info("Shutting down dts-node-agent")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()

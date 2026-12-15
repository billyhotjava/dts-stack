"""Multi-node DockerSpawner with mandatory dts-platform allocation verification (F6/S2/T02).

No Kubernetes or Swarm is assumed. Every single-user server launch must be pre-allocated by
dts-platform; this spawner verifies the allocation before creating a container on the target
Hygon node over Docker mTLS (port 2376), passes only the exact allocated device nodes (never
the entire /dev/dri, never --ipc=host), mounts the unified shared storage, and tags containers
with dts.session-id / dts.username / dts.node-code for platform reconciliation.
"""

from __future__ import annotations

import json
import os
import ssl
import urllib.error
import urllib.request
from typing import Any

try:
    from dockerspawner import DockerSpawner
except ImportError:  # pragma: no cover - allows pure-python unit tests without dockerspawner installed

    class DockerSpawner:  # type: ignore[no-redef]
        def __init__(self, *args, **kwargs):
            self.user = kwargs.get("user")
            self.name = kwargs.get("name", "")
            self.user_options = kwargs.get("user_options", {})
            self.image = ""
            self.environment = {}
            self.volumes = {}
            self.extra_create_kwargs = {}
            self.extra_host_config = {}
            self.host_ip = "0.0.0.0"
            self.port = 8888
            self.remove = True


class AllocationRejectedError(RuntimeError):
    """Raised when dts-platform rejects a spawn attempt."""


def verify_allocation_with_platform(
    platform_base_url: str,
    service_token: str,
    session_id: str,
    username: str,
    node_code: str,
    profile_code: str,
    timeout_seconds: int = 10,
) -> dict[str, Any]:
    if not session_id or not username:
        raise AllocationRejectedError("ALLOCATION_REJECTED: missing sessionId or username")
    if not platform_base_url or not service_token:
        raise AllocationRejectedError("ALLOCATION_REJECTED: platform verification endpoint or token not configured")

    url = platform_base_url.rstrip("/") + "/api/internal/notebooks/allocations/verify"
    payload = json.dumps(
        {
            "sessionId": session_id,
            "username": username,
            "nodeCode": node_code,
            "profileCode": profile_code,
        }
    ).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=payload,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "X-DTS-Service": "dts-jupyterhub",
            "X-DTS-Service-Token": service_token,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout_seconds) as resp:
            raw = resp.read().decode("utf-8")
            envelope = json.loads(raw)
    except urllib.error.HTTPError as exc:
        raise AllocationRejectedError(f"ALLOCATION_REJECTED: platform HTTP {exc.code}") from exc
    except Exception as exc:
        raise AllocationRejectedError(f"NODE_UNREACHABLE: platform verification failed: {exc}") from exc

    data = envelope.get("data") if isinstance(envelope, dict) and "data" in envelope else envelope
    if not isinstance(data, dict) or not data.get("allowed"):
        code = (data or {}).get("errorCode") or "ALLOCATION_REJECTED"
        msg = (data or {}).get("message") or "Platform rejected container launch"
        raise AllocationRejectedError(f"{code}: {msg}")
    return data


def build_container_spec(username: str, session_id: str, spec: dict[str, Any]) -> dict[str, Any]:
    """Builds authoritative Docker host_config, volumes, labels, and env strictly from platform response."""
    image = spec.get("image")
    if not image:
        raise AllocationRejectedError("ALLOCATION_REJECTED: platform returned empty image")

    devices = list(spec.get("devices") or [])
    for dev in devices:
        if dev.rstrip("/") == "/dev/dri":
            raise AllocationRejectedError("ALLOCATION_REJECTED: broad /dev/dri passthrough is forbidden")

    cpu_limit = max(1, int(spec.get("cpuLimit") or 4))
    mem_gb = max(1, int(spec.get("memoryLimitGb") or 16))
    shm_gb = max(1, int(spec.get("shmSizeGb") or 8))
    node_port = spec.get("nodePort")
    node_data_ip = (spec.get("nodeDataIp") or "0.0.0.0").strip()
    shared_mount = (spec.get("sharedMountPath") or "/mnt/dts-shared").rstrip("/")
    debug_caps = bool(spec.get("debugCapabilities", False))

    host_config: dict[str, Any] = {
        "nano_cpus": cpu_limit * 1_000_000_000,
        "mem_limit": f"{mem_gb}g",
        "shm_size": f"{shm_gb}g",
        "ipc_mode": "private",
        "security_opt": ["no-new-privileges"] if not debug_caps else ["seccomp=unconfined"],
    }
    if debug_caps:
        host_config["cap_add"] = ["SYS_PTRACE"]
    if devices:
        host_config["devices"] = [f"{d}:{d}:rwm" for d in devices]
        host_config["group_add"] = [g for g in os.environ.get("DTS_DCU_DEVICE_GROUPS", "video,render").split(",") if g.strip()]
    if node_port is not None:
        host_config["port_bindings"] = {8888: (node_data_ip, int(node_port))}

    volumes = {
        f"{shared_mount}/jupyter/users/{username}": {"bind": "/home/jovyan/work", "mode": "rw"},
        f"{shared_mount}/datasets": {"bind": "/home/jovyan/datasets", "mode": "ro"},
    }
    labels = {
        "dts.managed": "true",
        "dts.session-id": session_id,
        "dts.username": username,
        "dts.node-code": str(spec.get("dockerEndpointRef") or ""),
    }
    env = dict(spec.get("env") or {})
    env.setdefault("JUPYTER_ENABLE_LAB", "yes")
    env.setdefault("DTS_WORK_DIR", "/home/jovyan/work")
    env.setdefault("DTS_DATASETS_DIR", "/home/jovyan/datasets")
    for passthrough_key in (
        "DTS_PG_HOST",
        "DTS_PG_PORT",
        "DTS_PG_DATABASE",
        "DTS_PG_USER",
        "DTS_PG_PASSWORD",
    ):
        if os.environ.get(passthrough_key):
            env.setdefault(passthrough_key, os.environ[passthrough_key])

    return {
        "image": image,
        "docker_endpoint": spec.get("dockerEndpoint"),
        "node_data_ip": node_data_ip,
        "node_port": node_port,
        "host_config": host_config,
        "volumes": volumes,
        "labels": labels,
        "environment": env,
    }


class DtsNodeDockerSpawner(DockerSpawner):
    """Custom JupyterHub spawner enforcing platform allocation authority and multi-node Docker mTLS."""

    platform_base_url: str = os.environ.get("DTS_PLATFORM_BASE_URL", "http://dts-platform:8081")
    platform_service_token: str = os.environ.get("DTS_JUPYTERHUB_SERVICE_TOKEN", "")
    tls_certs_root: str = os.environ.get("DTS_NODE_TLS_DIR", "/etc/jupyterhub/node-certs")

    def _resolve_tls_config(self, node_code: str):
        try:
            import docker
        except ImportError:  # pragma: no cover
            return None
        node_dir = os.path.join(self.tls_certs_root, node_code)
        ca = os.path.join(node_dir, "ca.pem")
        cert = os.path.join(node_dir, "cert.pem")
        key = os.path.join(node_dir, "key.pem")
        if os.path.isfile(ca) and os.path.isfile(cert) and os.path.isfile(key):
            return docker.tls.TLSConfig(client_cert=(cert, key), ca_cert=ca, verify=True, ssl_version=ssl.PROTOCOL_TLS_CLIENT)
        return None

    async def start(self):
        options = getattr(self, "user_options", None) or {}
        session_id = str(options.get("sessionId") or "").strip()
        node_code = str(options.get("nodeCode") or "").strip()
        profile_code = str(options.get("profileCode") or "").strip()
        username = self.user.name if self.user else str(options.get("username") or "").strip()

        verified = verify_allocation_with_platform(
            platform_base_url=self.platform_base_url,
            service_token=self.platform_service_token,
            session_id=session_id,
            username=username,
            node_code=node_code,
            profile_code=profile_code,
        )
        spec = build_container_spec(username, session_id, verified)

        self.image = spec["image"]
        self.pull_policy = "never"  # Offline site: images must be pre-loaded on target node
        self.volumes = spec["volumes"]
        self.environment = spec["environment"]
        self.extra_create_kwargs = {"labels": spec["labels"]}
        self.extra_host_config = spec["host_config"]

        endpoint = spec.get("docker_endpoint")
        if endpoint:
            self.client_kwargs = {"base_url": endpoint}
            tls_cfg = self._resolve_tls_config(str(verified.get("dockerEndpointRef") or node_code))
            if tls_cfg is not None:
                self.client_kwargs["tls"] = tls_cfg

        await super().start()
        if spec.get("node_data_ip") and spec.get("node_port"):
            return (spec["node_data_ip"], int(spec["node_port"]))
        return (self.host_ip, self.port)

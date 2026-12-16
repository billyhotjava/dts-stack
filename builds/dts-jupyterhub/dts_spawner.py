"""Multi-node DockerSpawner with mandatory dts-platform allocation verification (F6/S2/T02).

No Kubernetes or Swarm is assumed. Every single-user server launch must be pre-allocated by
dts-platform; this spawner verifies the allocation before creating a container on the target
Hygon node over Docker mTLS (port 2376), passes only the exact allocated device nodes (never
the entire /dev/dri, never --ipc=host), mounts the unified shared storage, and tags containers
with dts.session-id / dts.username / dts.node-code for platform reconciliation.
"""

from __future__ import annotations

import asyncio
import ipaddress
import json
import os
import re
import urllib.parse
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
    except (OSError, ValueError) as exc:
        raise AllocationRejectedError(f"NODE_UNREACHABLE: platform verification failed: {exc}") from exc

    data = envelope.get("data") if isinstance(envelope, dict) and "data" in envelope else envelope
    if not isinstance(data, dict):
        raise AllocationRejectedError("ALLOCATION_REJECTED: invalid verification response")
    if data.get("allowed") is not True:
        code = (data or {}).get("errorCode") or "ALLOCATION_REJECTED"
        msg = (data or {}).get("message") or "Platform rejected container launch"
        raise AllocationRejectedError(f"{code}: {msg}")
    return data


def build_container_spec(username: str, session_id: str, spec: dict[str, Any]) -> dict[str, Any]:
    """Builds authoritative Docker host_config, volumes, labels, and env strictly from platform response."""
    image = spec.get("image")
    if not image:
        raise AllocationRejectedError("ALLOCATION_REJECTED: platform returned empty image")

    if not re.fullmatch(r"[\w@-][\w@.\-]*", username):
        raise AllocationRejectedError("ALLOCATION_REJECTED: invalid workspace owner")
    devices = list(spec.get("devices") or [])
    indices = spec.get("dcuIndices") or []
    expected = 2 * len(indices) + 1 if indices else 0
    if (len(set(devices)) != expected or len(devices) != expected
            or (indices and "/dev/kfd" not in devices)
            or sum(bool(re.fullmatch(r"/dev/dri/card[0-9]+", d)) for d in devices) != len(indices)
            or sum(bool(re.fullmatch(r"/dev/dri/renderD[0-9]+", d)) for d in devices) != len(indices)):
        raise AllocationRejectedError("ALLOCATION_REJECTED: invalid allocated DCU devices")

    cpu_limit = max(1, int(spec.get("cpuLimit") or 4))
    mem_gb = max(1, int(spec.get("memoryLimitGb") or 16))
    shm_gb = max(1, int(spec.get("shmSizeGb") or 8))
    node_port = spec.get("nodePort")
    node_data_ip = (spec.get("nodeDataIp") or "").strip()
    if (not isinstance(node_port, int) or not 1024 <= node_port <= 65535
            or not node_data_ip or ipaddress.ip_address(node_data_ip).is_unspecified):
        raise AllocationRejectedError("ALLOCATION_REJECTED: missing or invalid node address")
    shared_mount = (spec.get("sharedMountPath") or "/mnt/dts-shared").rstrip("/")
    if not shared_mount.startswith("/") or os.path.normpath(shared_mount) != shared_mount or ":" in shared_mount:
        raise AllocationRejectedError("ALLOCATION_REJECTED: unsafe workspace root")
    debug_caps = spec.get("debugCapabilities") is True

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
    host_config["port_bindings"] = {8888: (node_data_ip, node_port)}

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
        "shared_mount": shared_mount,
        "host_config": host_config,
        "volumes": volumes,
        "labels": labels,
        "environment": env,
    }


WORKSPACE_INIT = """
import os, pathlib, sys
directory = pathlib.Path("/users", sys.argv[1])
directory.mkdir(mode=0o700, exist_ok=True)
if directory.is_symlink() or directory.stat().st_uid != os.getuid() or not os.access(directory, os.W_OK | os.X_OK):
    raise PermissionError("invalid user workspace")
if not os.access("/datasets", os.R_OK | os.X_OK):
    raise PermissionError("unreadable datasets")
"""


class DtsNodeDockerSpawner(DockerSpawner):
    """Custom JupyterHub spawner enforcing platform allocation authority and multi-node Docker mTLS."""

    platform_base_url: str = os.environ.get("DTS_PLATFORM_BASE_URL", "http://dts-platform:8081")
    platform_service_token: str = os.environ.get("DTS_JUPYTERHUB_SERVICE_TOKEN", "")
    tls_certs_root: str = os.environ.get("DTS_NODE_TLS_DIR", "/etc/jupyterhub/node-certs")

    _endpoint = ""
    _node_code = ""
    _node_client = None

    def _resolve_tls_config(self, node_code: str):
        import docker

        if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]*", node_code):
            raise AllocationRejectedError("ALLOCATION_REJECTED: invalid node code")
        node_dir = os.path.join(self.tls_certs_root, node_code)
        ca = os.path.join(node_dir, "ca.pem")
        cert = os.path.join(node_dir, "cert.pem")
        key = os.path.join(node_dir, "key.pem")
        if not all(os.path.isfile(path) for path in (ca, cert, key)):
            raise AllocationRejectedError("NODE_UNREACHABLE: missing node mTLS certificates")
        return docker.tls.TLSConfig(client_cert=(cert, key), ca_cert=ca, verify=True)

    @property
    def client(self):
        # DockerSpawner 13 caches the first client on the class, shared across all nodes.
        import docker

        if self._node_client is None:
            target = urllib.parse.urlsplit(self._endpoint)
            if (target.scheme not in ("tcp", "https") or not target.hostname or target.port != 2376
                    or target.username is not None or target.path not in ("", "/") or target.query or target.fragment):
                raise AllocationRejectedError("NODE_UNREACHABLE: expected a Docker mTLS endpoint on 2376")
            self._node_client = docker.APIClient(
                base_url=self._endpoint, version="auto", tls=self._resolve_tls_config(self._node_code)
            )
        return self._node_client

    def get_state(self):
        state = super().get_state()
        if self._endpoint:
            state.update(dts_node_code=self._node_code, dts_endpoint=self._endpoint)
        return state

    def load_state(self, state):
        super().load_state(state)
        self._node_code = state.get("dts_node_code", "")
        self._endpoint = state.get("dts_endpoint", "")
        self._node_client = None

    def _prepare_workspace(self, root, username):
        # Bind mounts (not legacy binds) must already exist on shared storage. Docker
        # must not create a root-owned local directory when the storage is unavailable.
        from docker.types import Mount

        image = os.environ.get("IMAGE_DTS_JUPYTER_CPU")
        if not image:
            raise AllocationRejectedError("WORKSPACE_UNAVAILABLE: missing trusted workspace initializer image")
        client = self.client
        host = client.create_host_config(
            mounts=[
                Mount(target="/users", source=root + "/jupyter/users", type="bind"),
                Mount(target="/datasets", source=root + "/datasets", type="bind", read_only=True),
            ],
            network_mode="none", read_only=True, cap_drop=["ALL"], security_opt=["no-new-privileges"],
            mem_limit="128m", pids_limit=16,
        )
        init = client.create_container(
            image=image, user="1000:1000", host_config=host, labels={"dts.probe": "workspace"},
            entrypoint=["python3", "-B", "-c", WORKSPACE_INIT], command=[username],
        )["Id"]
        try:
            client.start(init)
            if client.wait(init, timeout=15)["StatusCode"] != 0:
                raise AllocationRejectedError("WORKSPACE_UNAVAILABLE: check shared storage and UID 1000 permissions")
        finally:
            client.remove_container(init, force=True, v=True)

    async def start(self):
        options = self.user_options or {}
        session_id = str(options.get("sessionId") or "").strip()
        node_code = str(options.get("nodeCode") or "").strip()
        profile_code = str(options.get("profileCode") or "").strip()
        username = self.user.name
        if not self.name or not node_code or not profile_code:
            raise AllocationRejectedError("ALLOCATION_REJECTED: a platform named server is required")

        verified = await asyncio.to_thread(
            verify_allocation_with_platform,
            self.platform_base_url, self.platform_service_token, session_id, username, node_code, profile_code,
        )
        if (verified.get("dockerEndpointRef") != node_code
                or (verified.get("env") or {}).get("DTS_SERVER_NAME") != self.name):
            raise AllocationRejectedError("ALLOCATION_REJECTED: wrong server or node")
        spec = build_container_spec(username, session_id, verified)
        self._endpoint = spec["docker_endpoint"] or ""
        self._node_code = node_code
        self._node_client = None
        await asyncio.to_thread(self._prepare_workspace, spec["shared_mount"], username)
        # Do not allow DockerSpawner's user_options.image to override the verified image.
        self.user_options = {}
        self.image = spec["image"]
        self.pull_policy = "never"
        self.remove = True
        self.port = 8888
        self.volumes = spec["volumes"]
        self.environment = spec["environment"]
        self.extra_create_kwargs = {"labels": spec["labels"]}
        self.extra_host_config = spec["host_config"]
        await super().start()
        return spec["node_data_ip"], spec["node_port"]

"""Multi-node Agent Spawner with mandatory dts-platform allocation verification.

No Kubernetes, Swarm, or exposed Docker 2376 mTLS is required. Every single-user server
launch is pre-allocated by dts-platform; this spawner verifies the allocation, then calls
the target node's lightweight dts-node-agent HTTP API (Bearer Token auth) to create,
poll, and remove the isolated Jupyter container.
"""

from __future__ import annotations

import asyncio
import ipaddress
import json
import os
import re
import urllib.error
import urllib.parse
import urllib.request
from typing import Any

try:
    from jupyterhub.spawner import Spawner
except ImportError:  # pragma: no cover - allows pure-python unit tests without jupyterhub installed

    class Spawner:  # type: ignore[no-redef]
        def __init__(self, *args, **kwargs):
            self.user = kwargs.get("user")
            self.name = kwargs.get("name", "")
            self.user_options = kwargs.get("user_options", {})
            self.port = 8888

        def get_env(self) -> dict[str, str]:
            return {}

        def get_args(self) -> list[str]:
            return []

        def get_state(self) -> dict[str, Any]:
            return {}

        def load_state(self, state: dict[str, Any]) -> None:
            return None


class AllocationRejectedError(RuntimeError):
    """Raised when dts-platform rejects a spawn attempt or agent launch fails."""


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


def fetch_node_agent_auth(
    platform_base_url: str,
    service_token: str,
    node_code: str,
    timeout_seconds: int = 8,
) -> tuple[str, str]:
    if not node_code or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}", node_code):
        raise AllocationRejectedError("ALLOCATION_REJECTED: invalid nodeCode")
    url = platform_base_url.rstrip("/") + f"/api/internal/notebooks/allocations/nodes/{urllib.parse.quote(node_code)}/agent"
    req = urllib.request.Request(
        url,
        method="GET",
        headers={
            "Accept": "application/json",
            "X-DTS-Service": "dts-jupyterhub",
            "X-DTS-Service-Token": service_token,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout_seconds) as resp:
            envelope = json.loads(resp.read().decode("utf-8"))
    except (urllib.error.HTTPError, OSError, ValueError) as exc:
        raise AllocationRejectedError(f"NODE_UNREACHABLE: failed to fetch node agent credentials: {exc}") from exc
    data = envelope.get("data") if isinstance(envelope, dict) and "data" in envelope else envelope
    if not isinstance(data, dict) or not data.get("agentUrl") or not data.get("agentToken"):
        raise AllocationRejectedError("NODE_UNREACHABLE: node agent credentials not configured")
    return str(data["agentUrl"]).rstrip("/"), str(data["agentToken"])


def _validate_devices(devices: list[str], indices: list[int]) -> None:
    if not indices and not devices:
        return
    if not devices:
        raise AllocationRejectedError("ALLOCATION_REJECTED: missing allocated accelerator devices")
    if len(set(devices)) != len(devices):
        raise AllocationRejectedError("ALLOCATION_REJECTED: duplicate accelerator devices")
    has_drm = any(d.startswith("/dev/dri/") or d == "/dev/kfd" for d in devices)
    has_nv = any(d.startswith("/dev/nvidia") for d in devices)
    if has_drm:
        expected = 2 * len(indices) + 1
        if (
            len(devices) != expected
            or "/dev/kfd" not in devices
            or sum(bool(re.fullmatch(r"/dev/dri/card[0-9]+", d)) for d in devices) != len(indices)
            or sum(bool(re.fullmatch(r"/dev/dri/renderD[0-9]+", d)) for d in devices) != len(indices)
        ):
            raise AllocationRejectedError("ALLOCATION_REJECTED: invalid allocated DRM/DCU devices")
    elif has_nv:
        for d in devices:
            if not re.fullmatch(r"(/dev/nvidia[0-9]+|/dev/nvidiactl|/dev/nvidia-uvm)", d):
                raise AllocationRejectedError("ALLOCATION_REJECTED: invalid allocated NVIDIA devices")
    else:
        raise AllocationRejectedError("ALLOCATION_REJECTED: unsupported device paths")


def build_container_spec(username: str, session_id: str, spec: dict[str, Any]) -> dict[str, Any]:
    """Builds authoritative node-agent workspace launch payload strictly from platform response."""
    image = spec.get("image")
    if not image:
        raise AllocationRejectedError("ALLOCATION_REJECTED: platform returned empty image")

    if not re.fullmatch(r"[\w@-][\w@.\-]*", username):
        raise AllocationRejectedError("ALLOCATION_REJECTED: invalid workspace owner")

    devices = list(spec.get("devices") or [])
    indices = list(spec.get("dcuIndices") or [])
    _validate_devices(devices, indices)

    cpu_limit = max(1, int(spec.get("cpuLimit") or 4))
    mem_gb = max(1, int(spec.get("memoryLimitGb") or 16))
    shm_gb = max(1, int(spec.get("shmSizeGb") or 8))
    node_port = spec.get("nodePort")
    node_data_ip = (spec.get("nodeDataIp") or "").strip()
    if (
        not isinstance(node_port, int)
        or not 1024 <= node_port <= 65535
        or not node_data_ip
        or ipaddress.ip_address(node_data_ip).is_unspecified
    ):
        raise AllocationRejectedError("ALLOCATION_REJECTED: missing or invalid node address")

    shared_mount = (spec.get("sharedMountPath") or "/mnt/dts-shared").rstrip("/")
    if not shared_mount.startswith("/") or os.path.normpath(shared_mount) != shared_mount or ":" in shared_mount:
        raise AllocationRejectedError("ALLOCATION_REJECTED: unsafe workspace root")
    debug_caps = spec.get("debugCapabilities") is True

    agent_url = (spec.get("agentUrl") or "").strip().rstrip("/")
    if agent_url:
        parsed = urllib.parse.urlsplit(agent_url)
        if parsed.scheme not in ("http", "https") or not parsed.hostname:
            raise AllocationRejectedError("NODE_UNREACHABLE: invalid node agentUrl")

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
        "sessionId": session_id,
        "username": username,
        "nodeCode": str(spec.get("dockerEndpointRef") or ""),
        "agentUrl": agent_url,
        "agentToken": str(spec.get("agentToken") or ""),
        "image": image,
        "cpuLimit": cpu_limit,
        "memoryLimitGb": mem_gb,
        "shmSizeGb": shm_gb,
        "debugCapabilities": debug_caps,
        "devices": devices,
        "nodeDataIp": node_data_ip,
        "nodePort": node_port,
        "sharedMountPath": shared_mount,
        "env": env,
    }


def call_node_agent(
    agent_url: str,
    agent_token: str,
    method: str,
    path: str,
    payload: dict[str, Any] | None = None,
    timeout_seconds: int = 30,
) -> dict[str, Any]:
    if not agent_url or not agent_token:
        raise AllocationRejectedError("NODE_UNREACHABLE: missing node agent URL or token")
    url = agent_url.rstrip("/") + path
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {
        "Authorization": f"Bearer {agent_token}",
        "Accept": "application/json",
    }
    if data is not None:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout_seconds) as resp:
            raw = resp.read().decode("utf-8")
            return json.loads(raw) if raw else {}
    except urllib.error.HTTPError as exc:
        body = ""
        try:
            body = exc.read().decode("utf-8", errors="replace")
        except Exception:
            pass
        raise AllocationRejectedError(f"NODE_AGENT_ERROR: HTTP {exc.code} {body[:200]}") from exc
    except (OSError, ValueError) as exc:
        raise AllocationRejectedError(f"NODE_UNREACHABLE: node agent call failed: {exc}") from exc


class DtsNodeAgentSpawner(Spawner):
    """Custom JupyterHub spawner delegating container lifecycle to remote dts-node-agent."""

    platform_base_url: str = os.environ.get("DTS_PLATFORM_BASE_URL", "http://dts-platform:8081")
    platform_service_token: str = os.environ.get("DTS_JUPYTERHUB_SERVICE_TOKEN", "")

    _session_id: str = ""
    _node_code: str = ""
    _agent_url: str = ""
    _agent_token: str = ""
    _container_id: str = ""

    def get_state(self) -> dict[str, Any]:
        state = super().get_state()
        if self._session_id:
            state.update(
                dts_session_id=self._session_id,
                dts_node_code=self._node_code,
                dts_agent_url=self._agent_url,
                dts_container_id=self._container_id,
            )
        return state

    def load_state(self, state: dict[str, Any]) -> None:
        super().load_state(state)
        self._session_id = str(state.get("dts_session_id") or "")
        self._node_code = str(state.get("dts_node_code") or "")
        self._agent_url = str(state.get("dts_agent_url") or "")
        self._container_id = str(state.get("dts_container_id") or "")
        self._agent_token = ""

    async def _ensure_agent_credentials(self) -> tuple[str, str]:
        if self._agent_url and self._agent_token:
            return self._agent_url, self._agent_token
        if not self._node_code:
            raise AllocationRejectedError("NODE_UNREACHABLE: missing node code in spawner state")
        url, token = await asyncio.to_thread(
            fetch_node_agent_auth,
            self.platform_base_url,
            self.platform_service_token,
            self._node_code,
        )
        self._agent_url = url
        self._agent_token = token
        return url, token

    async def start(self) -> tuple[str, int]:
        options = self.user_options or {}
        session_id = str(options.get("sessionId") or "").strip()
        node_code = str(options.get("nodeCode") or "").strip()
        profile_code = str(options.get("profileCode") or "").strip()
        username = self.user.name
        if not self.name or not node_code or not profile_code:
            raise AllocationRejectedError("ALLOCATION_REJECTED: a platform named server is required")

        verified = await asyncio.to_thread(
            verify_allocation_with_platform,
            self.platform_base_url,
            self.platform_service_token,
            session_id,
            username,
            node_code,
            profile_code,
        )
        if verified.get("dockerEndpointRef") != node_code or (verified.get("env") or {}).get("DTS_SERVER_NAME") != self.name:
            raise AllocationRejectedError("ALLOCATION_REJECTED: wrong server or node")

        spec = build_container_spec(username, session_id, verified)
        if not spec["agentUrl"] or not spec["agentToken"]:
            raise AllocationRejectedError("NODE_UNREACHABLE: target node has no configured agentUrl or agentToken")

        # Merge JupyterHub runtime environment (JUPYTERHUB_API_TOKEN, JUPYTERHUB_API_URL, etc.)
        merged_env = dict(self.get_env())
        merged_env.update(spec["env"])
        launch_payload = {
            "sessionId": session_id,
            "username": username,
            "nodeCode": node_code,
            "image": spec["image"],
            "cpuLimit": spec["cpuLimit"],
            "memoryLimitGb": spec["memoryLimitGb"],
            "shmSizeGb": spec["shmSizeGb"],
            "debugCapabilities": spec["debugCapabilities"],
            "devices": spec["devices"],
            "nodeDataIp": spec["nodeDataIp"],
            "nodePort": spec["nodePort"],
            "sharedMountPath": spec["sharedMountPath"],
            "env": merged_env,
        }
        cmd = list(self.get_args() or [])
        if cmd:
            launch_payload["cmd"] = ["jupyterhub-singleuser", "--ip=0.0.0.0", "--port=8888", *cmd]

        self.user_options = {}
        result = await asyncio.to_thread(
            call_node_agent,
            spec["agentUrl"],
            spec["agentToken"],
            "POST",
            "/api/v1/workspaces",
            launch_payload,
            60,
        )
        self._session_id = session_id
        self._node_code = node_code
        self._agent_url = spec["agentUrl"]
        self._agent_token = spec["agentToken"]
        self._container_id = str(result.get("containerId") or "")
        return spec["nodeDataIp"], spec["nodePort"]

    async def poll(self) -> int | None:
        if not self._session_id:
            return 0
        try:
            agent_url, agent_token = await self._ensure_agent_credentials()
            status = await asyncio.to_thread(
                call_node_agent,
                agent_url,
                agent_token,
                "GET",
                f"/api/v1/workspaces/{self._session_id}",
                None,
                10,
            )
            return None if status.get("running") is True else 0
        except AllocationRejectedError:
            return 0

    async def stop(self, now: bool = False) -> None:
        if not self._session_id:
            return
        agent_url, agent_token = await self._ensure_agent_credentials()
        await asyncio.to_thread(
            call_node_agent,
            agent_url,
            agent_token,
            "DELETE",
            f"/api/v1/workspaces/{self._session_id}",
            None,
            25,
        )


# Backward-compatible symbol alias for existing imports
DtsNodeDockerSpawner = DtsNodeAgentSpawner

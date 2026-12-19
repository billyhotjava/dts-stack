"""Unit tests for dts-node-agent hardware probing, auth, and controlled workspace launch."""

from __future__ import annotations

import json
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from tempfile import TemporaryDirectory

import agent


class FakeDockerClient(agent.LocalDockerClient):
    def __init__(self):
        super().__init__("/nonexistent")
        self.launched: list[dict] = []
        self.stopped: list[str] = []
        self.containers: list[dict] = [
            {
                "containerId": "abc123",
                "name": "/dts-nb-alice-1111",
                "state": "running",
                "status": "Up 2 minutes",
                "sessionIdLabel": "sess-1111",
                "usernameLabel": "alice",
                "nodeCodeLabel": "node-1",
                "managed": True,
            }
        ]

    def available(self) -> bool:
        return True

    def info(self) -> dict:
        return {"ServerVersion": "27.3.1", "NCPU": 16, "MemTotal": 64 * 1024**3, "OperatingSystem": "Ubuntu 24.04"}

    def list_managed_containers(self, session_id: str | None = None, include_stopped: bool = False) -> list[dict]:
        if session_id:
            return [c for c in self.containers if c["sessionIdLabel"] == session_id]
        return list(self.containers)

    def launch_workspace(self, spec: dict) -> dict:
        self.launched.append(spec)
        return {"containerId": "new-cid-001", "name": spec["containerName"], "status": "RUNNING"}

    def stop_workspace(self, session_id: str) -> dict:
        self.stopped.append(session_id)
        return {"stopped": True, "removed": 1}


class NodeAgentTests(unittest.TestCase):
    def test_parsers(self):
        cpu_txt = """
processor\t: 0
model name\t: Hygon C86 7491 32-core Processor
physical id\t: 0

processor\t: 1
model name\t: Hygon C86 7491 32-core Processor
physical id\t: 1
"""
        model, sockets, cores = agent.parse_cpuinfo(cpu_txt)
        self.assertEqual(model, "Hygon C86 7491 32-core Processor")
        self.assertEqual(sockets, 2)
        self.assertEqual(cores, 2)

        mem_gb = agent.parse_meminfo_gb("MemTotal:       131941395 kB\nMemFree: 1000 kB\n")
        self.assertEqual(mem_gb, 126)

        os_ver = agent.parse_os_release('NAME="Ubuntu"\nPRETTY_NAME="Ubuntu 24.04.1 LTS"\n')
        self.assertEqual(os_ver, "Ubuntu 24.04.1 LTS")

        nv_driver, nv_cards = agent.parse_nvidia_smi_csv(
            "0, NVIDIA L40S, 00000000:01:00.0, 550.54.15, 46068, 1200, 15, 42, 75.4\n"
        )
        self.assertEqual(nv_driver, "550.54.15")
        self.assertEqual(len(nv_cards), 1)
        self.assertEqual(nv_cards[0]["model"], "NVIDIA L40S")
        self.assertEqual(nv_cards[0]["vramTotalMb"], 46068)
        self.assertEqual(nv_cards[0]["vramUsedMb"], 1200)
        self.assertEqual(nv_cards[0]["powerWatts"], 75)

    def test_validate_workspace_rejects_unsafe_inputs(self):
        with self.assertRaises(ValueError):
            agent.validate_and_build_workspace_spec(
                {
                    "sessionId": "sess-0001",
                    "username": "alice",
                    "nodeCode": "node-1",
                    "image": "dts-jupyter-cpu:1.0.0",
                    "nodeDataIp": "10.0.0.1",
                    "nodePort": 30001,
                    "devices": ["/dev/dri"],
                }
            )
        with self.assertRaises(ValueError):
            agent.validate_and_build_workspace_spec(
                {
                    "sessionId": "sess-0001",
                    "username": "alice",
                    "nodeCode": "node-1",
                    "image": "evil:latest",
                    "nodeDataIp": "10.0.0.1",
                    "nodePort": 30001,
                },
                allowed_images={"dts-jupyter-cpu:1.0.0"},
            )

    def test_http_endpoints_and_token_auth(self):
        with TemporaryDirectory() as tmp:
            proc_dir = Path(tmp) / "proc"
            etc_dir = Path(tmp) / "etc"
            proc_dir.mkdir()
            etc_dir.mkdir()
            (proc_dir / "cpuinfo").write_text("processor : 0\nmodel name : Test CPU X\nphysical id : 0\n", encoding="utf-8")
            (proc_dir / "meminfo").write_text("MemTotal: 67108864 kB\n", encoding="utf-8")
            (etc_dir / "os-release").write_text('PRETTY_NAME="Test Linux 1.0"\n', encoding="utf-8")

            fake_docker = FakeDockerClient()
            cfg = agent.AgentConfig(
                token="secret-agent-token",
                docker_client=fake_docker,
                proc_root=str(proc_dir),
                sys_root=str(Path(tmp) / "sys"),
                etc_root=str(etc_dir),
                shared_mount_path=tmp,
            )
            server = agent.create_server("127.0.0.1", 0, cfg)
            port = server.server_address[1]
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                base = f"http://127.0.0.1:{port}"
                # healthz requires no auth
                with urllib.request.urlopen(f"{base}/healthz", timeout=3) as resp:
                    self.assertEqual(resp.status, 200)
                    self.assertEqual(json.loads(resp.read())["status"], "ok")

                # missing token -> 401
                with self.assertRaises(urllib.error.HTTPError) as ctx:
                    urllib.request.urlopen(f"{base}/api/v1/hardware", timeout=3)
                self.assertEqual(ctx.exception.code, 401)

                headers = {"Authorization": "Bearer secret-agent-token"}
                req = urllib.request.Request(f"{base}/api/v1/hardware", headers=headers)
                with urllib.request.urlopen(req, timeout=3) as resp:
                    hw = json.loads(resp.read())
                self.assertEqual(hw["cpuModel"], "Test CPU X")
                self.assertEqual(hw["memoryTotalGb"], 64)
                self.assertEqual(hw["osVersion"], "Test Linux 1.0")
                self.assertEqual(hw["dockerVersion"], "27.3.1")
                self.assertTrue(hw["sharedMountOk"])

                # containers list
                req = urllib.request.Request(f"{base}/api/v1/containers", headers=headers)
                with urllib.request.urlopen(req, timeout=3) as resp:
                    ctrs = json.loads(resp.read())["containers"]
                self.assertEqual(len(ctrs), 1)
                self.assertEqual(ctrs[0]["sessionIdLabel"], "sess-1111")

                # launch workspace
                body = json.dumps(
                    {
                        "sessionId": "sess-2222",
                        "username": "alice",
                        "nodeCode": "node-1",
                        "image": "dts-jupyter-cpu:1.0.0",
                        "cpuLimit": 4,
                        "memoryLimitGb": 16,
                        "shmSizeGb": 4,
                        "nodeDataIp": "127.0.0.1",
                        "nodePort": 30002,
                        "sharedMountPath": tmp,
                    }
                ).encode("utf-8")
                req = urllib.request.Request(
                    f"{base}/api/v1/workspaces",
                    data=body,
                    method="POST",
                    headers={**headers, "Content-Type": "application/json"},
                )
                with urllib.request.urlopen(req, timeout=3) as resp:
                    self.assertEqual(resp.status, 201)
                    launched = json.loads(resp.read())
                self.assertEqual(launched["containerId"], "new-cid-001")
                self.assertEqual(len(fake_docker.launched), 1)

                # delete workspace
                req = urllib.request.Request(f"{base}/api/v1/workspaces/sess-2222", method="DELETE", headers=headers)
                with urllib.request.urlopen(req, timeout=3) as resp:
                    self.assertEqual(resp.status, 200)
                self.assertEqual(fake_docker.stopped, ["sess-2222"])
            finally:
                server.shutdown()
                server.server_close()


if __name__ == "__main__":
    unittest.main()

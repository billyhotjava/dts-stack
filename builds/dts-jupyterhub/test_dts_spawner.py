"""Unit tests for DtsNodeDockerSpawner and DtsHeaderAuthenticator (F6/S2/T02-T03)."""

import asyncio
import http.server
import importlib.util
import os
import runpy
import tempfile
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock, patch
import json
import threading
import unittest

from dts_authenticator import DtsHeaderAuthenticator, validate_forward_auth_headers
from dts_spawner import (
    AllocationRejectedError,
    DtsNodeDockerSpawner,
    build_container_spec,
    verify_allocation_with_platform,
)


class _FakePlatformHandler(http.server.BaseHTTPRequestHandler):
    response_status = 200
    response_body = {}
    last_headers = {}
    last_payload = {}

    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length).decode("utf-8") if length else "{}"
        type(self).last_headers = dict(self.headers.items())
        type(self).last_payload = json.loads(body)
        self.send_response(type(self).response_status)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps(type(self).response_body).encode("utf-8"))

    def log_message(self, format, *args):
        return


class DtsSpawnerTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = http.server.HTTPServer(("127.0.0.1", 0), _FakePlatformHandler)
        cls.port = cls.server.server_address[1]
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def test_verify_allocation_success_and_headers(self):
        _FakePlatformHandler.response_status = 200
        _FakePlatformHandler.response_body = {
            "status": 200,
            "data": {
                "allowed": True,
                "dockerEndpointRef": "hygon-train-01",
                "dockerEndpoint": "tcp://10.100.0.11:2376",
                "nodeDataIp": "10.100.0.11",
                "nodePort": 30005,
                "image": "dts-jupyter-dcu:1.0.0",
                "cpuLimit": 16,
                "memoryLimitGb": 64,
                "shmSizeGb": 32,
                "debugCapabilities": False,
                "devices": ["/dev/kfd", "/dev/dri/card1", "/dev/dri/renderD129"],
                "dcuIndices": [0],
                "sharedMountPath": "/mnt/dts-shared",
                "env": {"HIP_VISIBLE_DEVICES": "0"},
                "idleTimeoutMinutes": 60,
            },
        }
        data = verify_allocation_with_platform(
            f"http://127.0.0.1:{self.port}",
            "token-32-chars-minimum-0123456789ab",
            "11111111-1111-1111-1111-111111111111",
            "alice",
            "hygon-train-01",
            "dcu-1",
        )
        self.assertTrue(data["allowed"])
        headers_lower = {k.lower(): v for k, v in _FakePlatformHandler.last_headers.items()}
        self.assertEqual(headers_lower.get("x-dts-service"), "dts-jupyterhub")
        spec = build_container_spec("alice", "11111111-1111-1111-1111-111111111111", data)
        self.assertEqual(spec["image"], "dts-jupyter-dcu:1.0.0")
        self.assertEqual(spec["host_config"]["ipc_mode"], "private")
        self.assertEqual(spec["host_config"]["shm_size"], "32g")
        self.assertEqual(
            spec["host_config"]["devices"],
            ["/dev/kfd:/dev/kfd:rwm", "/dev/dri/card1:/dev/dri/card1:rwm", "/dev/dri/renderD129:/dev/dri/renderD129:rwm"],
        )
        self.assertNotIn("cap_add", spec["host_config"])
        self.assertEqual(spec["labels"]["dts.session-id"], "11111111-1111-1111-1111-111111111111")
        self.assertIn("/mnt/dts-shared/jupyter/users/alice", spec["volumes"])

    def test_verify_allocation_rejected_blocks_bypass(self):
        _FakePlatformHandler.response_status = 200
        _FakePlatformHandler.response_body = {
            "status": 200,
            "data": {"allowed": False, "errorCode": "ALLOCATION_REJECTED", "message": "未在平台登记"},
        }
        with self.assertRaises(AllocationRejectedError) as ctx:
            verify_allocation_with_platform(
                f"http://127.0.0.1:{self.port}",
                "token-32-chars-minimum-0123456789ab",
                "22222222-2222-2222-2222-222222222222",
                "bob",
                "hygon-train-01",
                "dcu-1",
            )
        self.assertIn("ALLOCATION_REJECTED", str(ctx.exception))

    def test_broad_dri_device_is_forbidden(self):
        with self.assertRaises(AllocationRejectedError):
            build_container_spec(
                "alice",
                "1111",
                {"image": "dts-jupyter-dcu:1.0.0", "devices": ["/dev/kfd", "/dev/dri"]},
            )

    def test_header_authenticator_role_check(self):
        self.assertEqual(validate_forward_auth_headers("alice", "ROLE_DEPT_LEADER"), "alice")
        self.assertIsNone(validate_forward_auth_headers("alice", "ROLE_DATA_ENGINEER"))
        self.assertIsNone(validate_forward_auth_headers("../bob", "ROLE_ADMIN"))
        self.assertIsNone(validate_forward_auth_headers("guest", "ROLE_VIEWER"))
        self.assertIsNone(validate_forward_auth_headers("", "ROLE_ADMIN"))


    def test_untrusted_login(self):
        auth = DtsHeaderAuthenticator()
        handler = MagicMock()
        handler.request.headers = {}
        handler.request.connection.stream.socket.getpeername.return_value = ("127.0.0.1", 8000)
        self.assertIsNone(asyncio.run(auth.authenticate(handler, {"name": "bob"})))
        handler.request.headers = {"X-DTS-User": "Alice", "X-DTS-Roles": "ROLE_ADMIN"}
        self.assertEqual(asyncio.run(auth.authenticate(handler, {"name": "bob"})), "Alice")
        handler.request.connection.stream.socket.getpeername.return_value = ("10.0.0.1", 8081)
        self.assertIsNone(asyncio.run(auth.authenticate(handler, {})))


@unittest.skipUnless(importlib.util.find_spec("dockerspawner"), "requires the pinned Hub runtime")
class DtsHeaderAuthenticatorTests(unittest.TestCase):
    def test_hub_config(self):
        from traitlets.config import Config
        from jupyterhub.app import JupyterHub

        config = Config()
        with patch.dict(os.environ, {"DTS_JUPYTERHUB_API_TOKEN": "test-service-token",
                                     "DTS_JUPYTERHUB_CONNECT_HOST": "controller.internal",
                                     "DTS_JUPYTERHUB_API_PORT": "18081"}):
            runpy.run_path(str(Path(__file__).with_name("jupyterhub_config.py")), init_globals={"get_config": lambda: config})
        app = JupyterHub(config=config)
        self.assertEqual(app.base_url, "/jupyter/")
        self.assertTrue(app.authenticator_class().allow_all)
        self.assertEqual(config.Spawner.hub_connect_url, "http://controller.internal:18081")
        self.assertFalse(app.services[0].get("admin", False))
        self.assertIn("read:hub", app.load_roles[-1]["scopes"])
        self.assertTrue(app.db_url.startswith("sqlite:////var/lib/jupyterhub/"))

    def test_node_client_isolation(self):
        with tempfile.TemporaryDirectory() as cert_dir, patch("docker.APIClient") as api:
            api.side_effect = [object(), object(), object()]
            nodes = []
            for index in (1, 2):
                spawner = DtsNodeDockerSpawner()
                spawner.tls_certs_root = cert_dir
                spawner._node_code = f"node-{index}"
                spawner._endpoint = f"tcp://node-{index}:2376"
                with self.assertRaises(AllocationRejectedError):
                    _ = spawner.client
                root = Path(cert_dir, spawner._node_code)
                root.mkdir()
                for name in ("ca.pem", "cert.pem", "key.pem"):
                    (root / name).touch()
                nodes.append(spawner)
            self.assertIsNot(nodes[0].client, nodes[1].client)
            self.assertEqual(api.call_count, 2)
            self.assertIs(nodes[1].client, nodes[1].client)
            restored = DtsNodeDockerSpawner(user=SimpleNamespace(name="alice"), orm_spawner=SimpleNamespace(name="dts-a", server=None))
            restored.tls_certs_root = cert_dir
            restored.load_state(nodes[1].get_state())
            _ = restored.client
            self.assertEqual(api.call_args.kwargs["base_url"], "tcp://node-2:2376")
            self.assertTrue(api.call_args.kwargs["tls"].verify)

    def test_workspace_initializer(self):
        spawner = DtsNodeDockerSpawner()
        client = spawner._node_client = MagicMock()
        client.create_container.return_value = {"Id": "temporary"}
        client.wait.return_value = {"StatusCode": 1}
        with patch.dict(os.environ, {"IMAGE_DTS_JUPYTER_CPU": "trusted"}):
            with self.assertRaises(AllocationRejectedError):
                spawner._prepare_workspace("/mnt/shared", "alice")
        client.remove_container.assert_called_once_with("temporary", force=True, v=True)
        self.assertEqual(client.create_container.call_args.kwargs["user"], "1000:1000")
        self.assertEqual(client.create_host_config.call_args.kwargs["network_mode"], "none")
        self.assertEqual(client.create_host_config.call_args.kwargs["mounts"][0]["Source"], "/mnt/shared/jupyter/users")

    def test_spawner_binds_session(self):
        user = SimpleNamespace(name="alice")
        spawner = DtsNodeDockerSpawner(user=user, orm_spawner=SimpleNamespace(name="dts-a", server=None))
        spawner.user_options = {"sessionId": "sess", "image": "untrusted", "nodeCode": "node-a", "profileCode": "cpu"}
        verified = {"dockerEndpointRef": "node-a", "dockerEndpoint": "tcp://node-a:2376",
                    "image": "approved", "nodeDataIp": "10.0.0.1", "nodePort": 30001,
                    "env": {"DTS_SERVER_NAME": "dts-b"}}
        with patch("dts_spawner.verify_allocation_with_platform", return_value=verified), \
             patch.object(spawner, "_prepare_workspace") as prepare, \
             patch("dts_spawner.DockerSpawner.start", new_callable=AsyncMock) as launch:
            with self.assertRaises(AllocationRejectedError):
                asyncio.run(spawner.start())
            launch.assert_not_called()
            verified["env"]["DTS_SERVER_NAME"] = "dts-a"
            self.assertEqual(asyncio.run(spawner.start()), ("10.0.0.1", 30001))
            prepare.assert_called_once_with("/mnt/dts-shared", "alice")
            self.assertEqual(spawner.image, "approved")
            self.assertNotIn("image", spawner.user_options)
            self.assertTrue(spawner.remove)
            self.assertEqual(spawner.extra_host_config["port_bindings"][8888], ("10.0.0.1", 30001))


if __name__ == "__main__":
    unittest.main()

"""Unit tests for DtsNodeAgentSpawner and DtsHeaderAuthenticator."""

import asyncio
import http.server
import json
import threading
import unittest
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

from dts_authenticator import DtsHeaderAuthenticator, validate_forward_auth_headers
from dts_spawner import (
    AllocationRejectedError,
    DtsNodeAgentSpawner,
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

    def test_verify_allocation_success_and_agent_spec(self):
        _FakePlatformHandler.response_status = 200
        _FakePlatformHandler.response_body = {
            "status": 200,
            "data": {
                "allowed": True,
                "dockerEndpointRef": "train-01",
                "agentUrl": "http://10.100.0.11:9108",
                "agentToken": "agent-secret-token",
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
            "train-01",
            "dcu-1",
        )
        self.assertTrue(data["allowed"])
        headers_lower = {k.lower(): v for k, v in _FakePlatformHandler.last_headers.items()}
        self.assertEqual(headers_lower.get("x-dts-service"), "dts-jupyterhub")
        spec = build_container_spec("alice", "11111111-1111-1111-1111-111111111111", data)
        self.assertEqual(spec["image"], "dts-jupyter-dcu:1.0.0")
        self.assertEqual(spec["agentUrl"], "http://10.100.0.11:9108")
        self.assertEqual(spec["devices"], ["/dev/kfd", "/dev/dri/card1", "/dev/dri/renderD129"])
        self.assertEqual(spec["shmSizeGb"], 32)
        self.assertFalse(spec["debugCapabilities"])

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
                "train-01",
                "dcu-1",
            )
        self.assertIn("ALLOCATION_REJECTED", str(ctx.exception))

    def test_broad_dri_device_is_forbidden(self):
        with self.assertRaises(AllocationRejectedError):
            build_container_spec(
                "alice",
                "1111",
                {
                    "image": "dts-jupyter-dcu:1.0.0",
                    "devices": ["/dev/kfd", "/dev/dri"],
                    "dcuIndices": [0],
                    "nodeDataIp": "10.0.0.1",
                    "nodePort": 30001,
                },
            )

    def test_spawner_start_poll_stop_via_agent(self):
        spawner = DtsNodeAgentSpawner(user=SimpleNamespace(name="alice"), name="dts-a")
        spawner.user_options = {"sessionId": "sess-0001", "nodeCode": "node-a", "profileCode": "cpu"}
        verified = {
            "dockerEndpointRef": "node-a",
            "agentUrl": "http://10.0.0.1:9108",
            "agentToken": "tok-1",
            "image": "dts-jupyter-cpu:1.0.0",
            "nodeDataIp": "10.0.0.1",
            "nodePort": 30001,
            "env": {"DTS_SERVER_NAME": "dts-a"},
        }
        with patch("dts_spawner.verify_allocation_with_platform", return_value=verified), \
             patch("dts_spawner.call_node_agent", side_effect=[
                 {"containerId": "cid-1", "status": "RUNNING"},
                 {"exists": True, "running": True},
                 {"stopped": True, "removed": 1},
             ]) as agent_call:
            ip, port = asyncio.run(spawner.start())
            self.assertEqual((ip, port), ("10.0.0.1", 30001))
            self.assertEqual(spawner._container_id, "cid-1")
            self.assertIsNone(asyncio.run(spawner.poll()))
            asyncio.run(spawner.stop())
            self.assertEqual(agent_call.call_count, 3)
            # Token must not be persisted in JupyterHub state DB
            state = spawner.get_state()
            self.assertNotIn("agent_token", json.dumps(state))
            self.assertNotIn("tok-1", json.dumps(state))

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


if __name__ == "__main__":
    unittest.main()

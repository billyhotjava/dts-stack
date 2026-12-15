"""Unit tests for DtsNodeDockerSpawner and DtsHeaderAuthenticator (F6/S2/T02-T03)."""

import http.server
import json
import threading
import unittest

from dts_authenticator import validate_forward_auth_headers
from dts_spawner import (
    AllocationRejectedError,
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
        self.assertEqual(validate_forward_auth_headers("alice", "ROLE_DATA_ENGINEER"), "alice")
        self.assertIsNone(validate_forward_auth_headers("guest", "ROLE_VIEWER"))
        self.assertIsNone(validate_forward_auth_headers("", "ROLE_ADMIN"))


if __name__ == "__main__":
    unittest.main()

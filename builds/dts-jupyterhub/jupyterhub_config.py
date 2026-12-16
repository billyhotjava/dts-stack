"""JupyterHub configuration for DTS multi-node Hygon Docker deployment (F6/S2/T02 & T03)."""

import os
import sys

sys.path.insert(0, "/etc/jupyterhub")

from dts_authenticator import DtsHeaderAuthenticator
from dts_spawner import DtsNodeDockerSpawner

c = get_config()  # noqa: F821

base_url = os.environ.get("DTS_JUPYTER_BASE_URL", "/jupyter")
c.JupyterHub.bind_url = "http://0.0.0.0:8000" + base_url.rstrip("/") + "/"
c.JupyterHub.hub_bind_url = "http://0.0.0.0:8081"
c.JupyterHub.hub_connect_ip = "127.0.0.1"  # embedded proxy and culler
c.JupyterHub.db_url = "sqlite:////var/lib/jupyterhub/jupyterhub.sqlite"
c.JupyterHub.cookie_secret_file = "/var/lib/jupyterhub/jupyterhub_cookie_secret"

# Only single-user containers need a route back to the management host.
callback_host = os.environ.get("DTS_JUPYTERHUB_CONNECT_HOST", "").strip()
callback_port = int(os.environ.get("DTS_JUPYTERHUB_API_PORT", "18081"))
c.Spawner.hub_connect_url = f"http://{callback_host}:{callback_port}" if callback_host else "http://dts-jupyterhub:8081"

# Same-origin iframe support (F6/S2/T03)
c.JupyterHub.tornado_settings = {
    "headers": {
        "Content-Security-Policy": "frame-ancestors 'self'",
    }
}

# Named servers required for cross-node switching without destroying original session prematurely
c.JupyterHub.allow_named_servers = True
c.JupyterHub.named_server_limit_per_user = int(os.environ.get("DTS_JUPYTER_MAX_SERVERS_PER_USER", "3"))

# Disable self-service spawn on Hub UI; launches must go through dts-platform allocation authority
c.JupyterHub.redirect_to_server = False
c.Spawner.start_timeout = int(os.environ.get("DTS_JUPYTER_START_TIMEOUT", "180"))
c.Spawner.http_timeout = int(os.environ.get("DTS_JUPYTER_HTTP_TIMEOUT", "120"))
c.Spawner.default_url = "/lab"

c.JupyterHub.authenticator_class = DtsHeaderAuthenticator
c.JupyterHub.spawner_class = DtsNodeDockerSpawner

# Platform internal service token for managing user servers & reading Contents API on archive
platform_api_token = os.environ.get("DTS_JUPYTERHUB_API_TOKEN", "")
c.JupyterHub.services = []
if platform_api_token:
    c.JupyterHub.services.append(
        {
            "name": "dts-platform",
            "api_token": platform_api_token,
        }
    )

# Idle culler service (platform reconciles allocations after cull)
idle_timeout_seconds = int(os.environ.get("DTS_JUPYTER_IDLE_TIMEOUT_SECONDS", "3600"))
c.JupyterHub.services.append(
    {
        "name": "jupyterhub-idle-culler",
        "command": [
            sys.executable,
            "-m",
            "jupyterhub_idle_culler",
            f"--timeout={idle_timeout_seconds}",
            "--cull-every=300",
            "--remove-named-servers=true",
        ],
    }
)
c.JupyterHub.load_roles = [
    {
        "name": "jupyterhub-idle-culler-role",
        "scopes": ["list:users", "read:users:activity", "read:servers", "delete:servers"],
        "services": ["jupyterhub-idle-culler"],
    },
]
if platform_api_token:
    c.JupyterHub.load_roles.append({
        "name": "dts-platform-service-role",
        "scopes": ["admin:users", "servers", "access:servers", "read:hub"],
        "services": ["dts-platform"],
    })

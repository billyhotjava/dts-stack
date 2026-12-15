"""Shared Jupyter Server configuration for DTS CPU & DCU offline images (F6/S2/T01)."""

c = get_config()  # noqa: F821

c.ServerApp.ip = "0.0.0.0"
c.ServerApp.port = 8888
c.ServerApp.open_browser = False
c.ServerApp.root_dir = "/home/jovyan"
c.ServerApp.default_url = "/lab"
c.ServerApp.allow_origin = ""
c.ServerApp.tornado_settings = {
    "headers": {
        "Content-Security-Policy": "frame-ancestors 'self'",
    }
}
# Disable extension manager network access in offline environments
c.LabApp.extension_manager = "readonly"

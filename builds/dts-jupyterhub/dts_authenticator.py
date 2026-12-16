"""Trusted forward-auth header authenticator for DTS JupyterHub (F6/S2/T03)."""

from __future__ import annotations

import os
import re
from typing import Iterable, Optional

try:
    from jupyterhub.auth import Authenticator
    from jupyterhub.handlers import BaseHandler
except ImportError:  # pragma: no cover

    class Authenticator:  # type: ignore[no-redef]
        pass

    class BaseHandler:  # type: ignore[no-redef]
        pass


DEFAULT_ALLOWED_ROLES = {
    "ROLE_ADMIN",
    "ROLE_OP_ADMIN",
    "ROLE_INST_LEADER",
    "ROLE_DEPT_LEADER",
    "ROLE_INST_DATA_OWNER",
    "ROLE_DEPT_DATA_OWNER",
}


def parse_allowed_roles(raw: Optional[str] = None) -> set[str]:
    source = raw if raw is not None else os.environ.get("DTS_JUPYTER_ALLOWED_ROLES", "")
    parsed = {item.strip().upper() for item in source.split(",") if item.strip()}
    return parsed or set(DEFAULT_ALLOWED_ROLES)


def validate_forward_auth_headers(
    user_header: Optional[str],
    roles_header: Optional[str],
    allowed_roles: Optional[Iterable[str]] = None,
) -> Optional[str]:
    username = (user_header or "").strip()
    if not re.fullmatch(r"[\w@-][\w@.\-]*", username):
        return None
    permitted = {r.strip().upper() for r in (allowed_roles or parse_allowed_roles()) if r.strip()}
    user_roles = {r.strip().upper() for r in (roles_header or "").split(",") if r.strip()}
    if not user_roles.intersection(permitted):
        return None
    return username


class _DtsHeaderLoginHandler(BaseHandler):
    async def get(self):
        user = await self.login_user()
        if user is None:
            self.set_status(403)
            self.finish("当前账号无权访问交互式开发工作台")
            return
        self.redirect(self.get_next_url(user))


class DtsHeaderAuthenticator(Authenticator):
    """Authenticates requests exclusively via Traefik platform-forward-auth headers."""

    auto_login = True
    allow_all = True  # authenticate already enforces the platform role allowlist

    def normalize_username(self, username):
        # Keep the exact platform principal, including case, in the shared storage path.
        return username

    def get_handlers(self, app):
        return [(r"/login", _DtsHeaderLoginHandler)]

    async def authenticate(self, handler, data=None):
        # Only the local configurable-http-proxy can relay Traefik login headers.
        # Requests from the private single-user API port must use Hub tokens.
        peer = handler.request.connection.stream.socket.getpeername()[0]
        if peer not in ("127.0.0.1", "::1", "::ffff:127.0.0.1"):
            return None
        return validate_forward_auth_headers(
            handler.request.headers.get("X-DTS-User"),
            handler.request.headers.get("X-DTS-Roles"),
        )

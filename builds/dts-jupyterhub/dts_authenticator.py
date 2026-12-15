"""Trusted forward-auth header authenticator for DTS JupyterHub (F6/S2/T03)."""

from __future__ import annotations

import os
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
    "ROLE_DATA_ENGINEER",
    "ROLE_DATA_ARCHITECT",
    "ROLE_CATALOG_ADMIN",
    "ROLE_DATA_STEWARD",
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
    if not username:
        return None
    permitted = {r.strip().upper() for r in (allowed_roles or parse_allowed_roles()) if r.strip()}
    user_roles = {r.strip().upper() for r in (roles_header or "").split(",") if r.strip()}
    if not user_roles.intersection(permitted):
        return None
    return username


class _DtsHeaderLoginHandler(BaseHandler):
    async def get(self):
        username = validate_forward_auth_headers(
            self.request.headers.get("X-DTS-User"),
            self.request.headers.get("X-DTS-Roles"),
        )
        if not username:
            self.set_status(403)
            self.finish("当前账号无权访问交互式开发工作台")
            return
        user = await self.auth_to_user({"name": username})
        self.set_login_cookie(user)
        next_url = self.get_next_url(user)
        self.redirect(next_url)


class DtsHeaderAuthenticator(Authenticator):
    """Authenticates requests exclusively via Traefik platform-forward-auth headers."""

    auto_login = True

    def get_handlers(self, app):
        return [(r"/login", _DtsHeaderLoginHandler)]

    async def authenticate(self, handler, data=None):
        if isinstance(data, dict) and data.get("name"):
            return data["name"]
        return validate_forward_auth_headers(
            handler.request.headers.get("X-DTS-User"),
            handler.request.headers.get("X-DTS-Roles"),
        )

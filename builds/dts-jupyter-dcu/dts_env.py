"""Lightweight environment helper for DTS notebooks (ADR-10 future governance hook)."""

from __future__ import annotations

import os
from urllib.parse import quote_plus


def get_pg_sqlalchemy_url(database: str | None = None) -> str:
    host = os.environ.get("DTS_PG_HOST", "dts-pg")
    port = os.environ.get("DTS_PG_PORT", "5432")
    db = database or os.environ.get("DTS_PG_DATABASE", "biadmin")
    user = os.environ.get("DTS_PG_USER", "")
    pwd = os.environ.get("DTS_PG_PASSWORD", "")
    if not user:
        raise RuntimeError("未注入 DTS_PG_USER 环境变量，请联系管理员核对工作台配置")
    return f"postgresql+psycopg://{quote_plus(user)}:{quote_plus(pwd)}@{host}:{port}/{db}"


def workspace_dir() -> str:
    return os.environ.get("DTS_WORK_DIR", "/home/jovyan/work")


def datasets_dir() -> str:
    return os.environ.get("DTS_DATASETS_DIR", "/home/jovyan/datasets")

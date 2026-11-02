"""Model packages carry platform macros only as byte-identical copies and never reuse a platform macro name.

The platform runtime owns its macros and hooks: its dbt_project.yml runs ensure_date_helpers, and dts-platform
copies the deployed workspace macros into every build. A package keeps exact copies so its own isolated dbt build
works; a business macro with a platform name would instead replace or duplicate the platform one inside every
platform build that includes the package.
"""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import hashlib
import re
from pathlib import Path

REPO = _ASSET_REPO
PLATFORM_MACROS = REPO / "services/dts-dbt/macros"
# dts-platform writes these into the deployed workspace when they are missing (DbtConfigService), so the
# repository does not track them; packages still must not define them.
RUNTIME_GENERATED = {"parse_date_safe", "dts_unique_combination"}
DEFINITION = re.compile(r"\{%-?\s*(?:macro|materialization|test)\s+([A-Za-z_][A-Za-z0-9_]*)")
DEPENDENCY_DECLARATIONS = ("packages.yml", "dependencies.yml", "dbt_packages")


def platform_names() -> set[str]:
    names = set(RUNTIME_GENERATED)
    for path in PLATFORM_MACROS.rglob("*.sql"):
        names.update(DEFINITION.findall(path.read_text(encoding="utf-8")))
    return names


def check(project: Path) -> dict[str, str]:
    """Return {relative path: sha256} of the platform copies a package carries; raise on drift or shadowing."""
    reserved = platform_names()
    copies = {}
    for directory in ("macros", "tests"):
        for path in sorted((project / directory).rglob("*.sql")):
            relative = path.relative_to(project).as_posix()
            data = path.read_bytes()
            twin = PLATFORM_MACROS / path.relative_to(project / "macros") if directory == "macros" else None
            if twin is not None and twin.is_file():
                if twin.read_bytes() != data:
                    raise ValueError("Platform macro copy differs from services/dts-dbt/macros: " + relative)
                copies[relative] = hashlib.sha256(data).hexdigest()
                continue
            shadowed = sorted(reserved & set(DEFINITION.findall(data.decode("utf-8"))))
            if shadowed:
                raise ValueError(relative + " redefines platform macro(s) " + ", ".join(shadowed) + "; use a business prefix")
    present = [name for name in DEPENDENCY_DECLARATIONS if (project / name).exists()]
    if present:
        raise ValueError("Integrated packages declare no dbt package dependencies: " + ", ".join(present))
    return copies

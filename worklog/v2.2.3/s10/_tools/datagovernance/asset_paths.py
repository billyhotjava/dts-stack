"""Locations shared by the governance preparation and validation tools."""
from pathlib import Path

REPO = next(p for p in Path(__file__).resolve().parents if (p / "imgversion.conf").is_file())
TOOLS = Path(__file__).resolve().parent
ASSETS = REPO / "worklog/v2.2.3/s10/datagovernance"
LEGACY = TOOLS / "legacy-inputs"
DELIVERY = ASSETS / "06-delivery"

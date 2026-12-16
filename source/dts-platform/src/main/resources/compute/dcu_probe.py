"""Read-only inventory for the offline DTK image. Never derive a device path from a DCU index."""

import json
import re
import subprocess
import sys
from pathlib import Path


def read_device_mapping(drm_root):
    cards = {}
    for card in drm_root.glob("card*"):
        if not re.fullmatch("card[0-9]+", card.name):
            continue
        pci = (card / "device").resolve()
        vram = pci / "mem_info_vram_total"
        if not vram.is_file():
            continue
        render = [dev for dev in (pci / "drm").glob("renderD*") if re.fullmatch("renderD[0-9]+", dev.name)]
        if len(render) != 1:
            raise ValueError("missing or ambiguous DRM render device")
        model = pci / "product_name"
        numa = pci / "numa_node"
        cards[pci.name.lower()] = {
            "busId": pci.name.lower(),
            "cardDevice": "/dev/dri/" + card.name,
            "renderDevice": "/dev/dri/" + render[0].name,
            "model": model.read_text().strip() if model.is_file() else None,
            "vramTotalMb": int(vram.read_text()) // (1024 * 1024),
            "topologyGroup": numa.read_text().strip() if numa.is_file() else None,
        }
    return cards


def read_inventory(cards, report):
    result = []
    for key, metrics in report.items():
        matched = re.fullmatch(r"(?:card|dcu|gpu)[ _-]?([0-9]+)", key, re.IGNORECASE)
        if not matched or not isinstance(metrics, dict):
            continue
        buses = [str(v).lower().strip() for k, v in metrics.items() if "bus" in k.lower()]
        if len(buses) != 1 or buses[0] not in cards:
            raise ValueError("hy-smi PCI bus missing or inconsistent with DRM")
        card = cards[buses[0]]
        if not card["model"]:
            card["model"] = next((str(v) for k, v in metrics.items() if "model" in k.lower()), None)
        result.append(dict(card, deviceIndex=int(matched[1]), healthStatus="HEALTHY"))
    if not result:
        raise ValueError("hy-smi returned no mapped cards")
    return result


if __name__ == "__main__":
    devices = read_device_mapping(Path("/sys/class/drm"))
    if sys.argv[1] == "mapping":
        print(json.dumps(list(devices.values())))
    elif sys.argv[1] == "inventory":
        output = subprocess.run(
            ["hy-smi", "--showbus", "--json"], check=True, timeout=6, capture_output=True, text=True
        )
        print(json.dumps(read_inventory(devices, json.loads(output.stdout))))

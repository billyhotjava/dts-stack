"""Exercise the DCU inventory program against a synthetic DRM tree only."""

from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "main/resources/compute"))
from dcu_probe import read_device_mapping, read_inventory


class DcuProbeScriptTests(unittest.TestCase):
    def test_measured_paths(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            drm = root / "drm"
            (drm / "card5").mkdir(parents=True)
            pci = root / "0000:81:00.0"
            (pci / "drm" / "renderD133").mkdir(parents=True)
            (pci / "mem_info_vram_total").write_text(str(64 * 1024 ** 3))
            (pci / "product_name").write_text("BW100")
            (drm / "card5" / "device").symlink_to(pci)
            mapping = read_device_mapping(drm)
            result = read_inventory(mapping, {"card0": {"PCI Bus": "0000:81:00.0"}})
            self.assertEqual(result[0]["deviceIndex"], 0)
            self.assertEqual(result[0]["cardDevice"], "/dev/dri/card5")
            self.assertEqual(result[0]["renderDevice"], "/dev/dri/renderD133")
            self.assertEqual(result[0]["vramTotalMb"], 65536)

    def test_no_implicit_ordinal(self):
        with self.assertRaises(ValueError):
            read_inventory({}, {"card0": {"PCI Bus": "0000:01:00.0"}})

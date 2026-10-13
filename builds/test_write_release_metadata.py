import hashlib
import importlib.util
import io
import json
import tarfile
import tempfile
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("release_metadata", Path(__file__).with_name("write-release-metadata.py"))
metadata = importlib.util.module_from_spec(spec)
spec.loader.exec_module(metadata)


class ReleaseMetadataTest(unittest.TestCase):
    def test_native_release_rejects_wrong_arch_revision_and_duplicate_tags(self):
        for architecture, revision, copies, error in (
            ("amd64", "a" * 40, 1, "Wrong image platform"),
            ("arm64", "b" * 40, 1, "source revision mismatch"),
            ("arm64", "a" * 40, 2, "Duplicate image tag"),
        ):
            with self.subTest(error=error), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                (root / "images").mkdir()
                config = json.dumps({"architecture": architecture, "os": "linux", "config": {"Labels": {"org.opencontainers.image.revision": revision}}}).encode()
                manifest = json.dumps([{"Config": "config.json", "RepoTags": ["dts-platform:2.2.3-test"], "Layers": []}]).encode()
                for number in range(copies):
                    with tarfile.open(root / "images" / (str(number) + ".tar"), "w") as archive:
                        for name, raw in (("config.json", config), ("manifest.json", manifest)):
                            entry = tarfile.TarInfo(name)
                            entry.size = len(raw)
                            archive.addfile(entry, io.BytesIO(raw))
                with self.assertRaisesRegex(ValueError, error):
                    metadata.write_metadata(root, "extra", "a" * 40, "arm64")

    def test_archive_identity_and_lite_upgrader_checksums_match_actual_bytes(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "images").mkdir()
            (root / "dts-stack").mkdir()
            (root / "dts-stack" / "imgversion.conf").write_text("IMAGE_DTS_PLATFORM=dts-platform:s104-test\n")
            (root / "dts-stack" / ".env").write_text("IMAGE_DTS_PLATFORM=dts-platform:old\nIMAGE_POSTGRES=private/postgres:site\nSITE_SETTING=preserved\n")
            config = json.dumps({"architecture": "amd64", "os": "linux", "config": {"Labels": {"org.opencontainers.image.revision": "a" * 40}}}).encode()
            image_id = hashlib.sha256(config).hexdigest()
            archive_path = root / "images" / "platform.tar"
            with tarfile.open(archive_path, "w") as archive:
                content = {image_id + ".json": config, "manifest.json": json.dumps([{"Config": image_id + ".json", "RepoTags": ["dts-platform:s104-test"], "Layers": []}]).encode()}
                for name, data in content.items():
                    entry = tarfile.TarInfo(name)
                    entry.size = len(data)
                    archive.addfile(entry, io.BytesIO(data))
            metadata.write_metadata(root, "misc", "a" * 40)
            manifest = json.loads((root / "misc" / "release-manifest.json").read_text())
            self.assertEqual(manifest["images"][0]["images"][0]["imageId"], "sha256:" + image_id)
            self.assertEqual(manifest["sourceCommit"], "a" * 40)
            self.assertEqual((root / "dts-stack" / ".env").read_text(), "IMAGE_DTS_PLATFORM=dts-platform:s104-test\nIMAGE_POSTGRES=private/postgres:site\nSITE_SETTING=preserved\n")
            digest, filename = (root / "misc" / "checksums.txt").read_text().strip().split("  ")
            self.assertEqual(digest, metadata.sha256(root / "images" / filename))
            for line in (root / "misc" / "files-checksums.txt").read_text().splitlines():
                digest, filename = line.split("  ")
                self.assertEqual(digest, metadata.sha256(root / filename))

    def test_shipped_dts_images_must_use_declared_tags(self):
        # imgversion.conf fixes the release tags; upgrades only replace images, so a
        # DTS image tagged differently (for example with a build timestamp) is rejected.
        for shipped_tag, error in (("dts-admin:2.2.3-20260101000000", "not declared"), ("dts-admin:2.2.3-local", None)):
            with self.subTest(shipped_tag=shipped_tag), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                (root / "images").mkdir()
                (root / "dts-stack").mkdir()
                (root / "dts-stack" / "imgversion.conf").write_text(
                    "DTS_PRODUCT_VERSION=2.2.3\nIMAGE_DTS_ADMIN=dts-admin:2.2.3-local\nIMAGE_POSTGRES=postgres:17.6\n")
                config = json.dumps({"architecture": "arm64", "os": "linux", "config": {"Labels": {"org.opencontainers.image.revision": "a" * 40}}}).encode()
                manifest = json.dumps([{"Config": "config.json", "RepoTags": [shipped_tag], "Layers": []}]).encode()
                with tarfile.open(root / "images" / "admin.tar", "w") as archive:
                    for name, raw in (("config.json", config), ("manifest.json", manifest)):
                        entry = tarfile.TarInfo(name)
                        entry.size = len(raw)
                        archive.addfile(entry, io.BytesIO(raw))
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        metadata.write_metadata(root, "extra", "a" * 40, "arm64")
                else:
                    metadata.write_metadata(root, "extra", "a" * 40, "arm64")
                    self.assertEqual((root / "dts-stack" / "imgversion.conf").read_text(),
                                     "DTS_PRODUCT_VERSION=2.2.3\nIMAGE_DTS_ADMIN=dts-admin:2.2.3-local\nIMAGE_POSTGRES=postgres:17.6\n")

    def test_undeclared_image_uses_compose_default_tag(self):
        # imgversion.conf does not declare an optional image; the deployment
        # resolves ${IMAGE_DTS_OPTIONAL:-dts-optional:1.0.0}, so that tag is accepted.
        for shipped_tag, error in (("dts-optional:local", "not declared"), ("dts-optional:1.0.0", None)):
            with self.subTest(shipped_tag=shipped_tag), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                (root / "images").mkdir()
                (root / "dts-stack").mkdir()
                (root / "dts-stack" / "imgversion.conf").write_text("IMAGE_DTS_ADMIN=dts-admin:1.0.0\n")
                (root / "dts-stack" / "docker-compose.legacy.yml").write_text(
                    "services:\n  dts-optional:\n    image: ${IMAGE_DTS_OPTIONAL:-dts-optional:1.0.0}\n"
                    "  dts-admin:\n    image: ${IMAGE_DTS_ADMIN:-dts-admin:other}\n")
                config = json.dumps({"architecture": "arm64", "os": "linux", "config": {"Labels": {"org.opencontainers.image.revision": "a" * 40}}}).encode()
                manifest = json.dumps([{"Config": "config.json", "RepoTags": [shipped_tag], "Layers": []}]).encode()
                with tarfile.open(root / "images" / "optional.tar", "w") as archive:
                    for name, raw in (("config.json", config), ("manifest.json", manifest)):
                        entry = tarfile.TarInfo(name)
                        entry.size = len(raw)
                        archive.addfile(entry, io.BytesIO(raw))
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        metadata.write_metadata(root, "extra", "a" * 40, "arm64")
                else:
                    metadata.write_metadata(root, "extra", "a" * 40, "arm64")

    def test_explicit_no_images_does_not_emit_empty_rejected_checksum_file(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            metadata.write_metadata(root, "extra", "b" * 40)
            self.assertFalse((root / "extra" / "checksums.txt").exists())
            self.assertFalse(json.loads((root / "extra" / "release-manifest.json").read_text())["imagesIncluded"])


if __name__ == "__main__":
    unittest.main()

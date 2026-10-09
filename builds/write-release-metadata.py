#!/usr/bin/env python3
"""Create verifiable metadata from the actual offline package, without Docker access."""

import argparse
import hashlib
import json
import re
import tarfile
from datetime import datetime, timezone
from pathlib import Path


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def image_records(path):
    with tarfile.open(path, "r:*") as archive:
        manifest = json.load(archive.extractfile("manifest.json"))
        records = []
        for item in manifest:
            raw_config = archive.extractfile(item["Config"]).read()
            config = json.loads(raw_config)
            records.append({
                "imageId": "sha256:" + hashlib.sha256(raw_config).hexdigest(),
                "tags": item.get("RepoTags") or [],
                "architecture": config.get("architecture"),
                "os": config.get("os"),
                "sourceRevision": (config.get("config", {}).get("Labels") or {}).get("org.opencontainers.image.revision"),
            })
        if not records:
            raise ValueError(f"Image archive is empty: {path.name}")
        return records


def require_declared_dts_images(config, tags):
    """Upgrades only load replacement images, so each shipped DTS image must carry
    the tag the deployment resolves: the imgversion.conf value, or for a key that
    imgversion.conf does not declare, the ${IMAGE_X:-default} of the compose files."""
    declared_keys = {}
    for line in config.read_text().splitlines():
        match = re.fullmatch(r"(IMAGE_[A-Z0-9_]+)=(.*)", line.strip())
        if match:
            declared_keys[match[1]] = match[2].strip("\"'")
    declared = set(declared_keys.values())
    for compose in sorted(config.parent.glob("docker-compose*.yml")):
        for key, default in re.findall(r"\$\{(IMAGE_[A-Z0-9_]+):-([^}]+)\}", compose.read_text()):
            if key not in declared_keys:
                declared.add(default.strip("\"'"))
    for tag in sorted(tags):
        if tag.rsplit("/", 1)[-1].startswith("dts-") and tag not in declared:
            raise ValueError("Shipped DTS image tag is not declared in imgversion.conf: {}".format(tag))


def write_metadata(root, metadata_dir, revision, architecture=None):
    metadata = root / metadata_dir
    metadata.mkdir(parents=True, exist_ok=True)
    images = []
    checksums = []
    seen_tags = {}
    for path in sorted((root / "images").glob("*.tar")):
        digest = sha256(path)
        records = image_records(path)
        for image in records:
            if architecture and (image["architecture"] != architecture or image["os"] != "linux"):
                raise ValueError("Wrong image platform in {}: {}/{}".format(path.name, image["os"], image["architecture"]))
            for tag in image["tags"]:
                if tag in seen_tags:
                    raise ValueError("Duplicate image tag in package: {}".format(tag))
                seen_tags[tag] = image["imageId"]
                if architecture and tag.rsplit("/", 1)[-1].startswith("dts-") and image["sourceRevision"] != revision:
                    raise ValueError("DTS image source revision mismatch: {}".format(tag))
        images.append({"archive": path.name, "sha256": digest, "images": records})
        checksums.append(f"{digest}  {path.name}\n")
    # The lite upgrader reads .env after imgversion.conf. Align only image tags
    # actually shipped in this archive; retain all other site-specific values.
    tags = {tag for archive in images for image in archive["images"] for tag in image["tags"]}
    config = root / "dts-stack" / "imgversion.conf"
    if config.exists():
        require_declared_dts_images(config, tags)
    environment = root / "dts-stack" / ".env"
    if config.exists() and environment.exists():
        shipped = {}
        for line in config.read_text().splitlines():
            match = re.fullmatch(r"(IMAGE_[A-Z0-9_]+)=(.+)", line.strip())
            if match and match[2].strip("\"'") in tags:
                shipped[match[1]] = match[2]
        lines = environment.read_text().splitlines()
        for index, line in enumerate(lines):
            key = line.split("=", 1)[0]
            if key in shipped:
                lines[index] = f"{key}={shipped[key]}"
        existing = {line.split("=", 1)[0] for line in lines}
        lines.extend(f"{key}={value}" for key, value in shipped.items() if key not in existing)
        environment.write_text("\n".join(lines) + "\n")
    manifest = {
        "formatVersion": 1,
        "version": revision[:12],
        "sourceCommit": revision,
        "architecture": architecture,
        "generatedAt": datetime.now(timezone.utc).isoformat(),
        "images": images,
        "imagesIncluded": bool(images),
        "runtimeFilesRequired": True,
    }
    (metadata / "release-manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    checksum_file = metadata / "checksums.txt"
    if checksums:
        checksum_file.write_text("".join(checksums))
    else:
        # --no-images is explicit; the lite upgrader treats an absent file as preloaded.
        if checksum_file.exists():
            checksum_file.unlink()
    file_checksums = []
    for directory in (root / "dts-stack", metadata):
        for path in sorted(directory.rglob("*")):
            if path.is_file() and path.name != "files-checksums.txt":
                file_checksums.append(f"{sha256(path)}  {path.relative_to(root).as_posix()}\n")
    (metadata / "files-checksums.txt").write_text("".join(file_checksums))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--metadata-dir", choices=("extra", "misc"), required=True)
    parser.add_argument("--revision", required=True)
    parser.add_argument("--architecture", choices=("amd64", "arm64"))
    args = parser.parse_args()
    write_metadata(args.root, args.metadata_dir, args.revision, args.architecture)

"""Adapt an already-resolved DTS Compose configuration for an isolated restore."""

import json
import sys
from pathlib import Path


def escape_compose_interpolation(value):
    if isinstance(value, dict):
        return {key: escape_compose_interpolation(item) for key, item in value.items()}
    if isinstance(value, list):
        return [escape_compose_interpolation(item) for item in value]
    return value.replace("$", "$$") if isinstance(value, str) else value


def isolate_compose(config, root, postgres_image):
    services = config["services"]
    pg = services.get("dts-pg")
    if not pg or pg.get("image") != postgres_image:
        raise ValueError("dts-pg must use the restored imgversion.conf PostgreSQL image")
    data_target = "/var/lib/postgresql/data"
    data_source = root / "services/dts-pg/data"
    pg["environment"]["PGDATA"] = f"{data_target}/pgdata"
    pg_data_bound = False
    if config.get("secrets") or config.get("configs"):
        raise ValueError("restore cannot attach external Compose secrets or configs")

    for name, service in services.items():
        for field in ("container_name", "ports", "extra_hosts", "links", "external_links", "dns", "dns_search"):
            service.pop(field, None)
        if service.get("network_mode") == "none":
            service.pop("networks", None)
        elif service.get("network_mode") is None:
            attached = service.get("networks", {})
            aliases = []
            if isinstance(attached, dict):
                for settings in attached.values():
                    aliases.extend((settings or {}).get("aliases", ()))
            service["networks"] = {"dts-restore": {"aliases": aliases}}
        else:
            raise ValueError(f"{name}: unsupported network mode for an isolated restore")
        if service.get("privileged") or any(service.get(f) for f in ("devices", "volumes_from", "pid", "ipc", "build")):
            raise ValueError(f"{name}: unsupported host resources for an isolated restore")
        service.pop("deploy", None)
        service["restart"] = "no"

        labels = service.get("labels")
        if isinstance(labels, list):
            service["labels"] = [label for label in labels if not label.startswith("traefik.")]
        elif isinstance(labels, dict):
            for key in tuple(labels):
                if key.startswith("traefik."):
                    labels.pop(key)
        if name == "dts-proxy":
            service["command"] = [
                cmd for cmd in service.get("command", []) if not cmd.startswith("--providers.docker")
            ]

        volumes = []
        for volume in service.get("volumes", []):
            legacy = isinstance(volume, str)
            mode = ""
            if legacy:
                parts = volume.split(":")
                if len(parts) == 1:
                    volumes.append(volume)
                    continue
                source, target = parts[:2]
                mode = parts[2] if len(parts) > 2 else ""
                volume = {"type": "bind" if source.startswith(("/", ".")) else "volume", "source": source, "target": target}
                if "ro" in mode.split(","):
                    volume["read_only"] = True
            source = volume.get("source")
            target = volume["target"]
            if volume["type"] == "bind":
                if target == "/var/run/docker.sock" or (source == "/etc/localtime" and target == "/etc/localtime"):
                    continue
                if name == "dts-pg" and target == data_target:
                    source = data_source
                    pg_data_bound = True
                bind_path = (root / source).resolve()
                shared_memory = Path("/dev/shm/dts-dbt-runtime")
                if bind_path == Path("/dev/shm") or bind_path == shared_memory:
                    bind_path = root / ".dts-restore-shm"
                    if Path(source).resolve() == shared_memory:
                        bind_path /= "dts-dbt-runtime"
                    bind_path.mkdir(parents=True, exist_ok=True)
                if bind_path != root and root not in bind_path.parents:
                    raise ValueError(f"{name}: bind source outside the restore directory: {bind_path}")
                volume["source"] = str(bind_path)
            elif volume["type"] not in ("volume", "tmpfs"):
                raise ValueError(f"{name}: unsupported volume type {volume['type']}")
            if legacy:
                mount = f"{volume['source']}:{target}"
                volumes.append(f"{mount}:{mode}" if mode else mount)
            else:
                volumes.append(volume)
        service["volumes"] = volumes

    if not pg_data_bound:
        raise ValueError("dts-pg does not declare the restored data mount")
    isolated = {
        "services": services,
        "networks": {"dts-restore": {"driver": "bridge", "internal": True}},
        "volumes": {key: {} for key in config.get("volumes", {})},
    }
    if "version" in config:
        isolated["version"] = config["version"]
    return isolated


def main():
    source, destination, target, postgres_image = sys.argv[1:]
    with open(source, encoding="utf-8") as handle:
        if source.endswith(".json"):
            config = json.load(handle)
        else:
            import yaml

            config = yaml.safe_load(handle)
    adjusted = isolate_compose(config, Path(target).resolve(), postgres_image)
    with open(destination, "w", encoding="utf-8") as handle:
        json.dump(escape_compose_interpolation(adjusted), handle, indent=2)
        handle.write("\n")


if __name__ == "__main__":
    main()

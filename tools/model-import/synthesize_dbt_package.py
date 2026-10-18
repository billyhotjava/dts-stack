#!/usr/bin/env python3
"""Synthesize large dbt import packages from a real template package (S106 F0-T01).

Copies every model and test node of the template's manifest N times with a "_s<k>" suffix, rewriting
unique ids, names, file paths, relation names, depends_on edges, ref() calls and file checksums, and
copies the matching SQL files and catalog entries. Sources (ODS) and macros are shared by all copies,
as in a real warehouse. Output is deterministic for a given template and copy count.

Usage: synthesize_dbt_package.py <template.zip> <copies> <output.zip>
Test tooling only; never part of the delivery package.
"""
import copy
import hashlib
import io
import json
import re
import sys
import zipfile

SKIP_FILES = ("models.tsv", "package-contract.yml")


def suffixed_path(path, suffix):
    return re.sub(r"(\.sql)$", suffix + r"\1", path) if path else path


def main(template, copies, output):
    src = zipfile.ZipFile(template)
    names = src.namelist()
    manifest_name = next(n for n in names if n.endswith("target/manifest.json"))
    catalog_name = next((n for n in names if n.endswith("target/catalog.json")), None)
    root = manifest_name[: -len("target/manifest.json")]
    manifest = json.loads(src.read(manifest_name))
    catalog = json.loads(src.read(catalog_name)) if catalog_name else None

    originals = {k: v for k, v in manifest["nodes"].items() if v["resource_type"] in ("model", "test")}
    model_names = sorted({v["name"] for v in originals.values() if v["resource_type"] == "model"}, key=len, reverse=True)
    files = {}
    new_nodes = {k: v for k, v in manifest["nodes"].items() if v["resource_type"] not in ("model", "test")}
    new_catalog_nodes = {}

    def rewrite_refs(code, suffix):
        if not code:
            return code
        for name in model_names:
            code = re.sub(r"ref\(\s*(['\"])" + re.escape(name) + r"\1\s*\)", "ref('" + name + suffix + "')", code)
        return code

    for k in range(1, copies + 1):
        suffix = "_s%d" % k
        for uid, node in originals.items():
            n = copy.deepcopy(node)
            new_uid = uid + suffix
            n["unique_id"] = new_uid
            n["name"] = node["name"] + suffix
            if n.get("alias"):
                n["alias"] = node["alias"] + suffix
            n["fqn"] = node["fqn"][:-1] + [node["fqn"][-1] + suffix]
            n["depends_on"]["nodes"] = [d + suffix if d in originals else d for d in node["depends_on"].get("nodes", [])]
            if n.get("attached_node"):
                n["attached_node"] = node["attached_node"] + suffix
            if n.get("relation_name"):
                n["relation_name"] = re.sub(r'"?' + re.escape(node.get("alias") or node["name"]) + r'"?$', '"' + (node.get("alias") or node["name"]) + suffix + '"', node["relation_name"])
            for key in ("raw_code", "compiled_code"):
                n[key] = rewrite_refs(node.get(key), suffix)
            if node["resource_type"] == "model":
                n["original_file_path"] = suffixed_path(node["original_file_path"], suffix)
                n["path"] = suffixed_path(node["path"], suffix)
                original_sql = src.read(root + node["original_file_path"]).decode("utf-8")
                sql = rewrite_refs(original_sql, suffix)
                files[root + n["original_file_path"]] = sql.encode("utf-8")
                n["checksum"] = {"name": "sha256", "checksum": hashlib.sha256(sql.encode("utf-8")).hexdigest()}
                if catalog and uid in catalog.get("nodes", {}):
                    c = copy.deepcopy(catalog["nodes"][uid])
                    c["unique_id"] = new_uid
                    if "metadata" in c and c["metadata"].get("name"):
                        c["metadata"]["name"] = c["metadata"]["name"] + suffix
                    new_catalog_nodes[new_uid] = c
            new_nodes[new_uid] = n
        manifest["nodes"] = new_nodes

    # Parent and child maps must describe the synthesized graph.
    parents = {uid: list(n["depends_on"].get("nodes", [])) for uid, n in new_nodes.items()}
    children = {uid: [] for uid in list(new_nodes) + list(manifest.get("sources", {}))}
    for uid, deps in parents.items():
        for dep in deps:
            children.setdefault(dep, []).append(uid)
    manifest["parent_map"] = parents
    manifest["child_map"] = children
    if catalog:
        catalog["nodes"] = new_catalog_nodes

    out = zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED)
    model_paths = {root + v["original_file_path"] for v in originals.values() if v["resource_type"] == "model"}
    for name in sorted(names):
        if name in (manifest_name, catalog_name) or name in model_paths or name.endswith(SKIP_FILES) or name.endswith("/"):
            continue
        out.writestr(name, src.read(name))
    for name in sorted(files):
        out.writestr(name, files[name])
    out.writestr(manifest_name, json.dumps(manifest, ensure_ascii=False))
    if catalog_name:
        out.writestr(catalog_name, json.dumps(catalog, ensure_ascii=False))
    out.close()
    models = sum(1 for v in new_nodes.values() if v["resource_type"] == "model")
    tests = sum(1 for v in new_nodes.values() if v["resource_type"] == "test")
    print(json.dumps({"output": output, "copies": copies, "models": models, "tests": tests,
                      "graphNodes": len(new_nodes) + len(manifest.get("sources", {})),
                      "columns": sum(len(v.get("columns", {})) for v in new_nodes.values())}))


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(sys.argv[1], int(sys.argv[2]), sys.argv[3])

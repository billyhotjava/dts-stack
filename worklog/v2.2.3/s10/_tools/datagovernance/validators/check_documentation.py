"""Validate the offline documentation, its navigation and preserved business inputs."""
import base64
import hashlib
import json
import subprocess
import sys
import zipfile
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import unquote, urlsplit

REPO = next(p for p in Path(__file__).resolve().parents if (p / "imgversion.conf").is_file())
ROOT = REPO / "worklog/v2.2.3/s10/datagovernance"
TOOLS = REPO / "worklog/v2.2.3/s10/_tools/datagovernance"


class Page(HTMLParser):
    def __init__(self, text):
        super().__init__(convert_charrefs=True)
        self.links, self.ids, self.source, self.collect = [], set(), "", False
        self.feed(text)

    def handle_starttag(self, tag, attributes):
        attrs = dict(attributes)
        if attrs.get("id"):
            self.ids.add(attrs["id"])
        if tag in ("a", "link", "script", "img"):
            url = attrs.get("href") if tag in ("a", "link") else attrs.get("src")
            if url:
                self.links.append((tag, url))
        if tag == "script" and attrs.get("id") == "document-source":
            self.collect = True

    def handle_data(self, data):
        if self.collect:
            self.source += data

    def handle_endtag(self, tag):
        if tag == "script":
            self.collect = False


def validate():
    report = json.loads((TOOLS / "reports/html-documentation.json").read_text())
    generated = [d["html"] for d in report["documents"]] + ["index.html"] + [
        "departments/" + d["code"] + "/index.html" for d in report["departments"]]
    references = report.get("referencePages", [])
    generated.extend(entry["html"] for entry in references)
    for entry in references:
        assert hashlib.sha256((ROOT / entry["source"]).read_bytes()).hexdigest() == entry["sourceSha256"], entry["source"]
    reference_record = TOOLS / "reports/planning-reference-pages.json"
    if reference_record.exists():
        for source, digest in json.loads(reference_record.read_text())["sourceFiles"].items():
            assert hashlib.sha256((ROOT / source).read_bytes()).hexdigest() == digest, source
    pages = {p.resolve(): Page(p.read_text(encoding="utf-8")) for p in ROOT.rglob("*.html")}
    errors = []
    checked_links = 0
    for name in generated + ["01-planning/index.html"]:
        path = ROOT / name
        parsed = pages[path.resolve()]
        for tag, url in parsed.links:
            value = urlsplit(url)
            if value.scheme in ("https", "http", "mailto", "data"):
                if tag != "a":
                    errors.append([name, "external runtime dependency", url])
                continue
            target = (path.parent / unquote(value.path)).resolve() if value.path else path.resolve()
            checked_links += 1
            if not target.exists():
                errors.append([name, "missing target", url])
            elif value.fragment and target in pages and unquote(value.fragment) not in pages[target].ids:
                errors.append([name, "missing anchor", url])
    assert not list(ROOT.rglob("*.md")), "Markdown reading files remain in the business directory"
    source_count = 0
    for document in report["documents"]:
        page = pages[(ROOT / document["html"]).resolve()]
        metadata = json.loads(page.source)
        raw = base64.b64decode(metadata["base64"], validate=True)
        if document.get("package"):
            # Snapshot README re-presented after a later formal delivery: the package holds the original bytes.
            with zipfile.ZipFile(ROOT / document["package"]) as archive:
                original = archive.read(document["packageEntry"])
        else:
            original = subprocess.check_output(["git", "show", report["baselineCommit"] + ":" +
                str(ROOT.relative_to(REPO) / document["source"])], cwd=str(REPO))
        assert raw == original, document["source"]
        assert metadata["source"] == document["source"]
        assert hashlib.sha256(raw).hexdigest() == document["sha256"] == metadata["sha256"]
        source_count += 1
    manifest = json.loads((ROOT / "06-delivery/delivery-manifest.json").read_text())
    snapshot_files = 0
    for domain, package in manifest["modelPackages"].items():
        folder = ROOT / package["currentSourceDirectory"]
        presentation = {Path(d["source"]).relative_to(folder.relative_to(ROOT)).as_posix():
                        Path(d["html"]).relative_to(folder.relative_to(ROOT)).as_posix()
                        for d in package["documentationPresentation"]}
        with zipfile.ZipFile(ROOT / package["package"]) as archive:
            expected_files = {n for n in archive.namelist() if not n.endswith("/") and not n.startswith("target/")}
            actual_files = {p.relative_to(folder).as_posix() for p in folder.rglob("*") if p.is_file()}
            assert actual_files == {presentation.get(n, n) for n in expected_files}, domain
            for name in expected_files:
                if name in presentation:
                    original = json.loads(pages[(folder / presentation[name]).resolve()].source)
                    value = base64.b64decode(original["base64"], validate=True)
                else:
                    value = (folder / name).read_bytes()
                assert value == archive.read(name), domain + "/" + name
                snapshot_files += 1
    baseline = report["baselineCommit"]
    changed = subprocess.check_output(["git", "diff", "--name-only", baseline, "--", str(ROOT.relative_to(REPO))], cwd=str(REPO)).decode().splitlines()
    permitted = {d["source"] for d in report["documents"]} | {
        "01-planning/index.html", "06-delivery/delivery-manifest.json", "06-delivery/CONTENT-SHA256SUMS", "06-delivery/content-index.json"}
    permitted.update(generated)
    permitted.update({"_assets/site.css", "_assets/site.js"})
    for name in changed:
        local = Path(name).relative_to(ROOT.relative_to(REPO)).as_posix()
        assert local in permitted, "Unexpected business asset changed: " + local
    result = {"status": "FAIL" if errors else "PASS", "convertedDocuments": source_count,
              "departmentPages": len(report["departments"]), "referencePages": len(references), "checkedLinks": checked_links, "sourceSnapshotFiles": snapshot_files, "errors": errors}
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return not errors


if __name__ == "__main__":
    sys.exit(0 if validate() else 1)

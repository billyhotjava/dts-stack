"""Regenerate the offline PJM download links after updating the delivery manifests."""
import hashlib
import json
from pathlib import Path
import re

assets = Path(__file__).resolve().parents[2] / "datagovernance"
delivery = assets / "06-delivery"
page = assets / "03-modeling/pjm/index.html"
index_path = delivery / "content-index.json"
index = json.loads(index_path.read_text())
package = index["domains"]["pjm"]["currentModelPackage"]
metadata = json.loads((delivery / "delivery-manifest.json").read_text())["modelPackages"]["pjm"]
if metadata["package"] != package:
    raise ValueError("PJM package differs between the content index and delivery manifest")
for target in (package, package + ".sha256", metadata["buildEvidence"]):
    if not (assets / target).is_file():
        raise FileNotFoundError(target)

start = "<!-- current PJM model package -->"
end = "<!-- end current PJM model package -->"
before, section = page.read_text().split(start)
_, after = section.split(end)
links = f'''<ul>
<li><a href="../../{package}">{Path(package).name}</a> / <a href="../../{package}.sha256">SHA256</a></li>
<li><a href="dbt/index.html">当前源码</a>：从 ZIP 按原字节展开，构建元数据留在 ZIP 的 target/ 内。</li>
<li><a href="../../{metadata['buildEvidence']}">正式构建证据</a>：源提交 <code>{metadata['sourceCommit']}</code>，真实 dbt parse/build/docs 及隔离数据库结果。</li>
</ul>'''
html = before + start + "\n" + links + "\n" + end + after
checksums = delivery / "CONTENT-SHA256SUMS"
digest = hashlib.sha256(html.encode()).hexdigest()
page_path = page.relative_to(assets).as_posix()
[page_record] = [entry for entry in index["files"] if entry["path"] == page_path]
page_record["sha256"] = digest
index_text = json.dumps(index, ensure_ascii=False, indent=2) + "\n"
updated = checksums.read_text()
for path, checksum in [(page_path, digest), ("06-delivery/content-index.json", hashlib.sha256(index_text.encode()).hexdigest())]:
    updated, count = re.subn(r"^[0-9a-f]{64}  " + re.escape(path) + "$", checksum + "  " + path,
                             updated, flags=re.MULTILINE)
    if count != 1:
        raise ValueError(f"Expected one checksum for {path}")
page.write_text(html)
index_path.write_text(index_text)
checksums.write_text(updated)

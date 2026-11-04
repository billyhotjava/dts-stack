#!/usr/bin/env bash
# Real file/checksum contracts, no Docker or database.
set -euo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf -- "$T"' EXIT
helper=$HERE/lib/legacy-domain-retirement.sh
fixture() {
 mkdir -p "$T/$1"; ids=$T/$1/ids; evidence=$T/$1/source-export.txt
 printf '11111111-1111-4111-8111-111111111111\n' > "$ids"
 printf '06patch source export fixture\n' > "$evidence"
 cat > "$ids.meta" <<META
source_version=06patch
source_evidence=$evidence
source_evidence_sha256=$(sha256sum "$evidence" | cut -d' ' -f1)
ids_sha256=$(sha256sum "$ids" | cut -d' ' -f1)
META
}
n=0
for name in valid empty_ids invalid_uuid duplicate unsupported_version evidence_drift ids_drift missing_meta missing_evidence duplicate_meta unknown_meta symlink; do
 fixture "$name"; expected=fail
 case $name in
 valid) expected=pass;;
 empty_ids) expected=pass; : > "$ids"; sed -i "s/^ids_sha256=.*/ids_sha256=$(sha256sum "$ids" | cut -d' ' -f1)/" "$ids.meta";;
 invalid_uuid) printf 'not-a-uuid\n' > "$ids"; sed -i "s/^ids_sha256=.*/ids_sha256=$(sha256sum "$ids" | cut -d' ' -f1)/" "$ids.meta";;
 duplicate) cat "$ids" > "$ids.second"; cat "$ids.second" >> "$ids"; sed -i "s/^ids_sha256=.*/ids_sha256=$(sha256sum "$ids" | cut -d' ' -f1)/" "$ids.meta";;
 unsupported_version) sed -i 's/source_version=06patch/source_version=v2.2.3/' "$ids.meta";;
 evidence_drift) printf 'changed\n' >> "$evidence";;
 ids_drift) printf '22222222-2222-4222-8222-222222222222\n' >> "$ids";;
 missing_meta) rm "$ids.meta";;
 missing_evidence) rm "$evidence";;
 duplicate_meta) printf 'source_version=06patch\n' >> "$ids.meta";;
 unknown_meta) printf 'extra=untrusted\n' >> "$ids.meta";;
 symlink) mv "$ids" "$ids.actual"; ln -s "$ids.actual" "$ids";;
 esac
 if bash "$helper" validate "$ids" > "$T/$name/log" 2>&1; then actual=pass; else actual=fail; fi
 [[ $actual == "$expected" ]] || { cat "$T/$name/log"; echo "FAIL legacy-domain/$name: $actual expected $expected"; exit 1; }
 n=$((n+1))
done
printf 'PASS %s legacy-domain source-evidence contracts; no Docker or database.\n' "$n"

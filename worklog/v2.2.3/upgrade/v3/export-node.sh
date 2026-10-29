#!/usr/bin/env bash
# Export the coherent, formally built node1 release; never stop/recreate source services.
set -euo pipefail
umask 077
die() { echo "STOP: $*" >&2; exit 2; }
HERE=$(cd "$(dirname "$0")" && pwd)
B=${1:-}
[[ $EUID == 0 && $B =~ ^/[A-Za-z0-9_./-]+$ && $(readlink -m "$B") == "$B" ]] || die 'canonical source bundle required'
(cd "$HERE"; sha256sum --quiet -c SHA256SUMS) || die 'source tool checksum mismatch'
source "$HERE/lib/release-images.sh"
OUT=/opt/prod/s10/v2.2.3/builds/offline/node-export-$(date +%Y%m%d-%H%M%S)-$$
mkdir -m 700 "$OUT"
release_inventory "$B/pkg" "$B/images" "$OUT/check" >&2
release_verify_loaded "$OUT/check/catalog.tsv" >&2
mkdir "$OUT/images"
while IFS=$'\t' read -r key ref id revision archive; do
 file=${ref//\//_}; file=${file//:/_}.tar
 echo "Export $ref ($id)" >&2
 [[ $(docker image inspect "$ref" --format '{{.Id}}') == "$id" ]] || die 'source image drifted'
 docker save -o "$OUT/images/$file" "$ref"
 [[ $(docker image inspect "$ref" --format '{{.Id}}') == "$id" ]] || die 'source image drifted during export'
done < "$OUT/check/catalog.tsv"
(cd "$OUT/images"; sha256sum *.tar > SHA256SUMS)
release_inventory "$B/pkg" "$OUT/images" "$OUT/after" >&2
cut -f1-4 "$OUT/check/catalog.tsv" | sort > "$OUT/before.tsv"
cut -f1-4 "$OUT/after/catalog.tsv" | sort > "$OUT/after.tsv"
cmp -s "$OUT/before.tsv" "$OUT/after.tsv" || die 'exported IDs differ from formal release'
cp -a "$B/pkg" "$OUT/pkg"
tar -cf "$OUT/bundle.tar" -C "$OUT" pkg images
(cd "$OUT"; sha256sum bundle.tar > bundle.tar.sha256)
printf '%s\n' "$OUT"

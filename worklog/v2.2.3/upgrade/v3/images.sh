#!/usr/bin/env bash
# Save or restore the 8 DTS image tags that a v2.2.3 upgrade overwrites.
set -euo pipefail
umask 077
export LC_ALL=C
# Same tags in 06patch and v2.2.3: loading the new images re-points them, so save them first.
IMAGES=(dts-admin:1.0.0 dts-admin-webapp:1.0.0 dts-platform:1.0.0 dts-platform-webapp:1.0.0
 dts-analytics:1.0.0 dts-ingestion:1.0.0 dts-airflow-om:2.9.3-om dts-addax:6.0.8)
usage() {
 cat <<'HELP'
Usage:
  bash images.sh backup DIR     save the 8 images into DIR (a new or empty directory)
  bash images.sh restore DIR    load them back and check every tag points to the saved image
Images: dts-admin, dts-admin-webapp, dts-platform, dts-platform-webapp, dts-analytics,
        dts-ingestion (all 1.0.0), dts-airflow-om:2.9.3-om, dts-addax:6.0.8.
backup does not stop services. restore does not start or recreate containers: running
containers keep their image until recreated (cd /data/dts-stack && ./start.sh legacy).
Restoring images alone is not a full rollback; use inplace-upgrade.sh rollback for that.
HELP
}
die() { printf 'STOP: %s\n' "$*" >&2; exit 2; }
case "${1:-}" in -h|--help|'') usage; exit 0 ;; backup|restore) ;; *) usage >&2; exit 2 ;; esac
[[ $# == 2 ]] || die 'give exactly one directory'
MODE=$1; DIR=$(readlink -m -- "$2")
[[ $EUID == 0 ]] || die 'run as root'
command -v docker >/dev/null || die 'docker is not available'
if [[ $MODE == backup ]]; then
 [[ ! -e $DIR || -z $(ls -A -- "$DIR") ]] || die "$DIR is not empty"
 for REF in "${IMAGES[@]}"; do docker image inspect "$REF" > /dev/null 2>&1 || die "image not found: $REF"; done
 install -d -m 700 "$DIR"
 for REF in "${IMAGES[@]}"; do printf '%s\t%s\n' "$REF" "$(docker image inspect "$REF" --format '{{.Id}}')"; done > "$DIR/images.tsv"
 echo "Saving ${#IMAGES[@]} images to $DIR/images.tar ..."
 docker save -o "$DIR/images.tar" "${IMAGES[@]}"
 (cd "$DIR" && sha256sum images.tar images.tsv > SHA256SUMS)
 cat "$DIR/images.tsv"
 printf 'SAVED %s images: %s\n' "${#IMAGES[@]}" "$DIR"
else
 [[ -f $DIR/images.tar && -f $DIR/images.tsv && -f $DIR/SHA256SUMS ]] || die "$DIR has no images.tar, images.tsv and SHA256SUMS"
 (cd "$DIR" && sha256sum --quiet -c SHA256SUMS) || die 'backup fails its checksums'
 echo "Loading $DIR/images.tar ..."
 docker load -i "$DIR/images.tar" > /dev/null
 BAD=0
 while IFS=$'\t' read -r REF ID; do
  NOW=$(docker image inspect "$REF" --format '{{.Id}}' 2>/dev/null || true)
  if [[ $NOW == "$ID" ]]; then printf 'OK   %s %s\n' "$REF" "${ID:7:12}"; else printf 'DIFF %s expected %s got %s\n' "$REF" "${ID:7:12}" "${NOW:7:12}"; BAD=1; fi
 done < "$DIR/images.tsv"
 [[ $BAD == 0 ]] || { echo 'FAILED: some tags do not point to the saved images' >&2; exit 1; }
 printf 'RESTORED %s images. Recreate containers to use them: cd /data/dts-stack && ./start.sh legacy\n' "$(wc -l < "$DIR/images.tsv")"
fi

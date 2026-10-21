#!/usr/bin/env bash
# Offline tests: fake docker keeps tag -> image id in a file; real files and sha256.
set -euo pipefail
umask 077
[[ $EUID == 0 ]] || { echo 'Run as root'; exit 2; }
TOOL=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)/images.sh
T=$(mktemp -d)
trap 'rm -rf -- "$T"' EXIT
mkdir -p "$T/bin"
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
S=$FAKE_STATE
case "$1 $2" in
 "image inspect") LINE=$(grep -E "^$3\|" "$S") || exit 1; echo "${LINE#*|}" ;;
 "save -o") OUT=$3; shift 3; : > "$OUT"; for R in "$@"; do grep -E "^$R\|" "$S" >> "$OUT"; done ;;
 "load -i") while IFS='|' read -r R I; do grep -vE "^$R\|" "$S" > "$S.tmp" || true; echo "$R|$I" >> "$S.tmp"; mv "$S.tmp" "$S"; done < "$3" ;;
 *) exit 98 ;;
esac
MOCK
chmod +x "$T/bin/docker"; export PATH="$T/bin:$PATH"
REFS="dts-admin:1.0.0 dts-admin-webapp:1.0.0 dts-platform:1.0.0 dts-platform-webapp:1.0.0 dts-analytics:1.0.0 dts-ingestion:1.0.0 dts-airflow-om:2.9.3-om dts-addax:6.0.8"
fail() { echo "FAIL $CASE: $*" >&2; exit 1; }
run() { set +e; "$@" > "$T/out" 2>&1; RC=$?; set -e; }
N=0
for CASE in help backup backup_missing backup_not_empty restore restore_corrupt restore_mismatch; do
 W=$T/$CASE; mkdir -p "$W"; export FAKE_STATE=$W/tags; : > "$FAKE_STATE"
 for R in $REFS; do printf '%s|sha256:old%064d\n' "$R" 1 | cut -c1-200 >> "$FAKE_STATE"; done
 echo 'unrelated:1|sha256:keep' >> "$FAKE_STATE"
 case "$CASE" in
 help) run bash "$TOOL" --help; [[ $RC == 0 ]] && grep -q 'restore DIR' "$T/out" || fail help ;;
 backup)
  run bash "$TOOL" backup "$W/save"; [[ $RC == 0 ]] || { cat "$T/out"; fail 'backup failed'; }
  [[ $(wc -l < "$W/save/images.tsv") == 8 && $(wc -l < "$W/save/images.tar") == 8 ]] || fail 'not exactly 8 images'
  ! grep -q unrelated "$W/save/images.tar" || fail 'saved an unrelated image'
  (cd "$W/save" && sha256sum --quiet -c SHA256SUMS) || fail checksums ;;
 backup_missing)
  sed -i '/^dts-addax:/d' "$FAKE_STATE"; run bash "$TOOL" backup "$W/save"
  [[ $RC == 2 && ! -e $W/save/images.tar ]] && grep -q 'dts-addax:6.0.8' "$T/out" || fail 'missing image not refused' ;;
 backup_not_empty)
  mkdir -p "$W/save"; : > "$W/save/x"; run bash "$TOOL" backup "$W/save"; [[ $RC == 2 && ! -e $W/save/images.tar ]] || fail 'wrote into a non-empty dir' ;;
 restore|restore_corrupt|restore_mismatch)
  run bash "$TOOL" backup "$W/save"; [[ $RC == 0 ]] || fail 'backup failed'
  sed -i 's/|sha256:old/|sha256:new/' "$FAKE_STATE"   # the upgrade re-points the tags
  case "$CASE" in
  restore)
   run bash "$TOOL" restore "$W/save"; [[ $RC == 0 ]] || { cat "$T/out"; fail 'restore failed'; }
   [[ $(grep -c '|sha256:old' "$FAKE_STATE") == 8 && $(grep -c '^OK ' "$T/out") == 8 ]] || fail 'tags not restored' ;;
  restore_corrupt)
   echo x >> "$W/save/images.tar"; run bash "$TOOL" restore "$W/save"
   [[ $RC == 2 ]] && [[ $(grep -c '|sha256:new' "$FAKE_STATE") == 8 ]] || fail 'corrupt archive loaded' ;;
  restore_mismatch)
   sed -i 's/^dts-platform:1.0.0|sha256:old/dts-platform:1.0.0|sha256:other/' "$W/save/images.tar"
   (cd "$W/save" && sha256sum images.tar images.tsv > SHA256SUMS)
   run bash "$TOOL" restore "$W/save"; [[ $RC == 1 ]] && grep -q '^DIFF dts-platform:1.0.0' "$T/out" || fail 'tag mismatch not reported' ;;
  esac ;;
 esac
 N=$((N+1)); printf 'PASS %s\n' "$CASE"
done
printf 'PASS %s images cases; fake docker tag store, real files and sha256.\n' "$N"

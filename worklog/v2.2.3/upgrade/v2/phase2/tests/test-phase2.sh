#!/usr/bin/env bash
# Real temporary filesystem operations; only Docker and the parent inventory boundary are mocked.
set -euo pipefail
umask 077
HERE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
OPS="$(cd -- "$HERE/../.." && pwd)"
T="$(mktemp -d)"; trap 'rm -rf -- "$T"' EXIT
mkdir -p "$T/bin" "$T/tools/v2/phase1" "$T/tools/v2/phase2"
cp "$OPS/v2/phase1/lib.sh" "$T/tools/v2/phase1/"
cp "$HERE/"*.sh "$T/tools/v2/phase2/"
cp "$OPS/site-secrets.sh" "$T/tools/"
cp "$OPS/"*inventory-tsv.sql "$T/tools/"
cp "$HERE/"*.sql "$T/tools/v2/phase2/" 2>/dev/null || true
export PATH="$T/bin:$PATH"
REAL_MV=$(command -v mv); export REAL_MV
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -eu
case "$1" in
 inspect)
  case "$*" in
   *working_dir*) if [[ $2 == old-pg ]]; then echo "$FAKE_OLD"; else echo "$FAKE_TARGET"; fi ;;
   *com.docker.compose.project*) echo fixture ;;
   *) printf 'image=sha256:%064d\n' 1 ;;
  esac ;;
 ps) [[ ${FAKE_DOCKER_DOWN:-0} == 0 ]] || exit 99; [[ ${FAKE_RUNNING:-0} == 0 ]] || echo running ;;
 image) printf 'sha256:%064d\n' 1 ;;
 exec) if [[ $* == *pg_control_system* ]]; then [[ $2 != -i ]] || cat >/dev/null; echo "${FAKE_CLUSTER:-12345678}"; else cat >/dev/null; printf 'COUNT\tfixture\t0\n'; fi ;;
 *) exit 98 ;;
esac
MOCK
cat > "$T/bin/mv" <<'MOCK'
#!/usr/bin/env bash
set -eu
src=${@: -2:1}; dst=${@: -1}
if [[ ${FAKE_FAIL_BEFORE_RENAME:-0} == 1 && $src == "$FAKE_TARGET/.env" && $dst == */original ]]; then exit 88; fi
if [[ ${FAKE_FAIL_AFTER_RENAME:-0} == 1 && $src == */item && $dst == "$FAKE_TARGET/.env" ]]; then exit 89; fi
exec "$REAL_MV" "$@"
MOCK
cat > "$T/tools/run-ops.sh" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
mode=$1; shift
if [[ $mode == assert-stopped ]]; then exit 0; fi
[[ $mode == inventory ]]
while (( $# )); do case "$1" in --output) out=$2;shift 2;; *) shift;; esac; done
mkdir -p "$out"
printf 'project\tfixture\nroot\t%s\n' "$FAKE_TARGET" > "$out/meta.tsv"
printf 'dts-platform:1.0.0\tsha256:%064d\n' 1 > "$out/images.tsv"
MOCK
chmod +x "$T/bin/"* "$T/tools/run-ops.sh"
P="$T/tools/v2/phase2"
N=0
run_case() {
 local expected=$1 actual; shift
 set +e
 (set -e; "$@") > "$T/result" 2>&1
 actual=$?
 set -e
 if [[ $expected == pass && $actual != 0 || $expected == fail && $actual == 0 ]]; then cat "$T/result"; printf 'FAIL %s %s (exit %s)\n' "$expected" "$*" "$actual"; exit 1; fi
 N=$((N+1))
}
ok() { run_case pass "$@"; }
bad() { run_case fail "$@"; }
fixture() {
 C="$(mktemp -d "$T/case.XXXXXXXX")"
 export FAKE_OLD="$C/old" FAKE_TARGET="$C/new"
 mkdir -p "$FAKE_OLD/config/mdm" "$FAKE_TARGET/config/mdm" "$FAKE_OLD/data/mdm" "$FAKE_TARGET/data" "$FAKE_OLD/services/dts-platform/upload" "$FAKE_TARGET/services/dts-platform/upload"
 for key in AIRFLOW_FERNET_KEY ANALYTICS_ENCRYPTION_SECRET DTS_INFRA_ENCRYPTION_KEY OAUTH2_ADMIN_CLIENT_SECRET OAUTH2_PLATFORM_CLIENT_SECRET OPENMETADATA_JWT_SECRET; do
  printf '%s=old-fixture\n' "$key" >> "$FAKE_OLD/.env"; printf '%s=new-fixture\n' "$key" >> "$FAKE_TARGET/.env"
 done
 printf 'PG_SUPER_PASSWORD=same-fixture\nIMAGE_DTS_PLATFORM=old-reference\nBASE_DOMAIN=old.invalid\nDTS_MDM_GATEWAY_ENABLED=true\nDTS_MDM_GATEWAY_CALLBACK_AUTH_TOKEN=old-token\nDTS_MDM_GATEWAY_STORAGE_PATH=/old/path\n' >> "$FAKE_OLD/.env"
 printf 'PG_SUPER_PASSWORD=same-fixture\nIMAGE_DTS_PLATFORM=dts-platform:1.0.0\nBASE_DOMAIN=new.invalid\nDTS_MDM_GATEWAY_ENABLED=true\nDTS_MDM_GATEWAY_CALLBACK_AUTH_TOKEN=new-token\nDTS_MDM_GATEWAY_STORAGE_PATH=/data/mdm\n' >> "$FAKE_TARGET/.env"
 printf 'literal: $(touch NEVER_EXECUTE_THIS)\n' > "$FAKE_OLD/config/mdm/mdm-gateway.yml"
 printf 'new-config\n' > "$FAKE_TARGET/config/mdm/mdm-gateway.yml"
 printf 'new-version-extra\n' > "$FAKE_TARGET/config/mdm/new.yml"
 printf 'old-screen-asset\n' > "$FAKE_OLD/services/dts-platform/upload/image.bin"
 printf 'mdm-history\n' > "$FAKE_OLD/data/mdm/history.dat"
 : > "$FAKE_TARGET/docker-compose.legacy.yml"
 cp -a "$FAKE_TARGET/.env" "$C/original.env"
}
export_bundle() { bash "$P/03-export-site-files.sh" "$FAKE_OLD" old-pg "$C/bundle" --writes-frozen; }
plan() { bash "$P/04-plan-site-migration.sh" "$C/bundle" "$FAKE_TARGET" new-pg "$C/plan"; }
apply() { bash "$P/05-apply-site-migration.sh" "$C/plan" --reviewed --yes; }
rollback() { bash "$P/90-rollback-site-migration.sh" "$C/plan" --yes; }
fixture
ok export_bundle
ok plan
ok cmp "$FAKE_TARGET/.env" "$C/original.env"
ok apply
ok bash "$P/06-verify-site-migration.sh" "$C/plan"
verify_env() {
 grep -qx IMAGE_DTS_PLATFORM=dts-platform:1.0.0 "$FAKE_TARGET/.env"
 grep -qx BASE_DOMAIN=new.invalid "$FAKE_TARGET/.env"
 grep -qx DTS_MDM_GATEWAY_CALLBACK_AUTH_TOKEN=old-token "$FAKE_TARGET/.env"
 grep -qx DTS_MDM_GATEWAY_ENABLED=false "$FAKE_TARGET/.env"
 grep -qx DTS_MDM_GATEWAY_STORAGE_PATH=/data/mdm "$FAKE_TARGET/.env"
 grep -qx AIRFLOW_FERNET_KEY=old-fixture "$FAKE_TARGET/.env"
 cmp "$FAKE_TARGET/config/mdm/new.yml" "$C/plan/before/config/mdm/new.yml"
 cmp "$FAKE_TARGET/services/dts-platform/upload/image.bin" "$FAKE_OLD/services/dts-platform/upload/image.bin"
 [[ ! -e NEVER_EXECUTE_THIS ]]
}
ok verify_env
bad apply
ok rollback
ok cmp "$FAKE_TARGET/.env" "$C/original.env"
ok test ! -e "$FAKE_TARGET/data/mdm"
bad rollback
fixture; export_bundle >/dev/null; plan >/dev/null
bad bash "$P/05-apply-site-migration.sh" "$C/plan" --yes
bad env FAKE_RUNNING=1 bash "$P/05-apply-site-migration.sh" "$C/plan" --reviewed --yes
bad env FAKE_DOCKER_DOWN=1 bash "$P/05-apply-site-migration.sh" "$C/plan" --reviewed --yes
printf '# changed\n' >> "$FAKE_TARGET/.env"
bad apply
fixture; export_bundle >/dev/null; plan >/dev/null
printf '# tampered\n' >> "$C/plan/candidate/.env"
bad apply
fixture; export_bundle >/dev/null
printf changed > "$FAKE_TARGET/services/dts-platform/upload/image.bin"
bad plan
fixture; export_bundle >/dev/null
bad env FAKE_CLUSTER=99999 bash "$P/04-plan-site-migration.sh" "$C/bundle" "$FAKE_TARGET" new-pg "$C/plan"
fixture
ln -s "$C/original.env" "$FAKE_OLD/config/mdm/link"
bad export_bundle
fixture; export_bundle >/dev/null; plan >/dev/null; apply >/dev/null
printf '# new business write\n' >> "$FAKE_TARGET/.env"
bad rollback
# Reproduce interruption after receipt, before original rename. Must be recoverable.
fixture; export_bundle >/dev/null; plan >/dev/null
bad env FAKE_FAIL_BEFORE_RENAME=1 bash "$P/05-apply-site-migration.sh" "$C/plan" --reviewed --yes
ok rollback
ok cmp "$FAKE_TARGET/.env" "$C/original.env"
fixture; export_bundle >/dev/null; plan >/dev/null
bad env FAKE_FAIL_AFTER_RENAME=1 bash "$P/05-apply-site-migration.sh" "$C/plan" --reviewed --yes
ok rollback
ok cmp "$FAKE_TARGET/.env" "$C/original.env"
fixture
ok bash "$P/03-export-site-files.sh" "$FAKE_OLD" old-pg "$C/bundle"
ok plan
bad apply
fixture; export_bundle >/dev/null
printf 'PG_SUPER_PASSWORD=duplicate\n' >> "$FAKE_TARGET/.env"
bad plan
fixture; export_bundle >/dev/null
sed -i 's/PG_SUPER_PASSWORD=same-fixture/PG_SUPER_PASSWORD=different/' "$FAKE_TARGET/.env"
bad plan
fixture; export_bundle >/dev/null; plan >/dev/null
chmod 644 "$FAKE_TARGET/.env"
bad apply
fixture; export_bundle >/dev/null
printf '# changed source\n' >> "$C/bundle/site/.env"
bad plan
# Capture/compare: diagnostic snapshots cannot become release acceptance.
fixture
ok bash "$P/01-capture-preservation.sh" before old-pg "$C/before" --writes-frozen
ok bash "$P/01-capture-preservation.sh" after new-pg "$C/after" --writes-frozen
ok bash "$P/02-compare-preservation.sh" "$C/before" "$C/after" "$C/compare"
bad bash "$P/02-compare-preservation.sh" "$C/before" "$C/after" "$C/compare"
printf 'ROW\tfixture\t1\tchanged\n' >> "$C/after/screens.tsv"
(cd "$C/after"; sha256sum capture.meta screens.tsv admin.tsv keycloak.tsv dependencies.tsv identityextras.tsv sql.sha256 > SHA256SUMS)
bad bash "$P/02-compare-preservation.sh" "$C/before" "$C/after" "$C/compare-changed"
ok bash "$P/01-capture-preservation.sh" after new-pg "$C/diagnostic"
bad bash "$P/02-compare-preservation.sh" "$C/before" "$C/diagnostic" "$C/compare-diagnostic"
printf tampered >> "$C/before/admin.tsv"
bad bash "$P/02-compare-preservation.sh" "$C/before" "$C/diagnostic" "$C/compare-tampered"
# Refuse evidence in the deployed tree, and refuse existing output.
bad bash "$P/01-capture-preservation.sh" after new-pg "$FAKE_TARGET/evidence"
bad bash "$P/03-export-site-files.sh" "$FAKE_OLD" old-pg "$FAKE_OLD/evidence"
bad bash "$P/03-export-site-files.sh" "$FAKE_OLD" old-pg "$C/before"
# Literal shell syntax in a product env must remain bytes; never evaluate it.
fixture
printf 'DTS_MDM_GATEWAY_UPSTREAM_AUTH_TOKEN=$(touch %s/pwned)\n' "$C" >> "$FAKE_OLD/.env"
ok export_bundle
ok plan
ok apply
ok test ! -e "$C/pwned"
# The exact bytes must survive in the target env.
ok grep -Fx "DTS_MDM_GATEWAY_UPSTREAM_AUTH_TOKEN=\$(touch $C/pwned)" "$FAKE_TARGET/.env"
# A SQL -c helper must not consume the next pasted/SSH-script command.
stdin_retained() {
 printf 'next-step\n' | bash -c 'set -euo pipefail; source "$1"; p2_system_id new-pg >/dev/null; IFS= read -r line; [[ $line == next-step ]]' sh "$P/lib.sh"
}
ok stdin_retained
# Removed metrics service keys may be absent only when unused in the target Compose.
fixture
printf 'PG_DB_METRICS=legacy-db\nPG_USER_METRICS=legacy-user\nPG_PWD_METRICS=legacy-fixture\n' >> "$FAKE_OLD/.env"
export_bundle >/dev/null
ok plan
bad grep -q '^PG_DB_METRICS=' "$C/plan/candidate/.env"
fixture
printf 'PG_DB_METRICS=legacy-db\n' >> "$FAKE_OLD/.env"
printf 'database: ${PG_DB_METRICS}\n' > "$FAKE_TARGET/docker-compose.legacy.yml"
export_bundle >/dev/null
bad plan
fixture
printf 'PG_DB_UNKNOWN_LEGACY=legacy-db\n' >> "$FAKE_OLD/.env"
export_bundle >/dev/null
bad plan
printf 'PASS %s phase2 cases; temporary filesystem and mocked Docker/inventory boundary\n' "$N"

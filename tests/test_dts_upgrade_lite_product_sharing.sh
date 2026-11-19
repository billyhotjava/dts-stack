#!/usr/bin/env bash
# Exercise the shipped plan/apply/rollback entry points without starting or stopping containers.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
package="$work/dts-stack"
site="$work/site"
mkdir -p "$package" "$site" "$work/images" "$work/extra" "$work/bin"
export REAL_DOCKER="$(command -v docker)"
cat > "$work/bin/docker" <<'SH'
#!/usr/bin/env bash
case " $* " in
  *" config "*|*" compose version "*) exec "$REAL_DOCKER" "$@" ;;
  *" ps "*) echo dts-dataservice ;;
esac
SH
chmod +x "$work/bin/docker"
export PATH="$work/bin:$PATH"
cat > "$site/docker-compose.legacy.yml" <<'YAML'
services:
  dts-platform:
    image: dts-platform:1.0.0
    environment:
      KEEP_SITE: "yes"
  dts-dataservice:
    image: dts-dataservice:1.0.0
    environment:
      TZ: Asia/Shanghai
    labels:
      - 'traefik.http.routers.dts-dataservice-openapi.rule=Host(`api.site.local`) && PathPrefix(`/openapi/mdm`)'
      - site.custom=preserve
YAML
printf 'LEGACY_STACK=true\nSITE_ONLY=preserve\n' > "$site/.env"
cp "$site/.env" "$work/original.env"
cp "$site/docker-compose.legacy.yml" "$work/original.yml"
cp "$root/docker-compose.legacy.yml" "$package/"
printf 'IMAGE_DTS_DATASERVICE=dts-dataservice:1.0.0\n' > "$package/imgversion.conf"
printf 'DTS_DATASERVICE_TO_PLATFORM_TOKEN=package-fixture-only\n' > "$package/.env"
manifest="$work/extra/release-manifest.json"
printf '{"images":[{"images":[{"tags":["dts-platform:1.0.0"]}]}]}\n' > "$manifest"
upgrade() {
  local action="$1" report="$2"
  shift 2
  "$root/bin/dts-upgrade-lite" "$action" --target "$site" --source "$package" \
    --report-dir "$work/$report" --images-dir "$work/images" --extra-dir "$work/extra" "$@" >/dev/null
}
upgrade plan unrelated
if grep -q '产品共享 Compose' "$work/unrelated/summary.md"; then exit 1; fi
printf '{"images":[{"images":[{"tags":["dts-dataservice:1.0.0"]}]}]}\n' > "$manifest"
upgrade plan plan
grep -q '待更新项：3' "$work/plan/summary.md"
cmp "$site/.env" "$work/original.env"
cmp "$site/docker-compose.legacy.yml" "$work/original.yml"
upgrade apply applied --yes --skip-db-backup
rendered() {
  "$REAL_DOCKER" compose --env-file "$site/.env" -f "$site/docker-compose.legacy.yml" config --format json
}
rendered | python3 -c '
import json, sys
s = json.load(sys.stdin)["services"]
p, d = s["dts-platform"], s["dts-dataservice"]
key = "DTS_DATASERVICE_TO_PLATFORM_TOKEN"
assert len(d["environment"][key]) == 64 and d["environment"][key] == p["environment"][key]
assert p["environment"]["KEEP_SITE"] == "yes"
assert d["labels"]["site.custom"] == "preserve"
assert d["labels"]["traefik.http.routers.dts-dataservice-openapi.rule"] == "Host(`api.site.local`) && PathPrefix(`/openapi`)"
'
cp "$site/.env" "$work/first.env"
cp "$site/docker-compose.legacy.yml" "$work/first.yml"
upgrade apply reapplied --yes --skip-db-backup
cmp "$work/first.env" "$site/.env"
cmp "$work/first.yml" "$site/docker-compose.legacy.yml"
"$root/bin/dts-upgrade-lite" rollback --target "$site" --backup-dir "$work/applied/backup" --report-dir "$work/rollback" >/dev/null
cmp "$work/original.env" "$site/.env"
cmp "$work/original.yml" "$site/docker-compose.legacy.yml"
# A non-stock restriction must not be removed while widening the router path.
sed -i 's|PathPrefix(`/openapi/mdm`)|PathPrefix(`/openapi/mdm`) \&\& ClientIP(`10.0.0.0/8`)|' "$site/docker-compose.legacy.yml"
cp "$site/docker-compose.legacy.yml" "$work/custom.yml"
if upgrade apply restricted --yes --skip-db-backup 2>"$work/restricted.log"; then exit 1; fi
grep -q '自定义路由' "$work/restricted.log"
cmp "$work/custom.yml" "$site/docker-compose.legacy.yml"
cmp "$work/original.env" "$site/.env"
cp "$work/original.yml" "$site/docker-compose.legacy.yml"
# A comment containing the standard expression must not mask a hardcoded binding.
sed -i '/KEEP_SITE:/a\      DTS_DATASERVICE_TO_PLATFORM_TOKEN: custom # ${DTS_DATASERVICE_TO_PLATFORM_TOKEN:-}' "$site/docker-compose.legacy.yml"
if upgrade plan mismatched 2>"$work/mismatched.log"; then exit 1; fi
grep -q '自定义配置' "$work/mismatched.log"
cp "$work/original.yml" "$site/docker-compose.legacy.yml"
# Quotes denoting an empty site value must not prevent generating the new credential.
printf 'DTS_DATASERVICE_TO_PLATFORM_TOKEN=""\n' >> "$site/.env"
upgrade apply empty --yes --skip-db-backup
test "$(grep -c '^DTS_DATASERVICE_TO_PLATFORM_TOKEN=.' "$site/.env")" = 1
rendered | python3 -c 'import json,sys; assert len(json.load(sys.stdin)["services"]["dts-platform"]["environment"]["DTS_DATASERVICE_TO_PLATFORM_TOKEN"]) == 64'
upgrade plan private
if grep -Fq 'package-fixture-only' "$work/private/"{env-plan.tsv,env.diff,report.html}; then exit 1; fi
site_key="$(sed -n 's/^DTS_DATASERVICE_TO_PLATFORM_TOKEN=//p' "$site/.env")"
if grep -Fq "$site_key" "$work/private/"{env-plan.tsv,env.diff,report.html}; then exit 1; fi
cp "$work/original.env" "$site/.env"
cp "$work/original.yml" "$site/docker-compose.legacy.yml"
printf '{"images":[{"images":[{"tags":["dts-platform:1.0.0"]}]}]}\n' > "$manifest"
upgrade apply unrelated-apply --yes --skip-db-backup
if grep -q '^DTS_DATASERVICE_TO_PLATFORM_TOKEN=' "$site/.env"; then exit 1; fi
cmp "$work/original.yml" "$site/docker-compose.legacy.yml"
echo "Product sharing plan, apply, rerun, rendered Compose and rollback passed"

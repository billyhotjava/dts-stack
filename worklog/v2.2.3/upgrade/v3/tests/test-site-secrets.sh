#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
T="$(mktemp -d)"; trap 'rm -rf -- "$T"' EXIT
mkdir "$T/bin"
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
if [[ ${FAKE_RUNNING:-0} == 1 ]]; then echo running-container; fi
MOCK
chmod +x "$T/bin/docker"; export PATH="$T/bin:$PATH"
KEYS=(AIRFLOW_FERNET_KEY ANALYTICS_ENCRYPTION_SECRET DTS_INFRA_ENCRYPTION_KEY
 OAUTH2_ADMIN_CLIENT_SECRET OAUTH2_PLATFORM_CLIENT_SECRET OPENMETADATA_JWT_SECRET)
for KEY in "${KEYS[@]}"; do
 printf '%s=fixture-old-%s\n' "$KEY" "$KEY" >> "$T/old.env"
 printf '%s=fixture-new-%s\n' "$KEY" "$KEY" >> "$T/new.env"
done
printf 'PG_SUPER_USER=fixture-user\nPG_SUPER_PASSWORD=fixture-password\n' >> "$T/old.env"
printf 'PG_SUPER_USER=fixture-user\nPG_SUPER_PASSWORD=fixture-password\nIMAGE_DTS_PLATFORM=dts-platform:1.0.0\nBASE_DOMAIN=new.example.invalid\n' >> "$T/new.env"
cp "$T/old.env" "$T/old-original.env"; cp "$T/new.env" "$T/new-original.env"
COUNT=0
ok() { "$@" > "$T/out.log" 2>&1 || { cat "$T/out.log";exit 1; };COUNT=$((COUNT+1)); }
bad() { if "$@" > "$T/out.log" 2>&1; then echo "Unexpected success: $*" >&2;exit 1;fi;COUNT=$((COUNT+1)); }
TOOL="$DIR/../site-secrets.sh"
ok bash "$TOOL" --help
ok bash "$TOOL" plan "$T/old.env" "$T/new.env" "$T/plan"
cmp "$T/new.env" "$T/new-original.env"
test "$(awk -F '\t' '$2=="CHANGED"{n++}END{print n}' "$T/plan/keys.tsv")" = 6
bad env FAKE_RUNNING=1 bash "$TOOL" apply "$T/plan" test --yes
printf '# drift\n' >> "$T/new.env"
bad bash "$TOOL" apply "$T/plan" test --yes
cp "$T/new-original.env" "$T/new.env"
printf '# drift\n' >> "$T/old.env"
bad bash "$TOOL" apply "$T/plan" test --yes
cp "$T/old-original.env" "$T/old.env"
cp "$T/plan/after.env" "$T/after-original"
printf '# tamper\n' >> "$T/plan/after.env"
bad bash "$TOOL" apply "$T/plan" test --yes
cp "$T/after-original" "$T/plan/after.env"
ok bash "$TOOL" apply "$T/plan" test --yes
for KEY in "${KEYS[@]}"; do grep -qx "$KEY=fixture-old-$KEY" "$T/new.env";done
grep -qx 'IMAGE_DTS_PLATFORM=dts-platform:1.0.0' "$T/new.env"
grep -qx 'BASE_DOMAIN=new.example.invalid' "$T/new.env"
! grep -q fixture "$T/out.log"
bad bash "$TOOL" apply "$T/plan" test --yes
cp "$T/new-original.env" "$T/new.env"
printf 'AIRFLOW_FERNET_KEY=duplicate\n' >> "$T/old.env"
bad bash "$TOOL" plan "$T/old.env" "$T/new.env" "$T/duplicate"
cp "$T/old-original.env" "$T/old.env"
sed -i 's/PG_SUPER_PASSWORD=fixture-password/PG_SUPER_PASSWORD=different/' "$T/new.env"
bad bash "$TOOL" plan "$T/old.env" "$T/new.env" "$T/pg-difference"
cp "$T/new-original.env" "$T/new.env"
ln -s "$T/new.env" "$T/link.env"
bad bash "$TOOL" plan "$T/old.env" "$T/link.env" "$T/link-plan"
sed -i '/AIRFLOW_FERNET_KEY=/d' "$T/old.env"
bad bash "$TOOL" plan "$T/old.env" "$T/new.env" "$T/missing"
printf 'PASS %s secret migration cases; no secret values logged; domains/images preserved.\n' "$COUNT"

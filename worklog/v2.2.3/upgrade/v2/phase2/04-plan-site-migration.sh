#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
[[ $# -ge 4 ]] || v2_die '用法: 04-plan-site-migration.sh OLD_BUNDLE TARGET_ROOT PG_CONTAINER NEW_PLAN [--compose-file RELATIVE_FILE ...]'
OLD=$1; TARGET=$2; PG=$3; PLAN=$4; shift 4
p2_verify_seal "$OLD"; p2_pg_root "$PG"; [[ $TARGET == "$P2_ROOT" ]] || v2_die '目标根目录与 PG Compose 身份不符'
p2_external "$PLAN" "$TARGET"; p2_external "$OLD" "$TARGET"; v2_fresh "$PLAN"
[[ $(p2_system_id "$PG") == "$(v2_meta "$OLD/source.tsv" pg_system_identifier)" ]] || v2_die '源配置不属于此 PG 集群，不能混用密钥'
ARGS=(inventory --target "$TARGET" --anchor "$PG" --output "$PLAN/inventory")
if [[ $# == 0 ]]; then set -- --compose-file docker-compose.legacy.yml; fi
install -d -m700 "$PLAN" "$PLAN/before" "$PLAN/candidate" "$PLAN/fingerprints"
while (( $# )); do
 [[ $# -ge 2 && $1 == --compose-file && $2 != /* && $2 != *..* && -f $TARGET/$2 ]] || v2_die 'Compose 参数非法'
 ARGS+=(--compose-file "$2"); printf '%s\n' "$2" >> "$PLAN/compose-files.txt"; shift 2
done
bash "$P2_OPS/run-ops.sh" "${ARGS[@]}" > "$PLAN/inventory.log" 2>&1
[[ $(v2_meta "$PLAN/inventory/meta.tsv" project) == "$P2_PROJECT" ]] || v2_die '盘点项目不同'
printf 'target\t%s\nproject\t%s\nsource_frozen\t%s\n' "$TARGET" "$P2_PROJECT" "$(v2_meta "$OLD/source.tsv" frozen)" > "$PLAN/meta.tsv"
declare -A OLD_ENV=() NEW_ENV=()
v2_env_read "$OLD/site/.env" OLD_ENV; v2_env_read "$TARGET/.env" NEW_ENV
for KEY in $(printf '%s\n' "${!OLD_ENV[@]}" | sort); do
 [[ $KEY == PG_* ]] || continue
 if [[ -z ${NEW_ENV[$KEY]+x} ]]; then
  case "$KEY" in
  PG_DB_METRICS|PG_USER_METRICS|PG_PWD_METRICS)
   while IFS= read -r FILE; do
    if grep -Eq "dts-metrics|$KEY" "$TARGET/$FILE"; then v2_die "目标仍引用旧 metrics 配置，不能省略: $KEY"; fi
   done < "$PLAN/compose-files.txt"
   printf '%s\tOLD_ONLY_UNUSED_METRICS_REVIEWED\n' "$KEY" >> "$PLAN/pg-legacy-keys.tsv"
   continue ;;
  *) v2_die "PG 配置缺失，单独核实后再生成计划: $KEY" ;;
  esac
 fi
 [[ ${OLD_ENV[$KEY]} == "${NEW_ENV[$KEY]}" ]] || v2_die "PG 配置不同，单独核实后再生成计划: $KEY"
done
bash "$P2_OPS/site-secrets.sh" plan "$OLD/site/.env" "$TARGET/.env" "$PLAN/secrets" > "$PLAN/secrets.log" 2>&1
p2_mdm_env "$OLD/site/.env" "$PLAN/secrets/after.env" "$PLAN/merged.env"
INDEX=0
for REL in .env "${P2_RESOURCES[@]}"; do
 [[ $REL == .env || -e $OLD/site/$REL ]] || continue
 p2_selected_path "$TARGET" "$REL"
 p2_fingerprint "$TARGET/$REL" "$PLAN/fingerprints/$INDEX.before"
 install -d -m700 "$PLAN/before/$(dirname -- "$REL")" "$PLAN/candidate/$(dirname -- "$REL")"
 if [[ -e $TARGET/$REL ]]; then cp -a --reflink=never -- "$TARGET/$REL" "$PLAN/before/$REL"; cp -a --reflink=never -- "$TARGET/$REL" "$PLAN/candidate/$REL"; fi
 if [[ $REL == .env ]]; then cat "$PLAN/merged.env" > "$PLAN/candidate/.env"
 elif [[ $REL == config/mdm ]]; then
  [[ -d $OLD/site/$REL ]] || v2_die 'MDM 配置必须为目录'
  if [[ -d $PLAN/candidate/$REL ]]; then cp -a -- "$OLD/site/$REL/." "$PLAN/candidate/$REL/"; else cp -a -- "$OLD/site/$REL" "$PLAN/candidate/$REL"; fi
 else
  # Existing different resource files must be reviewed separately, never silently overwritten.
  while IFS= read -r -d '' FILE; do
   NAME=${FILE#"$OLD/site/$REL/"}
   if [[ -e $TARGET/$REL/$NAME ]]; then [[ -f $TARGET/$REL/$NAME ]] && cmp -s "$FILE" "$TARGET/$REL/$NAME" || v2_die "资源同名内容不同，先处理冲突: $REL/$NAME"; fi
  done < <(find "$OLD/site/$REL" -type f -print0)
  if [[ -d $PLAN/candidate/$REL ]]; then cp -an -- "$OLD/site/$REL/." "$PLAN/candidate/$REL/"; else cp -a -- "$OLD/site/$REL" "$PLAN/candidate/$REL"; fi
 fi
 p2_match "$TARGET/$REL" "$PLAN/fingerprints/$INDEX.before"
 p2_fingerprint "$PLAN/candidate/$REL" "$PLAN/fingerprints/$INDEX.after"
 printf '%s\t%s\n' "$INDEX" "$REL" >> "$PLAN/paths.tsv"
 INDEX=$((INDEX+1))
done
# Non-secret key-level report. Actual candidate env/YAML and full inventory remain private.
declare -A AFTER_ENV=(); v2_env_read "$PLAN/candidate/.env" AFTER_ENV
for KEY in $(printf '%s\n' "${!AFTER_ENV[@]}" | sort); do
 STATE=UNCHANGED; [[ ${NEW_ENV[$KEY]:-} == "${AFTER_ENV[$KEY]}" ]] || STATE=CHANGED
 printf '%s\t%s\n' "$KEY" "$STATE" >> "$PLAN/env-keys.tsv"
done
p2_seal "$PLAN"
printf 'PLAN_ONLY %s；先私下审查 env-keys.tsv、candidate/config/mdm 及路径清单。未修改部署。\n' "$PLAN"

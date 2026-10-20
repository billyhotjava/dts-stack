#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load; v2_yes "$@"; v2_require 05-start-postgres; v2_assert_only_pg; v2_check_image_refs
# Minimal startup isolation, not migration of MDM data or old business settings.
V2_ENV_DIR="$(mktemp -d "$DTS_DEPLOY_ROOT/.v2-hold-mdm.XXXXXXXX")"
V2_ENV_STAGE="$V2_ENV_DIR/site.env"
v2_write_mdm_hold "$DTS_DEPLOY_ROOT/.env" "$V2_ENV_STAGE"
chmod 600 "$V2_ENV_STAGE"; mv -T -- "$V2_ENV_STAGE" "$DTS_DEPLOY_ROOT/.env"
rmdir -- "$V2_ENV_DIR"
v2_psql "$DTS_AIRFLOW_DATABASE" > "$DTS_WORK_ROOT/private/dags-before-pause.tsv" <<'SQL'
\pset format unaligned
\pset tuples_only on
BEGIN READ ONLY;
SELECT dag_id,is_paused FROM dag ORDER BY dag_id;
DO $guard$ BEGIN
 IF EXISTS(SELECT 1 FROM dag_run WHERE state IN ('queued','running')) OR
 EXISTS(SELECT 1 FROM task_instance WHERE state IN ('scheduled','queued','running','restarting','up_for_retry','up_for_reschedule','deferred'))
 THEN RAISE EXCEPTION 'Active runs/tasks require review before scheduler startup'; END IF;
END $guard$;
ROLLBACK;
SQL
v2_compose run --rm --no-deps "$DTS_AIRFLOW_SERVICE" airflow dags pause --treat-dag-id-as-regex --yes '.*' >> "$DTS_WORK_ROOT/private/pause-dags.log" 2>&1
[[ $(v2_psql "$DTS_AIRFLOW_DATABASE" -Atc 'SELECT count(*) FROM dag WHERE NOT is_paused') == 0 ]] || v2_die '仍有未暂停 DAG'
v2_mark 06-freeze-background-jobs
printf 'PASS 已暂停现有 DAG，并关闭 MDM 自动同步开关；上游回调和平台业务入口还需保持维护冻结。\n'

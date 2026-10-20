#!/usr/bin/env bash
# 第一阶段：恢复当前新版本容器启动。复制到工具目录之外后修改，不填写密码/token。
# export DTS_V2_SETTINGS=/data/dts-upgrade-work/site-settings.sh
DTS_DEPLOY_ROOT=/data/dts-stack
DTS_PROJECT=dts-stack
DTS_COMPOSE_FILES=(docker-compose.legacy.yml)
DTS_PG_CONTAINER=dts-stack_dts-pg_1
DTS_PG_SERVICE=dts-pg
DTS_PG_ROOT="$DTS_DEPLOY_ROOT/services/dts-pg/data"
DTS_PG_SUBDIR=pgdata
DTS_PG_LOG_DIR="$DTS_DEPLOY_ROOT/logs/postgresql"
# 旧数据来源 PG 的实际 .Image，不能填 postgres:17.6 这样的 tag。
DTS_EXPECTED_PG_IMAGE_ID=CHANGE_ME
# 每次维护一个唯一目录；不能放在部署目录里面，不要动态生成日期。
DTS_WORK_ROOT=/data/dts-upgrade-work/v223-startup-CHANGE_ME
DTS_AIRFLOW_DATABASE=airflow
DTS_AIRFLOW_SERVICE=dts-airflow-webserver
DTS_ONE_SHOT_SERVICES=(dts-airflow-init dts-openmetadata-init dts-openmetadata-ingestion)
DTS_HEALTH_TIMEOUT=180

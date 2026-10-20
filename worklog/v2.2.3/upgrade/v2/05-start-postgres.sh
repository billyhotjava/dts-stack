#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load; v2_yes "$@"; v2_require 04-fix-pg-permissions; v2_assert_stopped; v2_check_image_refs
v2_compose up -d --no-deps --no-build --force-recreate "$DTS_PG_SERVICE" > "$DTS_WORK_ROOT/private/start-pg.log" 2>&1
v2_wait_pg
v2_psql postgres -Atc 'BEGIN READ ONLY; SELECT 1; ROLLBACK;' > "$DTS_WORK_ROOT/private/pg-connection.txt"
[[ $(docker inspect "$DTS_PG_CONTAINER" --format '{{.Image}}') == "$DTS_EXPECTED_PG_IMAGE_ID" ]] || v2_die '运行 PG Image ID 不符'
v2_mark 05-start-postgres
printf 'PASS 仅 PG 启动，pg_isready、容器内实际 SQL 连接及运行镜像 ID 检查通过。\n'

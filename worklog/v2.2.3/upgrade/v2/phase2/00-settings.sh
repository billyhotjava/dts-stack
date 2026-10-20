#!/usr/bin/env bash
# Copy outside the tool bundle, edit, then source your own file; never source product .env.
DTS_PHASE2=/data/dts-upgrade-tools/upgrade/v2/phase2
DTS_PHASE2_TARGET=/data/dts-stack
DTS_PHASE2_PG=dts-stack_dts-pg_1
# Used on the OLD host only. Adapt to the customer's actual original directory/container.
DTS_PHASE2_OLD_ROOT=/opt/s10-stack/06patch
DTS_PHASE2_OLD_PG=06patch_dts-pg_1
# Stable, unique maintenance identifier. Do not reuse an existing output directory.
DTS_PHASE2_CASE=/data/dts-upgrade-evidence/phase2-CHANGE_ME
DTS_PHASE2_OLD_BUNDLE="$DTS_PHASE2_CASE/old-site"
DTS_PHASE2_PLAN="$DTS_PHASE2_CASE/site-plan"
DTS_PHASE2_COMPOSE_FILES=(docker-compose.legacy.yml)

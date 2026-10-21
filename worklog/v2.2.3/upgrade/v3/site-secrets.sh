#!/usr/bin/env bash
# Controlled site configuration migration; never evaluates environment contents.
set -euo pipefail
umask 077
export LC_ALL=C
if [[ ${1:-} == --help || $# == 0 ]]; then
 cat <<'HELP'
site-secrets.sh plan OLD_ENV TARGET_ENV NEW_REPORT_DIR
site-secrets.sh apply REPORT_DIR STOPPED_COMPOSE_PROJECT --yes
Bash 4.4+, GNU coreutils; Docker required for apply. No Python/jq.
Plan copies only six database-bound secrets, never image refs, domains or paths.
The report contains private before/after .env files: keep outside Git/deployment.
HELP
 exit 0
fi
MODE=$1; shift
KEYS=(AIRFLOW_FERNET_KEY ANALYTICS_ENCRYPTION_SECRET DTS_INFRA_ENCRYPTION_KEY
 OAUTH2_ADMIN_CLIENT_SECRET OAUTH2_PLATFORM_CLIENT_SECRET OPENMETADATA_JWT_SECRET)
if [[ $MODE == plan ]]; then
 [[ $# == 3 ]] || exit 2
 OLD=$1 TARGET=$2 REPORT=$3
 [[ $OLD == /* && $TARGET == /* && $REPORT == /* && $OLD != "$TARGET" ]] || exit 2
 [[ -f $OLD && ! -L $OLD && -f $TARGET && ! -L $TARGET && ! -e $REPORT && ! -L $REPORT ]] || exit 2
 [[ $TARGET != *$'\n'* && $OLD != *$'\n'* ]] || exit 2
 install -d -m 700 "$REPORT"
 declare -A CHOSEN=() OLD_LINES=() TARGET_SEEN=() OLD_PG=()
 for KEY in "${KEYS[@]}"; do CHOSEN[$KEY]=1; done
 while IFS= read -r LINE || [[ -n $LINE ]]; do
  if [[ $LINE =~ ^([A-Z][A-Z0-9_]*)= ]]; then
   KEY=${BASH_REMATCH[1]}
   if [[ $KEY =~ ^PG_(SUPER_USER|SUPER_PASSWORD|DB_.*|USER_.*|PWD_.*)$ ]]; then OLD_PG[$KEY]=$LINE; fi
   if [[ -n ${CHOSEN[$KEY]:-} ]]; then
    [[ -z ${OLD_LINES[$KEY]:-} ]] || { echo "Duplicate source key: $KEY" >&2;exit 2; }
    VALUE=${LINE#*=}
    [[ -n $VALUE && $VALUE != '""' && $VALUE != "''" ]] || { echo "Empty source key: $KEY" >&2;exit 2; }
    OLD_LINES[$KEY]=$LINE
   fi
  fi
 done < "$OLD"
 for KEY in "${KEYS[@]}"; do [[ -n ${OLD_LINES[$KEY]:-} ]] || { echo "Missing source key: $KEY" >&2;exit 2; }; done
 cp -p -- "$TARGET" "$REPORT/before.env"
 : > "$REPORT/after.env"; : > "$REPORT/keys.tsv"
 while IFS= read -r LINE || [[ -n $LINE ]]; do
  if [[ $LINE =~ ^([A-Z][A-Z0-9_]*)= ]]; then
   KEY=${BASH_REMATCH[1]}
   if [[ -n ${OLD_PG[$KEY]:-} && $LINE != "${OLD_PG[$KEY]}" ]]; then echo "PG credential/name differs; review separately: $KEY" >&2;exit 2; fi
   if [[ -n ${CHOSEN[$KEY]:-} ]]; then
    [[ -z ${TARGET_SEEN[$KEY]:-} ]] || { echo "Duplicate target key: $KEY" >&2;exit 2; }
    TARGET_SEEN[$KEY]=1
    STATE=UNCHANGED; [[ $LINE == "${OLD_LINES[$KEY]}" ]] || STATE=CHANGED
    printf '%s\t%s\n' "$KEY" "$STATE" >> "$REPORT/keys.tsv"
    LINE=${OLD_LINES[$KEY]}
   fi
  fi
  printf '%s\n' "$LINE" >> "$REPORT/after.env"
 done < "$TARGET"
 for KEY in "${KEYS[@]}"; do [[ -n ${TARGET_SEEN[$KEY]:-} ]] || { echo "Missing target key: $KEY" >&2;exit 2; }; done
 printf '%s\n' "$OLD" > "$REPORT/source.path"
 printf '%s\n' "$TARGET" > "$REPORT/target.path"
 sha256sum "$OLD" | cut -d ' ' -f1 > "$REPORT/source.digest"
 sha256sum "$TARGET" | cut -d ' ' -f1 > "$REPORT/target.digest"
 sha256sum "$REPORT/after.env" | cut -d ' ' -f1 > "$REPORT/after.digest"
 printf 'PLAN_READY\n' > "$REPORT/STATE"
 cat "$REPORT/keys.tsv"
 printf 'PLAN_ONLY: target unchanged; report contains private environment files.\n'
elif [[ $MODE == apply ]]; then
 [[ $# == 3 && $3 == --yes ]] || exit 2
 REPORT=$1 PROJECT=$2
 [[ $(cat "$REPORT/STATE") == PLAN_READY ]] || exit 2
 OLD="$(cat "$REPORT/source.path")"; TARGET="$(cat "$REPORT/target.path")"
 [[ -f $OLD && ! -L $OLD && -f $TARGET && ! -L $TARGET ]] || exit 2
 [[ -z $(docker ps -q --filter "label=com.docker.compose.project=$PROJECT") ]] || { echo 'Project must be stopped' >&2;exit 2; }
 [[ $(sha256sum "$OLD" | cut -d ' ' -f1) == "$(cat "$REPORT/source.digest")" &&
    $(sha256sum "$TARGET" | cut -d ' ' -f1) == "$(cat "$REPORT/target.digest")" &&
    $(sha256sum "$REPORT/after.env" | cut -d ' ' -f1) == "$(cat "$REPORT/after.digest")" ]] || { echo 'Plan drift or tampering' >&2;exit 2; }
 LOCK="$(dirname -- "$TARGET")/.dts-upgrade-secret-lock"
 mkdir "$LOCK"
 STAGE=''
 trap '[[ -z $STAGE ]] || rm -f -- "$STAGE"; rmdir -- "$LOCK"' EXIT
 STAGE="$(mktemp "$(dirname -- "$TARGET")/.env.dts-upgrade.XXXXXX")"
 cat "$REPORT/after.env" > "$STAGE"
 chmod --reference="$TARGET" "$STAGE"
 chown --reference="$TARGET" "$STAGE"
 mv -T -- "$STAGE" "$TARGET"
 STAGE=''
 printf 'APPLIED\n' > "$REPORT/STATE"
 printf 'APPLIED: six old secrets retained; other target settings preserved; services not started.\n'
else exit 2
fi

#!/usr/bin/env bash
# Shared by fix-platform-ingestion.sh and diagnose.sh: marks the output lines that need attention.
# Colors go to the terminal only, never into console.log. DTS_COLOR=auto (default: on a terminal unless
# NO_COLOR is set), always or never.
DTS_COLOR=${DTS_COLOR:-auto}
[[ $DTS_COLOR =~ ^(auto|always|never)$ ]] || { echo 'STOP: DTS_COLOR must be auto, always or never' >&2; return 2; }

# Sets DTS_PAINT=yes when output to file descriptor $1 gets colors (call it before redirecting that
# descriptor, and not inside $(...), where it is a pipe).
dts_paint_for() {
 DTS_PAINT=no
 case $DTS_COLOR in
 always) DTS_PAINT=yes ;;
 auto) if [[ -t $1 && -z ${NO_COLOR:-} && ${TERM:-dumb} != dumb ]]; then DTS_PAINT=yes; fi ;;
 esac
 return 0
}

# Sets DTS_LEVEL for one line: stop (handle it before going on), warn (read it), ok (a check passed or
# a lock was proven safe to handle), step (a heading) or empty; a leading "<n>: " (attention lists) is
# ignored. DTS_CAUSE carries the lines indented under "failed during startup. Why, from its log:", which
# count as warn; callers set it to no before the first line.
dts_level_of() {
 local t=$1
 if [[ $t =~ ^\ *[0-9]+:\ (.*)$ ]]; then t=${BASH_REMATCH[1]}; fi
 DTS_LEVEL=''
 case $t in
 STOP*|'FAILED stage='*|ERROR:*|psql:*ERROR:*|*' failed during startup. Why, from its log:'|*' NOT HEALTHY after '*|*' FAILED after '*|\
 '   UNKNOWN'*|'   ACTIVE'*|*'<== 镜像装错'*)
  DTS_LEVEL=stop ;;
 WARN*|/*.log:[0-9]*:*|*'> NOTE:'*|*'OUTSIDE THE PROJECT'*|*'(NOT in this project)'*|*'still running: '*|*'lock left in place'*|\
 *'DIFFERENT or unreadable'*|*'did not show the lock poll'*|*' and is working: '*|*'    blocked by pid '*|\
 *'> liquibase state: UNKNOWN'|*'> liquibase state: ACTIVE'|*'> liquibase state: WAITING'|*'; lock held by '*|*'<=='*|'   ['*']'*)
  DTS_LEVEL=warn ;;
 'PASS:'*|'CHECK PASS'*|*'> result: PASS'|*' only waits for the lock '*|*' is no running platform/ingestion container '*|\
 '   锁空闲'*|'   WAITING（已证实）'*)
  DTS_LEVEL=ok ;;
 '['[0-9]/9']'*|'== '[0-9]*|'== 需要关注'*)
  DTS_LEVEL=step ;;
 esac
 if [[ ${DTS_CAUSE:-no} == yes && $t == '  '* ]]; then DTS_LEVEL=${DTS_LEVEL:-warn}; else DTS_CAUSE=no; fi
 if [[ $t == *' failed during startup. Why, from its log:' ]]; then DTS_CAUSE=yes; fi
 return 0
}

# Copies stdin to stdout line by line (so progress shows at once), coloring each line by its level when
# DTS_PAINT=yes.
dts_highlight() {
 [[ ${DTS_PAINT:-no} == yes ]] || { cat; return 0; }
 local line DTS_CAUSE=no
 local -A color=([stop]=$'\e[1;31m' [warn]=$'\e[33m' [ok]=$'\e[32m' [step]=$'\e[1;36m')
 while IFS= read -r line || [[ -n $line ]]; do
  dts_level_of "$line"
  if [[ -n $DTS_LEVEL ]]; then printf '%s%s\e[0m\n' "${color[$DTS_LEVEL]}" "$line"; else printf '%s\n' "$line"; fi
 done
 return 0
}

# The stop and warn lines of FILE, with the cause lines of a failed start, as "<line number>: <line>".
dts_attention() {
 local line n=0 DTS_CAUSE=no
 while IFS= read -r line || [[ -n $line ]]; do
  n=$((n + 1))
  dts_level_of "$line"
  if [[ $DTS_LEVEL == stop || $DTS_LEVEL == warn ]]; then printf '%d: %s\n' "$n" "$line"; fi
 done < "$1"
 return 0
}

# Prints the closing "== 需要关注" block for log FILE, whose line numbers WHERE names; with ATTENTION, the
# list is also saved there.
dts_attention_block() {
 local file=$1 where=$2 attention=${3:-} list
 list=$(dts_attention "$file")
 if [[ -n $attention ]]; then if [[ -n $list ]]; then printf '%s\n' "$list"; fi > "$attention"; fi
 if [[ -n $list ]]; then
  printf '== 需要关注：%s 行（红色先处理，黄色要看；行号对应%s%s；处理方法见 om.html「出错怎么办」）\n' \
   "$(wc -l <<< "$list")" "$where" "${attention:+，另存在 ${attention##*/}}"
  sed 's/^/  /' <<< "$list"
 else
  printf '== 需要关注：无（没有 STOP、WARN 或需要处理的行）\n'
 fi
}

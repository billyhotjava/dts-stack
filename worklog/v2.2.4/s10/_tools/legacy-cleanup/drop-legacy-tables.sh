#!/usr/bin/env bash
# 06patch 旧数据清理：默认只处理旧表/旧 stg_ 视图；--tasks-only 只处理历史接入任务。
# 用同一份清单；不删除模型记录，不删除已由当前模型管理的表。平台里还没有对应模型的表（如从 06patch 数据重来）也按清单处理。
#   bash drop-legacy-tables.sh check -f tables-pm-v2.txt
#   bash drop-legacy-tables.sh apply -f tables-pm-v2.txt
#   bash drop-legacy-tables.sh check --tasks-only -f tables-pm-v2.txt
#   bash drop-legacy-tables.sh apply --tasks-only -f tables-pm-v2.txt
# 旧文件任务缺少密级封存时，root 可显式加 --legacy-maintenance，使用接入服务鉴权删除并保留审计。
# 维护模式仍需平台账号登录，沿用真实操作者与角色；不补造密级，不直接改任务库。
# 任务清理时交互输入平台账号和密码；密码不保存。自动执行可用 --cookie-file <仅 root 可读的会话文件>。
# 任务模式仅匹配本机目标库及清单内目标；现代接入、模型绑定和清单外任务保留；跨表任务越界会中止。
# 执行前备份到 BACKUP_DIR（默认 /var/tmp）；任务经正式 API 软删除并清理调度制品，历史记录保留。
# 重复演练需先通过平台撤下当前模型，再清理任务和表；本工具不会恢复旧表。
# list 库.schema：列出可处理的表；-y：跳过执行确认。建议先 check、再 apply。
# 容器及平台库自动读取运行配置；PG_CONTAINER / PLATFORM_CONTAINER / PLATFORM_DB 可显式指定。
set -euo pipefail
umask 077

BACKUP_DIR=${BACKUP_DIR:-/var/tmp}
IDENT='^[a-z_][a-z0-9_]{0,62}$'
TS=$(date +%Y%m%d-%H%M%S)

die()   { echo "停止：$*" >&2; exit 1; }
usage() { sed -n '2,11p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

# ---------- 参数 ----------
# 历史任务单独处理，保持原有表清理路径的权限和归属检查。
for legacy_argument in "$@"; do
  if [ "$legacy_argument" = --tasks-only ]; then
    python3 - "$@" <<'LEGACY_TASK_PY'
import argparse
import getpass
from http.cookies import SimpleCookie
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
from urllib.parse import urlsplit


def run(arguments, **kwargs):
    return subprocess.run(arguments, check=True, **kwargs)


def output(arguments, **kwargs):
    return subprocess.check_output(arguments, universal_newlines=True, **kwargs).strip()


def container(service):
    names = output(['docker', 'ps', '--filter', 'label=com.docker.compose.service=' + service, '--format', '{{.Names}}']).splitlines()
    if len(names) != 1:
        raise RuntimeError('找不到唯一的运行中容器：' + service)
    return names[0]


def read_targets(arguments):
    lines = list(arguments.targets)
    for path in arguments.files:
        lines.extend(Path(path).read_text().splitlines())
    targets = set()
    for line in lines:
        value = line.split('#', 1)[0].strip()
        if not value:
            continue
        if not re.fullmatch(r'[a-z_][a-z0-9_]{0,62}(\.[a-z_][a-z0-9_]{0,62}){2}', value):
            raise ValueError('清单必须使用 库.schema.表：' + value)
        targets.add(tuple(value.split('.')))
    if not targets:
        raise ValueError('清单没有目标表')
    return targets


def task_targets(task):
    writer = task.get('destination_config') or {}
    schema = writer.get('schema') or 'public'
    tables, urls = set(), set()

    def table(value):
        if isinstance(value, list):
            for item in value:
                table(item)
        elif isinstance(value, str) and value.strip():
            value = value.strip().lower()
            tables.add(value if '.' in value else schema + '.' + value)

    def url(value):
        if isinstance(value, list):
            for item in value:
                url(item)
        elif isinstance(value, str) and value:
            urls.add(value)

    for item in task.get('table_mapping') or []:
        table(item.get('target'))
    table((task.get('source_config') or {}).get('_fileLanding', {}).get('targetTable'))
    table(writer.get('table'))
    url(writer.get('jdbcUrl'))
    connections = writer.get('connection') or []
    if isinstance(connections, dict):
        connections = [connections]
    for connection in connections:
        table(connection.get('table'))
        url(connection.get('jdbcUrl'))
    destinations = set()
    for jdbc in urls:
        if not jdbc.startswith('jdbc:postgresql://'):
            continue
        parsed = urlsplit(jdbc[5:])
        database = parsed.path.lstrip('/')
        for target in tables:
            if re.fullmatch(r'[a-z_][a-z0-9_]*\.[a-z_][a-z0-9_]*', target):
                destinations.add((parsed.hostname, database, *target.split('.')))
    return tables, destinations


def select_legacy_tasks(tasks, targets, hosts):
    selected = []
    requested_tables = {schema + '.' + name for _, schema, name in targets}
    for task in tasks:
        if str(task.get('status', '')).lower() == 'deleted':
            continue
        source = task.get('source_config') or {}
        writer = task.get('destination_config') or {}
        if source.get('_fileLanding') is not None or 'modelTarget' in writer:
            continue
        if task.get('source_type') not in ('txtfilereader', 'excelreader'):
            continue
        tables, destinations = task_targets(task)
        local = {(db, schema, name) for host, db, schema, name in destinations if host in hosts}
        if not local.intersection(targets):
            if tables.intersection(requested_tables) and not destinations:
                raise RuntimeError('旧任务 %s 的目标库无法确认，停止清理' % task['id'])
            continue
        if not destinations or any(host not in hosts or (db, schema, name) not in targets for host, db, schema, name in destinations):
            raise RuntimeError('旧任务 %s 还写入清单外的目标，停止清理' % task['id'])
        selected.append(task)
    return selected


def api(platform, port, method, path, cookie=None, body=None, base_url=None, headers=None):
    config = ['url = ' + json.dumps((base_url or 'http://localhost:' + port).rstrip('/') + '/api/' + path),
              'request = ' + json.dumps(method), 'header = "Content-Type: application/json"']
    for name, value in (headers or {}).items():
        config.append('header = ' + json.dumps(name + ': ' + value))
    if cookie:
        config.append('header = ' + json.dumps('Cookie: portal_session=' + cookie))
    if body is not None:
        config.append('data = ' + json.dumps(json.dumps(body, ensure_ascii=False), ensure_ascii=False))
    result = run(['docker', 'exec', '-i', platform, 'curl', '-sS', '--connect-timeout', '10', '--max-time', '90',
                  '--config', '-', '-D', '/dev/stderr', '-w', '\nHTTP_STATUS:%{http_code}'],
                 input='\n'.join(config) + '\n', universal_newlines=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    raw, _, status = result.stdout.rpartition('\nHTTP_STATUS:')
    response = json.loads(raw) if raw.strip() else {}
    if status not in ('200', '204'):
        raise RuntimeError('%s %s 返回 %s：%s' % (method, path, status, str(response.get('detail') or response.get('message', '请求失败'))[:300]))
    return response, result.stderr



def maintenance_headers(identity, token):
    roles = identity.get('roles') or []
    if not identity.get('authenticated') or not set(roles).intersection({'ROLE_ADMIN', 'ROLE_OP_ADMIN', 'ROLE_INST_DATA_OWNER'}):
        raise RuntimeError('遗留维护模式需要已登录的平台管理员或机构数据负责人')
    name = identity.get('name') or ''
    if not re.fullmatch(r'[A-Za-z0-9._@-]{1,128}', name) or any(not re.fullmatch(r'ROLE_[A-Z0-9_]+', role) for role in roles):
        raise RuntimeError('无法确认可转发的真实操作者身份')
    if not token:
        raise RuntimeError('未配置平台到接入服务的鉴权凭据')
    return {'X-DTS-Service': 'dts-platform', 'X-DTS-Service-Token': token,
            'X-DTS-User': name, 'X-DTS-Roles': ','.join(roles)}


def main():
    parser = argparse.ArgumentParser(description='只清理清单对应的 06patch 历史文件接入任务，不删除模型或物理表')
    parser.add_argument('command', choices=['check', 'apply'])
    parser.add_argument('--tasks-only', action='store_true', required=True)
    parser.add_argument('-f', dest='files', action='append', default=[])
    parser.add_argument('-y', action='store_true')
    parser.add_argument('--legacy-maintenance', action='store_true', help='root 专用：用现有接入服务鉴权及真实登录身份撤下旧任务，不修改密级')
    parser.add_argument('--username')
    parser.add_argument('--cookie-file', type=Path)
    parser.add_argument('targets', nargs='*')
    args = parser.parse_args()
    if args.legacy_maintenance and os.geteuid() != 0:
        raise RuntimeError('遗留维护模式只能在部署服务器的 root 终端执行')
    targets = read_targets(args)
    pg = os.environ.get('PG_CONTAINER') or container('dts-pg')
    platform = os.environ.get('PLATFORM_CONTAINER') or container('dts-platform')
    settings = json.loads(output(['docker', 'inspect', platform]))[0]
    env = dict(value.split('=', 1) for value in settings['Config']['Env'] if '=' in value)
    jdbc = env.get('SPRING_DATASOURCE_URL', '')
    match = re.fullmatch(r'jdbc:postgresql://[^/]+/([a-z_][a-z0-9_]*)(?:\?.*)?', jdbc)
    database = os.environ.get('PLATFORM_DB') or (match[1] if match else '')
    if not re.fullmatch(r'[a-z_][a-z0-9_]*', database):
        raise RuntimeError('无法从运行配置确定平台数据库')
    pg_settings = json.loads(output(['docker', 'inspect', pg]))[0]
    hosts = {pg, pg_settings['Config']['Hostname'], urlsplit(jdbc[5:]).hostname}
    for network in pg_settings['NetworkSettings']['Networks'].values():
        hosts.update(network.get('Aliases') or [])

    def query(statement):
        return output(['docker', 'exec', '-i', pg, 'sh', '-c',
                       'exec psql -X -q -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d "$0" -At', database], input=statement)

    def current_tasks():
        return json.loads(query("select coalesce(jsonb_agg(to_jsonb(t) order by id),'[]'::jsonb) from public.ingestion_task t where lower(coalesce(status,''))<>'deleted';"))

    selected = select_legacy_tasks(current_tasks(), targets, hosts)
    print('仅处理历史接入任务；平台库：%s；匹配 %d 个；现代文件接入和模型绑定任务保留' % (database, len(selected)), flush=True)
    for task in selected:
        _, destinations = task_targets(task)
        print('  ID %s | %s | %s | %s' % (task['id'], task['name'], task['status'], ', '.join('.'.join(x[1:]) for x in sorted(destinations))), flush=True)
    if args.command == 'check' or not selected:
        print('检查完成，未修改任务、模型或数据库表。' if selected else '没有需要清理的历史接入任务。')
        return
    if not args.y:
        with open('/dev/tty') as tty:
            print('将通过平台接口删除以上任务并停止调度；输入 yes 继续：', end='', flush=True)
            if tty.readline().strip() != 'yes':
                raise RuntimeError('已取消，未修改任何任务')
    backup = Path(tempfile.mkdtemp(prefix='dts-legacy-tasks-', dir=os.environ.get('BACKUP_DIR', '/var/tmp')))
    (backup / 'tasks.json').write_text(json.dumps(selected, ensure_ascii=False, indent=2) + '\n')
    os.chmod(str(backup / 'tasks.json'), 0o600)
    with (backup / (database + '.dump')).open('wb') as stream:
        run(['docker', 'exec', pg, 'sh', '-c', 'exec pg_dump -Fc -U "${POSTGRES_USER:-postgres}" -d "$0"', database], stdout=stream)
    if (backup / (database + '.dump')).stat().st_size == 0:
        raise RuntimeError('平台库备份为空，未删除任务')
    print('删除前备份：' + str(backup), flush=True)
    port = os.environ.get('PLATFORM_PORT', '8081')
    owned_session = args.cookie_file is None
    if args.cookie_file:
        raw = args.cookie_file.read_text().strip()
        match = re.search(r'(?:^|;\s*|Cookie:\s*)portal_session=([A-Za-z0-9._-]{1,512})(?:;|$)', raw, re.I)
        cookie = match[1] if match else raw
    else:
        username = args.username
        if not username:
            with open('/dev/tty') as tty:
                print('平台账号：', end='', flush=True)
                username = tty.readline().strip()
        password = getpass.getpass('平台密码（不保存）：')
        _, headers = api(platform, port, 'POST', 'keycloak/auth/login', body={'username': username, 'password': password})
        password = None
        jar = SimpleCookie()
        for line in headers.splitlines():
            if line.lower().startswith('set-cookie:'):
                jar.load(line.split(':', 1)[1].strip())
        if 'portal_session' not in jar:
            raise RuntimeError('登录响应缺少平台会话 Cookie')
        cookie = jar['portal_session'].value
    if not re.fullmatch(r'[A-Za-z0-9._-]{1,512}', cookie):
        raise ValueError('平台 Cookie 格式不正确')
    results = []
    try:
        headers = None
        if args.legacy_maintenance:
            identity, _ = api(platform, port, 'GET', 'auth-info', cookie=cookie)
            headers = maintenance_headers(identity.get('data') or {}, env.get('DTS_PLATFORM_TO_INGESTION_TOKEN'))
            print('遗留维护模式：操作者 %s；接入服务鉴权；删除和运行制品清理均保留审计' % headers['X-DTS-User'], flush=True)
        fresh = select_legacy_tasks(current_tasks(), targets, hosts)
        if fresh != selected:
            raise RuntimeError('检查后任务配置发生变化，请重新检查；未删除任务')
        for task in selected:
            if args.legacy_maintenance:
                response, _ = api(platform, port, 'DELETE', 'ingestion/tasks/' + str(task['id']),
                                  base_url=env.get('DTS_INGESTION_BASE_URL', 'http://dts-ingestion:8083'), headers=headers)
            else:
                response, _ = api(platform, port, 'DELETE', 'ingestion/tasks/' + str(task['id']), cookie=cookie)
            data = response.get('data') or {}
            cleanup = data.get('runtimeArtifactCleanup')
            if data.get('status') != 'deleted' or not cleanup or not cleanup.get('addaxCleaned') or not cleanup.get('airflowCleaned'):
                raise RuntimeError('任务 %s 的删除或运行制品清理未完成，请核对平台记录；备份：%s' % (task['id'], backup))
            results.append({'id': task['id'], 'name': task['name'], 'status': 'deleted', 'runtimeArtifactCleanup': cleanup,
                            'mode': 'legacy-maintenance' if args.legacy_maintenance else 'platform',
                            'operator': headers['X-DTS-User'] if headers else 'platform-session'})
            (backup / 'results.json').write_text(json.dumps(results, ensure_ascii=False, indent=2) + '\n')
            print('已删除任务 %s：%s；Addax 和调度制品清理完成' % (task['id'], task['name']), flush=True)
        if select_legacy_tasks(current_tasks(), targets, hosts):
            raise RuntimeError('仍有历史接入任务占用目标表，请核对')
    finally:
        if owned_session:
            api(platform, port, 'POST', 'keycloak/auth/logout', cookie=cookie, body={})
    print('完成：清理 %d 个历史接入任务，未删除模型或物理表。' % len(results))


if __name__ == '__main__':
    try:
        main()
    except (RuntimeError, ValueError, subprocess.CalledProcessError) as error:
        raise SystemExit('停止：' + str(error))
LEGACY_TASK_PY
    exit $?
  fi
done

CMD=${1:-}; [ $# -gt 0 ] && shift
case "$CMD" in list|check|apply) ;; -h|--help|"") usage 0 ;; *) usage 1 ;; esac
YES=0; RELS=()
while [ $# -gt 0 ]; do
  case "$1" in
    -y) YES=1 ;;
    -f) [ -r "${2:-}" ] || die "读不到清单文件：${2:-}"
        while IFS= read -r line || [ -n "$line" ]; do
          line=${line%%#*}; line=$(echo "$line" | tr -d '[:space:]')
          [ -n "$line" ] && RELS+=("$line")
        done < "$2"; shift ;;
    -h|--help) usage 0 ;;
    -*) die "不认识的选项：$1" ;;
    *) RELS+=("$1") ;;
  esac
  shift
done

# ---------- 找容器和平台库（从运行配置读取，不写死） ----------
find_container() { # $1=compose 服务名；优先运行中的，唯一才用
  local n
  n=$(docker ps --filter "label=com.docker.compose.service=$1" --format '{{.Names}}')
  [ -z "$n" ] && n=$(docker ps -a --filter "label=com.docker.compose.service=$1" --format '{{.Names}}')
  [ "$(printf '%s\n' "$n" | grep -c .)" = 1 ] || die "找不到唯一的 $1 容器：[$(echo $n)]，可用环境变量指定"
  printf '%s' "$n"
}
PG=${PG_CONTAINER:-$(find_container dts-pg)}
[ "$(docker inspect -f '{{.State.Running}}' "$PG" 2>/dev/null)" = true ] || die "数据库容器 $PG 未运行"
if [ -z "${PLATFORM_DB:-}" ]; then
  PLATFORM=${PLATFORM_CONTAINER:-$(find_container dts-platform)}
  PLATFORM_DB=$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$PLATFORM" \
    | sed -n 's#^SPRING_DATASOURCE_URL=jdbc:postgresql://[^/]*/\([^?]*\).*#\1#p')
fi
[[ "$PLATFORM_DB" =~ $IDENT ]] || die "读不出平台库名（dts-platform 容器的 SPRING_DATASOURCE_URL）"

psqlc() { # psqlc 库 [psql 参数...]；SQL 从标准输入读
  local db=$1; shift
  docker exec -i "$PG" sh -c 'exec psql -X -q -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d "$0" "$@"' "$db" "$@"
}
db_exists() { [ "$(echo "select 1 from pg_database where datname='$1'" | psqlc postgres -At)" = 1 ]; }

db_exists "$PLATFORM_DB" || die "平台库 $PLATFORM_DB 不存在"
if [ "$CMD" = apply ]; then
  mkdir -p "$BACKUP_DIR"; LOG="$BACKUP_DIR/drop-legacy-tables-$TS.log"
  exec > >(tee -a "$LOG") 2>&1; echo "日志：$LOG"
fi
[ "$(echo "select to_regclass('public.modeling_ods_target') is not null" | psqlc "$PLATFORM_DB" -At)" = t ] \
  || die "$PLATFORM_DB 里没有 modeling_ods_target，平台版本不对"
echo "数据库容器：$PG    平台库：$PLATFORM_DB"

# 模型 → 物理表名（含正式撤下的模型；当前归属/构建记录仍由 KNOWN_SQL 拦截）
MODEL_SQL="select i.settings_json::jsonb->>'targetPhysicalName' t, m.name, m.status, m.layer
  from modeling_model_implementation i join modeling_model_spec m on m.id = i.model_spec_id
  where (m.status <> 'ARCHIVED' or m.import_reset_id is not null) and i.settings_json::jsonb ? 'targetPhysicalName'"
# 平台已管理这张表：ODS 有归属登记，或任何层有过构建记录。
# 和平台规则一致：已删除（ARCHIVED）的模型留下的登记和记录不再占用表，除非这张 ODS 正在重建。
KNOWN_SQL="exists (select 1 from modeling_ods_target o
    left join modeling_model_spec m on m.id = o.model_spec_id and m.tenant_id = o.tenant_id
    where o.database_name = :'db' and o.schema_name = :'sch' and o.identifier = %s
      and (m.status is distinct from 'ARCHIVED' or exists (select 1 from modeling_ods_rebuild j
        where j.target_id = o.id and j.state = 'ACTIVE')))
  or exists (select 1 from modeling_physical_relation_observation b
    left join modeling_model_spec m on m.id = b.model_spec_id and m.tenant_id = b.tenant_id
    where b.database_name = :'db' and b.schema_name = :'sch' and b.identifier = %s
      and m.status is distinct from 'ARCHIVED')"

# ---------- list ----------
if [ "$CMD" = list ]; then
  [ ${#RELS[@]} = 1 ] || die "用法：list 库.schema（ODS 报错里“ODS 目标表”后面的前两段）"
  IFS=. read -r DB SCH extra <<<"${RELS[0]}"
  [[ "$DB" =~ $IDENT && "$SCH" =~ $IDENT && -z "${extra:-}" ]] || die "格式应为 库.schema：${RELS[0]}"
  db_exists "$DB" || die "库 $DB 不在 $PG 里"
  declare -A INFO=()
  while IFS='|' read -r t info; do INFO[$t]=$info; done < <(
    psqlc "$PLATFORM_DB" -At -v db="$DB" -v sch="$SCH" <<SQL
select x.t, string_agg(distinct x.layer || ' ' || x.name || '/' || x.status, ',') from ($MODEL_SQL) x
where x.t ~ '^[a-z_][a-z0-9_]{0,62}\$' and not ($(printf "$KNOWN_SQL" x.t x.t))
group by x.t;
SQL
  )
  [ ${#INFO[@]} = 0 ] && { echo "没有可清理的旧表。"; exit 0; }
  VALUES=$(printf "('%s')," "${!INFO[@]}"); VALUES=${VALUES%,}
  found=$(psqlc "$DB" -At -v sch="$SCH" <<SQL
select c.relname from (values $VALUES) w(t)
join pg_class c on c.relname = w.t and c.relkind = 'r'
join pg_namespace n on n.oid = c.relnamespace and n.nspname = :'sch';
SQL
)
  [ -z "$found" ] && { echo "没有可清理的旧表。"; exit 0; }
  for t in $found; do
    layer=${INFO[$t]%% *}
    case "$layer" in ODS) o=1 ;; DWD) o=2 ;; DWS) o=3 ;; ADS) o=4 ;; *) o=5 ;; esac
    printf '%s|%-48s # %s\n' "$o" "$DB.$SCH.$t" "${INFO[$t]}"
  done | sort -t'|' -k1,1n -k2,2 | cut -d'|' -f2-
  echo "（以上是“平台有模型、库里已有同名表、但平台没有归属登记也没有构建记录”的表。可以存成清单文件，# 后面会被忽略；只留本次要清理的行）" >&2
  exit 0
fi

# ---------- check / apply：校验输入 ----------
[ ${#RELS[@]} -gt 0 ] || die "请给出 库.schema.表，或用 -f 指定清单文件"
DB=""; SCH=""; TABLES=()
for rel in "${RELS[@]}"; do
  IFS=. read -r d s t extra <<<"$rel"
  [[ "$d" =~ $IDENT && "$s" =~ $IDENT && "$t" =~ $IDENT && -z "${extra:-}" ]] || die "表名格式不对：$rel"
  [ -z "$DB" ] && { DB=$d; SCH=$s; }
  [ "$d.$s" = "$DB.$SCH" ] || die "一次只能处理同一个 库.schema：$rel"
  printf '%s\n' "${TABLES[@]+"${TABLES[@]}"}" | grep -qx "$t" || TABLES+=("$t")
done
db_exists "$DB" || die "库 $DB 不在 $PG 里"
VALUES=$(printf "('%s')," "${TABLES[@]}"); VALUES=${VALUES%,}

# 平台侧：有没有模型、平台是否已管理这张表
declare -A MODEL=() REG=()
MODEL_REG_ROWS=$(
  psqlc "$PLATFORM_DB" -At -v db="$DB" -v sch="$SCH" <<SQL
select w.t, coalesce(string_agg(distinct x.layer || ' ' || x.name || '/' || x.status, ','), ''),
  $(printf "$KNOWN_SQL" w.t w.t)
from (values $VALUES) w(t) left join ($MODEL_SQL) x on x.t = w.t group by w.t;
SQL
) || die "平台归属查询失败，禁止继续清表"
while IFS='|' read -r t models reg; do MODEL[$t]=$models; REG[$t]=$reg; done <<<"$MODEL_REG_ROWS"

# 数仓侧：表类型、行数
declare -A KIND=() ROWS=()
WAREHOUSE_ROWS=$(
  psqlc "$DB" -At -v sch="$SCH" <<SQL
select w.t, coalesce(c.relkind::text, '-'),
  case when c.relkind = 'r' then (xpath('/row/c/text()', query_to_xml(
    format('select count(*) as c from %I.%I', :'sch', w.t), false, true, '')))[1]::text else '' end
from (values $VALUES) w(t)
left join pg_namespace n on n.nspname = :'sch'
left join pg_class c on c.relname = w.t and c.relnamespace = n.oid;
SQL
) || die "数仓表状态查询失败，禁止继续清表"
while IFS='|' read -r t kind rows; do KIND[$t]=$kind; ROWS[$t]=$rows; done <<<"$WAREHOUSE_ROWS"

# 数仓侧：所有直接和间接引用这些表的视图（含层级，用于按顺序删除）、外键引用
DEPS=$(psqlc "$DB" -At -v sch="$SCH" <<SQL
with recursive roots as (
  select c.oid root, c.relname t from (values $VALUES) w(t)
  join pg_namespace n on n.nspname = :'sch'
  join pg_class c on c.relname = w.t and c.relnamespace = n.oid and c.relkind = 'r'
), dep(root, oid, lvl) as (
  select r.root, v.oid, 1 from roots r
  join pg_depend d on d.refobjid = r.root and d.classid = 'pg_rewrite'::regclass
  join pg_rewrite rw on rw.oid = d.objid join pg_class v on v.oid = rw.ev_class
  where v.oid <> r.root
  union
  select dep.root, v.oid, dep.lvl + 1 from dep
  join pg_depend d on d.refobjid = dep.oid and d.classid = 'pg_rewrite'::regclass
  join pg_rewrite rw on rw.oid = d.objid join pg_class v on v.oid = rw.ev_class
  where v.oid <> dep.oid and dep.lvl < 20
)
select r.t, 'VIEW', n.nspname::text, c.relname::text, c.relkind::text, max(dep.lvl)
from dep join roots r on r.root = dep.root join pg_class c on c.oid = dep.oid
join pg_namespace n on n.oid = c.relnamespace group by 1, 2, 3, 4, 5
union all
select ref.relname::text, 'FK', fn.nspname::text, fc.relname::text, con.conname::text, 0
from pg_constraint con join pg_class ref on ref.oid = con.confrelid
join pg_namespace rn on rn.oid = ref.relnamespace and rn.nspname = :'sch'
join pg_class fc on fc.oid = con.conrelid join pg_namespace fn on fn.oid = fc.relnamespace
where con.contype = 'f' and ref.relname in (select t from (values $VALUES) w(t))
  and fc.oid <> ref.oid and not (fn.nspname = :'sch' and fc.relname in (select t from (values $VALUES) w(t)));
SQL
)

# ---------- 逐表判断 ----------
declare -A REASON=() VIEWLV=()
BLOCKED=0; TOTAL_ROWS=0; SKIPPED=0
for t in "${TABLES[@]}"; do
  r=""
  if [ "${KIND[$t]--}" = - ]; then REASON[$t]=SKIP; continue; fi   # 库里没有：没什么可删，跳过
  # 没有对应模型不拦截：从 06patch 数据重来时平台里还没有项目管理模型，清单本身就是处理范围；
  # 平台在用的表仍由下一行（归属登记 / 构建记录）拦截。
  [ "${REG[$t]-}" = t ] && r="平台已登记归属或有构建记录（平台在用）"
  [ -z "$r" ] && [ "${KIND[$t]-}" != r ] && r="不是普通表（relkind=${KIND[$t]-}）"
  while IFS='|' read -r root typ ns name kind lvl; do
    [ -z "$r" ] && [ "$root" = "$t" ] || continue
    if [ "$typ" = FK ]; then r="被 $ns.$name 的外键 $kind 引用"; break; fi
    if [ "$ns" != "$SCH" ] || [ "$kind" != v ] || [[ "$name" != stg_* ]]; then
      r="被 $ns.$name 引用（不是同 schema 的旧 stg_ 视图），请先核对"; break
    fi
    [ "${VIEWLV[$name]:-0}" -lt "$lvl" ] && VIEWLV[$name]=$lvl
  done <<<"$DEPS"
  REASON[$t]=$r
done

printf '\n%-46s %-8s %-36s %s\n' "表" "行数" "模型" "结果"
for t in "${TABLES[@]}"; do
  views=$(awk -F'|' -v t="$t" '$1==t && $2=="VIEW"{printf "%s ", $4}' <<<"$DEPS")
  if [ "${REASON[$t]}" = SKIP ]; then res="跳过：库里没有这张表，构建时会新建"; SKIPPED=$((SKIPPED+1))
  elif [ -n "${REASON[$t]}" ]; then res="不处理：${REASON[$t]}"; BLOCKED=$((BLOCKED+1))
  else res="可删除${views:+（连同视图 ${views% }）}"; TOTAL_ROWS=$((TOTAL_ROWS+${ROWS[$t]:-0})); fi
  printf '%-46s %-8s %-36s %s\n' "$DB.$SCH.$t" "${ROWS[$t]:--}" "${MODEL[$t]:-无（导入后新建）}" "$res"
done
echo
[ "$BLOCKED" = 0 ] || die "$BLOCKED 张表不能处理，请从清单里去掉或先核对；本次未改任何东西"

KEEP=(); for t in "${TABLES[@]}"; do [ "${REASON[$t]}" = SKIP ] || KEEP+=("$t"); done
TABLES=(${KEEP[@]+"${KEEP[@]}"})
[ ${#TABLES[@]} -gt 0 ] || { echo "清单里的表库里都没有（跳过 $SKIPPED 张），不需要删除。"; exit 0; }
NV=${#VIEWLV[@]}
[ "$SKIPPED" = 0 ] || echo "跳过 $SKIPPED 张库里没有的表。"
echo "检查通过：${#TABLES[@]} 张表（共 $TOTAL_ROWS 行）、$NV 个旧视图可删除。"
if [ "$CMD" = check ]; then
  echo "这是检查，未改库。确认后把 check 换成 apply 再执行。"; exit 0
fi

# ---------- apply ----------
if [ "$YES" != 1 ]; then
  read -r -p "确认删除以上 ${#TABLES[@]} 张表和 $NV 个视图？数据会先备份。输入 yes 继续：" ans || ans=""
  [ "$ans" = yes ] || die "已取消，未改任何东西"
fi

mkdir -p "$BACKUP_DIR"
BACKUP="$BACKUP_DIR/dts-legacy-tables-$DB-$TS.sql"
dump_args=()
for t in "${TABLES[@]}" "${!VIEWLV[@]}"; do dump_args+=(-t "\"$SCH\".\"$t\""); done
docker exec "$PG" sh -c 'exec pg_dump -U "${POSTGRES_USER:-postgres}" -d "$0" "$@"' "$DB" "${dump_args[@]}" > "$BACKUP" \
  || die "备份失败，未删除任何东西"
got=$(grep -c '^CREATE TABLE ' "$BACKUP" || true)
[ "$got" = "${#TABLES[@]}" ] || die "备份里只有 $got 张表（应为 ${#TABLES[@]}），未删除任何东西：$BACKUP"
echo "已备份：$BACKUP"

{
  echo "set lock_timeout = '15s';"
  for v in "${!VIEWLV[@]}"; do echo "${VIEWLV[$v]}|$v"; done | sort -t'|' -k1,1nr \
    | while IFS='|' read -r _ v; do echo "drop view \"$SCH\".\"$v\";"; done
  for t in "${TABLES[@]}"; do echo "drop table \"$SCH\".\"$t\";"; done
} | psqlc "$DB" --single-transaction \
  || die "删除失败，已全部回滚（常见原因：表正被接入任务占用，稍后重试）。备份在 $BACKUP"

left=$(psqlc "$DB" -At -v sch="$SCH" <<SQL
select count(*) from (values $VALUES) w(t) join pg_namespace n on n.nspname = :'sch'
join pg_class c on c.relname = w.t and c.relnamespace = n.oid;
SQL
)
[ "$left" = 0 ] || die "删除后仍有 $left 张表存在，请检查"
echo "完成：已删除 ${#TABLES[@]} 张表、$NV 个视图。已导入模型的，回到构建窗口点“更多 → 重新检查”；还没导入的，现在导入模型包。"
echo "如需恢复：docker exec -i $PG sh -c 'psql -U \"\${POSTGRES_USER:-postgres}\" -d $DB' < $BACKUP"

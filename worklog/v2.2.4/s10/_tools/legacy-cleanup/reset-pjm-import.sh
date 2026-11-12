#!/usr/bin/env bash
# 项目管理模型导入重置：整包退役，保留历史记录、物理表和表内数据；无需先在界面删除。
#   bash reset-pjm-import.sh check
#   bash reset-pjm-import.sh apply
# apply 自动备份平台库，通过平台正式接口取消可取消的发布单，再执行导入重置。
# 已发布发布单、真实构建、调度绑定和包外引用仍受平台约束；阻断时不会执行重置。
# 可选：--plan <方案ID> --project <projectKey> --username <账号> -f <清单>
# 清单用来定位并核对整包范围，不表示只重置清单的一部分。
set -euo pipefail
HERE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
command -v python3 >/dev/null || { echo "停止：需要 python3" >&2; exit 1; }
exec python3 - "$HERE" "$@" <<'PY'
import argparse
import getpass
from http.cookies import SimpleCookie
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid

RELEASED = {'CANCELLED', 'STALE', 'REJECTED', 'ROLLED_BACK', 'STRUCTURE_READY', 'STRUCTURE_FAILED'}
CLOSABLE = {'DRAFT', 'BUILD_FAILED', 'BUILT', 'QUALITY_FAILED', 'QUALITY_PASSED', 'REVIEW_PENDING'}
# 正式 1107 修复镜像，源码 5532a7f27ee46066c3a085504ae442c880be354d。
# 同名 tag 可指向不同构建；只使用容器实际运行的 image ID，不能检查宿主机 tag。
QUALITY_CANCEL_IMAGES = {'sha256:1ed0027864f2b421ec6a16902c495e2423573f81142846ca857ade733111ff30'}
LABEL = {'DRAFT': '草稿', 'BUILDING': '构建中', 'BUILD_FAILED': '构建失败', 'BUILT': '已构建',
         'QUALITY_RUNNING': '试算中（质量核验）', 'QUALITY_FAILED': '试算失败', 'QUALITY_PASSED': '试算通过',
         'REVIEW_PENDING': '待审核', 'APPROVED': '已审核', 'PUBLISHING': '发布中', 'PARTIAL': '部分发布',
         'PUBLISHED': '已发布', 'ARCHIVED': '已删除'}
UUID_RE = r'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'


def die(message):
    raise SystemExit('停止：' + message)


def run(cmd, **kw):
    return subprocess.run(cmd, check=True, **kw)


def output(cmd, input=None):
    return run(cmd, input=input, stdout=subprocess.PIPE, universal_newlines=True).stdout


def container(service):
    names = output(['docker', 'ps', '--filter', 'label=com.docker.compose.service=' + service,
                    '--format', '{{.Names}}']).split()
    if len(names) != 1:
        die('找不到唯一的 %s 运行中容器（%s）' % (service, ', '.join(names) or '无'))
    return names[0]


def lit(value):
    if not re.fullmatch(r'[A-Za-z0-9_.:-]{1,256}', value):
        die('参数格式不对：' + value)
    return "'" + value + "'"


def classify(c, image_id):
    if not c['only_scope']:
        return 'manual', '含包外模型，禁止自动关闭整张发布单'
    if c['status'] in ('QUALITY_PASSED', 'PUBLISHED') and c['all_scope_archived']:
        return 'auto', '重置时平台自动作废'
    if c['status'] in CLOSABLE:
        return 'close', '脚本会关闭'
    if c['status'] == 'QUALITY_RUNNING':
        if image_id in QUALITY_CANCEL_IMAGES:
            return 'close', '脚本会关闭'
        return 'manual', '运行镜像未确认支持关闭质量核验；需正式修复镜像，不能靠改 tag 放行'
    if c['status'] == 'PUBLISHED':
        return 'manual', '仍有已发布模型；需回滚有效发布，历史发布事实冲突需平台修复'
    if c['status'] in ('BUILDING', 'PUBLISHING'):
        return 'manual', '真实构建或发布正在进行；先在平台处理，不自动中断'
    return 'manual', '该状态没有自动关闭路径，需在平台处理'


def response_data(response):
    if not isinstance(response, dict):
        die('平台响应不是 JSON 对象')
    status = response.get('status')
    if isinstance(status, int) and status != 200:
        die('平台业务失败：%s %s' % (response.get('code') or status, response.get('message') or '请求失败'))
    if 'data' in response:
        if status != 200:
            die('平台响应缺少成功状态')
        return response['data']
    return response


def validate_preview(preview, expected_ids, closable_ids):
    if not isinstance(preview, dict) or not isinstance(preview.get('items'), list):
        die('导入重置预览缺少模型清单')
    ids = [item.get('modelSpecId') for item in preview['items']]
    if not ids or len(ids) != len(set(ids)) or set(ids) != expected_ids:
        die('平台预览范围与已确认的模型不一致，未执行重置')
    if not isinstance(preview.get('scopeChecksum'), str) or not preview['scopeChecksum'].strip():
        die('导入重置预览缺少范围校验值')
    if not isinstance(preview.get('blockers'), list):
        die('导入重置预览缺少阻断清单')
    for blocker in preview['blockers']:
        if (blocker.get('code') == 'MODEL_IMPORT_RESET_ACTIVE_CANDIDATE'
                and blocker.get('candidateId') in closable_ids
                and blocker.get('modelSpecId') in expected_ids):
            continue
        die('平台预览仍有阻断：%s %s（%s）' % (
            blocker.get('modelName') or '', blocker.get('code'), blocker.get('detail') or ''))


def main(here, argv=None):
    parser = argparse.ArgumentParser(description='整包导入重置；不要求预先删除模型，不删除物理表。')
    parser.add_argument('command', choices=['check', 'apply'])
    parser.add_argument('--plan')
    parser.add_argument('--project')
    parser.add_argument('--username')
    parser.add_argument('-f', dest='list_file', default=str(Path(here) / 'tables-pm-v2.txt'))
    args = parser.parse_args(argv)
    names = set()
    for line in Path(args.list_file).read_text().splitlines():
        value = line.split('#', 1)[0].strip()
        if value:
            names.add(value.split('.')[-1])
    if not names:
        die('清单里没有模型：' + args.list_file)

    pg = os.environ.get('PG_CONTAINER') or container('dts-pg')
    platform = os.environ.get('PLATFORM_CONTAINER') or container('dts-platform')
    pinfo = json.loads(output(['docker', 'inspect', platform]))[0]
    env = dict(v.split('=', 1) for v in pinfo['Config']['Env'] if '=' in v)
    match = re.fullmatch(r'jdbc:postgresql://[^/]+/([a-z_][a-z0-9_]*)(?:\?.*)?', env.get('SPRING_DATASOURCE_URL', ''))
    db = os.environ.get('PLATFORM_DB') or (match[1] if match else '')
    if not re.fullmatch(r'[a-z_][a-z0-9_]*', db):
        die('无法从运行配置确定平台数据库')
    image_id = pinfo['Image']
    print('平台库：%s    平台镜像：%s' % (db, pinfo['Config']['Image']))
    print('容器实际运行的镜像 ID：' + image_id)

    def query(sql):
        text = output(['docker', 'exec', '-i', pg, 'sh', '-c',
                       'exec psql -X -q -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d "$0" -At', db], input=sql)
        return json.loads(text.strip())

    groups = query("""
select coalesce(jsonb_agg(g order by g.models desc), '[]') from (
  select i.tenant_id, i.plan_id, coalesce(p.name, '') plan_name, i.project_key, count(*) models,
         count(*) filter (where s.status = 'ARCHIVED') archived
    from modeling_model_implementation i
    join modeling_model_spec s on s.tenant_id = i.tenant_id and s.id = i.model_spec_id
    left join modeling_warehouse_plan p on p.tenant_id = i.tenant_id and p.id = i.plan_id
   where i.import_reset_id is null and s.import_reset_id is null and s.contract_version = 2
     and split_part(i.dbt_unique_id, '.', 3) in (%s)
   group by 1, 2, 3, 4) g;""" % ','.join(lit(n) for n in sorted(names)))
    if args.plan or args.project:
        groups = [g for g in groups if (not args.plan or g['plan_id'] == args.plan)
                  and (not args.project or g['project_key'] == args.project)]
    if not groups:
        print('指定范围内没有待重置的导入模型；未修改任何内容。')
        print('这不代表物理表、接入任务已清理；重新导入仍需核对实际预览。')
        return
    if len(groups) != 1:
        for group in groups:
            print('租户 %s：--plan %s --project %s（方案“%s”，%d 个模型）' %
                  (group['tenant_id'], group['plan_id'], group['project_key'], group['plan_name'], group['models']))
        die('发现多个导入范围，请用 --plan 和 --project 明确选择')
    group = groups[0]
    plan, project, tenant = group['plan_id'], group['project_key'], group['tenant_id']
    if not re.fullmatch(UUID_RE, plan):
        die('方案 ID 格式不对：' + plan)
    P, K, T = lit(plan), lit(project), lit(tenant)
    scope_sql = """
select coalesce(jsonb_agg(jsonb_build_object('id', s.id, 'name', s.name, 'status', s.status,
                                          'unique_id', i.dbt_unique_id) order by s.name, s.id), '[]')
  from modeling_model_implementation i
  join modeling_model_spec s on s.tenant_id = i.tenant_id and s.id = i.model_spec_id
 where i.tenant_id = %s and i.plan_id = %s and i.project_key = %s and i.import_reset_id is null
   and s.import_reset_id is null and s.contract_version = 2;""" % (T, P, K)
    scope = query(scope_sql)
    if not scope:
        die('导入范围在检查期间变化，请重新 check')
    ids = {x['id'] for x in scope}
    if len(ids) != len(scope):
        die('存在一个模型对应多个未重置实现，需平台核对')
    extra = sorted({x['name'] for x in scope} - names)
    if extra:
        die('整包还有清单外模型，禁止扩大重置范围：' + '、'.join(extra))
    id_array = "array[%s]::uuid[]" % ','.join(lit(i) for i in sorted(ids))
    archived = {x['id'] for x in scope if x['status'] == 'ARCHIVED'}
    archived_array = "array[%s]::uuid[]" % ','.join(lit(i) for i in sorted(archived)) if archived else "'{}'::uuid[]"
    print('租户 %s，方案“%s”（%s），包 %s：整包 %d 个模型' % (tenant, group['plan_name'], plan, project, len(scope)))
    for status in sorted({x['status'] for x in scope}):
        items = [x['name'] for x in scope if x['status'] == status]
        print('  %s %d 个：%s' % (LABEL.get(status, status), len(items), '、'.join(items)))
    print('不要求预先删除模型；apply 的范围是上述整包模型，物理表和表内数据保留。')

    def load_candidates():
        return query("""
select coalesce(jsonb_agg(c order by c.status, c.id), '[]') from (
  select c.id, c.status, c.version,
         array_agg(distinct s.name order by s.name) filter (where e.model_spec_id = any(%s)) models,
         array_agg(distinct coalesce(s.name, e.model_spec_id::text))
             filter (where not (e.model_spec_id = any(%s))) outside_models,
         bool_and(e.model_spec_id = any(%s)) only_scope,
         bool_and(e.model_spec_id <> all(%s) or e.model_spec_id = any(%s)) all_scope_archived
    from modeling_model_release_candidate c
    join modeling_model_release_candidate_entry e on e.tenant_id = c.tenant_id and e.candidate_id = c.id
    left join modeling_model_spec s on s.tenant_id = e.tenant_id and s.id = e.model_spec_id
   where c.tenant_id = %s and c.plan_id = %s
     and c.id in (select candidate_id from modeling_model_release_candidate_entry
                   where tenant_id = %s and model_spec_id = any(%s))
     and c.status not in ('CANCELLED','STALE','REJECTED','ROLLED_BACK','STRUCTURE_READY','STRUCTURE_FAILED')
   group by c.id, c.status, c.version) c;""" % (
            id_array, id_array, id_array, id_array, archived_array, T, P, T, id_array))

    cands = load_candidates()
    manual = []
    for c in cands:
        kind, explanation = classify(c, image_id)
        print('  发布单 %s %s → %s' % (c['id'], LABEL.get(c['status'], c['status']), explanation))
        if c.get('outside_models'):
            print('    包外模型：' + '、'.join(c['outside_models']))
        if kind == 'manual':
            manual.append(c)
    bindings = query("""
select coalesce(jsonb_agg(distinct s.name), '[]') from modeling_plan_execution_binding_entry e
  join modeling_model_spec s on s.tenant_id = e.tenant_id and s.id = e.model_spec_id
 where e.tenant_id = %s and e.model_spec_id = any(%s) and s.status <> 'ARCHIVED';""" % (T, id_array))
    if bindings:
        print('调度绑定阻断：' + '、'.join(bindings))
        print('1107 没有独立解除调度绑定的接口；回滚发布仍保留绑定。暂停 DAG 也不能解除此阻断。')
        print('需要平台补齐有权限校验和审计的解除绑定操作；本脚本不会直接改库绕过。')
    refs = query("""
select coalesce(jsonb_agg(distinct s.name), '[]') from modeling_model_spec s
  cross join lateral (select d ->> 'modelSpecId' r from jsonb_array_elements(coalesce(s.depends_on, '[]')) d
                      union select d ->> 'modelSpecId' from jsonb_array_elements(coalesce(s.dimension_refs, '[]')) d) x
 where s.tenant_id = %s and s.contract_version = 2 and s.status <> 'ARCHIVED'
   and not (s.id = any(%s)) and x.r = any(%s::text[]);""" % (T, id_array, id_array))
    if refs:
        print('包外引用阻断：' + '、'.join(refs))
    blocked = bool(manual or bindings or refs)
    if args.command == 'check':
        print('结论：存在阻断，apply 会在备份和登录前停止。' if blocked else '结论：可以执行 apply；平台预览仍会再次核对权限及范围。')
        print('检查完成，未修改任何内容。')
        return
    if blocked:
        die('存在阻断；未进入备份、登录、取消发布单或重置步骤，模型仍在界面上是预期结果')

    port = os.environ.get('PLATFORM_PORT', '8081')
    if not port.isdigit() or not 1 <= int(port) <= 65535:
        die('PLATFORM_PORT 必须是有效端口')

    def api(method, path, cookie=None, body=None, headers=None, ok=('200', '204')):
        config = ['url = ' + json.dumps('http://localhost:%s/api/%s' % (port, path)),
                  'request = ' + json.dumps(method), 'header = "Content-Type: application/json"']
        for key, value in (headers or {}).items():
            config.append('header = ' + json.dumps(key + ': ' + value))
        if cookie:
            config.append('header = ' + json.dumps('Cookie: portal_session=' + cookie))
        if body is not None:
            config.append('data = ' + json.dumps(json.dumps(body, ensure_ascii=False), ensure_ascii=False))
        result = run(['docker', 'exec', '-i', platform, 'curl', '-sS', '--connect-timeout', '10',
                      '--max-time', '120', '--config', '-', '-D', '/dev/stderr', '-w', '\\nHTTP_STATUS:%{http_code}'],
                     input='\n'.join(config) + '\n', universal_newlines=True,
                     stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        raw, _, status = result.stdout.rpartition('\nHTTP_STATUS:')
        if status.strip() not in ok:
            # 不输出完整请求、响应头、Cookie 或登录请求正文。
            die('%s %s 返回 HTTP %s，请核对服务日志及账号权限' % (method, path, status.strip() or '未知'))
        response = json.loads(raw) if raw.strip() else {}
        return response_data(response), result.stderr

    with open('/dev/tty') as tty:
        print('将取消上述可关闭发布单并重置整包 %d 个模型。输入 yes 继续：' % len(scope), end='', flush=True)
        if tty.readline().strip() != 'yes':
            die('已取消，未修改任何内容')

    os.umask(0o077)
    backup = Path(os.environ.get('BACKUP_DIR', '/var/tmp')) / ('pjm-import-reset-' + time.strftime('%Y%m%d-%H%M%S') + '-' + uuid.uuid4().hex[:8])
    backup.mkdir(mode=0o700)
    dump = backup / (db + '.dump')
    with dump.open('wb') as stream:
        run(['docker', 'exec', pg, 'sh', '-c', 'exec pg_dump -Fc -U "${POSTGRES_USER:-postgres}" -d "$0"', db], stdout=stream)
    if dump.stat().st_size == 0:
        die('平台库备份为空')
    with dump.open('rb') as stream:
        run(['docker', 'exec', '-i', pg, 'pg_restore', '--list'], stdin=stream, stdout=subprocess.DEVNULL)
    (backup / 'scope.json').write_text(json.dumps(
        {'tenant': tenant, 'plan': plan, 'project': project, 'models': scope, 'candidates': cands,
         'imageId': image_id}, ensure_ascii=False, indent=2))
    print('已备份并检查平台库归档：' + str(dump))
    print('本备份仅包含平台库，不包含 biadmin 数仓数据。')

    username = args.username
    if not username:
        with open('/dev/tty') as tty:
            print('具有本方案维护权限的平台账号：', end='', flush=True)
            username = tty.readline().strip()
    password = getpass.getpass('平台密码（不保存）：')
    _, hdr = api('POST', 'keycloak/auth/login', body={'username': username, 'password': password})
    password = None
    jar = SimpleCookie()
    for line in hdr.splitlines():
        if line.lower().startswith('set-cookie:'):
            jar.load(line.split(':', 1)[1].strip())
    if 'portal_session' not in jar:
        die('登录响应缺少平台会话 Cookie')
    cookie = jar['portal_session'].value
    run_id = str(uuid.uuid4())
    request = {'planId': plan, 'projectKey': project, 'dbtUniqueIds': sorted(x['unique_id'] for x in scope)}
    closable_ids = {c['id'] for c in cands if classify(c, image_id)[0] == 'close'}
    try:
        if query(scope_sql) != scope or load_candidates() != cands:
            die('模型或发布单在确认后变化，请重新 check；未取消发布单或重置')
        preview, _ = api('POST', 'modeling/model-spec-imports/resets/preview', cookie=cookie, body=request)
        validate_preview(preview, ids, closable_ids)
        for c in cands:
            if c['id'] not in closable_ids:
                continue
            path = 'modeling/plans/%s/release-candidates/%s' % (plan, c['id'])
            current, _ = api('GET', path, cookie=cookie)
            entries = current.get('entries') if isinstance(current, dict) else None
            if (not entries or current.get('id') != c['id'] or current.get('tenantId') != tenant
                    or current.get('planId') != plan or current.get('version') != c['version']
                    or current.get('status') != c['status']
                    or not {entry.get('modelSpecId') for entry in entries}.issubset(ids)):
                die('发布单范围或版本已变化，未关闭该发布单；请重新 check')
            cancelled, _ = api('POST', path + '/cancel', cookie=cookie,
                headers={'If-Match': '"release-candidate:%s:%d"' % (c['id'], c['version']),
                         'Idempotency-Key': 'pjm-reset-cancel:%s:%s' % (run_id, c['id'])},
                body={'reason': '项目管理模型导入重置前关闭'})
            if not isinstance(cancelled, dict) or cancelled.get('candidate', {}).get('status') != 'CANCELLED':
                die('取消接口没有确认成功，请重新 check 核对该发布单')
            print('已关闭发布单 ' + c['id'], flush=True)
        preview, _ = api('POST', 'modeling/model-spec-imports/resets/preview', cookie=cookie, body=request)
        validate_preview(preview, ids, set())
        result, _ = api('POST', 'modeling/model-spec-imports/resets', cookie=cookie,
                        headers={'Idempotency-Key': 'pjm-reset:' + run_id},
                        body=dict(request, scopeChecksum=preview['scopeChecksum'], reason='项目管理模型整包重新导入'))
        (backup / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2))
        if (not isinstance(result, dict) or result.get('modelCount') != len(ids)
                or not re.fullmatch(UUID_RE, str(result.get('resetId', '')))):
            die('重置响应不完整，请按备份目录中的 result.json 核对平台状态')
        print('导入重置完成：%d 个模型已退役，重置记录 %s' % (result['modelCount'], result['resetId']))
    finally:
        try:
            api('POST', 'keycloak/auth/logout', cookie=cookie, body={}, ok=('200', '204', '401'))
        except (SystemExit, subprocess.CalledProcessError, ValueError):
            # 会话清理失败不能覆盖已完成的重置或原来的错误。
            print('提示：退出临时登录会话失败；不影响重置结果，请在平台注销该会话。', file=sys.stderr)

    left = query("""
select count(*) from modeling_model_implementation i
  join modeling_model_spec s on s.tenant_id = i.tenant_id and s.id = i.model_spec_id
 where i.tenant_id = %s and i.plan_id = %s and i.project_key = %s
   and i.import_reset_id is null and s.import_reset_id is null;""" % (T, P, K))
    if left:
        die('还有 %d 个模型未重置，请核对是否在维护期间又有导入；备份目录：%s' % (left, backup))
    print('核对通过：本包已没有未重置的模型。备份目录：' + str(backup))
    print('物理表和接入任务仍保留；后续清表或重新导入需另行执行相应流程，以实际导入预览为准。')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2:])
PY

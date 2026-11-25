#!/usr/bin/env python3
"""生成《源代码说明》Markdown 正文：版本范围、模块统计、新增源文件和完整提交清单。

用法：python3 gen_source_md.py <起点提交> <终点提交> <输出.md>
提交清单、统计数据全部取自 git，说明性章节在本脚本中维护。
"""
import os
import re
import subprocess
import sys

BASE, HEAD, OUT = sys.argv[1], sys.argv[2], sys.argv[3]
ENV = dict(os.environ, TZ='Asia/Shanghai')


def git(*args):
    return subprocess.run(['git', *args], check=True, capture_output=True, text=True, env=ENV).stdout


def cell(text):
    return text.replace('|', '/').strip()


MODULES = [
    ('source/dts-platform', 'dts-platform', '平台后端：数仓规划、数据建模、运维调度、目录、数据标准'),
    ('source/dts-platform-webapp', 'dts-platform-webapp', '平台前端：数据集成、数据建模、运维中心、大屏'),
    ('source/dts-ingestion', 'dts-ingestion', '数据集成服务：离线文件、数据库、API 接入与 ODS 落库'),
    ('source/dts-admin', 'dts-admin', '管理端后端：用户、部门、审批'),
    ('source/dts-admin-webapp', 'dts-admin-webapp', '管理端前端'),
    ('source/dts-common', 'dts-common', '公共库（API 落库计划）'),
    ('services/dts-dbt', 'services/dts-dbt', 'dbt 运行文件与平台宏（部署目录挂载）'),
    ('builds', 'builds', '镜像构建脚本、Addax 写入器、dbt 回归测试'),
    ('opmanager/patch', 'opmanager/patch', '目录式补丁包工具'),
    ('bin', 'bin', '升级与诊断脚本'),
    ('tests', 'tests', '仓库级契约与升级测试'),
    ('tools', 'tools', '离线工具（用友 OPM 凭据）'),
    ('docs', 'docs', '示例文档（H5 大屏样例）'),
    ('worklog', 'worklog', '需求、设计、验收记录与模型包交付物'),
]

TYPES = {
    'feat': '需求实现', 'fix': '缺陷修复', 'docs': '文档', 'build': '模型包构建',
    'test': '测试', 'refactor': '重构', 'chore': '整理', 'revert': '回退',
}


def is_test(path):
    return bool(re.search(r'/src/test/|\.test\.|\.spec\.|^tests/|/tests/', path))


def shortstat(path):
    s = git('diff', '--shortstat', BASE, HEAD, '--', path)
    ins = re.search(r'(\d+) insertion', s)
    dele = re.search(r'(\d+) deletion', s)
    return (int(ins.group(1)) if ins else 0), (int(dele.group(1)) if dele else 0)


def main():
    base_line = git('log', '-1', '--format=%h（%ad）', '--date=format-local:%Y-%m-%d %H:%M', BASE).strip()
    head_line = git('log', '-1', '--format=%h（%ad）', '--date=format-local:%Y-%m-%d %H:%M', HEAD).strip()
    head_full = git('rev-parse', HEAD).strip()
    commits = [ln.split('\t', 3) for ln in git(
        'log', '--reverse', '--format=%h%x09%ad%x09%P%x09%s', '--date=format-local:%m-%d %H:%M',
        f'{BASE}..{HEAD}').splitlines()]
    all_files = git('diff', '--name-only', BASE, HEAD).splitlines()
    total = git('diff', '--shortstat', BASE, HEAD).strip()
    code_total = git('diff', '--shortstat', BASE, HEAD, '--', '.', ':!worklog').strip()

    out = []
    w = out.append
    w('# 版本与获取方式')
    w('')
    w('## 版本范围')
    w('')
    w('| 项目 | 内容 |')
    w('| --- | --- |')
    w('| 代码仓库 | `github.com:billyhotjava/s10-stack`，分支 `v2.2.4` |')
    w(f'| 起点（不含） | `{base_line}`，2026-11-23 之前最后一次提交 |')
    w(f'| 终点（含） | `{head_line}` |')
    w(f'| 终点完整 SHA | `{head_full}` |')
    w(f'| 提交数 | {len(commits)} 个，其中合并提交 {sum(1 for c in commits if len(c[2].split()) > 1)} 个 |')
    w(f'| 全部改动 | {cell(total)} |')
    w(f'| 不含 worklog 的代码改动 | {cell(code_total)} |')
    w('')
    w('说明：提交时间均为北京时间。个别提交的作者时间早于 11-23（在主题分支上完成、11-23 之后合并进 `v2.2.4`），按合并进入的版本范围统计。')
    w('')
    w('## 获取源代码')
    w('')
    w('```bash')
    w('git clone -b v2.2.4 <仓库地址> s10-stack && cd s10-stack')
    w(f'git checkout {head_full[:9]}')
    w(f'git log --oneline {BASE}..{head_full[:9]}          # 本期提交清单')
    w(f'git diff --stat {BASE} {head_full[:9]}              # 本期改动文件')
    w(f'git archive --format=zip -o s10-stack-{head_full[:9]}.zip {head_full[:9]}   # 导出终点源码包')
    w(f'git diff {BASE} {head_full[:9]} > s10-stack-20261123-20261126.diff       # 导出本期差异')
    w('```')
    w('')
    w('源码交付以 Git 提交 SHA 为准。镜像通过标签 `org.opencontainers.image.revision` 记录构建所用提交，可与本说明核对。')
    w('')
    w('# 模块改动统计')
    w('')
    w('## 按模块统计')
    w('')
    w('| 模块 | 说明 | 改动文件 | 其中测试文件 | 新增行 | 删除行 |')
    w('| --- | --- | ---: | ---: | ---: | ---: |')
    for path, name, desc in MODULES:
        files = [f for f in all_files if f == path or f.startswith(path + '/')]
        if not files:
            continue
        ins, dele = shortstat(path)
        w(f'| `{name}` | {desc} | {len(files)} | {sum(1 for f in files if is_test(f))} | {ins} | {dele} |')
    w('')
    w('## 数据库与配置变更')
    w('')
    w('| 类别 | 文件 | 说明 |')
    w('| --- | --- | --- |')
    w('| 平台库变更集 | `source/dts-platform/src/main/resources/config/liquibase/changelog/20261122_01_modeling_ods_template.xml` | 新建 `modeling_ods_template`、`modeling_ods_template_revision`、`modeling_ods_table_readiness_confirmation`，服务启动时自动执行 |')
    w('| 平台库变更集 | `source/dts-platform/src/main/resources/config/liquibase/changelog/20261123_01_model_planning_default.xml` | 新建或调整 `modeling_plan_execution_binding`、`modeling_planning_default_sync_request`，服务启动时自动执行 |')
    w('| 服务配置 | `source/dts-ingestion/src/main/resources/application.yml` | 新增 `dts.ingestion.api.private-targets`（环境变量 `DTS_INGESTION_API_PRIVATE_TARGETS`，默认空） |')
    w('| 服务配置 | `source/dts-platform/.../application.yml`、`source/dts-admin/.../application.yml` | 新增 JDBC 写事务检查：`DTS_PLATFORM_JDBC_WRITE_TRANSACTION_CHECK`、`DTS_ADMIN_JDBC_WRITE_TRANSACTION_CHECK`（默认 `warn`，只记日志不拦截） |')
    w('| 编排 | `docker-compose-app.yml` | dts-ingestion 传入 `DTS_INGESTION_API_PRIVATE_TARGETS` |')
    w('| 运行文件 | `services/dts-dbt/macros/dts_platform/` | 平台 dbt 宏集中目录，含版本文件 `dts_platform_contract.sql`；原平铺宏文件删除 |')
    w('| 运行文件 | `services/dts-dbt/run-with-plan.py`、`run-model-build.sh` | 按运行计划执行模型、固定 ODS 批次 |')
    w('| 升级工具 | `opmanager/patch/`（`make-patch.sh`、`upgrade.sh`、`steps/`、`tools/widen-ods-text.sh`） | 目录式补丁包 |')
    w('')
    w('## 新增源文件')
    w('')
    w('以下为本期新增的非测试源文件（测试文件见测试报告）。')
    w('')
    w('| 序号 | 模块 | 文件 |')
    w('| ---: | --- | --- |')
    added = [ln.split('\t')[-1] for ln in git(
        'diff', '--name-status', '--diff-filter=A', BASE, HEAD, '--',
        'source', 'services', 'opmanager', 'bin', 'builds', 'tools').splitlines()]
    n = 0
    for f in added:
        if is_test(f):
            continue
        n += 1
        mod = f.split('/')[1] if f.startswith('source/') else f.split('/')[0]
        short = re.sub(r'^source/[^/]+/src/main/(java/com/yuzhi/dts/)?', '…/', f)
        w(f'| {n} | `{mod}` | `{cell(short)}` |')
    w('')
    w('# 提交清单')
    w('')
    w('## 按类型统计')
    w('')
    counts = {}
    for c in commits:
        m = re.match(r'^(\w+)(\(([^)]*)\))?!?:', c[3])
        t = TYPES.get(m.group(1), '其他') if m else ('合并' if c[3].startswith('Merge') else '其他')
        counts[t] = counts.get(t, 0) + 1
    w('| 类型 | 提交数 |')
    w('| --- | ---: |')
    for t in ['需求实现', '缺陷修复', '模型包构建', '测试', '重构', '整理', '回退', '文档', '合并', '其他']:
        if counts.get(t):
            w(f'| {t} | {counts[t]} |')
    w('')
    w('## 完整提交清单')
    w('')
    w('提交说明保留仓库原文（英文）。')
    w('')
    w('| 提交 | 时间 | 类型 · 范围 | 提交说明 |')
    w('| --- | --- | --- | --- |')
    for i, (h, d, _parents, s) in enumerate(commits, 1):
        m = re.match(r'^(\w+)(\(([^)]*)\))?!?:\s*(.*)$', s)
        if m:
            t, scope, msg = TYPES.get(m.group(1), m.group(1)), m.group(3) or '', m.group(4)
        else:
            t, scope, msg = ('合并' if s.startswith('Merge') else '其他'), '', s
        w(f'| `{h}` | {d} | {t}{" · " + cell(scope) if scope else ""} | {cell(msg)} |')
    w('')
    with open(OUT, 'w', encoding='utf-8') as fh:
        fh.write('\n'.join(out))
    print(f'  {OUT}  提交 {len(commits)}  新增源文件 {n}')


if __name__ == '__main__':
    main()

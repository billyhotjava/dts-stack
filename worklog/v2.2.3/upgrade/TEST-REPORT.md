# upgrade 工具验证记录

验证日期：2026-10-18。工作目录：远程鲲鹏服务器 /opt/prod/s10/v2.2.3，分支 v2.2.3。

本次提交保存 06patch → v2.2.3 的现场手册、检查清单和辅助工具。工具回归通过；客户数据库迁移、真实 Docker 镜像恢复、正式交付及大屏验收尚未执行。

| 阶段 | 状态 | 证据与限制 |
|---|---|---|
| 工具回归 | PASS | Python 3.7.4，24 个 unittest 用例通过 |
| Shell 入口 | PASS | bash -n run-ops.sh；verify-runtime --help 包含手册使用的 PG 回执参数 |
| 镜像归档/恢复逻辑 | PASS（模拟） | FakeDocker 验证实际 Image ID、独立备份标签、校验和、归档内容与恢复前置条件；未对真实 Docker 执行 save/load/tag |
| PG 文件复制 | PASS（临时文件） | 使用真实 GNU cp -a 和临时目录，验证副本独立、权限和 SHA256；不是客户 PostgreSQL 恢复演练 |
| preflight.sql 实库执行 | NOT_RUN | 文件为只读事务预检；需在客户实际各业务数据库验证 |
| 正式构建与交付包 | NOT_RUN | 本次未构建应用、镜像或正式离线包 |
| 客户容器部署与升级 | NOT_RUN | 未执行客户停服、init、apply、rollback 或数据库复制 |
| 真实接口与大屏页面 | NOT_RUN | 需用客户数据库、实际账号及 Chrome 95 单独验收 |

## 已执行命令

以下命令在上述远程开发目录运行：

~~~bash
python3 -B worklog/v2.2.3/upgrade/test_dts_upgrade_ops.py
bash -n worklog/v2.2.3/upgrade/run-ops.sh
worklog/v2.2.3/upgrade/run-ops.sh verify-runtime --help
~~~

24 个用例覆盖：同名 v1.0.0 标签已被覆盖时仍以原容器 Image ID 盘点、动态依赖漏项、混合版本拒绝、镜像归档内容及校验和篡改拒绝、加载备份不覆盖现有正式标签、运行中项目/任务和其他 Docker daemon 阻止恢复、摘要引用不伪造标签、在线数据/残留 pid/非空目标/不同 PG 镜像/外部 WAL 链接拒绝复制、复制期间源变化不发布副本、实际 PG 副本挂载核验、旧可写命名卷需明确允许、容器通过仍保留接口和页面 NOT_RUN。

## 影响分析

提交前对 verify_runtime、parser、UpgradeOpsTests 执行 GitNexus upstream 分析。verify_runtime 和测试类返回 UNKNOWN，未解析到调用边，不能据此断言无影响。parser 返回 CRITICAL，1 个直接调用者、75 条流程、20 个模块；详细调用边仅指向本工具的 main 和脚本文件，源码引用检查未发现现有业务代码依赖本工具。CRITICAL 结果已提示用户，大范围流程统计无法由这些调用边佐证。

本次功能改动限于 upgrade 工具：补充 PG 复制回执、镜像/版本/实际挂载比对及其测试；不修改现有业务服务、正式 Compose 或部署目录。

## 现场使用前补齐

按 CHECKLIST.md 完成真实镜像备份与恢复演练、客户数据库副本迁移、原大屏资产对账及页面验收，并将结果填入 ACCEPTANCE.md。不得将上述工具测试视为客户升级成功。

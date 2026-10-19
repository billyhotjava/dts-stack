# upgrade 工具验证记录

验证日期：2026-10-18。工作目录：远程鲲鹏服务器 /opt/prod/s10/v2.2.3，分支 v2.2.3。

本目录保存 06patch → v2.2.3 的现场手册、检查清单和辅助工具。工具测试和当前测试环境的只读核验通过；客户旧库的实际迁移、旧镜像恢复、正式交付和大屏页面验收尚未执行。

| 阶段 | 状态 | 证据与限制 |
|---|---|---|
| 工具回归 | PASS | Python 3.7.4，31 个 unittest 用例通过 |
| SQL 集成回归 | PASS | PostgreSQL 17.6，11 个测试方法通过；只创建会话 TEMP 表，测试脚本仅将 public 限定替换为 pg_temp，不改业务表 |
| 镜像归档/恢复逻辑 | PASS（模拟） | FakeDocker 验证实际 Image ID、备份专用标签、校验和与恢复条件；未对真实 Docker 执行 save/load/tag |
| PG 文件复制 | PASS（临时文件） | 真实 GNU cp -a 验证副本独立、权限与 SHA256；不是客户 PG 冷备恢复演练 |
| 当前测试栈盘点 | PASS（只读） | 实际 Compose 渲染、17 个镜像引用、PG 挂载；无盘点警告 |
| 当前测试栈运行比对 | PASS（只读） | 与先前盘点比较实际镜像、运行状态和 PG 路径；不等于正式包镜像一致性 |
| 当前测试库 preflight.sql | PASS（只读） | dts_platform、dts_analytics 在 PG 17.6 上执行并 ROLLBACK；不是客户 06patch 库 |
| 当前测试库大屏清单 | PASS（只读冒烟） | 两次独立导出及 compare-screens 一致；只有 2 个大屏、0 个版本、0 个授权，未覆盖客户真实发布/授权数据 |
| 正式构建与交付包 | NOT_RUN | 本次未构建应用、镜像或正式离线包 |
| 客户迁移、切换及回退 | NOT_RUN | 未执行客户停服、init、apply、rollback 或 PG 复制 |
| 真实接口与大屏页面 | NOT_RUN | 需客户数据库、实际账号及 Chrome 95 单独验收 |

## 已执行测试命令

以下命令在上述远程开发目录运行。SQL 测试容器是当前授权测试环境的 PG；不要将其替换为未经确认的客户生产实例。

~~~bash
python3 -B worklog/v2.2.3/upgrade/test_dts_upgrade_ops.py
DTS_UPGRADE_PG_TEST_CONTAINER=dts-stack_dts-pg_1 \
  python3 -B worklog/v2.2.3/upgrade/test_upgrade_sql.py
bash -n worklog/v2.2.3/upgrade/run-ops.sh
worklog/v2.2.3/upgrade/run-ops.sh verify-runtime --help
worklog/v2.2.3/upgrade/run-ops.sh compare-screens --help
~~~

新增回归先在修复前运行，31 个用例中出现 2 个失败、5 个错误：证实 PG 子挂载及同一根目录下其他 PGDATA 未被拦截，以及新回执字段和大屏对账能力尚不存在。修复后 31 个用例全部通过。

SQL 回归覆盖缺表、干净 v2、v1 和 v2 的旧字段残留、历史版本 spec_json、旧台账与目录引用、非旧资产类型、接入选择器内容及索引/约束/视图依赖、未设密大屏、旧大屏字段兼容、缺少必需大屏表时报错，以及新增可空字段不改变原内容指纹。真实当前库再次执行增强预检后通过。

全部运行证据位于开发目录的 ignored 路径 builds/offline/upgrade-tooling-20261018。盘点配置和资产清单受限保存，不进入 Git，也不是正式交付包。

## 影响与范围

编辑前已刷新 GitNexus 并执行 upstream 分析。pg_mapping 有 2 个工具调用者；parser 有 1 个调用者 main；风险 LOW，未识别业务流程影响。copy_pg、verify_runtime 通过动态 CLI 分发，结果 UNKNOWN；新增函数/测试类尚无索引记录。已补查源码引用，现有业务代码没有依赖本工具。索引的全文检索不可用，不能仅以未命中推断无影响。

本次改动限于 upgrade：补查已知迁移阻塞、拒绝遗漏的 PGDATA 子挂载、核验准确 PGDATA 路径、增加大屏定义/发布/授权清单与差异报告，并更新测试及手册。未修改现有业务服务、正式 Compose 或部署目录。

## 现场使用前补齐

按 CHECKLIST.md 完成真实镜像备份与恢复演练、客户数据库副本迁移、冻结基线与新版大屏资产对账及页面验收，将结果填入 ACCEPTANCE.md。大屏清单对账只比较定义和记录；数据源、查询结果、附件资源、播放链接、普通用户权限与浏览器交互仍需逐项验证。

## 2026-10-19：旧机 116.204.25.38 的只读模拟

实查明细见 [旧环境记录](OLD-ENVIRONMENT-20261019.md)，执行顺序见 [逐步操作手册](ON-SITE-RUNBOOK.md)。

| 检查 | 结果 |
|---|---|
| 平台/工具 | 麒麟 V10、ARM64、Docker 18.09/API 1.39、Compose 1.29.2、Python 3.7.4 |
| 真实盘点 | PASS；/opt/s10-stack/06patch，项目 06patch，21 服务、18 镜像引用、0 警告 |
| 运行比对 | PASS（只读）；对照旧机 baseline 核对实际 Image ID、状态与 PGDATA |
| 默认卷 | 已核实；Kafka/ES 为 local 默认卷、Options=null、Labels=null；Kafka 两个匿名卷为空 |
| 平台库预检 | REVIEW_REQUIRED，退出码 3；1 计划、14 SQL 模型、1 版本、各 14 条旧模型授权/归属引用 |
| 分析库预检/清单 | PASS（只读）；2 个大屏、0 个发布/历史版本、0 条授权，覆盖不足 |
| 调度 | 3 DAG、1 暂停；活跃 Run/待处理任务为 0，未修改调度状态 |
| 本机域名入口 | UI 和 SSO 发现入口均 HTTP 200；未验证 PC 浏览器及证书信任 |
| 完整升级/回退/页面 | NOT_RUN；未停服、未导入镜像、未复制 PG/卷、未执行迁移或 init/apply/rollback |

本轮仅更新操作文档及实查记录，不修改工具实现或业务代码。对新文档中的 Bash/Python 片段执行语法检查，并核对现有 CLI 参数；未重复执行或扩大为客户数据库上的临时表测试。所有将来会修改服务的操作均只写入手册，没有在旧机执行。

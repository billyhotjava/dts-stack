# upgrade 工具验证记录

## 2026-10-20 最终：旧库副本保留大屏及用户，正式产品修复与 Chrome 复测

最新结果优先于下方首次冷复制阶段的历史失败，完整清单见 [保留范围与验收](PRESERVATION-ACCEPTANCE.md)。

| 阶段 | 实际结果 |
|---|---|
| 后端源码回归 | PASS；104 项定向用例，包含真实 PostgreSQL 17.6 TEMP 表迁移、默认/业务双数据源、失败重试和 SQL 只读边界；不是全仓测试 |
| 前端源码回归 | PASS；6 文件 47 项甘特回归。新增旧字段 3 项先失败后通过；保持设备 ID/父子关系/原定义 |
| 正式构建 | PASS；干净 v2.2.3 提交 3b8b5f30269e46f6cec556ddb38c6176ec02043e，27 个构建契约，前端 tsc + pnpm build / Chrome95 目标；三镜像 ARM64，正式 :1.0.0 引用和 revision 一致 |
| 正式交付 | PASS；三项应用包约 997 MiB，SHA256 9008bac32841d22a7331f243688db03fb5d83640c2b311dd1b45702cdb89c882；逐归档 SHA、实际 ID、源码/部署版本配置核对通过 |
| 容器发布 | PASS；正式 plan 配置/runtime 无差异，通过部署 Compose 从包加载并重建三项；17 常驻 + 3 初始化 exited/0，其余镜像及 .env 不变 |
| 内容及用户 | PASS；3 屏/0 版本/0 授权，5 管理用户/2 角色成员/1 自定义角色/3 组织，原字段指纹一致；Keycloak 7 身份/5 凭据/40 角色映射/0 组成员及补充 9 用户属性/0 required action 一致 |
| 自动密级补齐 | 部分通过；屏 1/3 APPLIED，屏 2 原定义含 12 处 {{DATABASE_ID}}、FAILED 且保留。run 总体 FAILED，未删除草稿或伪造来源/密级 |
| 真实 Chrome 154 | PASS（原账号屏 3）；列表/编辑/预览与 28 组件，6 KPI 对旧值一致；1366×768、768×900，原名称、20/2 行展开/收起、月/季度切换，控制台/HTTP 错误 0；验收前整页刷新 |
| 调度 | 23/23 DAG 暂停，活跃运行/任务及复制后新运行均 0，保留旧库升级环境 |
| 镜像备份 | 实际 save 原 16 镜像集合约 12 GB，SHA/tar 校验通过；实际 load 新包通过。旧集合恢复引用/回退原新库 NOT_RUN |
| 现场覆盖限制 | 客户全量已发布屏/链接/授权、实际 Chrome95、dbt-Airflow 数据写入及完整回退 NOT_RUN；屏 1 未做该账号页面验收 |

最终私有证据在 /data/dts-upgrade-evidence/root-copy-20261020T045906Z：preservation-after-gantt 三份空 diff、browser 报告/截图、正式 plan/publish 日志、最终容器与镜像清单。无用户凭据、组件 SQL 或完整配置入 Git。


## 2026-10-20：跨机冷复制与 root 属主故障真实演练

完整命令、备份、阻塞及保留状态见 [跨机演练手册](PG-COPY-REHEARSAL-20261020.md)。下方 10-18/10-19 的 NOT_RUN 是当日历史，不覆盖本次实际结果。

| 阶段 | 结果 |
|---|---|
| 源码/工具 | 40 个既有 Shell 用例、12 个密钥迁移用例通过；GitNexus staged detect 已执行，改动限 upgrade |
| 工具附件 | 已提交 84601d1cb2007788de75b6bfcb2254df1b4d5f8c，干净工作区正式打包；内部/外部 SHA256 校验通过；包无 Python 文件 |
| 真实冷复制 | PASS；旧机正常停服归档后恢复，新机原库冷备校验，旧归档数值属主/文件 SHA256 校验；保留独立回滚副本 |
| 权限复现 | PASS；新部署根目录 chown -R root .、普通 cp -R 后 PG 实际 permission denied，外层 root:root 700 |
| 权限修复 | PASS；按实际镜像 UID:GID 999:999 修复 data/pgdata 和 PG 日志；恢复 16,050 个非 PG 路径原属主 |
| 密钥迁移 | PASS；新 OAuth secret 对旧库返回 401、旧 secret 返回 200；六键受控应用，保留新域名/路径/镜像设置 |
| 历史模型归档 | PASS（仅新副本）；1 计划、14 SQL 模型、1 版本、各 98 授权/归属，完整行归档校验；缺少/false 确认返回 3，默认 dry-run ROLLBACK，实际 apply 后双库 preflight 通过 |
| 新栈部署 | PASS（既有镜像）；17 常驻容器运行、3 初始化退出 0；平台正式 Liquibase 执行到 20261019_04，锁 false；20 容器 ID 与 16 标签指针未变 |
| 大屏文件对账 | PASS；旧库冻结清单 3 屏、0 版本、0 授权，升级后 TSV 完全一致 |
| 真实 Chrome 154 | 登录成功；大屏验收失败：新列表空、草稿 403、预览 409；旧机同账号可读/播放；原因定位至新版密级快照未迁移 |
| 管理员密级迁移 | WAITING；xiezm 调用正式 dry-run 被拒绝（500 Access Denied），run 表仍为 0；等待可用管理员，未改角色/公开密级/伪造快照 |
| 产品正式构建/同提交离线交付 | NOT_RUN；复用既有镜像，部分 OCI revision 不同，本轮不能证明同提交发布一致性 |
| 回退及客户范围 | NOT_RUN；未回滚原新库、未实际 save/load 镜像、未做客户全量屏/Chrome95/dbt-Airflow 数据写入验收 |

按用户选择，新机保留升级旧库副本，23 条已有 DAG 全部暂停；旧机已恢复原服务。保留环境不表示批准客户正式切换。机密配置、认证回执及截图均不入 Git。


## 2026-10-19：离线 Shell 工具替代现场 Python

现场入口已改为 run-ops.sh → dts-upgrade-shell.sh。Bash 4.4+、Docker/Compose 和 GNU 常用工具即可执行；数据库通过 PG 容器内 psql 操作，不需要宿主机 Python、jq 或 psql。历史 Python 结果仅代表旧实现，不作为新 Shell 版本已验证的依据。

| 项目 | 结果与证据 |
|---|---|
| Shell 回归 | PASS，40 个用例；Mock Docker，拦截 python/python3/jq 调用，均未触发；真实临时文件 cp/stat/SHA256/属主/权限/独立 inode 校验 |
| 状态保护 | PASS（模拟）；覆盖项目/任务未停止、跨 daemon、归档损坏、同引用不同 ID、PG 镜像不符/pid/符号链接/子挂载/路径重叠、已有卷、自定义卷参数、健康失败、未结束初始化服务、清单截断/重复及 SQL 失败 |
| PG 日志与系统接口 | PASS（模拟）；PGDATA 外日志子挂载不误判；不相关容器仅共用 docker.sock 不要求停服；PGDATA 内子挂载仍拒绝 |
| 新 TSV SQL 集成 | PASS，PostgreSQL 17.6，8 个用例；会话 TEMP 表，覆盖稳定导出、可空新字段、定义/发布/授权/v2 内容变化、三表为空、必需表缺失；无持久业务写入 |
| 当前测试库只读清单 | PASS；真实 PG 两次导出及 Shell diff 一致；仅 2 个大屏，不能代表客户发布/授权覆盖 |
| 当前测试栈盘点 | 正确拒绝；同一 dts-airflow-om:2.9.3-om 对应两个容器实际 ID：7b547bd0215e… 与 e70744b31ded…；未产生 COMPLETE，不能用于回退。未修改现有容器 |
| 旧机工具环境 | 只读确认 Bash 5.0.17、ARM64，以及 Docker/Compose、cp/sha256sum/find/sort/stat/tar/diff/awk/readlink/xargs 均存在 |
| 工具附件 | package-upgrade-tools.sh 新增；只在提交后干净工作区构建，记录 SOURCE_COMMIT 和 SHA256。构建结果以交付附件与执行记录为准 |
| 真实 save/load/标签恢复 | NOT_RUN；本轮仅 Mock Docker，不宣称真实镜像恢复演练通过 |
| 客户停机、PG/卷冷复制、迁移、apply/rollback、浏览器 | NOT_RUN |

开发端验证命令：

~~~bash
cd /opt/prod/s10/v2.2.3
bash worklog/v2.2.3/upgrade/test_upgrade_shell.sh
DTS_UPGRADE_PG_TEST_CONTAINER=dts-stack_dts-pg_1 \
  bash worklog/v2.2.3/upgrade/test_upgrade_sql_shell.sh
~~~

SQL 回归只能指定获准的开发测试容器；每次 fixture 与查询处于同一连接，public.analytics_* 仅在测试输入中替换为 pg_temp.analytics_*。现场只使用原始只读 SQL，不在客户库执行测试 fixture。

编辑前刷新 GitNexus，入口文件 upstream 直接关联 README，间接关联现场/通用手册及测试记录；LOW、0 业务流程。新 Shell 函数未入索引的分析为 UNKNOWN，补查均限升级工具内调用。源码/工具、附件、容器部署、真实页面分开记录。

以下为此前 Python 版本的历史测试与旧机实查记录。

---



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

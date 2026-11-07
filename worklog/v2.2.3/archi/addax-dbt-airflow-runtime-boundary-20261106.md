# Addax / dbt / Airflow：运行文件、业务文件与日志架构复核

复核基线：`v2.2.3`，`0b2acc2dc`（包含 `002bf9d47` 的 dbt 输出转发）。
触发事件：现场 dbt 启动失败，页面只显示产物错误；25.38 按正式包、`init.sh legacy`、旧数据库恢复后可以构建同一专利包。
本文记录源码复核、修正和测试边界，不表示现场根因已确认，也不表示新代码已部署。

> 2026-11-07 补充：第一轮修改已随 `40927bae3` 在 84.99 正式部署。本轮 review 修正和新增验收见 [后续复核](runtime-review-followup-20261107.md)；下文运行规则同步更新。

## 1. 架构结论

版本运行文件和运行生成的业务文件具有不同所有者与生命周期。不能按“整个 services 目录”发布、覆盖、清理或回滚；不能将包含 SQL 的文件一概当作业务内容，也不能将所有 Python DAG 都当作产品运行代码。

dbt 的不可变工程输入按 bundle checksum 标识；可变输出按 run group 标识。一次运行只读取自己的产物。版本升级不覆盖现场业务文件，业务文件清理不删除公共运行依赖。物理目录保留在现有挂载根内，通过明确的子目录和文件归属规则隔离，避免同时迁移现场数据和修复运行链路。

Addax 负责接入、dbt 负责数仓加工、Airflow 负责调度和任务日志；平台业务台账负责运行身份与最终状态。任何执行器都不以另一个执行器的“最新文件”作为成功依据。

## 2. 文件归属与生命周期

以下路径相对部署根；凭据目录为宿主机绝对路径。

| 类别 | 代表文件/目录 | 所有者与生命周期 | 升级/清理规则 |
| --- | --- | --- | --- |
| 产品运行代码 | `services/dts-airflow/extra/dts_runtime/`、`plugins/`；dbt 的 `run-model-build.sh`；Addax 镜像中的 `/opt/addax/addax-env-runner.jar` | Git + 正式镜像/交付清单，随版本更新 | 备份后更新产品文件；业务清理保留 |
| 公共 dbt 宏 | `services/dts-dbt/macros/` 中明确登记的十个名称 | 产品拥有，包含平台启动时生成的两个公共宏 | 更新/打包/清理共用 `bin/lib/dts-runtime-files.sh` 的归属规则 |
| 依赖与工程骨架 | dbt `dbt_project.yml`、`packages.yml`、`dbt_packages.sha256`、`dbt_packages/` | 产品拥有，离线锁定 | 必须由正式包提供；现场不执行联网补装 |
| 现场配置 | `.env`、Airflow `config/`、dbt 本地 `profiles/` | 现场/凭据管理 | 升级保留；本地 profile 不带入包，只交付无凭据示例 |
| 预置业务内容 | `services/dts-dbt/dbt_model/models/` | 预置模型内容，不是运行代码 | 全新包可包含初始内容；已有文件不由运行文件更新规则覆盖，内容变更走业务内容导入/迁移 |
| 生成的业务文件 | Airflow `dags/` 中的 DAG、密封 job JSON、交换文件；dbt `models/` 和未登记的业务宏 | 平台/接入业务命令，按模型/任务/版本管理 | 升级保留；不能从开发机或交付方现场快照覆盖 |
| 不可变工程输入 | `services/dts-dbt/.dts-scoped-runs/candidate-<checksum>/` | 平台生成，checksum 固定内容 | 执行前后核验输入；不作为安装文件交付 |
| 每次执行的产物 | `services/dts-dbt/.dts-run-artifacts/<runGroupId>/target/`、`logs/` | 当前 run group 的业务执行证据 | 不计入工程输入摘要、不被版本更新覆盖；重试前清除该运行旧 target；终态超过 7 天由平台定时清理，活动/未知运行保留 |
| 短期凭据 | `/dev/shm/dts-dbt-runtime/<leaseId>/`；Addax `/decrypted` tmpfs | 凭据租约/执行器 | 不进 DAG/XCom/持久业务 JSON；运行结束释放，空目录不单独判故障 |
| 运维日志 | `logs/airflow`、`logs/addax`、后端应用日志 | 运维证据 | 不带入交付包；按现场归档规则保留，不随运行文件回滚 |

公共宏保留名称：`get_custom_schema.sql`、`dts_schema_only.sql`、`dts_structure_create.sql`、`dts_empty_ref.sql`、`ensure_date_helpers.sql`、`parse_date_safe.sql`、`parse_numeric_safe.sql`、`nullif_placeholder.sql`、`truncate_relation.sql`、`dts_unique_combination.sql`。这些名称在公共宏根目录保留给产品；其他宏属于业务，不使用 `*.sql` 统配覆盖。新增公共宏须同时登记归属规则和回归用例。

## 3. 调用及文件流向

```mermaid
flowchart LR
    Release[Git / 正式交付] --> Runtime[运行脚本、任务工厂、公共宏、执行器镜像]
    Ledger[模型 / 接入任务 / 运行台账] --> Dag[业务 DAG 与密封作业]
    Ledger --> Bundle[按 checksum 固定的 dbt 输入]
    Dag --> Airflow[Airflow 调度与任务日志]
    Airflow --> Addax[Addax 执行器]
    Airflow --> Dbt[dbt 执行器]
    Runtime --> Addax
    Runtime --> Dbt
    Bundle --> Dbt
    Addax --> Lake[目标数仓]
    Dbt --> Lake
    Dbt --> Output[按 run group 隔离的产物和日志]
    Output --> Verify[平台产物与物理关系核验]
    Airflow --> Failure[仅含身份、退出码、错误码的失败结果]
    Failure --> Ledger
    Verify --> Ledger
```

业务 DAG 是已生成的调度快照，包含当时的模板与业务身份，不能在运行文件更新时覆盖。dbt 使用统一任务工厂；Addax 现有生成 DAG 仍包含较多模板代码，本次保留其快照语义，不通过批量重写历史 DAG 改变已提交任务。新生成的 Addax DAG 始终调用镜像内的执行器 JAR。

## 4. 发现与修正

| 编号 | 证据及问题 | 本次处理 | 验证 |
| --- | --- | --- | --- |
| R1 | `dts-reset` 只保留一个宏，会删掉公共运行宏；`--help` 原先进入删除确认 | 使用统一公共宏归属规则；增加真正的 help 和 dry-run；清理生成工程及独立运行产物 | 临时部署树执行，公共宏/脚本/配置/PG 文件保留，业务文件删除；帮助/预览无删除 |
| R2 | 升级归属规则将 `macros/*.sql`、生成的 release DAG、预置模型 SQL 统称运行文件；`*.sh` 模式还会匹配业务子目录 | 公共宏使用保留名称；所有业务 DAG、生成工程和执行产物排除；预置 SQL 不再归运行代码覆盖 | 包中即便有同名业务文件，已有现场文件仍保留；同步/回滚回归通过 |
| R3 | 构建包整目录复制 macros/profiles，可能夹带业务宏或自定义 profile | 只复制产品宏和 `profiles.example.yml` | 实际打包入口的夹带文件反例测试 |
| R4 | Addax 编译结果查找仍可回退到 DAG 目录的历史 JAR | 删除此回退及仓库内过时 DAG JAR，只接受 runner 构建目录中的产物 | DAG 目录单独存在旧 JAR 时查找失败，构建目录有新 JAR 时成功 |
| R5 | dbt 输出虽进入 Airflow 日志，但产物同步错误仍可掩盖启动失败 | 存储不含凭据的 typed failure；启动失败不读旧产物；发布/日常运行收尾均校验 group/checksum 并保留原始码 | 退出 64、自检拒绝、普通模型失败、失败记录写入失败、跨运行结果拒绝 |
| R6 | 内容相同的工程复用相同 `target`；manifest/results 互相一致并不能证明属于当前运行 | 输出改为 `.dts-run-artifacts/<runGroupId>`，平台不再读工程内共享 target；重试清除本次旧 target | 前次全局 target 留有完整结果但当前运行目录为空时，发布/日常运行均拒绝；两运行目录与失败重试隔离 |
| R7 | dbt 原脱敏模式不覆盖 JSON 引号键、带前缀变量和 URI；Addax `inheritIO` 直接转发引擎输出 | dbt 增强凭据过滤；Addax 合并读取 stdout/stderr，在进入 Airflow 前过滤已知凭据、赋值、URI 和 Authorization，并记录退出码 | JSON、环境值、URI、Bearer、非零退出、临时明文清理回归 |

R6 是代码复核确认的共享目录风险，不是本次现场根因结论。`seccomp=unconfined` 的实际值、自检程序直接执行结果和现场新失败的原始日志仍需采集，不能由目录整改反推现场原因。

## 5. 失败与日志约定

- 保留 Airflow 原生 `dag_id/run_id/task_id/attempt` 日志身份；额外记录 run group、bundle checksum、执行器、退出码和固定错误码。
- `DBT_RUNTIME_VERIFIER_UNAVAILABLE` 等原始错误不因缺失产物改写成通用产物错误。退出码本身不作为 seccomp/KySec 的定论。
- XCom 只承载 `pipelineRunGroupId/projectBundleChecksum/exitCode/errorCode`，不含错误全文、SQL、profile、密码或 token。最终状态由平台已有收尾接口写入，不新建第二套运行台账。
- dbt 正常模型执行失败仍收集本次逐模型结果；无法证明 dbt 已执行的启动失败跳过产物同步。没有失败结果时不猜测“最新工程”。
- 原始进程错误优先保留；附加失败记录格式或身份错误时忽略该记录，仍按 FAILED 收尾；必要的运行身份、终态和数据源保护继续严格校验。XCom 记录或停止进程失败单独记录，不能覆盖首个失败。平台已有失效数据源/过期运行保护仍优先，不改写成普通执行失败。
- Addax 输出仍进入 DockerOperator/Airflow 既有任务日志，接入统计解析使用匹配搜索，前缀不改变读/写/错误行统计。过滤不表示引擎自行写出的所有原生日志都已重新处理，正式镜像页面验收须抽查原生日志。

## 6. 发布与维护边界

这次修改平台回调、Airflow 工厂和 dbt 启动脚本的共同协议：启动脚本增加 run group 参数。必须以同一提交的正式包更新，不能单独拷贝 Python 或 Shell 给运行容器打补丁。Addax 执行器变更须进入正式 Addax 镜像。

1. 维护窗口暂停调度，等待正在执行的任务收尾；不跨版本继续旧的活动执行。
2. 按 `imgversion.conf` 正式构建，记录源码 SHA、镜像 ID、文件和镜像校验和。
3. 使用正式包更新产品文件，保留业务目录与现场配置；不得将本次复核的源码目录挂载到正式容器。
4. 历史按工程保存的产物保留为历史证据；新版运行只读取当前 run group 的独立目录，不以历史目录兜底成功。
5. 页面分别验收接入成功、模型构建、启动失败原始码、日志定位及脱敏。源码/单测/打包 fixture 通过不等于页面验收通过。
6. `.dts-run-artifacts` 属于业务证据目录，需要纳入现场备份与保留期限；按平台默认 7 天保留策略自动清理过期终态运行的文件证据，台账和宿主机任务日志不删除。`dts-reset` 是明确的文件清理工具，不清 PG 台账；正式业务重置仍使用业务流程，不能以删目录代替台账迁移。

## 7. 明确保留的后续事项

Addax 现有 `build_addax_environment()` 仍通过临时容器环境传入解密密钥和部分凭据；这与领域规则 D6 的长期目标存在差距。此次日志过滤减少泄漏面，但不等于已完成凭据传递整改。后续应复用受控短期凭据租约的模式，明确 Addax 的读取、续期、退出释放和异常回收，再替换环境变量。不能把业务 job 密封与“容器环境中没有凭据”混为一谈。

运行产物默认从运行台账终态的最后更新时间起保留 168 小时，平台每小时清理一次，启动 60 秒后首次检查；配置项为 `dts.dbt.run-artifacts-retention-hours`、`dts.dbt.run-artifacts-cleanup-delay-ms` 和 `dts.dbt.run-artifacts-cleanup-initial-delay-ms`。只删除既有发布/普通执行台账中 COMPLETED/FAILED 且过期的 UUID 目录，活动、UNKNOWN、未入台账和非 UUID 目录保留；不依赖文件 mtime，不删除数据库台账。长期归档应在保留期限内完成。Addax 业务 DAG 中的模板代码仍按生成快照保留；进一步提取统一任务工厂必须保持已有执行快照与重跑语义，不能靠升级时覆盖历史 DAG 完成。

## 8. 首轮验证与状态（a46f6e98f / 40927bae3）

验证在 84.99 的开发目录完成，最终复核时间为 2026-11-07（北京时间）。以下 Docker 命令均为一次性隔离测试进程，没有启动或重建现场服务。

| 验证层 | 执行入口与范围 | 结果与边界 |
| --- | --- | --- |
| Java 平台/接入 | Maven 离线模式，`-pl dts-platform,dts-ingestion -am`；限定本次产物服务、调度/回调、作用域工程、失败回执契约及 Addax 统计的七个测试类 | 平台 140 项、接入 6 项，失败/错误/跳过均为 0；使用整仓挂载满足既有 ZIP fixture，不访问数据库 |
| Airflow | 已有 Airflow 镜像内运行 `python -m unittest discover -s services/dts-airflow/extra/tests -p 'test_dbt*.py' -q` | 50 项通过；含转义 JSON 密码、原始失败保留、错误运行身份拒绝、普通模型失败仍同步产物 |
| Addax 执行器 | JDK 21 测试容器执行 `services/dts-airflow/runner/test-runner.sh`，按 Java 17 编译 | 既有 12 个场景及新增真实子进程输出测试通过；脱敏后保留统计，非零退出码不丢失，临时明文清理 |
| 运行文件更新 | `bash tests/test_dts_runtime_files.sh`；`python3 -m unittest discover -s tests -p test_dts_release_sync.py -q` | 同步/回滚契约及 10 项同步测试通过；坏校验和、未列文件、同目录更新等预期反例被拒绝 |
| 清理/输入输出隔离 | `bash tests/test_runtime_business_boundary.sh`；`bash tests/test_dbt_run_output_isolation.sh` | 在临时文件树运行实际脚本；公共文件保留、业务删除、旧 JAR 拒绝、两次运行产物及失败重试隔离通过；没有清理现场目录 |
| 打包边界 | `bash tests/test_dts_build_pack_contents.sh` | 使用临时仓库和小型模拟镜像执行正式打包入口，夹带宏/profile 被排除；不是正式产品交付包 |
| 诊断工具 | `python3 -m unittest discover -s tests -p test_dbt_diagnose.py -q` | 25 项通过；v4 区分已部署旧路径与新 run group 路径，新版不回退读取历史工程产物 |
| dbt 实际路径参数 | 现有 dbt 1.10.22 镜像，断网临时工程执行 `dbt parse`，显式指定独立 target/log 路径 | 生成 manifest，输入未变；仅验证实际 dbt 参数与输出路径，不等于 SQL 构建/真实页面验收 |
| 静态检查 | `git diff --check`、修改 Shell 的语法检查 | 通过 |

Java 详细日志：`/var/tmp/dts-runtime-boundary-maven-tests.log`；Airflow：`/var/tmp/dts-runtime-boundary-airflow-tests.log`；Addax：`/var/tmp/dts-runtime-boundary-addax-tests.log`；打包 fixture：`/var/tmp/dts-runtime-boundary-pack-tests.log`。

GitNexus 首次查询发现旧索引落后且数据损坏，已重新索引。刷新后 `FinalizeCommand` 的上游影响为 LOW（2 个直接调用方），发布/日常运行的 `finalizeRun` 和 `syncAndProbe` 为 LOW；Addax `runAddax` 为 LOW（1 个直接调用方）。Python/Shell 未完整入索引的条目按实际调用边界、全仓命令引用和上述回归补足，不把 UNKNOWN 当作无风险。提交前已执行 `gitnexus detect-changes --scope staged --limit 100`：28 个文件、73 个索引符号，风险 LOW；索引未映射到受影响执行流（0），不能替代跨组件协议与实际调用边界的人工复核。输出保留在 `/var/tmp/dts-runtime-boundary-gitnexus-staged.json`。

首次报告提交时的交付状态分别为：源码与上述测试完成；正式镜像构建/交付包未执行；容器部署未执行；新代码真实页面验收未执行。第一轮随后已随 `40927bae3` 完成正式构建和部署，页面验收仍未完成；后续修正按对应交付清单独立记录。此前 25.38 专利导入/构建成功仅证明旧基线演练，不代替本次改动验收。

# 项目管理 r3：清理旧模型并重新导入 53 个模型

本次目标：现场已执行清空 ODS 和删除 35 张派生表的脚本，已手工删除 36 个模型；继续清理 r3 包对应的全部有效模型身份和占用，然后重新导入同一个包，新建 53 个模型。

## 依赖与范围

现场入口为纯 Bash 脚本，不调用 Python、jq，也不安装依赖。只需 Bash、Docker、数据库容器已有的 psql，以及 sha256sum、awk、sed 等常用命令。测试文件中的 Python 仅用于开发服务器验证，不需要交付现场。

同目录必须有：
- reset-pjm-import.sh
- tables-pm-v2.txt
- pjm-dbt-model-20261112-r3-integrated.zip

脚本固定核验已确认 r3 包和 53 对象清单的 SHA256。53 个业务对象之外的技术节点不另计模型。不要修改包名、dbt 项目名、清单或脚本判断来绕过检查。

清理范围限定租户、数仓方案、pm_analytics_v3 包以及清单内模型。旧模型保留为 ARCHIVED 并登记新的导入代次；旧发布单作废为 STALE，清除有效占用；相关调度绑定禁用并解除条目，明确关联的接入任务标记 deleted 并禁用。历史记录不做物理抹除。这样可以释放旧导入身份，下一次同包导入使用新的模型 ID。

不删除数仓物理表、不清业务数据、不升级镜像、不自动启动服务、不做整库备份。只保存本次元数据的轻量计划及回执，权限为 600。

## 第一步：检查并生成计划

在现场实际目录执行：

```bash
cd /root/Downloads/20261112/v2
bash reset-pjm-import.sh plan
```

也可以用 check，效果都是查询业务库并生成报告，不修改业务数据。数据库会创建并随连接销毁会话临时对象，不安装永久函数或表。

默认自动寻找唯一方案。无法确定时，必须指定方案 ID：

```bash
bash reset-pjm-import.sh plan --plan-id <实际方案UUID>
```

不要把 84.99 的方案 UUID 直接当作现场 UUID。可用 --tenant 指定租户，--database 指定平台库，--airflow-db 指定 Airflow 库。数据库容器不唯一时设置 PG_CONTAINER。

输出对照包内全部 53 个对象，包括：
- EXISTS：有效模型仍在，纳入整包退役。
- ARCHIVED：模型已归档，但旧导入身份尚未退役，同样处理。
- RETIRED：已经完成导入重置，保留历史，不重复增加代次。
- ABSENT：模型和实现均不存在；不漏掉该对象，下一次重新上传并新建。

状态需要逐项解释，不能只看“36 + 17”的数量。SKIPPED 但有效模型存在可能是正常内容相同；模型不存在时不能复用旧导入预览和旧执行结果。

计划默认保存到 /var/tmp/pjm-plan-随机值/plan.json。可用 --out 指定尚不存在的文件。计划有校验值，执行前会再次比较脚本版本和数据库状态；改过脚本、重新构建或继续导入后必须重新生成计划。

## 第二步：按已审阅计划离线执行

**这里是直接数据库维护操作，基于 root 的数据库权限，不是平台 API 删除，也不冒充平台登录身份。** 原有审计与历史记录保留，另有导入重置登记和本地回执。执行需要 root 和明确的包名确认：

```bash
bash reset-pjm-import.sh apply \
  --plan-file /var/tmp/pjm-plan-实际值/plan.json \
  --confirm pm_analytics_v3 \
  --stop-services
```

--stop-services 明确允许停止同一 Compose 项目的 dts-platform、dts-ingestion、dts-dbt、Airflow scheduler/worker/triggerer；只停止正在运行的匹配服务，不停止数据库、不修改部署配置。也可事先自行停好，再不加该参数执行。

步骤：
1. 校验计划、包、清单和范围，存在阻断则在停止服务前退出。
2. 停止相关服务；核对 Airflow 的关联 DAG 没有 running/queued 任务，将这些 DAG 暂停。
3. 再次锁定并核对平台记录，在一个事务内退役模型及实现、作废发布单、解除本包调度条目、撤下本包接入任务、请求取消旧导入执行。
4. 校验并保存 .receipt.json。旧导入执行会留下取消请求，服务恢复后按平台流程收尾，不把历史结果改成成功。
5. 校验全部 53 对象不再有旧有效导入身份、发布占用、调度条目或启用的关联任务。

数据库元数据修改为一个事务；服务停止和 Airflow 暂停属于独立步骤。事务失败时服务/DAG 仍可能保持停止。若连接中断、出现 .pending 回执，不能假定提交或回滚成功，也不要覆盖重跑，先使用 verify 核对实际状态。

此脚本只清理模型元数据，不保证构建和发布业务全链路已验收。

## 主要阻断及处理分支

| 阻断 | 处理 |
|---|---|
| MISSING_IMPLEMENTATION / ORPHAN_IMPLEMENTATION | 历史关联不完整。停止，核对指定对象的元数据来源，不伪造实现记录或导入代次 |
| DUPLICATE_* / IDENTITY_INCONSISTENT | 多份有效身份或包、方案、重置代次不一致。先明确合法对象，不按表名扩大清理 |
| REVISION_INCONSISTENT / DOMAIN_REQUIRED | 版本快照或数据域不满足现有数据库约束。不能只改一个 status 强行归档 |
| MIXED_CANDIDATE / MIXED_BINDING / EXTERNAL_REFERENCE | 涉及其他对象，停止；不能作废整张混合发布单或清除其他业务绑定 |
| MIXED_TASK / TASK_DATABASE_UNKNOWN_OR_OTHER | 任务跨表、绑定其他模型，或不能确认属于本机 biadmin。先确认并撤下该任务，不自动猜测 |
| RUNNING_CANDIDATE / RUNNING_DISPATCH / RUNNING_PIPELINE / ACTIVE_ODS_REBUILD | 真实作业尚未结束。先在对应运行系统完成/终止，再重新生成计划 |
| AIRFLOW_RUNS_ACTIVE | Airflow 仍有运行或排队记录。结束关联作业后再执行；暂停 DAG 不等于取消在途作业 |
| STATE_CHANGED | 计划后状态变化。数据库清理未执行，服务可能已经停止；重新 plan |
| 查询失败、列不存在或输出不完整 | 直接失败，不把它解释为“没有占用”或“没有模型” |

QUALITY_RUNNING 属于质量核验阶段，在离线且没有真实在途作业的前提下，可以随整包清理作废；不靠镜像 tag 或关闭按钮绕过。

## 第三步：检查物理表残留，再重新导入

清理提交后服务保持停止。先处理空 ODS、维表、旧 STG 等残留，使用本次同步的 drop-legacy-tables.sh：

```bash
bash drop-legacy-tables.sh check -f tables-pm-v2.txt
# 检查范围、归属和依赖均允许后：
bash drop-legacy-tables.sh apply -f tables-pm-v2.txt
```

不存在的表会跳过。有不允许的视图/外键、其他模型归属或孤立登记时停止；不能直接删保护判断或加 CASCADE。脚本已修正“平台归属查询失败仍继续”的问题；保留其他业务保护。

本次模型清理已经撤下明确关联的接入任务，不需要再用旧 tasks-only 流程试图清掉新版绑定任务。文件、任务历史和旧 DAG 文件可能保留；旧 DAG 必须保持暂停。

之后按现场现有部署配置启动所需服务；本脚本不会替你启动或切换镜像。重新进入逆向建模，上传 r3，**重新生成预览**。完整复位后的目标是预览和实际导入均新建 53 个，而不是复用旧页面点重试。随后构建 ODS，创建绑定新模型 ID 的接入任务，完整导入 Excel，再构建下游。不要启用旧 DAG 或旧任务代替新模型的部署。

## 校验与撤销

```bash
bash reset-pjm-import.sh verify --receipt /实际路径/plan.receipt.json
```

校验针对“清理后的空有效模型状态”。已经重新导入新模型后，verify 会提示状态已变化，不会自动再次清理。

如果尚未继续导入，且平台记录与清理后的回执完全一致，可撤销本次元数据修改：

```bash
bash reset-pjm-import.sh rollback \
  --receipt /实际路径/plan.receipt.json \
  --confirm pm_analytics_v3 --stop-services
```

撤销只恢复本次平台元数据，不自动重启服务或恢复 DAG 启停状态。已经产生新模型、任务或其他记录变化时拒绝覆盖；回执不能替代数仓备份，也不能找回执行清空脚本之前的数据。

## 本次交付验证（2026-11-12）

- Bash 语法检查和 Git 空白检查通过；30 项开发自动测试通过。其中 20 项在隔离 PostgreSQL 容器中执行，8 项验证原有清单/鉴权辅助逻辑，2 项验证查询失败不能绕过清表保护。
- 隔离库使用当前运行库的真实列定义、CHECK、唯一约束、模型内部外键和校验触发器；未复制无关业务域外键。模拟“36 个 ARCHIVED + 17 个仍在”的完整清理、校验、撤销，以及混合发布单/绑定、外部引用、在途任务、计划变化、执行中 SQL 失败等分支。数仓哨兵数据保持不变。
- 84.99 实际只运行 check，结果为 53 个待退役模型、44 张待作废发布单、1 个待解除绑定、19 个待撤下任务，无阻断。未在真实业务库执行 apply，未停止真实服务。
- GitNexus 未覆盖 Bash 内嵌 SQL 的调用关系，影响分析为 UNKNOWN；通过逐项源码核对和上述真实 PostgreSQL 测试补充验证，不能把图谱无调用方当作无影响。
- 尚未验证客户现场实际执行，以及真实平台重新导入、构建和页面验收；本次没有构建或部署镜像。开发测试文件不交付到现场目录，现场不需要 Python。

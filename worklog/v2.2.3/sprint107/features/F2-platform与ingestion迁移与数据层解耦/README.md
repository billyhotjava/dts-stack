# F2：platform 与 ingestion 迁移与数据层解耦

产品能力：`DTS-PLATFORM-INGESTION-DECOUPLING`（本次追溯标识）；版本：`v2.2.3`；优先级：P0 迁移互不阻塞与存量升级、P1 数据权限边界与残留锁、P2 运行时去循环与密钥；状态：**DRAFT**；负责人待指派。

需求来自用户 2026-10-22 提出的“platform、ingestion 为什么绑定这么紧，怎么解耦”，起因是现场升级反复卡在 Liquibase 锁（[设计 §1](../../assets/05-platform与ingestion解耦设计.md#1-问题与根因)）。F2 是 Sprint107 中与 F1 并列的独立工作流：不改逆向建模，不在 F1 关键路径上，有自己的测试、交付与验收任务。本次是规划，不授权启动实现或部署。

## 1. 使用者与端到端结果

使用者是交付运维、现场实施和后端开发：

- 现场按任意顺序启动或重启 dts-platform、dts-ingestion，两者各自迁移，不再互相等待，也不需要注释或恢复 Compose 依赖。
- 任一服务迁移被中断（重启、OOM、误停）后，只影响它自己；同一容器重启后能自行恢复，其余情况由升级工具识别处理，现场不需要手工改锁表。
- 存量站点升级到含 F2 的版本时，ingestion 首次启动自动迁移执行历史，不重跑已执行的 changeset；可以回退到上一版镜像。
- （N2/N3）ingestion 只能访问自己的 schema；platform 暂时不可用时 ingestion 任务照常完成，血缘、质量运行结果事后补投；ingestion 自有配置使用独立密钥。

## 2. 范围与边界

包含 R08–R13（[Sprint README §3](../../README.md#3-需求与业务结果)），分三阶段：N1 独立跟踪表与锁（T03/T04/T05）、N2 独立 schema 与角色（T06）、N3 运行时去循环与密钥（T07/T08/T09），以及基线、设计、测试、演练和交付（T01/T02/T10/T11/T12）。N1 可以单独交付；容量不足时 N2/N3 顺延，不压缩 N1 的测试与演练。

不包含：拆分 PostgreSQL 实例；本期把 ingestion 拆成独立数据库；修改 platform 表结构；处理其他 4 个共用 `DTS_INFRA_ENCRYPTION_KEY` 的服务；引入新的消息中间件；修改 `/data/dts-stack` 或在现场手改 Compose。

## 3. 决策与契约

### 决策（T02 冻结）

| ID | 问题 | 建议 | 状态 |
|---|---|---|---|
| D06 | 拆分粒度与顺序 | N1 分锁表 → N2 分 schema+角色；不拆实例；独立数据库不在本期 | 建议，待评审 |
| D07 | 如何识别共享历史中 ingestion 的行 | `filename` ∈ ingestion jar 中 `config/liquibase/changelog/*.xml`；84.99 实测无歧义（C19） | 建议，待 T01 用现场库确认 |
| D08 | 历史引导在哪里执行 | ingestion 启动时、Liquibase 之前（幂等、单事务、advisory 锁）；升级工具只检查与展示 | 建议，待评审 |
| D09 | 残留锁方案 | 先评估会话锁扩展 `liquibase-sessionlock`，不满足条件则做“同主机名启动自检” | 待 T04 评估 |
| D10 | schema 与角色命名、迁移窗口 | schema `ingestion`、角色 `dts_ingestion`；维护窗口内执行 | 待定 |
| D11 | 通知类调用的异步通道 | 复用 ingestion 既有 outbox 模式（A4），不引入 Kafka | 建议，待评审 |
| D12 | ingestion 自有密钥的交付方式 | 按 domain-dts D6 经站点密钥机制进程内解密，不放环境变量；双读迁移 | 待定 |

### 契约

| 类型 | 契约 | 关键字段/签名 | 设计 |
|---|---|---|---|
| 配置 | ingestion `spring.liquibase.database-change-log-table` / `database-change-log-lock-table` | 默认 `ingestion_databasechangelog` / `ingestion_databasechangeloglock`，可由同名环境变量覆盖 | §4.1 |
| 数据 | `public.ingestion_databasechangelog` | 结构 = `LIKE public.databasechangelog INCLUDING ALL`；行 = 共享表中 ingestion 归属行，`orderexecuted`/`md5sum` 原样 | §4.2 |
| 数据 | `public.ingestion_databasechangeloglock` | Liquibase 标准锁表（`id=1`），由 Liquibase 自建 | §4.3 |
| 启动 | 历史引导组件 | 输入：类路径 changelog 集合；输出：复制行数/归属不明行数日志；失败即启动失败；只读预演开关 | §4.2 |
| 部署 | `docker-compose.legacy.yml:444-445`、`docker-compose-app.yml` 同类项 | 删除 platform 对 ingestion 的 `service_healthy` 依赖 | §4.4 |
| 工具 | 升级工具探测/释放/诊断 | 两种布局：共享锁 / 两把锁；锁归属列；释放按表名参数化 | §4.5 |
| 数据（N2） | schema `ingestion`、角色 `dts_ingestion` | 18 表 + 跟踪表移入；`search_path=ingestion`；无 `public` 权限 | §6 |
| 数据（N3） | `ingestion_platform_outbox` | `idempotency_key` 唯一；`(status, next_attempt_at)` 索引；PENDING/DELIVERED/DEAD | §7.2 |
| REST（N3） | platform 血缘/质量运行接口 | 按 `Idempotency-Key` 去重（现状待 T07 核对） | §7.2 |

### 操作界面

F2 主要面向运维与现场。可操作的界面是升级工具的屏幕输出、`console.log`/`attention.txt` 和 `om.html`：拆分后要能看到两把锁各自的状态、引导复制了多少行；启动顺序的说明随之修改。唯一面向业务用户的变化是 T08 的降级提示：ingestion 不可用时入湖相关页面显示“入湖服务暂不可用，请稍后重试”，具体页面与路由在 T08 Ready 前确认，Chrome 95 下验收。

### 全部 Task 的通用约束

- 改代码前执行 GitNexus upstream impact，提交前 detect_changes（A1/A5；工具缺口见 C12/C27）。
- 已执行的 changeset 不得修改（checksum）；新增 changelog 按 C1 命名并注册进 `master.xml`；结构变更按 expand/contract，保证上一版镜像可回退。
- 数据迁移必须提供预演、执行、回滚（C3）；动存量数据前先在库上做归属统计（C4）。
- 开发、测试、构建只在远程开发目录；正式包从干净已提交源码产出；部署、升级、重跑 init 和对正式库的 schema 迁移须用户确认。
- 新增第三方依赖（如会话锁扩展）必须能离线构建与打包，不依赖部署时联网。

## 4. 可观察验收示例

| 场景 | Given / When | Then |
|---|---|---|
| 同时启动 | 新版本、存量库；同时 `up` 两个服务 | 两者各自迁移并变为 healthy；platform 长迁移期间 ingestion 不等待 |
| 首次引导 | 共享表含 ingestion 58 行；新版本 ingestion 首次启动 | 新表 58 行，`md5sum`/`orderexecuted` 一致；0 个 changeset 重跑；共享表原行仍在 |
| 并发引导 | 两个 ingestion 实例同时首次启动 | 只复制一次，无重复行 |
| 迁移中被杀 | platform 迁移中 SIGKILL，同一容器重启 | ingestion 不受影响；platform 自行恢复或由工具识别，无 5 分钟循环 |
| 回退 | 新版本运行后回退到上一版镜像 | 旧 ingestion 正常启动，不重跑、不失败 |
| 权限边界（N2） | ingestion 角色查询 platform 表 | 被数据库拒绝 |
| platform 不可用（N3） | 停 platform，执行一个入湖任务 | 任务完成；血缘/质量事件进入 outbox，platform 恢复后各投递一次 |

完整用例见 [测试方案 §6](../../it/README.md#6-f2-测试方案与用例) TC41–TC56。

## 5. Task 与实施顺序

| ID | 类型/目标产出 | 首轮估算 | 输入依赖 | 状态 |
|---|---|---|---|---|
| [T01](T01-核对解耦基线与存量站点画像.md) | 探索：核对基线、工具与存量库归属统计 | 1人日 | 本次账本；授权读取的现场库副本 | READY |
| [T02](T02-冻结解耦方案与决策.md) | 设计：冻结 D06–D12 与契约 | 1–2人日 | 设计初稿；T01 统计 | READY |
| [T03](T03-ingestion独立迁移跟踪表与历史引导.md) | 后端开发（含真实 PG 测试）：独立跟踪表与历史引导 | 2–3人日 | T02 的 D07/D08 | DRAFT |
| [T04](T04-残留迁移锁自动识别与释放.md) | 评估+后端开发：残留锁不再需要人工处理 | 2–3人日 | T02 的 D09；T03 | DRAFT |
| [T05](T05-去除启动串行依赖并适配升级工具.md) | 部署配置+工具开发：去掉启动串行、工具兼容两种布局 | 2–4人日 | T03 契约 | DRAFT |
| [T06](T06-ingestion独立schema与数据库角色.md) | 后端+数据迁移：独立 schema 与角色 | 3–5人日 | T02 的 D10；N1 完成 | DRAFT |
| [T07](T07-通知类调用改为outbox异步投递.md) | 后端开发：通知类调用异步投递 | 3–5人日 | T02 的 D11；platform 接口幂等现状 | DRAFT |
| [T08](T08-同步调用超时重试与页面降级.md) | 前后端开发：同步调用超时、重试与页面降级 | 2–3人日 | 页面/路由确认 | DRAFT |
| [T09](T09-ingestion自有配置密钥独立.md) | 后端+工具：ingestion 自有配置密钥独立 | 1–2人日 | T02 的 D12 | DRAFT |
| [T10](T10-设计解耦测试条件与可重复数据.md) | 测试设计/数据准备 | 1–2人日 | R08–R13 与设计初稿 | READY |
| [T11](T11-执行并发启动故障注入与升级演练.md) | 集成测试与演练：并发启动、故障注入、升级与回退 | 3–5人日 | T03–T05（N1）；T10；隔离环境授权 | DRAFT |
| [T12](T12-形成正式交付包与部署回退方案.md) | 正式交付、部署回退方案与运行交接 | 1–2人日 | T11 结论；干净已提交源码；部署确认 | DRAFT |

合计 12 项、22–37 人日；READY=3（T01/T02/T10），DRAFT=9。

- **N0**：T01/T02/T10 先行。
- **N1**（可单独交付）：T03 → T05，T04 并行；T11 的 N1 部分 → T12 首次交付。
- **N2**：T06，随后 T11/T12 补对应演练与交付。
- **N3**：T07/T08/T09 可与 N2 并行，各自补测试与交付。

F2 与 F1 无代码交集，可并行。正式构建可与 F1 的 T13 同批，但各自验收、各自报告。

## 6. Ready 与完成标准

Feature 当前 DRAFT：根因与耦合点已有源码和 84.99 证据；现场库归属统计、D06–D12、会话锁扩展可行性尚未确认。T01/T02/T10 可以开始；开发任务在各自输入就绪后再 Ready。

F2（至少 N1）DONE 必须同时满足：

1. 两服务任意顺序或同时启动均能各自完成迁移；一方的残留锁不影响另一方；同一容器重启场景无需人工处理。
2. 存量库首次启动引导历史正确（行数、checksum、0 重跑），可预演，可回退到上一版镜像。
3. 升级工具、诊断与 `om.html` 能识别两种布局；Compose 正式配置不再依赖启动顺序。
4. TC41–TC56 中适用项有真实 PostgreSQL 与运行实例证据；故障注入在隔离环境执行。
5. 正式 arm64 制品来自干净已提交源码，在线/离线同批；部署与回退按正式边界执行；源码/测试、正式包、部署、真实运行四阶段分别报告。

## 7. 实际结果

本次仅生成规划文档。没有业务代码变更，没有执行测试、构建或部署。

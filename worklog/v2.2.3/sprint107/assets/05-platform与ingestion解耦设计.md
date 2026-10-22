# platform 与 ingestion 迁移与数据层解耦设计（F2）

状态：**DRAFT**（设计初稿，D06–D12 待 T02 冻结）；依据源码 `9edb9c2f89c413fe4af722fb69877b5106eb2267`；2026-10-22。
事实编号 C17–C27 见 [Sprint README §5](../README.md#5-context-ledger)，本文只引用，不重复取证。

## 1. 问题与根因

现场升级时 platform、ingestion 反复卡在 “waiting for changelog lock” 和 migration guard，看起来像死锁。根因分三层：

| 层 | 机制 | 与“同一个库”的关系 | 证据 |
|---|---|---|---|
| 1 残留锁 | Liquibase 的锁是 `databasechangeloglock` 里的一行，不是会话锁，也没有租约。持锁进程被 SIGKILL、`docker stop` 超时、`rm -f`、重建或 OOM 时不会释放；之后每次启动等 10 秒×5 分钟后失败，再被重启策略拉起 | 无关：单个服务也会把自己卡住 | C24 |
| 2 互相等待 | 两个服务都用默认跟踪表名，在同一库同一 schema 里共用一把锁和一份执行历史。一方迁移另一方等；一方留下的锁挡住双方 | 同库 + 同 schema + 同表名 | C17–C19 |
| 3 同库事务阻塞 | `CREATE INDEX CONCURRENTLY`（platform `20260815_01`）要等同一数据库中所有更早开始的事务结束；ingestion 或 SQL 工具的 `idle in transaction` 会让迁移停在 `Lock:virtualxid`，此时被停就留下半成品索引和残留锁 | 直接由同库引起；分锁表/分 schema 都不能消除 | C24；现场是否发生待 C26 |

放大因素：首次升级 platform 迁移超过 5 分钟；现场注释掉启动依赖导致同时启动；down/`rm -f`/`--force-recreate` 中断迁移；备份时锁被占、恢复后锁回来；本项目以外的客户端连着库。

代码和表结构上两者其实已分开（C20）。耦合集中在共享基础设施：同库同账号、同一组跟踪表、Compose 启动串行（C21）、双向同步 HTTP（C22）、共享密钥（C23）。这是“进程拆开了，数据和迁移没拆”的分布式单体。

## 2. 目标与边界

目标（对应 R08–R13）：两服务可按任意顺序或同时启动、各自迁移；一方的残留锁只影响自己并能被自动识别处理；数据和权限边界由数据库强制；ingestion 的通知类调用在 platform 不可用时不丢失、不阻塞；ingestion 自有配置的密钥独立；存量站点升级平滑、可回退。

不做：不拆 PostgreSQL 实例；本期不把 ingestion 拆成独立数据库（第 3 层用 §9 的检查兜底）；不改 platform 的表结构；不调整其他 4 个共用 `DTS_INFRA_ENCRYPTION_KEY` 的服务；不引入新的消息中间件（A4，复用既有 outbox）。

## 3. 分阶段方案

```
现状                                    N1 之后                                 N2 之后
dts_platform 库 / public schema         dts_platform 库 / public                dts_platform 库
  platform 258 表 ┐                       platform 表 + databasechangelog(lock)   public：platform（角色 dts_platform）
  ingestion 18 表 ├ 账号 dts_platform     ingestion 表 + ingestion_databasechangelog(lock)
  databasechangelog(lock) ┘ 共用一把锁    两把锁，启动无先后                      ingestion schema：ingestion 表 + 跟踪表（角色 dts_ingestion，无权访问 public）
```

| 阶段 | 内容 | Task | 能否单独交付 |
|---|---|---|---|
| N1 | ingestion 独立跟踪表与锁 + 历史引导；残留锁自检；去掉启动串行依赖；升级工具兼容两种布局 | T03/T04/T05 | 能，收益最大，优先 |
| N2 | ingestion 独立 schema 与数据库角色 | T06 | 依赖 N1 |
| N3 | 通知类调用异步化；同步调用超时/降级；ingestion 自有密钥 | T07/T08/T09 | 与 N2 无依赖，可后移 |

容量不足时只做 N1，N2/N3 顺延到后续 Sprint，不压缩 N1 的测试与演练。

## 4. N1：独立迁移跟踪表与锁

### 4.1 配置契约

ingestion `application.yml` 增加默认值（不只放在 Compose 里，保证任何启动方式一致）：

```yaml
spring:
  liquibase:
    change-log: classpath:config/liquibase/master.xml
    database-change-log-table: ${SPRING_LIQUIBASE_DATABASE_CHANGE_LOG_TABLE:ingestion_databasechangelog}
    database-change-log-lock-table: ${SPRING_LIQUIBASE_DATABASE_CHANGE_LOG_LOCK_TABLE:ingestion_databasechangeloglock}
```

platform 不改，仍为 `databasechangelog`/`databasechangeloglock`（`LiquibaseConfiguration.java:75-76` 已从属性读取，C18）。表名为 ASCII 小写，符合 C6。

### 4.2 历史引导（bootstrap）

存量库里 ingestion 的执行历史在共享表中（84.99：58 行，C19）。若直接换表名，Liquibase 会认为全部 changeset 未执行并重跑，必须先复制历史。

执行位置（D08，推荐）：ingestion 启动时、Liquibase 之前的一个引导组件；Liquibase bean 依赖它。现场无需额外手工步骤；升级工具只做检查与展示（§4.5）。

输入：ingestion jar 中 `config/liquibase/changelog/*.xml` 的路径集合（运行时用类路径扫描得到，与 jar 内容天然一致；格式与库中 `filename` 相同，C19）。`master.xml` 不含 changeset，不参与。

算法（单事务，幂等）：

```sql
BEGIN;
SELECT pg_advisory_xact_lock(hashtext('dts-ingestion:changelog-bootstrap'));  -- 多实例同时启动只做一次
-- 1. 新表已存在且有行：已引导过，结束（COMMIT）
-- 2. 共享表 public.databasechangelog 不存在：新库，结束，交给 Liquibase 建新表并执行全部 changeset
-- 3. 共享表中属于 ingestion 的行数 = 0：从未执行过 ingestion 迁移，结束
CREATE TABLE IF NOT EXISTS public.ingestion_databasechangelog (LIKE public.databasechangelog INCLUDING ALL);
INSERT INTO public.ingestion_databasechangelog
SELECT * FROM public.databasechangelog WHERE filename = ANY(:ingestion_files) ORDER BY orderexecuted;
-- 4. 核对：插入行数 = 共享表中归属行数；每行 md5sum 非空；否则 ROLLBACK 并启动失败（不让 Liquibase 带着不全的历史运行）
COMMIT;
```

- 共享表中的原行**保留不删**，用于回退（§4.6）。以后由单独的清理变更在回退窗口关闭后删除。
- 锁表 `ingestion_databasechangeloglock` 不复制，由 Liquibase 首次运行时自行建表并插入 `id=1`。
- 预演（C3）：引导组件提供只读模式（环境变量开启），只打印“将复制 N 行、归属不明 M 行”，不建表；升级工具 check 调用同一 SQL 的只读版本。
- 归属不明的行（filename 既不在 ingestion 集合也不在 platform 集合）只记录告警，不复制、不删除；84.99 实测为 0（C19），现场以 T01 统计为准（C4/C26）。
- 日志：`> liquibase bootstrap: copied N ingestion history rows from databasechangelog`，不含 SQL 以外的敏感信息。

### 4.3 锁

两把锁互不影响：ingestion 只读写 `ingestion_databasechangeloglock`，platform 只读写 `databasechangeloglock`。残留锁处理见 §5。

### 4.4 启动依赖

删除 `docker-compose.legacy.yml:444-445`（及 `docker-compose-app.yml` 同类项）中 `dts-platform → dts-ingestion: service_healthy`。platform 启动不调用 ingestion（C21），运行时调用失败按 §7.3 降级。正式配置随正式包发布，不在现场手改（部署边界）。

### 4.5 升级工具适配

升级工具（`worklog/v2.2.3/upgrade/v3` 或新版本，T05 决定）必须同时支持两种布局：

| 布局判定 | 探测/释放 | 启动 |
|---|---|---|
| 无 `ingestion_databasechangelog`（旧版本或尚未引导） | 维持现有逻辑：一把共享锁 | 维持 ingestion → platform 顺序 |
| 有新表 | `migration-probe.sql` 分别输出两把锁（新增锁归属列），`release-stale-lock.sql` 按表名参数化，`diagnose.sh` 第 5 段分别显示 | 两者分别释放、分别启动，不再要求顺序 |

引导前的检查：check 显示“将复制 N 行、归属不明 M 行”；M>0 时 STOP，不让引导带着不明历史运行。

### 4.6 回退

回退到上一版镜像时，旧 ingestion 只看共享表，其中的原行仍在，因此不重跑、不失败；新表留在库里无害。约束：N1 之后新增的 ingestion changeset 必须按 expand/contract 写，保证旧代码在新结构上可运行（G3）。回退窗口关闭后再删除共享表中的 ingestion 行。

## 5. 残留锁（D09）

| 方案 | 做法 | 优点 | 风险/前提 |
|---|---|---|---|
| a 会话锁扩展 | 采用第三方 `liquibase-sessionlock`，在 PostgreSQL 上以会话级 `pg_advisory_lock` 代替锁表行；连接断开即释放 | 从机制上消除残留锁 | 第三方依赖须离线打包；与 Liquibase 4.29.2 兼容性、两服务锁键是否不同须验证（C26） |
| b 启动自检 | Liquibase 之前读锁行：若被占且 `lockedby` 的主机名等于本容器主机名，说明是同一容器上一次运行留下的（一个容器只有一个 JVM），按锁版本条件释放（复用 `release-stale-lock.sql` 的条件更新思路）；主机名不同则不动，交给升级工具 | 无新依赖，覆盖最常见的“重启循环”场景 | 前提是每个容器主机名唯一：Compose 不得为两服务设置固定 `hostname:`（现状未设置），否则规则失效，需加启动检查 |

T04 先评估 a，满足条件则采用 a；否则实现 b。两方案都只处理本服务自己的锁表。

## 6. N2：独立 schema 与数据库角色

契约（D10 待定名称，以下为建议）：

```sql
CREATE ROLE dts_ingestion LOGIN;                        -- 口令按 D6 经站点密钥机制下发，不写入环境变量/明文配置
CREATE SCHEMA ingestion AUTHORIZATION dts_ingestion;
ALTER TABLE public.<18 张 ingestion 表> SET SCHEMA ingestion;   -- 序列随 OWNED BY 移动；独立序列逐个 ALTER SEQUENCE ... SET SCHEMA
ALTER TABLE public.ingestion_databasechangelog SET SCHEMA ingestion;
ALTER TABLE public.ingestion_databasechangeloglock SET SCHEMA ingestion;
ALTER ROLE dts_ingestion SET search_path = ingestion;
REVOKE ALL ON SCHEMA public FROM dts_ingestion;          -- ingestion 无权访问 platform 表
-- platform 角色不授予 ingestion schema 任何权限
```

- 应用配置：`spring.liquibase.default-schema=ingestion`、`liquibase-schema=ingestion`，JPA `hibernate.default_schema=ingestion`；数据源用户改为 `dts_ingestion`。
- 迁移三件套（C3）：预览（列出将移动的对象、行数、约束/索引数）、执行（维护窗口内，`SET SCHEMA` 只改元数据但要 ACCESS EXCLUSIVE 锁）、回滚（`SET SCHEMA public` 并恢复账号）。执行前后核对对象与行数一致。
- 前置：platform 不访问 ingestion 表（C20 已验证，T06 编码前再用 GitNexus 复核）。

## 7. N3：拆掉运行时同步循环

### 7.1 调用分类（C22）

| 调用（`PlatformInfraClient`） | 性质 | 处理 |
|---|---|---|
| `:76` 数据源运行时详情 | 执行前门槛 | 保持同步；超时、有限重试、短期缓存；失败让任务明确失败，不挂起 |
| `:140` 质量预检 | 执行前门槛 | 同上 |
| `:103` 回滚完成 | 通知 | 已有 outbox（`RollbackCompletionOutboxService`），作为推广样板 |
| `:185`/`:232` 质量运行 | 通知 | 改为 outbox |
| `:312` 血缘、`:449` OpenLineage | 通知 | 改为 outbox |

### 7.2 outbox 契约（D11 推荐，复用既有模式，A4）

`ingestion_platform_outbox`：`id bigserial pk`、`event_type varchar(64)`（LINEAGE_EXECUTION / OPENLINEAGE / QUALITY_RUN）、`aggregate_ref varchar(128)`、`payload jsonb`、`idempotency_key varchar(128)` 唯一、`status varchar(16)`（PENDING/DELIVERED/DEAD）、`attempts int`、`next_attempt_at timestamptz`、`last_error varchar(500)`、`created_at`、`delivered_at`；索引 `(status, next_attempt_at)`（C5）。业务写入与 outbox 插入同一事务；投递器指数退避、上限后转 DEAD 并告警；platform 对应接口按 `Idempotency-Key` 去重（各接口现状待 T07 DoR 核对）。是否与回滚 outbox 合表由 T07 决定，禁止再造第三套。

### 7.3 platform → ingestion

`IngestionServiceClient`（68 处调用）为用户发起的命令，保持同步；统一连接/读取超时；ingestion 不可用时返回可识别的错误码，前端显示“入湖服务暂不可用，请稍后重试”而非笼统 500。具体页面/路由在 T08 Ready 前确认。

## 8. N3：ingestion 自有密钥（D12）

`DTS_INFRA_ENCRYPTION_KEY` 被 6 个服务以环境变量共享（C23），与 D6 冲突。本期只处理 ingestion 自有配置（`InfraSettingsCryptoService`）：改用独立密钥，按 D6 经站点密钥机制进程内解密下发；迁移期双读（新密钥优先，旧密钥只读），启动时或经工具重加密，完成后去掉旧密钥读取。数据源密钥仍只由 platform 持有，ingestion 继续通过运行时详情获取。其他服务的共享密钥另立任务。

## 9. 第 3 层（同库事务阻塞）的兜底

N1/N2 不能消除。本期措施：迁移前检查 `dts_platform` 中超过阈值的 `idle in transaction` 与长事务，升级工具已能显示阻塞会话（v3 diagnose 第 5 段）；T05 把“迁移前无长事务”纳入 check；T11 用故障注入验证可观测性。是否拆独立数据库留待后续评估。

## 10. 风险与开放问题

- 现场库的历史归属可能与 84.99 不同（旧版本留下的 changelog 路径已不在 jar 中）：T01 统计；M>0 时引导 STOP，按个案处理。
- 引导必须先于 Liquibase 执行，靠 Spring bean 依赖保证；ingestion 用 Spring Boot 自动配置的 Liquibase，T03 需用集成测试证明顺序。platform 的 `LiquibaseConfiguration` 不改。
- 会话锁扩展的离线打包和许可证需确认（T04）。
- N2 需要维护窗口并动正式库，部署前须用户确认。

# 06patch：六月基线 MDM 导入修复

本文保留 MDM 增量包及现场升级操作。2026-09-15 后续的完整服务器部署、新域名和当前进展见 [完整部署记录](full-deployment-20260915.md)。

## 基线与范围

- 发行标识：`2.2.3-06patch.1`；分支：`06patch`。
- 固定基线：`a385ccda356f44c4322958f797d82b887d50c21a`，2026-06-18 22:35（北京时间）。
- 仅回移 MDM 人员导入相关修复，不合并当前主线或整个六月下旬提交。
- `PersonnelImportService` 采用批次仓库事务先提交、逐条新事务、失败明细单独保存的处理，并挂起外层调用者事务。来源为 `64d7e5dcf` 的人员事务调整及 `f9b1c6a20` 的批次事务修复。
- Keycloak 增加严格查询方法；人员导入遇到查询异常会记录失败，不将其当作账号不存在。原查询方法及其他调用方保持原行为。
- 在六月 `master.xml` 末尾只增加 `20260914-01_person_import_history_constraints.xml`，按当前 schema 中字段定义移除 `keycloak_user_id` 单列全表唯一限制，保留普通索引、主键、批次外键及复合约束。
- 迁移不更新、置空或删除任何人员历史。旧迁移及其校验和保持不变。旧去重迁移不能重新执行。

## 验证范围

- PostgreSQL 四种状态：小写唯一约束、混合大小写约束、独立唯一索引、已取消唯一限制。每种保留 8,000 条历史并比较完整行摘要；保留其他 schema 的约束。
- MDM/API/Excel/手工四入口重复导入；调用者事务回滚后已提交的批次和明细仍存在。
- 单条失败能记录并继续后续成功项，批次计数和状态正确。
- Keycloak HTTP 401/503、非法 JSON、正常空结果、已有账号，以及查询失败时不创建账号。
- Java 回归复用真实 PostgreSQL 与 Spring 事务代理；仓库使用 JDBC 适配，外部 Keycloak 和输入解析器在此层使用 mock。实际模拟器/API/Keycloak 验证须单独记录。

## 构建与部署边界

- 本地开发：`/opt/prod/s10/v2.2.3/.claude/worktrees/06patch`，仅编辑、静态检查、提交推送。
- 指定鲲鹏服务器：`116.204.25.38`。远程编译目录：`/opt/dts/`；远程正式部署目录：`/data/dts-stack`。
- 远程从已提交并推送的 `06patch` 检出，执行 `git pull --ff-only` 并核对 SHA，原生构建 ARM64 镜像。保留 SHA、镜像架构与 ID、归档 SHA-256。
- Compose 使用本分支 `tools/compose/arm/docker-compose-venv-arm64-1.29.2.tgz` 及说明安装，先检查现有 `/opt/dcenv`、Python/系统兼容性。不得直接执行会删除旧虚拟环境的 `mkcompose.sh`。
- 部署前盘点现有容器/项目名、镜像、挂载、数据库类型/版本/schema、Liquibase 账本、人员批次/明细数量；备份数据库及配置。已有业务数据和运行配置保持保留。
- 仅发布 admin 修复镜像及对应版本/校验清单；配置按远程现状设置，不能覆盖为本机模拟器地址。新环境缺少依赖时，先记录现状再确定初始化范围。

## 升级与回退边界

新迁移锁等待上限 5 秒，无法取得锁或遇到依赖冲突则失败，迁移事务撤销本次结构变更。不得使用 CASCADE 强行删除依赖。

取消唯一限制后可以出现合法的重复历史，迁移 rollback 明确拒绝重新添加唯一约束。停止同步后保留兼容数据库结构进行前向修复；备份恢复只能在可接受恢复点并核对数据库与 Keycloak 外部状态后执行。不能删除新历史来满足旧约束。

## MDM 增量阶段验收（2026-09-15 13:12）

源码修复提交：`a604b66c0af80c8bd353c52b6e6b10a807da8ebf`，已推送 `origin/06patch`，父提交为固定六月基线。

本地源码验证在 `/data/dts-stack/.worktrees/06patch` 执行。GitHub 拉取中途停滞后，改用本地 Git 从已推送的提交同步，并通过 `git pull --ff-only` 与 SHA 核对；没有复制未提交源文件。Maven 命令：

```bash
mvn -B -f source/pom.xml -pl dts-admin -am -Dskip.npm \
  -Dtest=PersonnelImportHistoryRegressionTest,PersonnelImportServiceTest,KeycloakUserProvisioningServiceTest,KeycloakAdminStrictLookupTest \
  -Dsurefire.failIfNoSpecifiedTests=false -DskipITs package
```

结果：16 项测试通过，0 失败、0 错误、0 跳过；`BUILD SUCCESS`。包内新迁移与源码逐字节一致，master 只包含本分支预期迁移。源码、构建目录、JAR 校验和与报告见 [verification.json](verification.json)。本地 JAR/测试属于 x86_64 构建主机的源码验证，不代替指定服务器的原生 ARM64 构建或实际部署验收。

一次集中静态检查：GitNexus 对补丁索引的提交范围检测为 LOW，共 12 个文件；主线严格查询影响分析曾提示 HIGH，因此保留旧方法，仅将人员导入接入新增严格方法。旧迁移清单、旧迁移文件及相关生产代码来源核对通过。Git 提交钩子提示未找到 lefthook，已独立执行差异空白检查、XML 检查和上述 Maven 回归。

Compose 离线归档校验包含 AArch64 ELF（machine 183）及 Python 3.7 扩展，版本为 1.29.2；仍需到目标服务器确认系统库兼容。

远程状态：更新凭据后已成功登录 `116.204.25.38`，用户为 root，架构为 aarch64，系统为麒麟 V10，Docker 为 18.09.0。服务器原先无镜像、容器和业务数据。本轮部署为 MDM 联调环境，不是已有约 8,000 条历史的现场数据库。

原生构建 SHA：`07e76104388812dc3ff56583713cbe1b5b99f0c2`，其中生产修复与 `a604b66c0` 一致，新增提交仅记录本地验证。通过已推送分支的浅层 Git 快照同步到 `/opt/dts`，执行 `git pull --ff-only` 并核对 SHA；GitHub 私库访问凭据没有复制到服务器。

- 使用仓库 ARM 离线归档安装 Compose 1.29.2，Python 3.7.4，版本检查成功。
- 在 `/opt/dts` 使用正式 `builds/dts-build.sh --image dts-admin --legacy --opmanager-output ...` 原生构建。Maven 3.9.9、Java 21；16 项回归全部通过，0 失败、0 错误、0 跳过。
- 镜像 `dts-admin:1.0.0`：`sha256:6a1b745448fcd332d16523e9f5d81a63074cdd7da272e03f141969535915698e`。保存镜像中的 JAR 与原生编译产物逐字节一致；迁移内容与源码一致。
- `/data/dts-stack` 从正式部署包展开，`.env` 使用同版本初始化函数生成；按空环境补齐 PostgreSQL 目录属主和运行时建库步骤。Compose 使用该目录的 `docker-compose.legacy.yml`，项目名 `dts-stack`。admin、PostgreSQL、Keycloak、Traefik 均健康。
- Keycloak 使用仓库人员属性规则初始化 S10 与服务客户端，未导入 realm 文件里的历史用户。模拟器单独使用原生构建 JAR 和一份合法 JSON 测试样本。
- 同一 JSON 连续两次回调成功。人员批次 `1101`、`1102` 均为 `COMPLETED`，每批成功 1 条、失败 0 条；历史记录 `1201`、`1202` 共用 Keycloak ID `6b70e519-c044-42be-be57-be768313ea29`，Keycloak 精确匹配只有 1 个账号。测试账号验收后已禁用，保留两条历史。
- 服务器内 `http://127.0.0.1:38012/management/health` 返回 `UP`；SSO OIDC 端点经代理返回 200。工作站直连公网 38012 得到空响应，公网访问尚未确认，未调整云安全组或主机防火墙。
- 未部署完整平台或前端，未执行真实用户页面验收；没有用新环境验收替代现场存量数据库升级验收。

详细证据见 [arm64-verification.json](arm64-verification.json)。正式包内会补齐六月打包脚本预留的版本、镜像和校验清单。服务器构建日志及操作证据保存在 `/root/dts06patch-artifacts`，其中 `.env`、数据库备份和完整配置不放入交付包。

## 现场增量升级

本包只含 admin 修复镜像，要求现场已有同基线的数据库、Keycloak 和代理。现场保留原有 `.env`、证书、数据目录及 MDM 配置；不要把本次联调地址或凭据覆盖到现场。不要对已有环境执行首次初始化、`--reset-pg` 或旧去重 SQL。

1. 暂停 MDM 同步，记录当前 admin 镜像 ID、Compose 项目/目录、人员批次及历史记录数、Liquibase 账本。备份 `dts_admin`、现场配置，并保存旧 admin 镜像用于服务回退。
2. 校验交付包及包内 `misc/checksums.txt`，加载 `images/dts-admin_*.tar`，核对加载后的镜像 ID 与发行清单一致。
3. 在现场实际部署目录使用原 Compose 文件，仅更新 admin，例如 `docker-compose -p <原项目名> -f docker-compose.legacy.yml up -d --no-deps dts-admin`。不得重建数据库、Keycloak 或删除数据卷。
4. 核对迁移 `20260914-01-person-import-history-constraints` 为 `EXECUTED`；`person_import_record` 的主键和批次外键保留，`keycloak_user_id` 单列唯一限制已取消。锁等待失败时先定位占锁事务，再择时重试，不改旧迁移校验和。
5. 核对原历史数据数量及内容；用同一人员重复同步，确认两个成功批次、两条历史、一个 Keycloak 账号。HTTP 200 只是收件成功，必须检查异步导入结果。
6. 若需回退，先停止同步并保留现场证据；镜像回退与数据库回退分开处理。新历史写入后不得重建旧唯一约束或删历史“去重”；数据库恢复必须对齐备份恢复点及 Keycloak 外部状态。

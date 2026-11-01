# dts-admin 审计缺陷修复与验证

日期：2026-11-01。范围为 2026-10-31 两轮审查已确认的管理端缺陷；`dts-platform` 的全面覆盖审查另行进行。

开发、修改、测试均在 `root@116.204.84.99:/opt/prod/s10/v2.2.3`，Git 分支 `v2.2.3`。审查基线为 `b2a2d62f54755a673e81e5954539c49747992d51`。共享工作区内的并行提交 `2aefe8718`、`538a19cbd` 已包含本轮主要改动，未重写这些提交；本轮收尾提交只包含管理端相关文件及本报告。

## 修复结果

| 发现 | 本轮处理 | 验证依据 |
| --- | --- | --- |
| R1 失败/拒绝漏记、业务请求误记登录 | 在认证后的安全链增加显式管理接口审计兜底，记录 HTTP 400/403/404/405/500 与 HTTP 200 的业务拒绝；已有同结果业务审计时不重复；JWT 业务认证不再当作交互登录；工作流参数错误改为 400 | 实际生产安全链 + MockMvc、异常与业务拒绝测试、JWT 回归 |
| R2 外部请求关闭审计 | 不再接受 `X-Audit-Silent` / `auditSilent` 关闭审计 | 带静默参数查询仍留痕；原方法调用链审查 |
| R3 在线清空审计表 | DELETE 接口返回 405，不调用批量删除；已认证的清空尝试由请求审计记录 FAILED；既有保留策略任务未改变 | 三员接口拒绝与 never purgeAll 断言 |
| R4 用户/角色查询缺失 | 补用户、角色、成员、候选人、删除前检查的显式动作映射 | 请求审计回归与动作目录 |
| R5 单项运维、测试日志、驱动目录缺失 | 补查询动作；数据湖增加独立 GET by ID，前端详情按 ID 读取并记录对象 | 接口映射测试、模拟页面详情正确、无全集加载 |
| R6 人员主数据查询缺失 | 补批次、人员列表和详情；已有导入业务审计继续使用，失败有兜底；api/excel/manual 不再被当作尚未生成的批次 ID | 显式路由目录与查询回归 |
| R7 日志详情查看缺失 | 补日志详情查看动作 | 请求审计回归 |
| R8 模型治理读取分类错误 | 管理端策略及切换影响查询产生明确动作；identity 轮询不新增业务查询事件 | 路由目录、治理接口及 JWT 回归 |
| R9 不同查询误去重 | 成功 QUERY 指纹纳入规范化 metadata、details、targets、请求参数的 SHA-256；FAILED 不去重；失败写入撤销指纹；真正相同查询仍合并 | 不同条件、重复查询、失败查询、实际 Recorder 与过滤器协作测试 |
| R10 审计失败无感知 | 数据湖/工作流 helper 不再静默吞异常；兜底尝试补记，最终失败输出结构化 ERROR 和指标；保留原业务 fail-open 策略 | 故障注入验证业务结果、失败计数与可用时的响应标记；可靠性限制见下文 |
| R11 系统任务混同用户 | 输出 HUMAN/SYSTEM 与中文类型，定时任务等展示中文名称；原始 actor ID 保留；界面新增操作主体筛选，默认全部；导出附加显示名和类型列 | 机器分类、列表/导出契约、PostgreSQL 与桌面/窄屏预览 |
| R12 跨服务角色字段不一致 | ingest 同时兼容单数 `actorRole` 与现有复数字段，不放宽生产者或机器身份鉴权 | 真实接收控制器 + pairwise 鉴权及角色断言、原 ingest 回归 |
| R13 platform 空清理任务噪声 | 本轮未修改 producer；管理端可以按系统任务筛选，历史任务证据保留 | 待 platform 全面 review 后处理任务语义 |
| R14 完整系统账号查询不到 | 所有相关 Criteria LIKE 明确使用反斜线 escape | 真实 PostgreSQL 17.6 验证下划线、百分号、反斜线；类型筛选仍受三员可见范围约束 |
| R15 资源名被当作人名 | 移除 targetName/resourceName 的操作人姓名兜底 | 列表/CSV 测试保证资源名不替代人名 |

上述路由是经审查的管理接口集合，不代表已完成管理端所有接口的全量审计验收。系统身份分类仅影响展示和筛选，不授予权限，也不重写历史 actor ID。失败登录的普通账号（例如 biadmin）仍属于用户证据。

## 数据与权限

- 新增动作目录及资源字典迁移：`20261101-01_admin_audit_coverage.xml`、`20261101-02_admin_audit_resource_dictionary.xml`，均仅增加缺失记录并保留既有分类。已提交的 01 文件保持原字节，后续资源补充放在 02，避免更改 checksum。
- 在独立 PostgreSQL 测试容器中把两份迁移 SQL 各执行两次，验证幂等性、既有分类保留与中文资源名称。未对部署数据库执行迁移；该测试不等同于整套 Liquibase 启动验收。
- 保持三员日志可见范围、生产者 pairwise 鉴权、机器身份白名单和既有保留策略。未隐藏或删除历史机器日志，未把资源或微服务名强行归给某个真实用户。
- 兜底审计仅收集接口动作、目标、状态与允许的查询字段；不记录请求体、密码、令牌或异常原文。

## 验证结果

| 阶段 | 结果与边界 |
| --- | --- |
| 源码/测试 | `dts-admin` 149 项 + `dts-common` 14 项，合计 163 项通过，0 failure/error/skip；前端既有 2 项契约测试通过 |
| 前端编译 | `pnpm build` 通过；数据湖初始化时序修正后再次执行菜单同步、TypeScript noEmit 与 Chrome95 legacy Vite 构建通过 |
| 浏览器预览 | 使用远程生成的 dist 静态产物和模拟 API，以 Chromium 检查 1366px/390px 页面、主体筛选、导出条件和数据湖详情；无页面异常，390px 下 body 无横向溢出；表格内部保留滚动 |
| Chrome95 | 已执行项目 Chrome95 编译目标；未执行真实 Chrome95 运行时测试 |
| 正式构建/交付包 | 未执行正式服务打包、DTS 镜像构建、归档或交付包校验；前端编译产物仅用于验证 |
| 容器部署 | 未修改 `/data/dts-stack`，未部署、升级、重启或重跑 init |
| 真实页面验收 | 既有缺陷有前轮真实站点证据；本次修复尚未部署，因此未宣称真实站点的修复验收通过 |

测试使用现有 ARM64 `maven:3.9.9-eclipse-temurin-21` 与 `node:20.17.0-alpine3.20` 工具镜像，PostgreSQL 为独立临时测试容器。前端测试复用仓库内现有 Vitest 工具，未修改 platform 源码。

后端执行入口（在工具容器中以 `/workspace/source` 为工作目录，完整仓库挂载到 `/workspace`）：

```sh
/usr/bin/mvn -B -q -o -pl dts-admin -am \
  -Dtest=AdminAudit*Test,Audit*Test,AuthAudit*Test,AuditEntryPurgeRegressionTest,AdminInfra*Test,InfraAdminService*Test,AdminModelGovernancePolicyResourceTest,AdminApiResourceChangeAuditTest,SessionInactivityFilterTest,SecurityUtilsTest \
  -Ddts.test.postgres.unrestricted=true -Dsurefire.failIfNoSpecifiedTests=false \
  org.jacoco:jacoco-maven-plugin:0.8.13:prepare-agent test \
  org.jacoco:jacoco-maven-plugin:0.8.13:report
```

本轮累计 JaCoCo 行覆盖率：请求兜底过滤器 47/49（95.9%）；主体分类 17/17、路由目录 53/53、业务结果 advice 6/6。该数字不是整个服务覆盖率，也不等同于每个路由均做过真实页面验收。MVC 映射测试排除无关 OAuth2 自动配置，避免访问占位 issuer；另有使用生产安全配置的独立安全链测试验证实际权限拒绝与操作者。

## 审计可靠性与后续验收

`dts.admin.audit.fallback{result}` 统计兜底写入，`dts.admin.audit.record.failure` 统计最终写入失败；应用日志事件为 `admin_request_audit_failed`。响应尚未提交时还会返回 `X-DTS-Audit-Status: unavailable`。运维应对最终失败计数增量和该 ERROR 事件告警。

数据库持续不可用时，本轮保留业务继续执行的原策略，未增加持久 outbox 或跨重启可靠补录。helper 失败可由请求兜底再尝试，但这不保证最终入库，也不能将本次修复描述为审计零丢失。R10 的可观测性已修复，持久可靠投递应作为后续独立设计。

后续发布必须以干净、已提交源码走正式构建入口，严格使用该提交的 `imgversion.conf`；保留源码 SHA、镜像 ID 与包校验和。部署/升级需另获用户确认。部署后再以三员账号进行真实页面和受控成功写入验收，核对人、动作、对象、结果与列表/导出一致性。

## 证据

- [原漏记审查](20261101-admin-audit/baseline-review-20261031.txt)、[原身份审查](20261101-admin-audit/baseline-identity-review-20261031.txt)。
- [测试统计与源码 SHA-256 清单](20261101-admin-audit/verification-summary.json)。
- [模拟 API 页面验证](20261101-admin-audit/fixed-ui-mocked-verification.json)。
- [桌面预览](20261101-admin-audit/fixed-audit-desktop-mocked.png)、[窄屏预览](20261101-admin-audit/fixed-audit-narrow-mocked.png)、[数据湖详情预览](20261101-admin-audit/fixed-lake-detail-mocked.png)。

GitNexus 已在编辑前逐符号执行 upstream impact；高风险入口 `KeycloakApiResource.isAuditSuppressed`（7 个直接调用者、2 个流程）和前端 `buildQuery`（2 个直接调用者）已提前告知影响范围。共享索引曾因并行重建出现过期/损坏，最终使用本任务独立的存储目录和注册表完成完整重建及后续增量更新，不再共享 CSV 临时文件。关闭 FTS 只影响关键字检索。分析器提示部分 Java 通配导入归属和执行流程受预算截断，因此图结果只作为影响范围的辅助证据。图中无调用关系的结果未当作无影响证明，而以源码调用核对和实际安全链/接口测试补充。人员导入路径的最终修正已在修改前追加 impact（2 个直接调用点，LOW，另有接收者推断缺失提示），新增三个失败对象断言先红后绿。提交前通过本任务独立 Git index 执行 detect-changes：12 个文件、3 个符号，风险 LOW，未解析到受影响流程（不视为实际影响为零）；审查不会覆盖并行的协议、专利或接入端修改。

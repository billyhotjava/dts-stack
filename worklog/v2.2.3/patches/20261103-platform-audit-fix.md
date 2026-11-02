# dts-platform 审计缺陷修复与验证记录

日期：2026-11-03。远程开发目录 `/opt/prod/s10/v2.2.3`，分支 `v2.2.3`，本轮开始基线 `b174387501f64903614342bee2623519f6ffb0d4`。对应 [第一轮横向审查](20261102-platform-audit-review.md) 的 P01–P08；不代表全部 1,034 个映射及跨服务按钮已逐一验收。

## 修复内容

| 缺陷 | 改动与验证 |
| --- | --- |
| P01 异常误记成功 | 未处理异常强制 FAILED；不存异常消息。先判定缓存响应中的业务失败再回写响应，HTTP 200 的业务拒绝也保留 FAILED；原异常和响应正文保持可见。 |
| P02 误去重 | 仅成功读取可去重；查询条件以 SHA-256 摘要进入指纹，结合角色、目标和事件上下文。失败、导出、下载不合并。相同指纹串行执行入队，拿到回执后才占用去重窗口；存储失败不吞掉下一次尝试。 |
| P03 业务读取漏记 | 移除 GET `/api/modeling/**` 整体排除；保留既有明确辅助读取降噪，失败不因辅助查询而跳过。 |
| P04/P05 动作缺目录或语义错误 | 在现有 HTTP 兜底中加入 35 条精确方法/路径映射，登记稳定 code、中文动作、类型和目标。管理端迁移共登记 579 个已审查 HTTP/实际引用领域动作；未知路由继续显式暴露 catalog miss，不统一伪装成某模块。 |
| P06 目标错误 | SQL 已保存查询新增取返回 ID，更新/删除取路径 ID，替换用户名目标。 |
| P07 入队前误标完成 | 领域完成标记后移到转发完成之后；strict 要求有效回执。标记同时携带结果，先成功后失败仍补记失败；PENDING 不被误报成领域完成 SUCCESS。provider 缺失触发 HTTP 兜底，最终失败输出 ERROR、指标及响应可写时的故障头。 |
| P08 角色缺失 | 增加完整 actorRoles，去重排序，同时保留 actorRole 兼容。建模权限审计优先当前认证登录名，目录 UUID 留在详情中，避免以目录 UUID 冒充登录账号。 |

共享动作目录补 MODELING_COLUMN_SYNC，同时同步 admin/platform 两份 fallback 目录。新增管理端 `20261103-01_platform_audit_coverage.xml` 已挂到 master；INSERT ON CONFLICT DO NOTHING，不覆盖现场人工分类或历史审计。回退应用时保留新增字典，兼容尚未投递的 outbox，不删除存量日志。

外部 Chrome 展开现网记录发现 `发布plans` 的实际目标是 `structure-builds`，旧规则把结构构建误标为发布。补充独立结构构建 EXECUTE、构建等待 QUERY、候选版本发布 PUBLISH 映射；候选版本发布目标保留 candidate ID，结构构建目标保留 plan ID。

## 编码顺序与测试

按用户要求，先完成整批生产代码和回归用例，再开始测试。第一轮公共目录完整性测试暴露两份 fallback 未同步，停止测试进入修正；同步完成后统一重跑。页面基线发现结构构建分类问题后，完成全部补充代码与用例，再统一重跑最终测试。

最终 Maven exit 0：**180 项通过，0 failures / errors / skipped**，其中 dts-common 14、dts-platform 83、dts-admin 83。包括入队失败注入、失败重复请求、不同查询条件、HTTP 200 业务失败、原异常保留、响应正文、完整角色、目标 ID、结构构建拒绝分类，以及 PostgreSQL 上真实执行目录 SQL、重复执行及人工分类保留。仅对指定审计相关测试集负责，未宣称整个仓库全量测试通过。实际测试含共享工作区其他会话尚未提交的源文件，最终交付必须在干净提交上重新经过正式构建。

运行位置为远程开发目录，使用现有 ARM Maven 工具镜像与 Testcontainers PostgreSQL，未在部署目录编译或启动另一套 DTS 服务。

```bash
docker run --rm --network host --memory=4g --security-opt seccomp=unconfined --ulimit nproc=65535 \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v /opt/prod/s10/v2.2.3:/workspace -v /root/.m2:/root/.m2 -w /workspace/source \
  -e TESTCONTAINERS_RYUK_DISABLED=true -e DOCKER_API_VERSION=1.39 \
  -e JAVA_HOME=/opt/java/openjdk -e PATH=/opt/java/openjdk/bin:/usr/share/maven/bin:/usr/bin:/bin \
  maven:3.9.9-eclipse-temurin-21 /usr/bin/mvn -B -q -o -pl dts-platform,dts-admin -am \
  -Dtest=PlatformAudit*Test,Audit*Test,SqlWorkbench*Test,ModelingPermissionAudit*Test,ModelingIdentityFilter*Test,GovernancePolicyAuditClassificationTest \
  -Ddts.test.postgres.unrestricted=true -Dsurefire.failIfNoSpecifiedTests=false \
  org.jacoco:jacoco-maven-plugin:0.8.13:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.13:report
```

静态检查：git diff --check 通过；XML 可解析，迁移的 579 个 action code 与生成时逐项清单完全一致且无重复。未设置本轮代码覆盖率达标承诺。

## 影响范围

修改前做 GitNexus upstream impact。AuditService.submitAuditInternal、markDomainAuditSafe、ModelingPermissionAudit.denied 为 HIGH，已在修改前告知用户；涉及 SQL 查询/结果保存、导出及建模身份拒绝等流。其余已解析方法大部分 LOW，框架/反射入口 UNKNOWN，结合源码调用核对；新目录类尚未收录时不把“找不到”解释为无影响。

提交前 detect-changes 对 14 个源码/配置/测试文件识别 36 个符号，工具汇总 LOW、0 个已关联流程。该摘要不能推翻逐符号 HIGH 结论；索引存在流程预算截断与新文件未收录限制。保留证据，不据此宣称零风险。

## 外部 Chrome 与交付阶段

| 阶段 | 本轮状态 |
| --- | --- |
| 源码/相关测试 | 完成；最终 180 项通过。 |
| 正式镜像/交付包 | 尚未完成。固定构建目录仍有另一会话 5 个未提交文件，违反 AGENTS.md 的干净工作区要求；没有 stash、藏匿、回滚或代为提交这些改动。所选正式标签仅为已提交 imgversion.conf 的 dts-admin:1.0.0 和 dts-platform:1.0.0。 |
| 容器部署 | 未执行；未修改 /data/dts-stack、运行容器或历史 DEAD；没有热补丁。正式包准备好后，平台与管理端发布还须取得用户确认。 |
| 真实页面 | 已连接外部 Chrome，使用 auditadmin 正常登录管理端 /admin/audit，表格、展开及原始详情可查看。此为现网基线，不能当作未部署修复的验收。业务端明确禁止三元账号登录，等待获准业务账号或用户在外部 Chrome 正常登录后继续；未注入 token 绕过限制。 |

正式构建阻塞文件：ExcelImportService.java、OdsGenerationService.java、IngestionAccessDecisionService.java、IngestionTaskProxyResource.java、ExcelImportResource.java。需原会话提交完成，或用户明确批准调整固定构建目录约束，才能继续正式入口。

## 保留限制与后续验收

- 本轮是第一轮共性缺陷修复和已定位动作分类，不是全平台/analytics/ingestion 全覆盖验收。
- 最终 outbox 存储不可用时，普通业务保持既有 fail-open，仅增加可观测性；不能承诺进程崩溃后补回从未入队的事件。strict 路径继续要求持久回执。HTTP 故障头在响应已提交时无法保证出现。
- 历史 12 条 DEAD 未重放、未改 SENT；需关联合法身份和接收端拒绝证据后走受控流程。历史未分类记录也未批量重写。
- 正式发布后需业务账号经外部 Chrome 操作模型列表/详情/版本、摘要、结构构建拒绝、SQL 保存查询及数据接入查看，再由 auditadmin 核对新记录的模块、动作、目标、身份和结果。旧历史记录不应作为新版本失败依据。

证据目录：[20261103-platform-audit-fix](20261103-platform-audit-fix/)，含测试摘要、路由表、源码哈希、影响分析和脱敏浏览器检查结果。完整测试日志及清单留在远程 git-ignored `builds/dist/platform-audit-fix-20261103/`。

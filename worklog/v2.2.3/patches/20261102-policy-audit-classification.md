# 模型发布治理策略审计分类修复

日期：2026-11-02。开发与验证目录：`root@116.204.84.99:/opt/prod/s10/v2.2.3`，分支 `v2.2.3`。

用户截图对应日志 ID `15567`，发生于 `2026-11-02 01:26:40+08`，来源 `platform`，请求为 `GET /api/internal/modeling/governance-policy`。实际存储动作码为“查看MODELING”，模块为 `platform.unclassified` / “未分类业务操作”；同一路径另有两条相同情况的记录。

根因是平台 HTTP 审计兜底从路径片段推导出通用动作“查看modeling”，未提供登记动作码。管理端对未登记的平台动作保留未分类标记。仅修改页面名称、全局登记含义不明确的“查看MODELING”，都会掩盖其他请求的真实缺口。

## 修改范围

平台 `AuditLoggingFilter.applySemanticHints` 仅对下面三个准确的 HTTP 方法/路径组合设置明确动作，并沿用既有转发 outbox；保留操作者、IP 和成功/失败状态。

| 请求 | 稳定动作码 | 操作名称 | 类型 |
| --- | --- | --- | --- |
| GET `/api/internal/modeling/governance-policy` | `MODELING_GOVERNANCE_POLICY_VIEW` | 查看模型发布治理策略 | QUERY |
| GET `/api/internal/modeling/governance-policy/impact` | `MODELING_GOVERNANCE_POLICY_IMPACT` | 查看治理策略切换影响 | QUERY |
| PUT `/api/internal/modeling/governance-policy` | `MODELING_GOVERNANCE_POLICY_UPDATE` | 修改模型发布治理策略 | UPDATE |

目标为 `model_governance_policy / PLATFORM_DEFAULT`，对应平台全局策略，不再把请求 URI 当作策略 ID。模块为 `platform.modeling` / “模型管理”。

管理端新增 `20261102-01_model_governance_policy_audit_catalog.xml` 并加入 master，登记上述三个平台动作、模块及资源名称。仅使用 INSERT ... ON CONFLICT DO NOTHING，保留已有人工分类。回滚保留字典以支持延迟到达的 outbox 事件。未修改历史迁移，未修改或重分类历史审计行，未将其他未知动作统一改为“模型管理”。

这次是该页面三个内部接口的定点修复，不代表 `dts-platform` 全面审计 review 已完成。

## 验证

- 先用真实 AuditLoggingFilter → AuditForwarderService → 出站 outbox 报文复现：9 个成功/拒绝/异常用例全部因缺少动作码失败。修复后 9 项全部通过，检查动作码、中文内容、策略对象、主体、IP 和结果。
- 平台相关回归 62 项，管理端相关回归 29 项，共 **91 项通过，0 failure/error/skip**。包含原 HTTP 兜底其他业务路径、治理接口权限、审计转发、业务审计及接收端回归。
- PostgreSQL 17.6 独立测试容器验证迁移 SQL 可重复执行、已有人工分类不会被覆盖；使用真实目录仓库、AuditActionCatalogService、AuditV2Service、AuditRecorder，验证三个动作和所有结果状态入库后均保持“模型管理”分类，不产生目录缺失标记。
- 测试为远程 ARM64 Maven 正式测试入口，未访问或修改现场业务数据库；现场核查 SQL 均为 READ ONLY 事务。迁移 SQL 测试不等同于整套 Liquibase 应用启动验收。
- 前端未改，本轮无需重新执行前端构建。未制作正式交付包或镜像，未部署、升级、重启或重跑 init，未进行修复后的真实页面验收。

执行入口（工具镜像 `maven:3.9.9-eclipse-temurin-21`；挂载完整开发仓库，工作目录 `/workspace/source`）：

```sh
mvn -B -q -o -pl dts-platform,dts-admin -am \
  -Dtest=GovernancePolicyAuditClassificationTest,AuditLoggingFilterTest,AuditForwarderServiceTest,AuditServiceTest,ModelGovernancePolicyInternalResourceTest,AdminAuditQueryPostgresTest,AuditV2ServiceTest,AuditIngestResourceTest,AdminModelGovernancePolicyResourceTest \
  -Ddts.test.postgres.unrestricted=true -Dsurefire.failIfNoSpecifiedTests=false \
  org.jacoco:jacoco-maven-plugin:0.8.13:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.13:report
```

## 运行版本与发布边界

核查时，运行的管理端镜像 ID 为 `sha256:9ccc804cd30c79875b7c05cfa459c95d449795b536e682675baf859eeb0c6784`，与首轮审查时相同，镜像声明源码 revision 为 `5a4b023f0a576b72349b648f96ab3bb467e90f19`。它尚未包含上一轮 `f20e5dd99` 等源码修复及字典迁移。平台镜像声明 revision 为 `99a77ce626b382cceec00dc3044c615f0c22b6c6`，同样尚不包含本次定点修复。

需要通过正式交付流程一起发布平台生产端修正及管理端目录迁移，才能验收新增日志为“模型管理 / 查看模型发布治理策略”。只更新平台而不执行目录迁移，仍会出现 NO_CATALOG_MATCH。截图中的旧记录保持原有证据，不自动改写。部署前按项目规则确认已提交源码、干净工作区、imgversion.conf、镜像 ID / 源码 SHA 和交付包清单，并获得用户部署确认。

GitNexus 共享索引存在损坏/FTS 问题，已使用本任务独立索引完整重建。编辑前 impact 得到 `applySemanticHints` 1 个直接调用者、沿调用链 2 个方法，LOW，0 个已解析流程；类测试入口影响同为 LOW。分析器有流程预算和类型推断边界，未解析到流程不能视为无影响。提交前使用独立 Git index 限定本任务 8 个文件执行 detect-changes：11 个符号、LOW、0 个已解析流程。报告包含测试类插入方法引起的位置变化；实际生产代码差异限定在上述一个方法。

证据：[现场只读快照](20261102-policy-audit-classification/baseline-evidence.json)、[测试统计和源码 SHA-256](20261102-policy-audit-classification/verification.json)。

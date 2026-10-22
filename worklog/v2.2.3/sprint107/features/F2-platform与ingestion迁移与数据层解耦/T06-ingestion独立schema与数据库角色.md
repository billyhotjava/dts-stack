# T06：ingestion 独立 schema 与数据库角色

类型：后端开发 + 数据迁移；负责人：后端/DBA（待指派）；状态：**DRAFT**（缺 D10 与 N1 完成）。
粗估：3–5人日。
需求/设计依据：R10/R13；C17/C20；设计 §6。通用约束见 [F2 README §3](README.md#全部-task-的通用约束)；设计见 [解耦设计](../../assets/05-platform与ingestion解耦设计.md)。
输入依赖：T02 的 D10；N1（T03/T05）已交付；T01 的对象清单。输出消费方：T11/T12。

## 目标和范围

ingestion 的 18 张表和跟踪表移入独立 schema，使用独立数据库角色；ingestion 无权访问 platform 表，platform 无权访问 ingestion schema。

## 技术设计

- **输入契约**：T01 产出的 ingestion 对象清单（表、序列、索引、约束、视图如有）。
- **输出契约**：schema `ingestion`、角色 `dts_ingestion`、`search_path=ingestion`；应用配置 `spring.liquibase.default-schema`/`liquibase-schema`、`hibernate.default_schema`；数据源账号切换；角色口令按 D6 下发。
- **迁移三件套**：预览（对象与行数清单）→ 执行（维护窗口内 `SET SCHEMA`，前后核对对象与行数）→ 回滚（`SET SCHEMA public`、恢复账号）。
- **错误路径**：对象清单与预期不符 → 不执行；执行中失败 → 事务回滚；platform 代码若被发现引用 ingestion 表 → 先改 platform 再迁移。
- **复用点**：升级工具的备份与停服流程；不另造迁移工具。

## 影响范围

ingestion 配置与数据源、部署 `.env`/站点密钥、升级工具迁移步骤、`om.html`。编码前对 platform 再做一次 GitNexus 引用检查。

## Ready 条件

D10 冻结；N1 已在演练环境通过；维护窗口与正式库操作获得确认。

## 完成标准与验证

TC50/TC51：迁移前后对象与行数一致；跨 schema 访问被拒；回滚后上一版本可运行。

## 实际结果

尚未执行。

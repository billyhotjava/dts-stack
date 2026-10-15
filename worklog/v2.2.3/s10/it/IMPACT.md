# 变更影响复核

2026-10-15，在固定开发工作区执行 GitNexus upstream impact、context 及提交前 detect-changes。索引基线已刷新到 a118b1739，未修改 AGENTS.md 或注入技能文件。

旧索引的 detect-changes 把 ModelPackageCanonicalProjector 关联到 245 条跨语言流程，返回 CRITICAL，已在继续前告知。context 随后明确提示落后 2 个提交，因此重新 analyze。新索引识别本次方法级变更，detect-changes 返回 LOW、95 个符号、0 条匹配流程；不是以“0 匹配流程”证明无影响。

新 ModelOdsStructureSupport.isStructure 的 upstream impact 为 LOW，直接调用 2、上游符号共 8，集中在 converter/mapping。直接调用为 DbtModelPackageConverter.convert 和 ModelPackageCanonicalProjector.implementation。规范模型投影的实际生产入口是 ModelSpecImportPreviewService，已核对其对 canonicalProjector.project 的调用。原共享 ModelSchemaOnlySupport 保持不变。

Java 生产变更仅为显式 ODS 包识别/契约辅助类、转换器中的物化及宏闭包、映射器中三个 SCHEMA_ONLY 配置行；普通未标记模型仍沿用原路径。dbt 宏增加可选 identity/default 与兼容目标复用；未标记 reuse 的已有表行为保持阻断。Python 整理/规划/结构包/验收脚本仅服务本测试资产目录。

初次影响分析中未索引到的脚本和宏已经人工补查入口：manage.py sync/check、ods_package.py build/check、verify_ods_runtime.py，以及 schema-only dbt materialization。索引刷新还报告 Java 同包符号注入上限和执行流采样上限，因此对遗漏符号不作“未被使用”的断言。

对照验证：57 个后端相关回归、11 个资产失败场景、17 张 ODS 真实数据库复用与下游执行、632 个独立业务结果断言。扩大接入回归的既有数据库分表字段错误见 source-verification.json；当前平台导入/接入/页面验收仍需正式部署后执行。

# finance 导入测试包（2026-10-26）

25 个 dbt 模型、21 个可选业务/ODS 模型、0 个外部来源。保留原项目名与模型名称；只改来源关系和明确的导入语义，不修改业务 SQL 计算。财务 ODS 声明与平台文件接入规则一致；开启自动 ID，动态来源信息由接入生成。先接入 Excel，再导入本包并构建；包内 file-ods-contract.json 记录程序生成的 DDL。测试数据没有打入 ZIP。专利包保留原维度定义编码及静态 SQL。

全部 dbt 数据质量测试为 WARN（与 06patch 一致），数据异常记录告警并继续构建；ODS 结构检查和 SQL 执行错误仍会阻止构建，降级不会修正数据。

本包不声明 dbt 依赖包，也不携带 dbt_packages/。随包的 macros/dts_schema_only.sql、macros/ensure_date_helpers.sql、macros/nullif_placeholder.sql、macros/parse_numeric_safe.sql 与平台运行时逐字节一致，只供隔离构建使用。

域代码和维度定义编码属于可复用的业务建议/逻辑定义，不是客户规划记录 ID。目标 database/schema 由 profile 决定；manifest/catalog 的 biadmin/public 是隔离构建快照。导入时仍由操作者确认规划映射、维度冲突和字段发布密级；无规划草稿能力取决于当前程序，ZIP 不伪造规划记录或发布状态。

通过“逆向建模”上传 ZIP 并检查预览。导入仅生成/更新草稿，后续建表、发布、文件接入分别验收。不执行旧版参考 DDL，不删除既有数据。该包是测试候选，真实页面应用及运行环境认证不是隔离 dbt 验证的一部分，详见同目录验收记录。

包内 package-build-evidence.json 记录输入提交、哈希、镜像 ID、实际 dbt 及独立业务对账结果；不代表完整客户业务验收。

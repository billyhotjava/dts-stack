# 新环境手动回归

三个新 ZIP 已完成正式模型构建；程序镜像已从同一提交正式构建并核验归档，尚未部署，现场空库页面验收尚未执行。必须配合源提交 `2fc320dbd92ac69a9485a0f76f14c89b77e82f7c` 的程序修复使用，不能仅替换 ZIP 后沿用旧文件接入程序。

## 文件入口

| 领域 | 一体化 ZIP | 可导入模型 / SQL 节点 | 文件接入样例 |
|---|---|---:|---|
| EQP | [新设备包](../eqp/models/eqp-dbt-model-20261018-integrated.zip) | 14 / 17 | [设备数据](../pjm/testdata/eqp/)：基础 20、节点 83、付款 48，共 151 行 |
| PJM | [新项目包](../pjm/models/pjm-dbt-model-20261018-integrated.zip) | 53 / 73 | [项目数据](../pjm/testdata/project-management/)：10 张 ODS，共 155 行 |
| Finance | [新财务包](../finance/models/finance-dbt-model-20261018-integrated.zip) | 24 / 28 | [财务数据](../finance/testdata/)：4 张 ODS，共 58 行 |
| Patent | [原专利包](../patent/models/patent-dbt-model-20261015-integrated.zip) | 1 / 1 | 无文件接入 ODS，本次无须重打 |

新 ZIP 同目录包含 `.sha256`、正式构建证据和 `current/` 完整源码快照。历史合包和分体 ODS 包仅用于追溯，本次按上表导入。

## 操作与预期

1. 确认备份与清空范围，使用正式镜像和 `/data/dts-stack` 发布配置重建。清空数据库、删除卷和重跑 init 在用户明确确认后执行；本次生成模型包没有修改部署数据库。
2. 首先回归 EQP：在页面建立 Excel 文件接入任务，目标表分别使用 `ods_eqp_project_info`、`ods_eqp_node_plan_import`、`ods_eqp_payment_plan`；选同一个实际目标 schema，启用自动 ID，按原始表头接入对应 xlsx。样例业务字段保持默认字符串 varchar(500)，不要逐列手改为 text、数字或日期。确认三表行数为 20/83/48。
3. 通过逆向建模导入新 EQP ZIP，选择相同目标数据库/schema，完成密级确认和预览。规划绑定依程序草稿流程可选，ZIP 不强制数据域或集市。空环境预期新建 14、失败/阻断 0；技术节点不单独作为业务模型导入。
4. 通过平台正式流程发布并构建，预期 14 个导入模型构建成功；17 个 dbt SQL 节点包含 3 个技术 STG。不应再遇到 id 主键缺失、业务字段 text/varchar 不一致、技术列长度或固定来源默认值冲突。不得为通过测试人工 ALTER 真实表。
5. 对活动模型再次导入相同 ZIP，未变化的模型可以正常 SKIP；这与“已删除模型被错误跳过”不同。删除/归档后按页面提供的导入记录重置或恢复流程重新预览，预期重新创建或明确冲突，不得显示 0 成功、全 SKIP 后仍无法打开模型。删除操作先使用独立测试数据和模型。
6. 再次构建，确认 151 行原始数据及业务字段值保留。重复接入同一文件可能追加重复记录，因此验证重复构建时不重复执行接入。
7. 导入 [设备屏](../eqp/screens/gpmc-eqp-tracking-20261018.json)，把 `{{DATABASE_ID}}` 绑定到实际设备数仓。核对 20 台层级设备、12 台采购设备、层级展开/收起、点击节点明细、151 行来源数据与金额汇总。日期状态随当天变化，不能固定以旧截图的逾期数验收。
8. 按同样顺序回归 PJM 和 Finance 的样例、各自新 ZIP、重复构建及原始行数，使用各自目标 schema，不混用历史合包。

EQP 正式测试保留三项样例质量警告：`test_eqp_node_data_error`、`test_eqp_deadline_after_parent`、`test_eqp_rollup_amount_conflict`。它们用于展示既有异常样例；本次构建 ERROR=0，未关闭告警或放宽结构校验。设备业务对账 528 项、项目 11 项、财务 93 项通过；这不代表全部客户口径或现场页面已验收。

## 分阶段证据

- [源码回归](source-regression.json)：91 项后端用例通过；17 张表的模型与真实程序字段定义一致。
- [真实 DDL 隔离验证](structure-unit.json)：17 张表、364 行，生成主键、字段类型、行号及重复 Addax SQL 的数据保留检查通过。
- [正式模型交付](model-delivery-verification.json)：三个 ZIP 的 SHA256、业务/宏 SQL 未额外改动、源提交和快照校验通过。
- 程序镜像：[正式构建证据](application-build-verification.json) 已记录三项镜像 ID、标签、归档哈希及源提交；构建完成，未部署。
- 容器部署与现场空库 Chrome 验收：尚未执行，模型构建结果不能替代。

本次镜像构建固定于 `2fc320dbd`，其他会话之后提交的甘特图与 upgrade 变更未混入此构建。若现场已有更新前端，应保留它并由对应会话确认统一发布版本，避免用本次前端归档覆盖更新版本。

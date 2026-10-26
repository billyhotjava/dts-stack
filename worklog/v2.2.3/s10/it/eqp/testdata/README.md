# 独立设备测试数据

| 导入 Excel | 对应 ODS | 行数 |
|---|---|---:|
| ods_eqp_project_info.xlsx | ods_eqp_project_info | 20 |
| ods_eqp_node_plan_import.xlsx | ods_eqp_node_plan_import | 83 |
| ods_eqp_payment_plan.xlsx | ods_eqp_payment_plan | 48 |
| ods_eqp_risk.xlsx | ods_eqp_risk | 36 |

四份 Excel 与同名 CSV 逐值一致，共 187 行；可用本业务目录直接接入。前三份的表头就是 ODS 列名，风险台账的 Excel 用客户模板的中文表头、CSV 用 ODS 列名（对应关系见下文）。先按一体化包或平台文件接入能力准备 4 张 ODS；Excel 和 CSV 只导一种格式。设备独立于项目管理，历史字段名 project_info/task_no 不表示业务归属。

客户原始工作簿为 原始信息表.xlsx，空模板在 templates/，离线节点转换页面在 tools/node-plan/，均与历史 pjm/testdata/eqp/ 路径逐字节相同。客户原表不能直接代替上表 3 份标准导入文件。设备序号、父编号、文本日期与空值均保留，由模型标准化。

## 设备风险台账（S10DC-191）

`build_risk_xlsx.py` 生成 `ods_eqp_risk.xlsx` 和 `ods_eqp_risk.csv`，同时写到本目录和 `../../pjm/testdata/eqp/`。共 36 条风险，挂在 15 台设备上（以叶子设备为主，少量在分系统和一级设备）：
- 人名一律写成“王某某”“李某”这样，不用真实姓名；
- 项目编号就是设备编号；
- 日期是文本，有 2026-11-20、2026年12月31日、2026/9/15 几种写法，另有一条没填管控完成时间、一条没填管控完成时间但已完成；
- 按 2026-10-26 计算 7 种完成状态都有样本，状态会随日期变化。

| Excel 表头 | ODS 列 |
|---|---|
| 序号 | seq_no |
| 项目编号 | project_no |
| 项目名称 | project_name |
| 风险名称 | risk_name |
| 风险描述 | risk_desc |
| 风险分类 | risk_category |
| 管控完成时间 | control_finish_date |
| 实际完成时间 | actual_finish_date |
| 牵头领导 | lead_leader |
| 牵头部门 | lead_dept |
| 责任人 | resp_person |
| 风险级别 | risk_level |

接入时按右列填写字段名。

请参照 ../models/ 当前一体化 ZIP，不要使用 06patch 的外部 ODS/14 模型包。校验结果见 ../../content-verification.json。

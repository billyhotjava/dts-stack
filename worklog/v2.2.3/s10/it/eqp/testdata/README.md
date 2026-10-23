# 独立设备测试数据

| 导入 Excel | 对应 ODS | 行数 |
|---|---|---:|
| ods_eqp_project_info.xlsx | ods_eqp_project_info | 20 |
| ods_eqp_node_plan_import.xlsx | ods_eqp_node_plan_import | 83 |
| ods_eqp_payment_plan.xlsx | ods_eqp_payment_plan | 48 |

三份 Excel 与同名 CSV 逐值一致，共 151 行；可用本业务目录直接接入。先按一体化包或平台文件接入能力准备 3 张 ODS；Excel 和 CSV 只导一种格式。设备独立于项目管理，历史字段名 project_info/task_no 不表示业务归属。

客户原始工作簿为 原始信息表.xlsx，空模板在 templates/，离线节点转换页面在 tools/node-plan/，均与历史 pjm/testdata/eqp/ 路径逐字节相同。客户原表不能直接代替上表 3 份标准导入文件。设备序号、父编号、文本日期与空值均保留，由模型标准化。

请参照 ../models/ 当前一体化 ZIP，不要使用 06patch 的外部 ODS/14 模型包。校验结果见 ../../content-verification.json。

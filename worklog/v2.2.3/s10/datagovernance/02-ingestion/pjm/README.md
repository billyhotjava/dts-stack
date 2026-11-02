# PJM 测试数据与现场转换

project-management/ 下 10 组 CSV/Excel 共 155 行：项目节点 50 行，预算 25 行，其余 8 表各 10 行。eqp/ 下设备基本信息 20 行、节点长表 83 行、付款计划 48 行，共 151 行。

PJM Excel 工作表名等于 ODS 表名。设备采购工作表分别为“项目基本信息”“项目节点计划-导入”“项目付款计划”。独立 Excel 使用英文字段头；[eqp/原始信息表.xlsx](../eqp/原始信息表.xlsx) 使用客户中文表头，三组数据在映射后逐值一致；客户模板在 [eqp/templates/项目1014.xlsx](../eqp/templates/项目1014.xlsx)。

接入时选择已构建的 SOURCE/ODS 模型表，明确工作表并配置字段映射。CSV 第一行为 ODS 字段名，UTF-8 编码；空值保持空值，不补零。不要写入 id，业务列不包含这些由结构或接入维护的追溯字段。

现场工具 [项目节点计划转换.html](../eqp/preparation/node-plan/项目节点计划转换.html) 可单文件离线打开，读取 WPS 保存的 .xlsx，将“项目节点计划”转为仅含“项目节点计划-导入”的新工作簿。六列映射：序号→seq_no、设备编号→device_no、设备名称→device_name、节点名称→node_name、计划完成时间→plan_finish_date、实际完成时间→actual_finish_date。

HTML 未改动，SHA256 为 45ce5aaf23291e9fb0f8af0492b89be9fbee6e5ec1c4b8e6d2b90c5035d3ad50。既有 [Chrome 95 验证记录](../eqp/preparation/node-plan/verification.md) 仅适用于这个工具，不覆盖平台大屏或原型。

预算快照日 2026-08-12；设备样例基准日 2026-10-14，运行日状态会变化。刻意异常包括有实际无计划、父子金额冲突、下级期限晚于上级，不能为消除告警删行。原始生成器随 v4、202610 退役，可从 git 历史找回；现在直接修改本目录的 Excel 和 CSV（两者必须逐值一致），然后运行 `../../manage.py sync`。

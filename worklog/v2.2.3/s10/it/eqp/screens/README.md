# EQP 设备大屏

导入文件：[gpmc-eqp-tracking-20261018.json](gpmc-eqp-tracking-20261018.json)，[SHA256](gpmc-eqp-tracking-20261018.json.sha256)。内容与历史兼容路径 `../../pjm/screens/current/eqp/gpmc-eqp-tracking-1014.json` 逐字节一致，哈希见 `../../delivery-manifest.json`；两份不手改。

- 28 个组件、12 个 SQL 数据源，数据库为 `{{DATABASE_ID}}`，导入时选择设备数据源；查询表由 EQP 包提供。
- 左侧是设备层级甘特（高 696 像素），右侧是逾期任务、资金计划、节点执行，主屏不显示采购明细（S10DC-188）。
- 甘特按 `parent_device_no → device_no` 建树，可多级展开/收起，点击设备查看标准节点计划和实际进度；保留“一、（一）、1、4.1、4.1.1”等客户序号，无节点计划的父级设备也显示，筛选时保留命中设备的祖先。
- 风险颜色：蓝色正常、黄色关注、红色逾期/高风险，父设备取本级及下级中的最高风险。
- 设备层级模式（`hierarchyMode: equipment`）、字体放大和风险图例依赖 v2.2.3 前端；最近一次已验收的前端提交为 `9b3474bb8`（2026-10-18，Chromium 95 真实页面验收通过）。

06patch 版本适配了相同布局，但只支持设备汇总和缩进显示。

# 项目管理业务包

63 个项目管理下游节点加 10 张 ODS，一体化后 73 个节点、53 个可导入模型。设备 EQP 已独立，见 [eqp](../eqp/README.md)。

- [models](../../03-modeling/pjm/README.md)：当前一体化包与构建入口。
- [testdata/project-management](../../02-ingestion/pjm/README.md)：10 份 Excel，155 行。
- [screens](../../05-applications/pjm/README.md)：12 张当前屏、2 张候选、HTML 原型。
- [planning](asset-map.json)：规划映射建议。

`testdata/eqp/` 和 `screens/current/eqp/` 是设备资产的历史兼容路径（`manage.py check` 会校验），不表示项目管理归属。

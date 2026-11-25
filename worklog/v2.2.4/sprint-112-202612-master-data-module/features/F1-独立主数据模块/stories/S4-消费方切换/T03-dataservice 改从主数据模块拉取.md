# F1/S4/T03 dataservice 改从主数据模块拉取

归属 [F1](../../README.md) / [S4](README.md) · 类型 开发 · 状态 **DRAFT** · 估算待定

输入依赖：S2/T01、S3

## 工作内容

- 先做影子比对：dataservice 同时从 admin 和主数据模块拉导出，逐条比对，差异为零后再切换地址。
- 部门和人员两份快照来自同一版本；切换后全量重新同步，不直接改快照表。[现有拉取地址](../../../../../../../source/dts-dataservice/src/main/java/com/yuzhi/dts/dataservice/mdm/AdminOpenMdmClient.java#L22)
- 对外接口 `/openapi/mdm/v1/*` 字段、过滤和错误返回不变。

## 完成标准

对外查询样例与切换前一致；admin 停机时对外查询不受影响。

## 实际结果

**NOT_RUN**。

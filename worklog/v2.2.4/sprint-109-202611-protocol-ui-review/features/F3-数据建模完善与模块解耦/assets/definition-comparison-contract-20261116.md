# 已保存设计修订比较契约（2026-11-16）

F3/S3/T02子范围。读取原设计快照，保留现有hash、读写、发布与部署路径。本片没有新建模型定义存储、规则执行引擎或DDL入口。

GET /api/modeling/model-specs/{id}/revision-comparison?fromRevision=1&toRevision=3&offset=0&limit=20

- fromRevision/toRevision为正int；offset非负，limit范围1～100、默认20。服务端租户独立确定，不读取客户端tenantId。响应Cache-Control:no-store。
- 先验证当前模型可读，再逐个验证精确历史快照可读；相同修订只读一次。缺失或受限返回原404语义，损坏快照不转换为“无差异”。
- 输出modelSpecId、scope=DESIGN_DEFINITION、fromVersion/toVersion{revision,checksum}及differences。差异页含totalChanges、totalAttentionChanges、structureReviewRequired、offset、limit、nextOffset、content。
- Change包含JSON Pointer位置、分组、ADDED/REMOVED/MODIFIED、beforeValue/afterValue和attention[{scope,code,message}]。attention范围STRUCTURE/SECURITY/REFERENCES/RULES用于人工评审，不授予DDL、计算或访问权限。
- 对ModelSpecView生成新的只读比较投影，剔除id/contractVersion/status/revision/checksum/createdAt/updatedAt/compatibilityMode/legacyRefs，保留显示名等定义元信息。原contentChecksum算法不改。
- 字段按name对齐，字段顺序单列；字段缺名/重名时409，避免把模糊历史报告为无差异。其他数组逐项比较，路径可定位固定引用修订及标准版本。
- 字段删除、增加、类型变化、空值变化及KEY角色变化要求结构核对；类型变化仅保守提示，不承诺适配器类型转换安全。密级/归属范围变化要求访问核对；来源和标准变化要求引用核对。说明/显示名不伪造结构变更。
- 全量总数与需关注统计在分页前计算。风险不因当前页没有对应条目而消失，后续nextOffset可访问剩余条目；返回的关注原因不在UI截断。复杂值可展开完整JSON。
- 前端在原版本列表后补入比较区，按确切数字修订请求。选择变化清除旧结果；一般临时失败保留已读取页并按原offset重试，权限拒绝/404清除旧结果，跨模型迟到响应忽略。现有生命周期/产物区保留。
- 本片比较设计定义；加工实现、物理目标、数据批次差异仍按各自不可变引用/环境事实处理。差异API不调用dbt、ODS扫描、质量服务或资产登记。

生产构建、部署、认证页面和真实规模验收仍为独立阶段，本片的组件固定样例不能代替业务验收。

# F1-T02：Revision 不可变性、checksum 统一与编写态单一版本链

**状态**：DRAFT；**类型**：开发；**优先级**：P0；**估算**：M
**负责人**：建模后端，人员待定
**依赖**：F1-T01；S104 `it/20260907-authoring-version-chain-fix.md` 的修补现状；**消费方**：F3-T01、F4（编译输入）、S104 F5 `UpstreamPin`

## 目标

让 Revision 成为可以信任的事实：内容不可篡改，checksum 有唯一的计算方式，所有引用都带上 checksum。同时完成 S104 tbd 阶段 4：编写草稿的基线改为不可拆分的模型版本 + 实现版本对，消除"两条版本链"（tbd P4）。

## 背景

现有 `modeling_model_spec_revision`、`modeling_model_implementation_revision` 与 `ModelSpecSnapshotCodec`（671 行）已具备修订和快照能力。但 checksum 可能在多处分别计算（需核实 `ModelSpecSnapshotCodec`、`ModelPackageCanonicalProjector`、`DbtProjectBundleManifest` 等）。S104 F5 的 `UpstreamPin` 同时依赖设计 checksum 和实现 checksum。

## 工作内容

1. 用 `gitnexus_query` 和 `gitnexus_context` 找出所有 checksum 的计算点，输出清单。
2. 收敛为一个 `RevisionChecksum` 工具：规范化 JSON（键排序、空值规则、数值格式）后计算 SHA-256。其他计算点改为调用它；确实需要不同口径的，改名以示区别（如 `bundleDigest`）。
3. 数据库层保证 Revision 不可变：对 revision 表的 UPDATE 设置触发器拒绝，或在仓储层删除更新方法并加 ArchUnit 约束。具体方案由 T01 决定；采用触发器时须经 PG 实测。
4. 历史数据核验：用新算法重算全部历史 Revision 的 checksum，与已存值比较。不一致的记录登记原因，不直接改写；需要时增加 `checksum_v2` 列，以前向 changeSet 方式补齐。
5. 所有跨对象引用统一为 `(modelSpecId, revision, checksum)` 值对象。
6. **编写态单一版本链**（tbd 阶段 4）：先核对 09-07 两轮修补后的现状（`it/20260907-authoring-version-chain-fix.md`），把草稿的 `base_model_revision`/`base_implementation_revision` 合成为一个基线值对象；同步、校验、提交统一对整对做 CAS；只保留一条首个实现的保存路径。
7. 不改变现有错误码 `DBT_DRAFT_BASE_MODEL_CONFLICT`、`DBT_DRAFT_BASE_IMPLEMENTATION_CONFLICT` 的对外语义（前端映射依赖它们），只改内部判定。

## 完成标准（DoD）

- [ ] checksum 计算点只剩一个（grep 和 GitNexus 双重确认），其余调用方均已改为委托。
- [ ] 尝试 UPDATE 已提交的 Revision 会失败（真实 PG 集成测试）。
- [ ] 历史 Revision 重算报告已归档，不一致项为 0 或已逐条解释。
- [ ] 性质测试：同一 snapshot 的字段顺序任意打乱后，checksum 不变。
- [ ] 并发测试：两个会话分别修改模型和实现后提交同一草稿，结果是一个成功、一个返回基线冲突，不会出现"模型新、实现旧"的组合。
- [ ] 黄金路径和 S104 F5 相关测试通过。

## 风险与回退

checksum 口径变化会让历史 `UpstreamPin` 失配。新旧口径并存一个版本，引用比较时先比 v2，没有 v2 再回退比较 v1。

## 实际结果

NOT_RUN。

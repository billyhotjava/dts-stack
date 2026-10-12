# F7-T03：OpenAPI 生成前端类型，替代手写契约

**状态**：DRAFT；**类型**：开发；**优先级**：P2；**估算**：M
**负责人**：前端 + 建模后端，人员待定
**依赖**：F7-T01；**消费方**：F7-T04、F4-T01

## 目标

契约只在后端定义一次（Java 契约 → OpenAPI/JSON Schema），前端类型和校验通过生成得到，消除三处手工同步造成的漂移（S104 C01：Java 草稿过滤、前端完整校验与 Schema 不一致）。

## 工作内容

1. 后端：用 springdoc 输出建模资源的 OpenAPI；对枚举、可空性、oneOf（实现模式）等注解补齐，使生成结果准确。`model-spec-v2.schema.json` 改为从同一来源生成，或在 CI 中与 OpenAPI 做一致性比对。
2. 前端：选定生成工具（`openapi-typescript` 或团队已在使用的同类工具；依赖须能离线安装，版本固定，并纳入离线交付依赖），生成 `src/api/generated/modeling.ts`。
3. `modelSpecV2Contract.ts` 中手写的类型改为再导出生成类型；保留的纯前端逻辑（表单默认值等）迁到独立文件。
4. **前端不再自行比对版本**（S104 tbd 阶段 5，P6）：后端在交付状态、工作区、发布单接口中直接返回 `matchesCurrentModel`、`matchesCurrentImplementation`、`attemptIsCurrent` 等结论字段；删除 `ModelPublishDialog.tsx` 中的 `identityMatches`/`aggregateMatches`，以及 `useModelDeliveryStatus.ts` 中的本地比对。
5. 错误码目录（F2-T04）随 OpenAPI 导出，前端映射由生成结果驱动。
6. CI 检查：后端 OpenAPI 变化而前端生成物未更新时构建失败。

## 完成标准（DoD）

- [ ] 前端 `tsc` 通过，`modelSpecV2Contract.ts` 中不再有手写的接口类型定义。
- [ ] 前端代码中不存在对模型/实现 revision、checksum、候选单 version 的本地比较（grep）。
- [ ] CI 的生成物一致性检查有一次被拦截的记录。
- [ ] 离线构建验证：在断网环境中可以完成前端构建。

## 实际结果

NOT_RUN。

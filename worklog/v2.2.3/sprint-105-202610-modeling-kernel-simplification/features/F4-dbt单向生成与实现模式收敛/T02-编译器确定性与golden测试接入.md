# F4-T02：编译器确定性与 golden 测试接入

**状态**：DRAFT；**类型**：开发；**优先级**：P1；**估算**：M
**负责人**：建模后端，人员待定
**依赖**：F8-T02（golden 测试框架）、F8-T05（新测试须能被编译执行）；**消费方**：F3-T03（COMPILE 步骤）、F4-T05

## 目标

保证 `ModelingDbtCompiler` 是纯函数：相同 Revision 输入，得到字节一致的 dbt 产物（SQL、`schema.yml`、`sources.yml`）。以 golden 文件锁定输出，让编译行为的任何变化都在代码评审中可见。

## 工作内容

1. 审查编译器中的不确定性来源：Map/Set 的遍历顺序、时间戳、随机 ID、默认时区、本地化格式，全部消除或固定。
2. 编译器入口只接收 Revision snapshot 和必要的环境参数（schema 名等），不在编译过程中访问数据库或外部服务；如有访问，提前到调用方批量准备。
3. golden 用例集（放在 `src/test/resources/modeling/golden/<case>/`，每个用例包含 `input.json` 和 `expected/`）：
   - 每种 kind 至少 1 个用例（ODS、DWD、DWS、ADS、DIMENSION、日期维度）；
   - 特性：INNER/LEFT JOIN、11 种过滤算子、6 种聚合、复合键（S104 C03、F1-T04）、无键全量、SCD 配置（只验证配置的生成结果，不宣称 TYPE2 已实现，见 S104 ADR"维度历史"）、类型转换（含空字符串转 NULL 的修复 `a04b4c3ce`、`6b33f3d7e`）、汇总表必须有度量（`c81a3bac4`）、SOURCE/ODS 结构物化（S104 F3 K33）；
   - 已知回归：从近 3 个月 `fix(modeling)` 提交中挑出与编译相关的场景，每个转为一个用例。
4. 提供 `-Dgolden.update=true` 更新模式；更新 golden 的 PR 必须在评审中展示 diff。

## 完成标准（DoD）

- [ ] golden 用例 ≥ 30 个，全部通过；编译器行覆盖率 ≥ 85%。
- [ ] 同一输入并发编译 100 次，输出哈希完全一致。
- [ ] 编译器类中没有对 Repository 或外部端口的依赖（ArchUnit）。

## 实际结果

NOT_RUN。

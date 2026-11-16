# F3 加工来源元数据复用与原生类型匹配（2026-11-16）

状态：源码子范围，完整Feature仍IN_PROGRESS。基于本机 `v2.2.4` 的 `38f31da69`；本批未连接真实数据库、dbt/Airflow或远程运行环境。

## 实现

同一加工图中的多个来源别名，可以引用同一固定来源版本。`ModelPipelineSourcePolicy` 在一次校验内按完整 `ImplementationInput` 复用来源字段读取结果，再分别为各别名传播字段与密级；没有新增跨请求缓存。不同来源版本分别检查，每次新操作也重新检查权限。来源不可用、权限拒绝、未知密级与输出密级不足继续拒绝，异常不转换成默认成功。

新增用例复现了另一个缺陷：字段目录返回PostgreSQL原生类型名 `int8` 时，与逻辑 `BIGINT` 的比较被误判为不同类型。本批在既有 `canonicalPostgresType` 中归一 `int8→bigint`、`int4→integer`，同时保留不同整数宽度和数组类型的区别；没有添加第二套类型映射器，也未扩大模型字段声明的允许类型清单。

## 本机验证

- 本批9组相关代码测试共77项通过，0失败、0错误、0跳过。
- 随后与前一批固定上游任务的14组测试合并运行：共23组、271项通过，0失败、0错误、0跳过。
- `dts-platform` 主源码及全部测试源码编译通过；Maven自动执行了既有格式处理与JaCoCo报告。
- 类型匹配用例是纯Java测试；不把类名中的“Postgres”误记为真实数据库验证。
- 代码校验和、测试分组与图分析限制见本目录JSON记录。

命令在本机 `/opt/prod/s10/s10-stack/source` 执行：

```sh
mvn -pl dts-platform -am -Dmaven.test.skip=false -DskipTests=false \
  -Dtest=OperationalModelDependenciesTest,ModelMaterializationSourceAvailabilityGuardTest,PlanOperationalRunServiceTest,PlanExecutionDeploymentServiceTest,PlanExecutionHealthServiceTest,CandidatePublicationCommitServiceTest,CandidateRollbackCommitServiceTest,DbtScopedProjectServiceTest,DbtScopedProjectDeclarationConflictTest,ModelMaterializationSourceSnapshotRepositoryTest,PlanOperationalRuntimeSpecServiceTest,PlanOperationalRunArtifactServiceTest,ModelMaterializationRunArtifactServiceTest,ModelMaterializationPlanServiceTest,ModelPipelineSourcePolicyTest,ModelFieldSourcePreviewServiceTest,ModelFieldPhysicalTypeContractNativePostgresTest,ModelDecimalTextParserTest,ModelTimestampTextParserTest,ModelTransformPipelineTest,ModelDeduplicationCompilationTest,ModelImplementationExecutionPlannerTest,ModelingDbtCompilerTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

本批来源策略影响分析为MEDIUM、5个直接引用，类型契约为LOW、4个直接引用。符号图已更新，全文索引保持禁用；跨语言推断和全仓流程预算仍存在未解析范围，零个已解析流程不是无影响结论。

## 剩余边界

本批只减少同版本来源别名的重复读取，不声称实现所有不同来源的批量接口。运行预算、输入批次/水位、受控数据预览、真实数据库/引擎联调、ARM64正式构建和交付验收仍待后续完成；Task不标DONE。

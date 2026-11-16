# F3 固定任务范围与上游物理结果复用（2026-11-16）

状态：S5/T02～T04 的产品源码子范围；完整 Feature 仍 IN_PROGRESS。开发目录为本机 `/opt/prod/s10/s10-stack`，分支 `v2.2.4`，本批基于 `d0ead7def`。本机执行源码与代码级测试；数据库 SQL、真实 dbt/Airflow、ARM64 运行和完整页面验证留到 84.99。

## 本批行为

任务依旧只计算用户选择的模型。所选范围之外的上游模型引用，在运行准备时检查其已完成计算的物理结果，形成 ephemeral 只读代理；不增加执行选择器，不启动上游任务，不遍历已物化上游的原始 ODS 来源。

上游引用核对模型 ID、设计修订/checksum、加工修订/checksum 和 dbt 节点六项固定值，同时检查当前权限、部门边界、执行目标、adapter、环境及数据代际。查询按最多100个外部模型批量读取既有物理观测记录；旧数据发布构建和独立加工任务都可以提供成功结果，质量失败或资产登记状态不充当该计算结果的替代状态。

最新物理观测先确定，再核对固定引用。新版本、失败观测、仅建结构或代际失效均不能通过回退到旧的成功观测伪装成当前可用；加工编辑头和新草稿本身则不覆盖不可变历史引用。运行恢复还会核对已准备工程中记录的物理目标，变化时保留失败原因并要求新建运行。

暂停任务的部署包可保存经过格式验证的上游引用占位文件，尚不要求输入数据就绪。可执行运行包必须把该引用绑定到所选模型或验证过的只读物理代理。复用冻结包时，所选 SQL 与平台写入的配置/身份信息按同一渲染函数核对；受控物理代理可以覆盖冻结包中的上游代码，普通工作区重名冲突、宏保护及内容 checksum 校验继续生效。

本批还迁移了上一轮“隐式重建整份规划任务”的测试引用，覆盖显式范围、独立任务修订、部署请求重放及暂停操作。数据库隔离场景改用已提交迁移中的实际只读视图 SQL。

## 本机验证

使用 Java 21、Maven 3.9.13，明确启用测试编译与执行：

```sh
cd /opt/prod/s10/s10-stack/source
mvn -pl dts-platform -am -Dmaven.test.skip=false -DskipTests=false \
  -Dtest=OperationalModelDependenciesTest,ModelMaterializationSourceAvailabilityGuardTest,PlanOperationalRunServiceTest,PlanExecutionDeploymentServiceTest,PlanExecutionHealthServiceTest,CandidatePublicationCommitServiceTest,CandidateRollbackCommitServiceTest,DbtScopedProjectServiceTest,DbtScopedProjectDeclarationConflictTest,ModelMaterializationSourceSnapshotRepositoryTest,PlanOperationalRuntimeSpecServiceTest,PlanOperationalRunArtifactServiceTest,ModelMaterializationRunArtifactServiceTest,ModelMaterializationPlanServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
mvn -pl dts-platform jacoco:report
```

14组相关测试共194项通过，0失败、0错误、0跳过；源文件校验和见本目录验证记录。新增物理依赖解析器行覆盖率59/62（95.2%）、分支覆盖率39/44（88.6%），不代表整个Feature的覆盖率。覆盖固定版本、权限撤回、缺失物理结果、目标/adapter不一致、范围限制、只读代理、不增加选择器、所选上游内部匹配、部署包到运行包的重建以及恢复时的物理目标变化。完整测试源码编译同时检查了数据库集成测试，但不将“已编译”记为“数据库用例已通过”。

新增 `OperationalModelDependenciesPostgresIT` 提供6个真实 PostgreSQL 场景：历史版本与质量失败隔离、独立加工任务的物理结果、环境/执行目标隔离、最新观测不回退、仅建结构、失败与代际隔离。它仅接受显式提供的 `DTS_F3_PG_URL`/USER/PASSWORD，并要求数据库名以 `f3_` 开头；每例使用独立临时 schema。**本机未执行该集成测试**，应在84.99同步同一提交后执行并记录结果。

GitNexus 对来源校验器及共享工程组装器给出 CRITICAL 风险，运行服务与快照 Repository 为 HIGH；已在编辑前说明并检查相关调用。本轮符号图已更新，但全文索引因Invalid UTF-8降级；命名符号与变更图检查继续可用。全仓图仍存在跨语言推断、候选数和流程预算边界，零个已解析流程不代表没有影响；提交前分别检查完整工作区与本批暂存范围，保留未解析项。

## 仍未完成

- 按输入批次/水位固定数据版本、WAITING_INPUT 的可恢复调度判断、全量/增量/补数范围和资源预算。
- 真实受控节点预览、坏行定位及完整质量/资产异步协作验收。
- 数据库集成用例与既有真实 PostgreSQL 隔离回归的实际执行；真实 dbt 编译/运行、Airflow 恢复和权限变更联调。
- 正式 ARM64 构建/交付包、容器部署、真实登录页面和业务验收。

本批不关闭 Task，不把单元测试或新测试源码充当完整 F3 交付。

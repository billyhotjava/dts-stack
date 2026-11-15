# F3 当前加工子范围实现与验证 · 2026-11-15

本session只维护F3。F2测试计划在权威远程目录实际存在，Review中的缺失结论不适用于该目录；重复预算编号及F2边界反向同步由F2 session处理。共享Sprint旧汇总与F3的1376笔误已修正。详见[Review取舍及实施边界](../../../features/F3-数据建模完善与模块解耦/assets/review-response-and-implementation-slice-20261115.md)。

## 本批已实现

- 原模型加工配置顶部增加流程概览；节点定位原来源、过滤、映射/聚合、去重和输出表单，不保存第二套图形规则。目标与加载移到输出部分，原模型/代码/来源入口保留。当前执行顺序固定；不是任意DAG编辑器。
- 原模型实现设置增加`deduplication`：1～8个业务排序字段（ASC/DESC、FIRST/LAST）及1～8个稳定字段；复用现有去重键、模型草稿、实现版本、保存API、能力查询、后端设置校验和dbt SQL。字段必须是受控标识符；编译时拒绝未知输出字段。
- 表单、保存、重开、字段改名和禁用配置走同一设置对象。服务未声明该能力时禁止生成新排序；旧配置可明确移除。清除最后一个去重键时同步移除其排序配置。
- 先等价抽取设置校验和SQL渲染，再新增规则。`ModelingDbtCompiler.java`由989行降至约511行，`ModelLifecycleContract.java`由858行降至约673行；无第二套parser、模型台账、执行器或发布控制面。

## 验证事实

| 范围 | 实际结果 | 限制 |
|---|---|---|
| 前端配置/草稿往返与旧表单 | 94个用例PASS | 不代表全部前端测试 |
| TypeScript、所改文件Biome | PASS | 未产出正式前端交付包 |
| 后端所选8个测试类 | 71个用例PASS，含新增5个 | 不代表整个后端回归通过 |
| 扩大到输入策略测试 | 另外6个失败；原始编译器/生命周期契约独立进程同样6个失败 | `ModelImplementationInputPolicyTest`现有fixture缺少sourceScope，保留基线缺口；未改变其权限代码 |
| 原实现兼容 | 9组完整产物（路径、SQL/YAML、输出目录）旧/新SHA一致 | 覆盖所选旧单链，不是全部适配器/数据规模 |
| 真实PostgreSQL生成SQL | 临时表5行→2行，金额32；反序重放仍一致；事务最终ROLLBACK | 独立开发测试库，仅测试拥有的临时对象；不是千万行性能验收 |
| Chrome156/Chromium95 | 实际新增组件各6项行为，1366×768/390×844通过 | 固定数据的隔离组件环境；真实登录后的完整产品页面未验收 |

命令、用例、输入哈希、截图与结果索引见[verification.json](verification.json)。Java黄金核对以`4cabec8b7ba5b37995a712464e867fe1fda2d385`原编译器为基准，在独立JVM中使用相同输入逐文件核对，未通过改写当前实现制造预期。SQL探针只创建临时表并回滚，未清理或改写现场业务数据。

## 仍未完成与不能发布的条件

F3仍为15 Story/57 Task，4项IN_PROGRESS、53项DRAFT；S8/T01、S12/T01、S13/T01与S13/T03只完成所选子范围，没有Task标DONE。完整清洗表达式、业务冲突/稳定键重复的运行时拦截、任意多步骤及多输出、真实节点预览、后端生命周期全面解耦、真实数据画像与扫描预算仍待实现/验证。

GitNexus全仓注册已恢复并刷新，但FTS/部分符号及流程覆盖存在缺口；模块索引取得了直接影响关系，保留CRITICAL/HIGH/UNKNOWN告警。`detect-changes`对子目录未关联到Git修改，不是clean check，状态仍UNRESOLVED，未提交Git。当前工作区包含多个session的改动；本批没有构建DTS镜像或正式交付包，没有部署容器，也没有声明真实业务验收。运行中的DTS页面因此尚未更新。

## 复核入口

- 前端：`node node_modules/vitest/vitest.mjs run`后跟本目录verification中登记的5个测试文件；`node node_modules/typescript/bin/tsc --noEmit`。
- 后端：远程正式Maven/JDK21工具，`-pl dts-platform -am -Dtest=ModelDeduplicationCompilationTest,ModelingDbtCompilerTest,ModelLifecycleContractTest,ModelImplementationExecutionPlannerTest,ModelSpecCompilerProjectionTest,CanonicalModelLifecycleCompilerAdapterTest,ModelSchemaOnlySupportTest,ModelImplementationOwnershipTransitionServiceTest,ModelImplementationInputPolicyTest -Dsurefire.failIfNoSpecifiedTests=false test`。保留最后一类的6个既有失败，不用删测试或跳过权限类伪造全绿。
- 本批产物没有进入运行容器；正式构建/交付/部署仍遵守仓库干净提交、版本配置和用户确认要求。

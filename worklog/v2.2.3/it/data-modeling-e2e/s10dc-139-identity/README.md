# S10DC-139：运行概览的可信规划身份修复

## 问题与根因

工单：https://jira.yuzhicloud.com/browse/S10DC-139

运行概览通过 `/api/ops/metrics/dev-center` 读取可见规划。该路径不经过建模身份过滤器，直接读取规划会触发 `MODELING_REAUTHENTICATION_REQUIRED`，前端将 401 当作会话过期。此前止血方案捕获所有建模身份异常，避免跳转，但会隐藏规划列表及真实目录故障。

另一个筛选问题是：原 `buildPlanOptions` 仅显示已有归属运行或已选中的规划。2026-10-13 前序现场复核的 52 条运行均没有 `planId`/`plan_id`，且没有 `artifactId` 对应数仓规划；即使修复身份绑定，原逻辑仍会隐藏全部规划选项。

## 实现范围

唯一生产文件：`source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/ops/OpsService.java`。

- 仅在规划读取期间，从已认证 OAuth 主体的 `directory_user_id` 读取稳定用户 ID，再通过现有 `ModelingIdentityService.asCurrentUser` 获取用户目录当前角色、部门与启用状态。不使用用户名、旧会话角色或请求参数推断权限。
- 继续调用既有规划读取端口及可见性规则，部门作者只能读取本部门规划，机构角色按现有规则读取。
- 只有准确的 403 / `MODELING_ROLE_REQUIRED` 降级为“不附带规划的运行指标”；普通运维查看者仍能获取指标。
- 缺少可信身份、账号停用分别保留相应 401；目录不可用保留 503；其他规划权限错误和存储错误继续作为失败返回。
- 成功和异常退出均通过现有身份作用域恢复外层 `ModelingIdentity` 和 Spring Security 上下文；每次请求重新查询目录，撤销角色后不会继续沿用旧权限。
- 返回全部已经授权可见的规划选项，即使 `runCount=0` 也可筛选。不会为缺少关联事实的历史运行推测规划名称。

未修改权限过滤器、规划授权规则、数据库、接口结构或前端。未将整个 `/api/ops/**` 限定为建模角色。

## 源码与测试验证

- 业务修复提交：`eb3bade56fbf20a39cee5fedf44ac0b1ad94ee9a`。
- 已推送测试通过的源码提交：`56b914d0dd6c7a76ebc511c9054ab326eb0bb32e`，分支 `v2.2.3`。
- 按用户此前确认的服务器规则，在 `/opt/prod/s10/v2.2.3` 提交并 push、确认工作区干净且 HEAD 等于 origin 后，使用 Java 21 / Maven 3.9.9 及仓库 Maven 入口执行测试。未修改纯部署目录 `/data/dts-stack`。
- Maven 入口：`-f pom.xml -pl dts-platform -am -Dsurefire.failIfNoSpecifiedTests=false test -DskipTests=false -Dmaven.test.skip=false`，通过 `-Dtest` 选择下表测试类；完整 Docker/Maven 命令与 SHA 记录在服务器证据目录。
- 2026-10-13 23:15:23（北京时间）结束，Maven `BUILD SUCCESS`；合计 **91 项，0 失败，0 错误，0 跳过**。

| 测试类 | 项数 |
| --- | ---: |
| OpsMetricsModelingIdentityTest | 23 |
| OpsServiceWarehousePlanTest | 2 |
| ModelingIdentityServiceTest | 20 |
| ModelingIdentityFilterTest | 3 |
| ModelFieldIndicatorIdentityFilterTest | 19 |
| IndicatorCalculationIdentityFilterTest | 21 |
| WarehousePlanOperationsReadAdapterTest | 3 |

新增用例覆盖当前目录身份、六类建模角色、普通查看者、伪身份/失效身份、目录故障、其他权限错误、异常与嵌套作用域清理、角色撤销、无历史关联的规划选项、不可见规划过滤及其他运维读取不受影响。

扩展回归中发现并修正了测试夹具：对有身份约束的 mock 使用 `doAnswer`，避免重新设桩时提前执行旧 answer；旧适配器测试通过真实身份作用域运行，部门可见性场景使用部门建模作者。生产授权守卫未放宽。

初始缺陷复现运行共有 22 项，13 项行为断言失败、9 项为设桩夹具错误；不将这 9 项错误算作缺陷复现证据。

JaCoCo：`visiblePlans` 行覆盖 8/8、分支覆盖 10/10；`buildPlanOptions` 方法本体行覆盖 8/8、分支覆盖 3/4。以上仅为相关方法结果，不代表全项目覆盖率。

服务器原始证据：`/opt/prod/s10/releases/s10dc139-identity/`，包括 `tests-green-invocation.json`、`tests-green.log`、`tests-green-result.json`、`tests-green-summary.json` 及此前失败记录。

## 影响审查与交付状态

编辑前已执行 GitNexus upstream impact，提交前执行 detect_changes；分析基于精确源码快照的聚焦索引，结合完整人工 diff 审查，不将聚焦索引视为全仓依赖证明。整体检测因共享 OpsService 及身份调用链标为 HIGH，已提示用户；实际生产行为变更集中在规划读取与选项生成，其他运维读取方法未修改并有回归覆盖。

本次仅完成源码修复、提交推送与上述源码/MockMvc 回归。**未正式构建镜像或交付包，未部署新版本，未执行新版本真实页面验收**，工单保持开放。

后续使用同一已提交 SHA 的正式交付镜像部署后，以有建模权限账号验证“运维中心 → 运行概览”停留正确页面、指标请求 200、规划筛选可见且无越权；以普通运维查看者验证指标可用、无规划扩展信息。现场无历史规划关联的运行仍可能不显示规划名称，此事实缺失不通过猜测补齐。

# F3 编码收口与统一验证

日期：2026-11-17。执行者：本 session 的 Codex。受测对象为本机 `v2.2.4` 的 F3 工作区；统一验证起点 HEAD 为 `76b334955d61dca8afdd9e7ab11cffc6e7fb9e92`。该 HEAD 是比较基线，不能代替随后提交的 F3 源码 SHA。正式包与远程验证必须另行记录准确提交。

产品编码按[固定清单](../../../features/F3-数据建模完善与模块解耦/assets/coding-closeout-20261117.md) C1～C4 补齐后统一测试，随后只修复对应测试发现的缺陷。本记录区分源码测试、正式包、容器部署和真实页面验收。57项产品Task仍为57 IN_PROGRESS、0 DRAFT、0 DONE，不能把源码覆盖换算为业务验收完成。

## 验证范围与结果

| 项目 | 结果 | 证据及边界 |
| --- | --- | --- |
| Java主源码及测试源码编译 | PASS | `/tmp/f3-closeout-draft-persistence-backend-verified.log` 最终编译并执行成功；未跳过该批实际测试 |
| 前端类型检查 | PASS | `/tmp/f3-closeout-draft-types.log`，`pnpm exec tsc --noEmit` |
| Java重点规则及真实PostgreSQL | PASS，105项、0跳过 | `/tmp/f3-closeout-backend-and-postgres.log`；含模块事实查询、清洗SQL、码表映射、范围更正和服务规则；不同批次有重叠，不相加为独立覆盖数 |
| 新增回归及迁移 | PASS，23项 | `/tmp/f3-closeout-new-regression-verified.log`；含真实Liquibase迁移、数据库查询、明确失败断言。迁移夹具为最小历史表结构，不等于现场完整schema升级已通过 |
| 关系草稿保存复验 | PASS，22项、0跳过 | `/tmp/f3-closeout-draft-persistence-backend-verified.log`；15项真实PostgreSQL定义草稿测试、4项关系解析、3项严格提交验证。只保存设计关系不要求先选ODS，重新读取保留意图；空模式不能夹带加工映射/转换 |
| 前端建模、运维及CSS | PASS，184文件，1109通过、5跳过 | `/tmp/f3-closeout-frontend-delivery.log`，包括最后关系草稿修正；另有4项使用node:test的运维源码契约独立通过（`/tmp/f3-closeout-ops-node-contract.log`） |
| 共享关系图 | PASS，6项Node契约及10项单元/组件 | `/tmp/f3-closeout-shared-lineage-contract.log`、`/tmp/f3-closeout-shared-lineage-unit.log`；修正G6刷新时重复添加标题 |
| 固定输入Python运行脚本 | PASS，22项 | `/tmp/f3-closeout-runtime.log`；5项真实PostgreSQL运行函数测试，含物理对象替换拒绝、固定输入与预算回滚 |
| Airflow执行工厂 | PASS，58项 | `/tmp/f3-closeout-airflow-final.log`；发布构建终态为BUILT，业务运行终态独立处理，停止确认后释放租约 |
| Shell制品、租约预检及输出隔离 | PASS | `/tmp/f3-closeout-runtime-contract.log`、`/tmp/f3-closeout-profile-contract.log`、`/tmp/f3-closeout-output-contract.log`；预期拒绝分支出现错误输出不代表脚本失败 |
| 前端legacy生产构建 | PASS | `/tmp/f3-closeout-legacy-build-delivery.log`，关系草稿修正后最终源码构建成功（1m47s）；首次3GB堆构建OOM，最终6GB堆通过 |
| Chrome95及当前Chrome组件浏览器 | PASS，各2项 | [浏览器证据](evidence/browser-results.json)；1366×768与390×844、普通HTTP。真实生产组件和G6，API为mock，资产请求经localhost转发；不计为完整页面或真实接口验收 |
| dts-platform全量测试 | FAIL，5245项，41失败、99错误、80跳过 | `/tmp/f3-closeout-platform-full-final.log`；140个失败用例与基线40个对应失败类的418项复跑逐项一致，0新增失败，见[失败清单及比较](evidence/platform-baseline-failures.json)。这是未通过，不能宣称全量PASS。该全量批次早于最后关系草稿修正，后者已用上述22项后端和完整前端回归复验 |
| GitNexus最终索引与变更分析 | COMPLETE，CRITICAL | 索引205863节点/526744边；初始240个源码及记录文件、1829个符号、27条流程（不含随后归档的图分析文件）。整批列表触及1000上限，已用4份逐文件差异复核，均无partial/truncated，合并计数一致；[摘要](evidence/gitnexus-summary.json)、[完整分组结果](evidence/gitnexus-complete-shards.json.gz)。全文搜索失效及流程发现上限仍是工具限制，不据此断言无影响 |
| ARM64正式镜像构建 | PASS，6项 | b2c70a966；所选镜像标签、arm64与revision一致，[正式构建记录](../arm64-closeout-20261117/README.md) |
| 运行文件包与升级预览 | PASS；完整离线包未完成 | 6项预加载镜像加不含镜像的运行文件包；文件/依赖校验与只读预览通过，未apply |
| 整栈功能测试 | NOT_RUN | 须确认升级84.99测试栈后执行，不能使用旧运行实例证明新代码通过 |
| 容器部署、真实页面及业务验收 | NOT_RUN | 未部署/升级/init。完整页面测试因缺登录态/运行准备失败，不能用组件mock结果替代 |
| 现场容量、并发及回退演练 | GAP | 无真实规模画像和回退演练证据，不宣称千万级性能、完整上线或回退通过 |

## 缺陷处理与保留问题

统一测试已修复本批范围内发现的：已发布模型派生草稿的权限判断、旧中间状态被误当可恢复四态、未选分支阻断节点预览、发布构建终态响应、关系图刷新重复标题、窄屏归属确认排版，以及关系意图保存后重开丢失。调整过期测试夹具以匹配真实接口；金额/日期坏值依然严格失败，没有通过降级为null/空结果来通过测试。

140个基线失败包含旧运行/发布语义、测试夹具及WebMvc依赖装配问题；本批没有将这些旧失败改成通过或静默跳过。基线比较只针对全量失败的40个类，不能称为基线全量通过。回归比对证明的是“没有新增这140项以外的失败”，不证明所有业务行为正确。

完整应用浏览器尝试 `/tmp/f3-closeout-browser-current.log` 为7项中2通过5失败；`/tmp/f3-closeout-graphs-current.log` 亦未通过。缺少有效认证状态和模型页面就绪条件，未产生真实业务验收证据。组件截图：[Chrome95桌面](evidence/chrome95-1366.png)、[Chrome95窄屏](evidence/chrome95-390.png)、[当前Chrome桌面](evidence/chrome156-1366.png)、[当前Chrome窄屏](evidence/chrome156-390.png)。

## 执行与隔离

- 前端：`pnpm exec tsc --noEmit`；`pnpm exec vitest run --maxWorkers=2 --testTimeout=15000 --exclude '**/Sprint45OpsEvidence.source-contract.test.ts' src/pages/data-modeling src/pages/ops tools/postcss/legacy-css-fallbacks.test.ts`；node:test文件另跑，未作为Vitest漏测处理；`NODE_OPTIONS=--max-old-space-size=6144 pnpm build`（默认legacy）。
- 后端使用仓库Maven入口、JUnit/Mockito及真实PostgreSQL；Testcontainers测试指定 `-Dapi.version=1.44` 以匹配本机Docker API。本轮临时禁用Ryuk，JUnit扩展负责关闭自建容器；未清理现有业务容器或数据卷。
- 自有数据库为本机 `f3-closeout-pg-20261117` / `f3_closeout`，仅绑定 `127.0.0.1:15441`；凭据存本机受限临时文件，不归档。SQL仅操作本轮schema/临时表及Testcontainers实例。
- Chrome95为官方Chromium快照919982，实际版本95.0.4638.0，来源与SHA见浏览器证据。旧Playwright附带的Chrome96/97未作为95证据。普通HTTP断言 `isSecureContext === false`，浏览器测试没有注入安全上下文或API替身。
- 其他session的F2构建与测试不计入F3结果。没有从本机未提交改动构建DTS正式镜像或交付包。

## 交付边界

源码固定范围补齐、本机验证和失败基线已分别记录；正式ARM64镜像与运行文件包已核验，完整离线包、部署、真实页面、规模与回退验证仍待完成。发布/回退限制见[发布安全计划](../../../features/F3-数据建模完善与模块解耦/assets/release-plan-20261117.md)。只有获得对应真实证据后才能关闭相关Task与G3/G4。

## 图影响复核说明

27条已发现流程包含模型工作台权限/导航、多步骤字段与码表读取；另有通用`read`/`failure`名称关联至管理操作的流程。这些通用名称边不作为业务耦合事实，实际提交没有改动管理角色/菜单/审计写入代码。索引存在名称回退和跨语言解析限制；模块边界另以源码消费者、严格契约、数据库及运行脚本验证交叉核对。聚合风险保持CRITICAL，未用分组低风险覆盖整批结论。补充归档文件本身不改变产品源码；源文件哈希见[source-sha256.json](evidence/source-sha256.json)。

## 正式入口打包契约补充

源码提交`4848f4578d54840665df86502a3a91b1ec66a12a`已推送，84.99干净工作区同步后尝试正式构建。前置31项契约中的`test_dts_build_pack_contents.sh`失败，原因是其独立fixture只复制旧启动脚本，漏带新增`run-with-plan.py`及`dts_data_run.sql`；未开始构建镜像或写部署目录。该夹具已在本机补齐，新增包内逐字节比较和缺少执行器的明确拒绝断言，单独复验通过；随后在本机执行完整31项契约全部通过（`/tmp/f3-closeout-all-contracts.log`），再提交该夹具修正。

本次仅改测试夹具，不修改Java/前端/运行器产品源码。GitNexus对该Shell文件未找到符号，impact保持UNKNOWN；文本确认调用方为`tests/run-contract-tests.sh`，正式构建入口强制运行该集合。`detect-changes --scope all`确认有变更但无对应索引符号，未将零符号解释成无影响。完整31项行为回归用于补充Shell图解析边界。

## 2026-11-17 正式构建和最终预览

所选6项镜像同SHA、运行文件包、依赖校验与只读预览已完成，现有8个相关容器未变；[记录与部署边界](../arm64-closeout-20261117/README.md)。完整离线镜像归档受磁盘预算阻止，使用正式支持的预加载镜像模式，未绕过资源预检或清理现场数据。部署、整栈及真实页面仍为NOT_RUN，平台140项基线失败仍保持FAIL。

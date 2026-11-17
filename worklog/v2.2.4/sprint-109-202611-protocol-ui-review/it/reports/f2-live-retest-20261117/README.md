# F2 三应用升级与真实链路复验

日期：2026-11-17；执行者：Codex，用户授权账号 `xiezm`。**批准的三个应用已更新到 `f59b361b38b4512edaf3b63a546c6863561e274e`，原五项 F2 缺陷的复现场景通过；新增手动选表缺陷仍未修复，不能宣布 F2/F3 完整验收通过。**

本轮为缺陷确认及关联回归：**26 项子检查 PASS、1 项 FAIL、8 项 NOT_RUN**，逐项见 [执行结果](results.json)。这些子检查不是原 [52 条主用例](../../case/README.md) 的通过统计；首轮报告及其 FAIL 结论保留，不倒改历史结果。

## 版本、授权与部署

用户明确批准使用已核验升级包更新 84.99 的 `dts-platform`、`dts-ingestion`、`dts-platform-webapp` 并继续功能复验。本轮仅操作这三个应用；未访问或部署25.38，未重跑init，未执行人工迁移，未复制代码/JAR给容器打补丁。

- 源码 SHA：`f59b361b38b4512edaf3b63a546c6863561e274e`。84.99构建目录分支 `v2.2.4`、工作区干净；fetch后快进并核对到批准的F59。其后 `4dcb9d629fa407d36b9065b36ee22a647edd8791` 仅补充文档，不是本轮运行镜像的源码标签。
- 正式包：`dts-opmanager-upgrade-20261117-185635.tar.gz`，1,043,247,435字节，SHA256 `835f9a31ce436538c8df05f48068a274e4ce279b99cda08898860b3ecc64a3e8`。构建记录见 [正式ARM64交付](../f2-remediation-20261117/arm64-delivery.md)。
- 从正式包加载并逐项校验3个镜像归档，再在 `/data/dts-stack` 执行原项目Compose：`docker-compose -p dts-stack -f docker-compose.legacy.yml up -d --no-deps --no-build dts-platform dts-ingestion dts-platform-webapp`。命令退出0；没有启动第二套DTS容器。
- 镜像名称严格匹配已提交 `imgversion.conf`、部署目录版本文件、`.env` 及实际解析后的Compose。选中服务的挂载、全部部署配置摘要及其他容器ID/启动时间均保持原状，旧镜像未清理。

| 服务 | 正式标签 | 部署后实际镜像ID | 运行结果 |
| --- | --- | --- | --- |
| dts-platform | `dts-platform:1.0.0` | `sha256:450e8cd6d185e935e5fccfdd385b47e9b114bc655b3ded2416a4f29a4b0241b3` | running / healthy |
| dts-ingestion | `dts-ingestion:1.0.0` | `sha256:145647776a7fc252b80d7adb6544a597b8c8872dfdbe2fdaa420d9377a449314` | running / healthy |
| dts-platform-webapp | `dts-platform-webapp:1.0.0` | `sha256:fc685f595e75003b96b7464d1af921bd649d92922da8007d10d05647a9b148ef` | running，未配置容器健康检查 |

三个镜像均为linux/arm64、源码标签均F59。完整身份、配置摘要与其他容器比较见 [部署前核对](evidence/deployment-preflight.json)、[实际升级](evidence/deployment-apply.json)、[复验后运行核对](evidence/runtime-final.json)。升级记录中 `UPDATED_PENDING_HEALTH` 是应用更新阶段的记录名；后续健康状态以最终核对为准。

## 执行边界与数据

使用外部 Google Chrome **156.0.8078.79**，视口1366×768，Playwright操作真实页面 `https://bi.test.yuzhicloud.com`；复用用户此前处理过证书提示的浏览器配置，没有启用忽略证书错误。仅QA子进程关闭代理；未改变系统代理。原向导完成创建/编辑/保存和首次执行确认；后续部分轮次通过同一登录浏览器调用正式执行API。没有模拟路由、模拟后端或直接插入产品元数据。驱动定位器/新标签加载超时不计为产品失败，仍按业务响应及SQL核对结果判断。

新建隔离来源 `biadmin.s109_retest_20261117.source_orders`，仅两行30元起步，之后按竞态步骤增加3/4/5号合成记录。创建任务62～66及唯一目标，见 [对象清单](evidence/test-object-index.json)。保存计划和生效不会代替显式执行；任务62首次执行前事实中的 `latestAttempt`、`lastCommittedBatch` 均null。

保留首轮任务60/61和 `s109_case` 的异常记录，未重写旧重复数据或客户数据。结构不匹配故障只改本轮新建任务63的目标字段类型，失败取证后已恢复原 `numeric(18,2)`；未停止共享服务。两个测试事务和一次仅针对自建目标表的锁均已释放，最终无本轮活动执行或遗留事务。

## 五项修复的真实确认

| 首轮问题 | 本轮实际结果 | 主要证据 |
| --- | --- | --- |
| QA-01 编辑丢增量策略，重复及遗漏迟提交 | 任务62从全量切到timestamptz / UTC / bounded_replay / id / 7200秒。保存DTO与已生效修订均保留相同策略；全量2行30，首次增量3行37，迟提交后4行42，重复仍4行42 | [已生效配置](evidence/db-admitted-policy.json)、[迟提交前快照](evidence/db-before-late-commit.log)、[迟提交后SQL](evidence/db-late-and-file-initial-sql.log)、[事务交互摘录](evidence/concurrent-transactions.txt) |
| QA-02 Excel首批结构指纹SQL报错 | 任务63，decimal(18,2)，执行226经真实Airflow/Addax成功写入2行30；未再出现text与PG char拼接错误 | [首批执行](evidence/file-initial.json)、[实际SQL](evidence/db-late-and-file-initial-sql.log) |
| QA-03 准备失败后无效自动重试 | 执行235明确FILE_TARGET_SCHEMA_MISMATCH，未生成DAG、retry_count=0、next_retry_at=null；后续观察仍无自动子执行，人工恢复后执行237/238成功 | [失败后观察](evidence/file-preparation-failure-observed.json)、[重试字段](evidence/file-preparation-no-retry.log)、[最终执行集](evidence/runtime-final.json) |
| QA-04 facts/history-sync公开入口404 | 旧任务60/61的四个请求均HTTP200、业务status200；旧失败事实未伪装成功。新任务63最新失败235与已提交成功233同时存在，并在页面正确分开显示 | [四个公开请求](evidence/existing-task-fact-routes.json)、[失败与旧成功批次](evidence/latest-failed-keeps-committed-batch.png) |
| QA-06 公式文本误作值 | 同一已提交公式样本预览amount=30，执行231成功落库1行30，保留Sheet=Data、原行号2和文件摘要；页面说明只读取保存的缓存、不重新计算 | [缓存预览](evidence/formula-cached-preview.png)、[公式落库SQL](evidence/file-v3-formula-and-db-next-sql.log) |

QA-03本轮结构不匹配仍归类为 `RUNTIME_ERROR`，但没有安排自动重试。这里确认的是“未派发的准备失败不做失败表重试”；没有据此宣称所有永久DDL分类和所有已派发重试故障矩阵都已验证。

数据库上界另做实际时序验证：执行230冻结上界为01:00Z后，保持本轮自建目标表锁，插入并提交02:00Z的id5，再释放锁；本轮仍4行42，下一轮232才5行47。[冻结记录](evidence/db-freeze-before-new-row.log)、[新增行提交](evidence/db-new-row-after-freeze.log)、[本轮目标](evidence/db-freeze-and-file-v2-sql.log)、[下一轮目标](evidence/file-v3-formula-and-db-next-sql.log)。这验证普通水位回看，未验证物理删除捕获或CDC。

## 离线文件关联回归

| 操作 | 独立业务预期 | 实际对账 |
| --- | --- | --- |
| v1首次导入226 | A10+B20=30 | 2行30 |
| 同任务替换v2，执行229 | A10+B25=35 | 2行35 |
| 同任务替换v3，执行233 | 仅A10；原B消失 | 1行10 |
| v3之后追加E5/F7，执行237 | 原A保留，合计22 | 3行22 |
| 同一已登记文件再次执行238 | 保留3行22，不累计重复 | 3行22 |
| multi-sheet选择2026-11，执行234 | 仅C40+D50 | 2行90；Sheet与原行号2/3正确 |
| empty.xlsx，执行236 | 正常零行成功提交 | 0行；事实有非null成功批次、提交行数0 |
| truncated-input.xlsx | 解析失败，无成功数据 | HTTP200 / 业务status400 / data=null |

数据期望来自已提交合成样本，不从执行器产出反推。[最终五目标对账](evidence/final-data-controls.json)、[追加及零行SQL](evidence/file-append-and-empty-sql.log)、[重复追加SQL](evidence/file-append-repeat-sql.log)、[多Sheet行号](evidence/file-failure-and-sheet-sql.log)、[损坏文件响应](evidence/truncated-file-rejected.json)。

追加237与238是**两个不同执行/批次**，说明该已登记文件再次运行的行为幂等；不是响应丢失后的同执行重放，也不是重新上传相同内容后新建申请的策略验证。此轮追加前置为v3的10元，所以预期22元；不冒充原用例v1的30元前置及42元断言。共享目标隔离、按完整业务范围替换及其他任务保护仍待测。

## 新发现 QA-07：数据库手动选表无法保持选择

严重程度：较高，影响数据库向导的手动选表分支。首次建任务62时发现，随后使用全新、未保存的向导独立复现：选择数仓连接，Schema=`s109_retest_20261117`、筛选=`source_orders`，发现唯一来源表，切换“手动选择”。点击复选框/标签或键盘Space后，复选框仍未选中；点击下一步仍停留步骤2，未出现字段校验说明。

预期：勾选后状态保持，可进入落地策略。实际：[第二次复现截图](evidence/manual-selection-second-reproduction.png)、[下一步后截图](evidence/manual-selection-after-next.png)、[状态记录](evidence/manual-selection-observation.json)。本轮主链使用“全部表”配合精确Schema/表名筛选继续，保存后核对仅绑定该一张合成表；该替代操作不关闭手动选择缺陷。

只读源码定位线索：`DatabaseAccessStep.tsx`用 `Form.useWatch("selectedTables", form)`控制selectedRowKeys，但此字段在该组件没有对应Form.Item注册。是否需要preserve监听或字段注册，应在本机补行为测试后确定，**本轮未改业务源码、未制作新补丁或再次更新镜像**。未保存的复现向导已离开，没有新增产品任务。

## 未覆盖范围与阶段结论

- API分页、失败页保留旧批次和并发发布本轮未执行；此前隔离HTTP源受现行私网URL治理限制，不绕过SSRF策略、不使用无依据放行。
- F3原模型“业务定义”页签QA-05未修复、未在本轮重新验收。模型发布/结构/计算/质量解耦及F2与F3联合作业不在这27项已执行检查内。
- 非UTC时区/补数/删除协议、取消竞态、跨库崩溃恢复、共享目标/业务范围替换、同执行响应丢失重放、重新上传重复申请、XLS/CSV编码和大文件容量未验证。
- 当前真实页面使用Chrome156。此前Chrome95检查采用本机构建前端及受控只读API样本，不能当作本次真实后端全流程的Chrome95验收。
- 本轮公开查询正常响应已验证；上游403/503/超时及越权用户的真实错误透传矩阵仍未执行。

| 阶段 | 状态 | 依据 |
| --- | --- | --- |
| 源码/开发测试 | 修复已完成，沿用先前181项聚焦结果；本轮未重新跑全仓测试 | [修复报告](../f2-remediation-20261117/README.md)明确了136后端+45前端及其他会话测试编译阻断 |
| 正式ARM64构建/交付 | 已核验 | 同一F59源码、三个正式镜像、包校验和 |
| 三应用部署 | 已完成 | 原Compose、实际镜像ID/标签/源码SHA、健康及配置/其他容器核对 |
| 真实功能复验 | 五项原缺陷复现场景通过，关联回归部分通过；新增QA-07失败 | 26 PASS / 1 FAIL / 8 NOT_RUN子检查，不是52主例全通过 |

最终保留任务62～66、隔离来源及目标，均手动调度；不自动删除测试或客户数据。外部Chrome保持已登录任务63详情，供人工复核。密码、Cookie、令牌、完整含凭据连接配置及作业JSON不纳入报告。

文档修改前已执行GitNexus影响分析：报告索引和新报告均UNKNOWN；已用文本核对新路径无既有入站链接，保留原报告与链接，仅添加报告和索引项，不把无图边解释为低风险。索引刷新完成，但BM25构建失败及部分流程索引上限有明确警告，详见 [索引记录](evidence/graph-index-refresh.txt)。提交前完整差异图分析和文档校验另记于 [归档校验](validation.json)。

文件完整性见 [SHA256SUMS](SHA256SUMS)。

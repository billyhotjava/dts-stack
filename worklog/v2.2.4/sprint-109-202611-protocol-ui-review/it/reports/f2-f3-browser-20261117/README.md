# F2/F3 真实环境验证报告

日期：2026-11-17；执行者：Codex，使用用户授权的 `xiezm` 账号。结论：**本轮验证未通过，不能宣布 F2/F3 完成验收。** 已复现数据库增量重复/丢数、文件执行失败、事实入口404和模型创建界面阻断。

这是首轮真实环境验证记录。52条完整主用例：**PASS 0、FAIL 5、BLOCKED 35、NOT_RUN 12**；另有14项已执行子检查通过、8项失败、2项受阻。通过的子检查包含数据库全量、定义发布/撤回/幂等/冲突和原值解析，不据此关闭包含更多变体的主用例。逐例执行与剩余范围见 [52条结果](case-results.md) 和 [机器记录](case-results.json)。

## 受测环境与证据边界

- 外部 Google Chrome **156.0.8078.79**，Playwright 控制，桌面视口1366×768；仅当前QA子进程取消代理。证书提示由用户亲自处理，随后通过正常表单登录；没有配置忽略证书校验。密码、登录令牌和Cookie未存入报告。
- 入口 `https://bi.test.yuzhicloud.com`，运行在84.99的正式部署目录 `/data/dts-stack`。25.38本轮未访问。测试仅操作 `S109_CASE_20261117` 名下新对象、合成来源及目标；没有清理客户数据。
- 开始时平台前端、平台后端、接入和Airflow均标记 **`bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4`**。测试期间前端被本会话以外的发布更新为 **`225832c192036c31083d4588d70428c14bb5b4b1`**，启动时间16:37:21；后端和接入始终bd0。**不能将整轮报告标为单一SHA验收通过。** [前后容器记录](evidence/s109-browser-readiness.json)、[最终记录](evidence/runtime-identity-final.json)、[浏览器资源地址](evidence/browser-asset-identity.json)保留完整镜像ID和时间。
- 两个前端提交间生产改动位于服务令牌/外部应用页面，未包含接入向导与模型工作台，见 [生产前端差异路径](evidence/frontend-product-diff.txt)。这支持保留本轮F2/F3观察，但不能替代统一正式交付包的一致性复验。
- 84.99源码为获取已提交合成测试源而快进到 **`e1ce50aad2a826bf96d1a4feef72686dc5a6572a`**，最终工作区干净；其生产源码/构建/版本配置与bd0相同，见 [同步记录](evidence/s109-fixture-sync.json)。本会话没有构建或升级镜像、重启服务、重跑init或迁移。

| 服务 | 最终提交 | 最终镜像ID |
| --- | --- | --- |
| dts-platform-webapp | 225832c19 | `sha256:7381478561fca10d9f9b376bb63a7629deb4f8efdae20588cb0c88dc3e5b9282` |
| dts-platform | bd0ade128 | `sha256:2a9e524caa922dd260bee2dea307a81f7bd8f5a31da53dfa90d82e3096bc335d` |
| dts-ingestion | bd0ade128 | `sha256:18461b6a8c4bcfc14d32944c9004d8d3499d997a1b7614d101004b2ba1086b37` |
| Airflow | bd0ade128 | `sha256:cc893fd406cffb07d5f6675225a0d5b35311a5d6b81842469ec4ee930d119ac6` |

## 已完成的正常链路

**数据库独立接入全量成功。** 从原数据库接入向导创建任务61，选择 `s109_case.source_orders`，独立维护目标 `public.s109_case_db_mwkhsjhn_source_orders`，不绑定模型、不发布模型定义。执行221经实际Airflow/Addax链路读取并写入2行，目标SQL为A=10、B=20、金额30.00。DAG为 `ingestion_revision_1_execution_221_task_61`，批次为 `batch-task-61-49f455dc82c3411397ec7ecd93ba84db`。[执行记录](evidence/db-task61-execution.json)、[落库对账](evidence/s109-db-full-result.log)。关联模型草稿后的维护方检查仍未执行，因此DC-02全例受阻。

**定义生命周期的正常分支独立成功。** 新建模型界面受阻后，使用同一登录会话调用正式API准备模型 `5f0c3f53-b5d4-4045-8a12-b564178aa1da`，保存r2的两个字段；随后回到原工作台通过界面发布和撤回r2。重复发布命令同键重放返回同一命令ID和 `replayed=true`，错误checksum返回409；保存r3草稿后r2仍已发布，旧ETag保存返回409。[发布事实](evidence/definition-published-fact.json)、[撤回](evidence/definition-withdrawal.json)、[幂等及过期校验](evidence/definition-idempotence-and-stale.json)、[草稿与冲突](evidence/definition-new-draft-and-conflict.json)。API准备不计为模型创建UI成功。

按该模型UUID限定查询24张关联表：发布前后只有定义事件变化；最终定义事件3条、定义修订3条，其他22张关联表均0，包括物理目标、构建等待、执行绑定、实现、dbt产物和模型运行。最终观察距首次发布约50分钟，未看到隐式建表或计算。[发布前](evidence/s109-model-before-publication.log)、[发布后](evidence/s109-model-after-publication.log)、[最终快照](evidence/model-counts-final.log)。没有注入质量/目录故障，也没有完整外部调用审计及轮询参数，故DC-03完整故障矩阵仍为BLOCKED。

**文件解析部分通过。** 原界面上传和解析成功；`cleaning-good.xlsx`的5行保留 `000123` 和金额原文，空文件解析0行，多Sheet响应发现2张Sheet。截断文件明确失败：HTTP200、业务status400、`文件上传失败`、data=null。[解析结果](evidence/parse-fixtures.json)、[损坏文件复核](evidence/parser-truncated-result.json)。首次解析脚本仅判断HTTP状态而错误等待成功提示，造成驱动超时；已用业务status复核，不将这个自动化超时登记为产品缺陷。以上没有证明ODS成功提交或F3清洗执行。

## 缺陷与能力缺口

严重程度表示本轮业务影响，不代替团队排期决策。

### QA-01 严重：增量配置丢失，成功运行仍重复并漏掉同水位迟提交

关联：S109-F2-01、E2E-02。前置是任务61全量2行金额30。通过编辑向导填写：`updated_at` / timestamptz / UTC、**回看并按主键更新**、主键id、回看7200秒、勾选源契约，初始水位 `2026-09-30T23:59:59Z`，保存。[保存前截图](evidence/db-bounded-replay-config.png)。

1. 保存后的GET任务只返回增量类型、初始水位和列名；缺少回看策略、主键、回看秒数、契约确认和源时区，目标writeMode仍为insert。[实际保存配置](evidence/db-task61-saved-incremental-config.json)。
2. 会话A插入id3/金额5/01:00Z但不提交，会话B插入id4/金额7/同01:00Z并提交。执行222返回成功、读写3行；实际目标5行、金额**67.00**，id1/2各两行，预期应为3行37.00。
3. 提交会话A后再次执行223，返回成功、读写0行。实际源4行金额42，目标仍5行67，缺id3。执行快照显示222采用严格 `>` 下界，223的where为 `1=0`，没有应用界面声明的回看策略。

[最终执行记录](evidence/final-executions.json)、[冻结快照](evidence/db-frozen-watermark-snapshots.log)、[源/目标逐行SQL](evidence/db-source-and-target-after-late-commit.log)。这不是仅凭页面状态推测：数据库对账已确认重复与遗漏。当前UTC配置被丢弃，但本轮没有完成独立时区矩阵，不另行断言时区算法错误。

### QA-02 严重：离线文件准备失败，无法完成首批落地

关联：S109-F2-08～10、DC-20、E2E-01。任务60 `S109_CASE_20261117_file_v1`，上传 `period-2026-10-v1.xlsx`，选择新建独立贴源目标、替换本任务，amount设置decimal(18,2)，保存后显式执行。

执行217失败：`自动建表失败: ERROR: operator is not unique: text || "char"`。目标 `public.s109_case_file_mwkg4k4m` 已建但0行，尚未派发Airflow，预期2行金额30。`ManagedFileTargetBinding` 的结构指纹SQL拼接 `pg_attribute.attidentity/attgenerated` 是应优先检查的代码位置；此处是根据错误和SQL的定位线索，本轮未修改修复。[执行错误](evidence/file-task60-execution.json)、[目标结构与0行](evidence/s109-file-target-readonly.log)。

### QA-03 较高：准备失败后自动重试范围错误

关联：QA-02、F2恢复。217之后自动产生218、219、220，均报“缺少原执行的表级结果，无法确定失败范围，请选择整批重跑”，未恢复原错误。准备阶段本就没有可用表级结果，自动失败范围重试因此连续无效。未人工点击这些重试。[最终四次执行](evidence/final-executions.json)。需复核准备失败是否具备自动重试资格与整批恢复语义。

### QA-04 较高：接入事实与同步状态的公开入口404

关联：S109-DC-14、DC-13/17。打开任务60/61详情，数据状态区显示 `No static resource api/ingestion/tasks/<id>/facts.`；浏览器GET这两个任务的 `/facts`、`/history-sync` 均404。正常任务GET和执行历史GET可用，不能用旧历史列表回退代替新事实契约。[事实响应](evidence/task-61-facts.json)、[历史同步响应](evidence/task-61-history-sync.json)。只读源码核对中，平台 `IngestionTaskProxyResource` 未找到对应代理映射；是否同时缺少其他鉴权/转发契约须在修复时检查。

### QA-05 较高：原建模工作台不能切到业务定义

关联：S109-DC-01及后续F3界面前置。规划部→新建模型→新建贴源表→点击“业务定义”，URL已转definition，按钮选中态改变，但内容仍为字段表，没有模型名输入。新会话中重现，等待及重新进入仍相同。[截图](evidence/model-business-tab-reproduced.png)、[页面文本](evidence/model-business-tab-reproduced.txt)。这不是readonly下拉框、定位器误点或驱动超时；后者仅算自动化调整。

### QA-06 中等/能力缺口：公式缓存策略无法按用例执行

关联：S109-F2-11。`formula-input.xlsx`已有缓存30，预览amount却显示 `SUM(E2:F2)`；未找到声明的“读取公式缓存值”策略或明确不支持提示。[预览截图](evidence/parse-formula-input.xlsx.png)、[解析记录](evidence/parse-fixtures.json)。本轮未落库，因此不能宣称已造成金额错误；需要明确公式支持契约后修复或给出可执行的不支持提示，再核对原文/缓存的区分。

## 环境阻断与未执行范围

API使用已提交合成服务，在84.99 Docker网桥 `192.168.32.1:18091` 临时运行。独立HTTP API数据源 `S109_CASE_20261117_API_SOURCE` 开启仅该测试连接的HTTP许可，测试 `/normal` 时返回 `API_RUNTIME_BLOCKED_URL` / “API host 解析到非公网单播地址”。安全限制正常拦截了测试源，**这不构成分页功能失败或通过**。[实际响应](evidence/api-source-preview.json)。没有修改URL治理、放开网络或对外暴露临时服务。响应建议却要求调整并发/窗口，与URL错误不符，可另行改善提示。

完整F3清洗、确定去重、多步骤、节点预览、结构部署、任务启停、取消恢复与模型加工尚未完成真实验证；目录/质量/血缘故障注入、其他账号权限、Chrome95、390宽度、千万级容量、历史库重复升级、离线包恢复与回滚均未执行。本轮没有拿既有静态Demo、源码单测或早期构建PASS替代这些结果。MQ/JSON文件/日志仍按用户指令延后。

建议修复顺序：先恢复事实代理与模型界面入口，修复文件结构指纹和重试，再修复增量配置端到端保存/消费；在统一正式版本上先复现并通过这些原步骤，然后继续52条剩余场景。API需要符合既有URL治理的可达合成源。

## 保留对象与清理状态

| 本轮对象 | 最终状态 |
| --- | --- |
| 任务60与 `public.s109_case_file_mwkg4k4m` | 4次执行均失败，目标0行，保留错误现场 |
| 任务61与 `public.s109_case_db_mwkhsjhn_source_orders` | 全量成功、两次增量显示成功；目标5行67，含重复，缺id3；手动调度 |
| `biadmin.s109_case` 合成schema | 源id1～4，4行42；权限仅为测试读取既有角色增加此schema的USAGE/SELECT |
| 测试模型 `5f0c3f53-b5d4-4045-8a12-b564178aa1da` | 草稿r3、已发布r2，无物理部署/模型运行 |
| API测试数据源 `d5df4b5f-4b08-488c-99c1-52cad7dbd0e3` | 保留，未创建API任务；地址指向已停止的临时服务 |
| 临时HTTP源 | 已停止；没有遗留监听进程或新增容器 |
| 迟提交psql会话 | 已COMMIT并退出，无遗留事务 |
| 最终执行 | 任务60均failed、61均success，没有本轮仍运行/排队的执行 |
| 外部Chrome | 保留已登录窗口，便于人工复核；浏览器配置在/tmp，不进入Git |

## 文档交付与后续复验

`features/it` 的219个文件已合并至Sprint根级 `it`：217个相同副本去重，2个旧README按原字节归档，根级当前文件不覆盖；见 [合并报告与逐文件摘要](../features-it-merge-20261117/README.md)。历史报告结论保持原样。

本轮仅新增报告/证据并删除重复测试目录。源码/单测、正式构建/交付包、容器部署、真实页面验收分开记录：本轮执行了最后一项的部分场景和只读运行核对，**没有重新构建或交付、没有实施部署，也没有完成全量产品测试**。原用例文件中的NOT_RUN是设计时基线，最新执行结果以本报告为准。

提交前已执行GitNexus `detect_changes(scope=all)`：全工作区80个变更符号、173条受影响流程，风险CRITICAL；80个符号均来自其他会话代码。本次只提交报告与重复IT目录删除，不将该结果宣称为全仓代码审查通过。[分析摘要](evidence/graph-change-analysis.json)保留这一风险；其他会话源码改动不纳入本提交。

暂存区另外执行图分析：318个报告/重复目录文件，风险LOW，索引符号0；不据此推断旧文件无人使用，删除依据仍为逐文件摘要和入站链接核验。新写MD/JSON的差异格式检查通过；页面innerText和psql原始快照保留尾部空白，完整差异检查中的相应空白提示未通过改写证据消除。

所有本轮归档文件的摘要见 [SHA256SUMS](SHA256SUMS)，报告结构/合并复核见 [validation.json](validation.json)。

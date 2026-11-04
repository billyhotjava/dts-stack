# 2026-11-04 S10DC 开放 Bug：根因、修复及手工构建说明

## 范围与结论

通过外部 Chrome 登录 Jira，读取 S10DC 当前开放的缺陷及截图，排除已关闭但未填写解决结果的旧票和需求类型。共复核 15 张 Bug；S10DC-61 按用户本轮要求暂不处理。每票根因或证据不足之处已通过页面提交备注，并核验保存结果；192、217 又补充了页面复核和用户确认的规则。未更改 Jira 状态。

本轮新增修复 11 项，另 3 项已有对应修复，避免重复改动。源码工作目录为远程鲲鹏 `/opt/prod/s10/v2.2.3`、分支 `v2.2.3`；测试基线为 `f5df35b3a0234e975f78bc3d32da9f5481704fd4` 加本轮冻结修改。另一会话已提交的审计修复及用户未跟踪的手册保留。

| 票据 | 已确认原因与本轮处理 |
| --- | --- |
| [192](https://jira.yuzhicloud.com/browse/S10DC-192) | 当前 xiezm 页面刷新后可见 6 屏，未复现原来的“总计 0”。另确认加载失败后重试成功不清除旧 error；补成功分支清错及真实页面状态回归，不放宽权限。 |
| [194](https://jira.yuzhicloud.com/browse/S10DC-194) | 原因是 ODS 技术字符串列已有容量更宽却被严格相等检查拒绝，后续模型为连带跳过。已有 f0b05c9de 修复，不重复改宏；原包页面复验仍需执行。 |
| [207](https://jira.yuzhicloud.com/browse/S10DC-207) | 柱图明确选择“全部显示”后仍自动采样及隐藏重叠标签。仅该选项关闭这些隐藏行为，自动、首系列、不显示及显式间隔保持。 |
| [209](https://jira.yuzhicloud.com/browse/S10DC-209) | 画布 pointerdown 抢走列宽手柄的 mousedown。仅隔离手柄 pointerdown，保留列宽、缩放修正及持久化，普通组件移动保持。 |
| [210](https://jira.yuzhicloud.com/browse/S10DC-210) | 设备风险屏按 root_task_no 筛选，月表没有 device_no。改项目编码 device_no 的选项及消费查询；月趋势从现有明细按月聚合，不改数仓月表粒度。 |
| [211](https://jira.yuzhicloud.com/browse/S10DC-211) | 科研经费源为元，STG 提前限制两位且展示误用万元；科学计数法也被错误清洗/转浮点。内部使用精确 numeric 保留元，科研屏聚合后只换算一次万元并保留两位。 |
| [212](https://jira.yuzhicloud.com/browse/S10DC-212) | 预算两金额仍 numeric(18,2)。改 numeric(22,6)，保留原十六位整数容量；预算现有万元单位保持，不套用科研经费换算。 |
| [213](https://jira.yuzhicloud.com/browse/S10DC-213) | 财务预算屏 fb-detail-table 未配置采购名称且仍显示执行率。增加 budget_content，将该明细列替换为 book_cost 账面成本（万），其他执行率图表保持。 |
| [214](https://jira.yuzhicloud.com/browse/S10DC-214) | 个人辅助余额明细明确配置了借方/贷方列。仅去掉该表展示及对应输出，保留内部计算、抵扣说明和其他借贷统计。 |
| [215](https://jira.yuzhicloud.com/browse/S10DC-215) | 甘特弹窗设备模式文案硬编码错误。仅设备分支改“逾期时间”“逾期与延期”，普通项目及日期计算保持。 |
| [217](https://jira.yuzhicloud.com/browse/S10DC-217) | 原升级保留 catalog_domain，且新建模候选未排除归档域。按用户规则，使用明确 06patch 源 UUID 清单归档旧域；ACTIVE 才可用于新规划/模型/维度，历史读取保留。 |
| [218](https://jira.yuzhicloud.com/browse/S10DC-218)、[219](https://jira.yuzhicloud.com/browse/S10DC-219) | authorization_date 被误认作认证头。已有 b5984fc94 和 dbba48f7b 修复字段、快照、上传和就绪证明；本次复核并备注。218 的已存在模型表应选择“已有模型表”。 |
| [220](https://jira.yuzhicloud.com/browse/S10DC-220) | 加密配置失败退回掩码密码，403 又被视为 DAG 未就绪。取消这一降级，保留明确配置失败；401/403 立即明确失败，404 才等待。初始化不覆盖坏配置，页面和相关任务日志只输出固定安全句，内部 cause 保留。 |
| [61](https://jira.yuzhicloud.com/browse/S10DC-61) | 用户已要求本轮忽略；不更改表/行/列权限规则。 |

## 财务模型的正式来源

原正式 builder 从旧 ZIP 解包，直接改 `03-modeling/finance/dbt` 快照会在下次构建回退；该目录还被声明为已交付 ZIP 的逐字节快照，不能假更新。

本轮在 `03-modeling/finance/source-patches/` 提供明确 7 项源文件，正式 builder 按固定名单读取并在证据中记录路径及 SHA256。不覆盖历史 ZIP、旧构建证据或 `03-modeling/finance/dbt` 快照。

平台保留的 `parse_numeric_safe` 必须与平台版本一致，因此新修复使用财务专用 `fin_parse_numeric_safe`，仅科研/预算两条加工链调用；个人、合同及平台全局宏保持。回归实际执行了平台保留宏校验，避免“数值测试通过但正式入口拒绝”。

finance 正式构建入口同时修正为读取当前仓库 `imgversion.conf` 的 IMAGE_DBT、IMAGE_POSTGRES，按精确标签锁定实际 linux/arm64 镜像 ID；全程使用同一 ID 并记录 tag/ID，不再继承旧的无标签固定 ID。保留 dbt 1.10.22 检查；没有环境变量覆盖、重打标签或生成新镜像。

四份正式大屏 JSON 已改并同步校验信息。来源记录保留原 06patch commit/hash，明确追加 v2.2.3 补丁及结果 hash；未伪称仍与旧来源逐字相同。另仅修正已存在校验文件中三条滞后的规划文件 hash，规划源文件未改。

## 217 升级与回退边界

新增 `upgrade/v3/upgrade-all.sh --legacy-domain-ids FILE`，沿既有检查、备份、恢复和启动流程使用。FILE.meta 为数据，不执行其中内容；限定 source_version、source_evidence、source_evidence_sha256、ids_sha256。来源文件、私有副本及运行输入均绑定校验，缺来源或漂移时在停机前拒绝；真实空清单正常无需归档。状态、恢复、回滚及仅主机检查保留原适用行为。

检查阶段只读列出旧 UUID 及引用。平台完成正式生命周期迁移并健康后，归档仅作用于集合内 ACTIVE 旧域。新域、parent_id、指标/集市/资产外键不删除或重写。归档前行留存于受控证据中，重复执行不覆盖原证据。历史管理读取保持，新建模、维度及工作台候选只用 ACTIVE；新子域即使位于归档父域下也保留真实上级，不提升为根。

哈希只能核验文件完整性，不能自行证明文件来自 06patch；操作者必须核对原库/冷备及完整 UUID 清单。不能从升级后的目标库全量猜测旧域，也不能按名称或创建时间清理。

本轮没有对现场运行库执行归档。已验证隔离库的归档和幂等性；整套现场升级/冷备恢复未演练，不能写成发布回滚已经验收。实际使用沿正式升级计划审查和冷备回退流程，不从开发目录向部署目录临时覆盖脚本。

## 验证结果

| 层次 | 结果 |
| --- | --- |
| ingestion 配置读取、初始化、Airflow、失败消息及 ODS 导出 | 32 项通过，0 失败/错误/跳过；RED 32 项有 9 项业务失败 |
| platform 归档域写入限制 | 4 项通过，0 失败/错误/跳过；RED 原有 4 项中新增 1 项失败 |
| 关联前端 | 最终 11 个 Vitest 文件、133 项通过；含页面重试、图表、列宽、甘特、4 屏内容、候选域及旧工作台行为 |
| 前端类型与格式 | tsc --noEmit 通过；新测试及受改小服务的定向 Biome 通过，git diff --check 通过 |
| 财务真实加工 | 当前正式 DBT 工具镜像 + 独立 PostgreSQL：11 模型成功，80 项金额/精度/平台宏校验通过；旧源码 RED 为 79 项中 52 项失败 |
| 模型输入与工具选择 | ODS 来源对齐 2 项通过；镜像选择入口 fake-Docker 单元测试 3 项通过，不调用真实构建 |
| 升级 Shell | 最终 upgrade-all 47、来源证据 12、步骤 18 项全部通过；使用真实文件、假部署操作 |
| 升级真实 PG | 独立容器/临时 dts_rehearsal 库验证无生命周期列时只读预览、模拟迁移后归档、旧/新 ID、父关系、三类 FK、before 行、空清单、幂等及缺迁移拒绝，全部通过 |
| 内容一致性 | 18 屏来源校验、check_content --origins、完整 CONTENT-SHA256SUMS、财务 4 项 SHA、既有 manage.py check 均通过；旧 modelPackages 声明保持 |
| 浏览器 | 外部 Chrome 156.0.8078.79、xiezm 页面正常显示 6 屏；仅本页阻断首次列表读取后恢复并点击重试，真实复现“数据返回/总计6但旧错误仍显示”，结束已解除阻断并刷新恢复 |

验证边界：未宣称全量仓库测试通过。已存在的 DataV source-contract 正则仍按旧函数参数匹配，在 HEAD 和工作区均失败；未改此无关基线。Chrome 95 完成源码兼容检查，真实浏览器为 Chrome 156；不能把当前旧镜像的故障复现当成修复版页面已验收。

真实数据库测试仅用独立容器、隔离数据库和本轮夹具，没有连接运行数据库。未直接调用业务 API 做验收。正式镜像构建、交付包、部署、新版本真实页面验收分别未执行。

原始证据在远程：
- `/var/tmp/s10dc-openbugs-final-20261104/`：最终前端、类型、升级 Shell、源码 SHA256。
- `/var/tmp/s10dc-220-20261104/`：接入 RED/GREEN。
- `/var/tmp/s10dc-217-20261104/`：域 Java/Shell/PG、影响分析及首次只读 TEMP 表错误到数组输入修正的证据。
- `/var/tmp/s10dc-211-212-numeric-green-final/`：真实财务 80 项结果和 dbt 日志。
- `/var/tmp/s10dc-211-212-finance-images-*.log`、`/var/tmp/s10dc-211-212-ods-source-alignment.log`：构建输入验证。
- `/var/tmp/s10dc-207-215-analysis/`：各前端 RED/GREEN、内容校验及 Chrome95 源码检查。
- 本机 `/tmp/s10dc-open-bugs-20261104/`：Jira 原文、截图、备注保存回执和浏览器证据；不含登录凭据。

## 影响分析与提交范围

每个受改符号已运行 GitNexus upstream impact。索引有陈旧/重复及错配定义，返回 UNKNOWN，不能当作 LOW；通用图表/画布、域写入/候选及升级流程按手工调用链保守评估 HIGH，已向用户提示。没有对运行环境再次施加索引重建压力。

提交前对精确暂存范围运行 detect_changes，结果保留在 `/var/tmp/s10dc-openbugs-final-20261104/gitnexus-detect-staged.log`。旧图谱的计数及无关流程不作为准确范围；以冻结文件 SHA、独立交叉审查和上述行为回归补证。用户的 `worklog/v2.2.3/s10/20261103/` 手册不纳入本次提交。

## 用户手工构建与后续验收

应用改动涉及 `dts-ingestion`、`dts-platform`、`dts-platform-webapp`。按同一提交和正式 `imgversion.conf` 构建、记录镜像 ID/SHA，再沿部署目录正式流程发布；本轮未构建或重建容器。

金额模型和大屏配置保存在业务内容中，重建应用镜像不会自动替换已经导入或保存的实例。需要正式构建新的财务模型内容、重新导入/更新模型，以及更新这四份大屏配置后复测。

在已提交、干净的 v2.2.3 同一 SHA、JDK 21 环境，财务正式模型入口为：

```bash
cd /opt/prod/s10/v2.2.3/source
./mvnw -pl dts-ingestion -am -Dtest=FileOdsContractTest -Dsurefire.failIfNoSpecifiedTests=false test
cd ..
PYTHONDONTWRITEBYTECODE=1 python3 worklog/v2.2.3/s10/_tools/datagovernance/generators/build_other_domain_packages.py \
  --domain finance \
  --package-date "$(date +%Y%m%d)" \
  --evidence-dir "/var/tmp/finance-model-$(date +%Y%m%d-%H%M%S)"
```

两步间不要 clean target 或更换 SHA；第一步生成当前源码的文件落表契约，第二步严格核验同 SHA/sourceHashes。工具镜像须已按正式配置存在，不依赖临时补装。以上仅为交接命令，本轮未运行正式构建、未生成新 ZIP。

217 另须用真实 06patch 来源清单生成并核对正式升级计划；本轮未清理现场域。发布后通过外部 Chrome 验证原票步骤，重点为专利接入与整批执行、全部数字标签、缩放下列宽拖拽、全部项目编码筛选控件、金额聚合和单位、两种甘特模式、归档域不可新选及正常历史查看。


## 并发增量 62a52eb53 的审查与分类补修

本报告主体修复已在 64594200c 提交并推送。随后另一会话追加 62a52eb53：归档模型不再永久占用已经删除或重建为另一物理对象的表名。本轮 56 份已验证文件的内容未变化。

补充只读审查确认：活动模型及归档模型登记的原 OID 仍受保护，JDBC/平台查询失败不放行；新建模式的已有表冲突、显式重建确认继续生效。归档后的新物理对象可复用名字，是该增量的明确规则，不据此前的快速概括将其误判为漏洞。另一会话的 26 项定向测试为 0 失败/错误/跳过，8 个源码/测试文件与提交字节一致；测试基线为 f5df35b3a 加补丁，不冒称最终 HEAD 全量测试。

另确认并修复分类器 P2：对整段消息匹配 `_unavailable`，会把 `public.ods_unavailable_test` 之类合法目标名当作临时故障。现在提取首个完整 MODEL_INGESTION 错误码，仅真实 TARGET_POLICY_UNAVAILABLE、TARGET_VALIDATOR_UNAVAILABLE 作为运行错误；目标/字段名不再覆盖主错误。保持已有 API_RUNTIME 及其余分类顺序，不修改目标表保护或重试配置。默认重试类别不包含 MODEL_TARGET_ERROR。

本次小补修只改分类器、对应测试及本说明。修改前已告知 classify 的 CRITICAL 图谱结果及陈旧/截断限制；新增符号亦已 impact。新增用例 RED：8 项中 2 项业务失败；修复后在主开发目录正式 Maven 入口运行接入相关 47 项，全部通过，0 错误/跳过。与此前平台域校验 4 项合计，相关后端验证为 51 项；前端、金额、升级结果没有重复累计。

增量根因已补到 [S10DC-218](https://jira.yuzhicloud.com/browse/S10DC-218#comment-11431)，明确与原授权日误判分开。证据位于远程 `/var/tmp/s10dc-62a-review/`。62a52eb53 的已构建快照与开发源码文件独立，本补丁没有混入那次构建；需要以后续最终补丁提交重新走正式构建，本轮仍未构建或部署。

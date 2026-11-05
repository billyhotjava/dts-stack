# 2026-11-05 S10DC 开放缺陷复核与手工构建清单

## 范围和结果

通过外部 Chrome 登录 Jira，按编号从新到旧读取当前 21 张开放缺陷的描述、最新备注和附件。S10DC-61 按此前要求忽略；S10DC-221 本轮再次经用户确认由其他 session 解决，不重复修改。需求类型和已关闭票据未计入。

本轮新增修复 S10DC-225、224、223、222。其余票据对照已有修复及当前证据复核，未为了消除保护提示而放宽类型、归属或权限校验。根因先写 Jira，再修改；结果另补备注，未改变问题状态。

唯一源码工作目录：远程鲲鹏 116.204.84.99 的 /opt/prod/s10/v2.2.3，分支 v2.2.3；基线 fb8c655e228c0e1204ff74e879c4fa625911985d。本轮源文件由根代理和两轮独立交叉审查核对。用户最新指定自行手动构建、部署，本轮不生成交付包、不构建镜像、不变更部署容器。

## 逐票复核

| 票据 | 原因与处理 |
| --- | --- |
| [226](https://jira.yuzhicloud.com/browse/S10DC-226) | 原图是 ODS 构建前计划阻断，包含默认值、业务字段类型、归属和数据就绪四类原因。旧技术列默认值兼容已由 95f089c6c 修复，当前平台与运行宏一致。现表 seq_no 为 varchar(500)、OID 与有效 PUBLISHED 模型一致，不应由新模型强占。另只读核对接入 #28：失败执行 #53/r2 的字段是 double；现场改为 string 后，#54/r4 于 11-05 10:47:09 +08 成功读取、写入各 100 行。本轮未触发这些执行，未重复改校验；不能从现表猜原截图的旧类型。 |
| [225](https://jira.yuzhicloud.com/browse/S10DC-225) | 人员的主数据 mdmEnabled 与登录 enabled 不同；组织状态 0 也被部分入口遗漏。统一候选新增 availableOnly，业务选择只用可用数据。合法空结果不回退旧目录或当前部门；不可用父部门仅作 disabled 结构节点，保留可用子部门的真实上级。历史绑定、管理员维护及身份解析保留完整读取；历史 owner 标签 disabled 回显，不能重新成为新候选。治理候选 API、大屏分享旁路一并覆盖。 |
| [224](https://jira.yuzhicloud.com/browse/S10DC-224) | 离线接入向导 shell 固定 max-width:1180px 且居中，造成宽屏留白。改为使用内容区全部宽度，保留页面和窄屏边距；只改该 CSS。 |
| [223](https://jira.yuzhicloud.com/browse/S10DC-223) | 两端已知密码不匹配码 0x0a000024 映射为技术化 PIN 文案。仅该码改“密码错误，请重新输入。”；锁定、驱动不可用、未知错误和认证协议保持。本票无现场返回码证据，真实 UKey 仍须现场验证。 |
| [222](https://jira.yuzhicloud.com/browse/S10DC-222) | 审计员原范围只排本人，没有强制人员操作；默认列表混入系统事件。服务端对列表、导出强制 HUMAN，详情拒绝系统身份，客户端指定 SYSTEM 也不能绕过。页面同步限制筛选。职责分离、排除本人及其他角色范围保持，系统事件采集与历史存储保留。 |
| [221](https://jira.yuzhicloud.com/browse/S10DC-221) | 用户确认其他 session 已解决，本轮不处理。只读记录中两张专利 DIM 今天已有单独及批量 BUILT/真实关系校验成功；不据此推测原错误唯一原因。 |
| [220](https://jira.yuzhicloud.com/browse/S10DC-220) | 已有解密失败不退回掩码密码、初始化不覆盖坏配置、Airflow 401/403 明确失败和安全错误提示修复仍在。当前接入相关 45 项回归通过。 |
| [219](https://jira.yuzhicloud.com/browse/S10DC-219)、[218](https://jira.yuzhicloud.com/browse/S10DC-218) | authorization_date 被误作认证头的已有修复及就绪证明/上传处理保留；目标模型归属与写入契约不能用普通建表绕开。当前接入回归通过，#28 正确映射后实际接入成功。 |
| [217](https://jira.yuzhicloud.com/browse/S10DC-217) | 已有明确 06patch 来源 UUID 归档流程和新建模 ACTIVE 候选过滤保留。按用户规则只保留 v2.2.3 创建的数据域；不能从目标库按名称/时间猜旧域。本轮未对现场归档，仍须真实来源证据和正式升级流程。 |
| [215](https://jira.yuzhicloud.com/browse/S10DC-215) | 设备甘特“逾期时间”“逾期与延期”的既有修复保持，两种模式回归通过。 |
| [214](https://jira.yuzhicloud.com/browse/S10DC-214) | 个人余额明细去掉借方/贷方的配置修复保持，底账和内部计算保留。 |
| [213](https://jira.yuzhicloud.com/browse/S10DC-213) | 预算明细采购名称和账面成本列的配置修复保持。 |
| [212](https://jira.yuzhicloud.com/browse/S10DC-212) | 预算 numeric(22,6) 源补丁及正式 builder 读取路径保持，原万元口径保留；镜像重建不能替代模型内容更新。 |
| [211](https://jira.yuzhicloud.com/browse/S10DC-211) | 科研经费内部精确元、展示仅换算一次万元的模型/大屏源补丁保持；本轮未重新生成财务包或运行导入。 |
| [210](https://jira.yuzhicloud.com/browse/S10DC-210) | device_no 项目编码筛选和月趋势明细聚合修复保持，配置回归通过。 |
| [209](https://jira.yuzhicloud.com/browse/S10DC-209) | 列宽手柄 pointerdown 隔离修复保持，列宽及画布行为回归通过。 |
| [207](https://jira.yuzhicloud.com/browse/S10DC-207) | 明确“全部显示”时不再自动隐藏标签的修复保持，其他标签模式回归通过。 |
| [194](https://jira.yuzhicloud.com/browse/S10DC-194) | 原技术字符串列更宽被拒绝的问题已有 f0b05c9de 修复；随后旧默认值兼容由 95f089c6c 补齐。业务字段类型与归属保护保留。 |
| [192](https://jira.yuzhicloud.com/browse/S10DC-192) | 列表成功重试清除旧 error 的已有修复保持并再次通过回归。未破坏性重演“删四张屏”的历史场景，不把当前非空列表当完整事故验收。 |
| [61](https://jira.yuzhicloud.com/browse/S10DC-61) | 按用户此前要求忽略，权限规则不作无依据修改。 |

旧票的详细根因、财务内容和升级操作边界见 [20261104-s10dc-open-bugs.md](20261104-s10dc-open-bugs.md)。

## 关键交叉审查

大屏旧分享搜索原先先合并本地 active 用户，再查目录；这会重新带回主数据不可用账号。现仅由可用目录提供候选，正常空结果保持为空，目录读取/响应格式错误明确失败，不伪装成本地成功。

交叉审查另外发现真实目录只有 id/username 等字段，没有 email。分享若丢弃平台 ID、按用户名派生邮箱，会与真实登录采用的平台 ID 身份错位。现分享保留目录 id，派生规则与 PlatformTrustedUserService 一致；已有数值 ACL ID 保留，新建保存 platformUsername，不改认证或迁移存量账号。两条使用真实无 email 目录的回归覆盖“先登录后分享”和“先分享后登录”，后者实际调用既有可信登录服务，确保同一行、同一 ID。

## 验证

| 检查 | 结果 |
| --- | --- |
| 接入定向回归 | 最新基线 8 类、45 项通过，0 失败/错误/跳过 |
| platform 目录/治理候选 | 16 项通过 |
| admin 人员/组织、建模候选、审计范围/身份 | 48 项通过 |
| analytics 候选及可信登录 | 13 项通过，含 10 项候选行为和身份顺序回归 |
| 审计真实 PostgreSQL | 独立 Testcontainers PostgreSQL 17.6，4 项通过；不连接运行库，测试后容器已清理 |
| 后端合计 | 上述 126 项通过，非全仓库测试 |
| 业务端前端 | 集中 15 个 Vitest 文件、157 项通过，含旧图表/甘特/列宽/屏配置/候选和接入向导 |
| 前端其他定向行为 | dashboard 5 项、治理 owner 16 项、管理端审计/PIN/契约 7 项，均通过；与前项合计 185 项，未重复计两端 PIN |
| 类型 | dts-platform-webapp、dts-admin-webapp 各自 tsc --noEmit 通过 |
| 变更检查 | git diff --check、受改小文件定向格式检查通过；Chrome95 新增源码禁用特性扫描 0 命中 |

RED 证据包括：225 目录 Java 未过滤/额外回退，前端空候选回流与历史 owner 再可选；222 审计员列表/导出/详情；223 两端已知 PIN 提示；旧 BI 名单、目录失败被吞、坏响应伪空及真实身份 ID 错位。修复后均转绿。

集中测试首次有一条新增审计夹具失败：夹具 actorName 使用原机器 ID，却直接断言 Mapper 自行转换可读名；实际 Resource 名称补全职责并未变化。仅让夹具采用既有 AuditActorIdentity.displayName，保留原 ID 和所有断言后通过，未为通过测试改生产显示逻辑。真实 PostgreSQL 4 项在相同生产源码下已通过，未无依据重复运行。

正式镜像构建、交付包和部署均未执行。实际外部 Chrome 为 156.0.8078.79；静态兼容检查不能称 Chrome95 引擎验收。浏览器读取了既有现场页面，随后 DTS 标签页均回到登录页，没有推断具体退出原因、没有反复登录。新修复尚未部署，宽屏/1366x768/窄屏、候选、审计和真实硬件登录页面验收待用户部署后执行。未直接调用登录或业务 API 做现场验收。

## 影响与提交边界

修改前逐符号执行 GitNexus upstream impact。索引落后且 incomplete；依 AGENTS 重跑一次受限 analyze（1.5GiB、1 worker、120s）因内存退出 137，失败证据保留。部分符号 UNKNOWN；OrgNode 给出膨胀的 CRITICAL，建模部门筛选给出 HIGH，均已在编辑前告知用户。以精确源码调用链、独立交叉审查和行为回归补证，不将缺失边当 LOW。提交前对精确暂存范围执行 detect_changes；其图谱计数仍受同样限制。

仅提交本轮明确的 38 份源码/测试及本报告。用户未跟踪的 20261103 手册保留。提交前还发现另一会话在修改模型绑定字段映射的 5 个文件，均保留、不纳入本轮提交；不会将并行未验证内容混入本轮修复。手工构建前须确认各会话变更均已提交、工作区干净，并核对最终 v2.2.3 SHA。

证据：
- 远程 /var/tmp/s10dc-review-20261105/：RED/GREEN、真实 PG、两端类型、源码快照、Chrome95 静态扫描和 GitNexus 记录。
- 远程 /var/tmp/s10dc-review-20261105/225/：27 份候选修改冻结清单与前端行为证据。
- 远程 /var/tmp/s10dc-223-222-20261105/：PIN、审计 UI 及精确影响查询。
- 本机 /tmp/s10dc-review-20261105/：Jira 原文、附件、每次备注保存回执及外部 Chrome 基线；不含凭据。

## 用户手工构建、部署的容器清单

以下 5 个服务有本轮应用源码改动。标签逐字取自当前正式 imgversion.conf；按最终已提交、干净的 v2.2.3 SHA 使用正式构建入口，部署仍沿 /data/dts-stack 原 Compose。

| Compose 服务 / 当前容器 | 正式镜像 | 改动 |
| --- | --- | --- |
| dts-admin / dts-stack_dts-admin_1 | dts-admin:1.0.0 | 可用人员/部门候选、建模部门状态、审计员人员事件范围 |
| dts-platform / dts-stack_dts-platform_1 | dts-platform:1.0.0 | 统一目录候选读取与治理候选，保留权限/历史目录 |
| dts-analytics / dts-stack_dts-analytics_1 | dts-analytics:1.0.0 | 大屏分享可用人员、空/失败语义及稳定授权身份 |
| dts-admin-webapp / dts-stack_dts-admin-webapp_1 | dts-admin-webapp:1.0.0 | 密码错误提示、审计员事件类型筛选 |
| dts-platform-webapp / dts-stack_dts-platform-webapp_1 | dts-platform-webapp:1.0.0 | 业务候选过滤/历史回显、接入向导宽度、密码错误提示 |

此前财务模型、大屏 JSON 和旧数据域治理属于内容/数据步骤，重建上述镜像不会自动替换已经导入的实例或清理旧域。沿 11 月 4 日记录的正式内容更新和升级路径执行，不从开发目录向部署目录复制补丁，不自动清理数据。镜像、源码 SHA、运行实例与页面验收分别记录。

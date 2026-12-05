# v2.2.4 Sprint队列

| Sprint | Feature | 本期目标 | Story / Task | 状态 |
|---|---|---|---|---|
| [Sprint109](sprint-109-202611-protocol-ui-review/README.md) | [F1 协议差距界面补齐与评审](sprint-109-202611-protocol-ui-review/features/F1-协议差距界面补齐与评审/README.md) | 保留完整界面并补齐静态原型，待共同评审 | 13 Story / 147 Task | IN_PROGRESS，待共同评审 |
| [Sprint109](sprint-109-202611-protocol-ui-review/README.md) | [F2 数据集成完善与稳定性治理](sprint-109-202611-protocol-ui-review/features/F2-数据集成完善与稳定性治理/README.md) | 数据集成可靠性、模块独立和来源联调；已有三应用部署与真实复验，MQ/JSON/日志延后 | 15 Story / 61 Task | IN_PROGRESS |
| [Sprint109](sprint-109-202611-protocol-ui-review/README.md) | [F3 数据建模完善与模块解耦](sprint-109-202611-protocol-ui-review/features/F3-数据建模完善与模块解耦/README.md) | 独立生命周期、dbt 可视化和纯构建四态；S18 规划模型变更上线与重算 | 18 Story / 71 Task | IN_PROGRESS |
| [Sprint109](sprint-109-202611-protocol-ui-review/README.md) | [F4 模型工作台界面优化与重构](sprint-109-202611-protocol-ui-review/features/F4-模型工作台界面优化与重构/README.md) | 维度建模列表与模型详情页布局、操作收敛和批量操作，产品与F1原型统一；真删除已实施，后续批量删除、受控重建和按层构建结构待整体验收 | 5 Story / 18 Task | IN_PROGRESS |
| [Sprint109](sprint-109-202611-protocol-ui-review/README.md) | [F5 大屏数据权限与跨部门快速授权](sprint-109-202611-protocol-ui-review/features/F5-大屏数据权限与跨部门快速授权/README.md) | 全量大屏统一切换至服务端部门范围（精确匹配 `deptCode`）、可选密级不筛数、非 Owner 领导/管理员对用户/角色快速跨部门授数及多屏批量共享（已合并原 Sprint110/F8） | 5 Story / 16 Task | IN_PROGRESS（84.99 已部署 402～408 批次并复验单屏授权与撤权，待多角色同屏验收） |
| [Sprint110](sprint-110-202611-open-mdm-api/README.md) | [F1 dts-admin 组织人员内部接口](sprint-110-202611-open-mdm-api/features/F1-admin主数据内部接口/README.md) | admin 按接入指南字段输出内部导出接口，换算规则只在 admin 实现 | 3 Task | IN_PROGRESS |
| [Sprint110](sprint-110-202611-open-mdm-api/README.md) | [F2 dts-dataservice 服务骨架与交付](sprint-110-202611-open-mdm-api/features/F2-dataservice服务骨架与交付/README.md) | 独立服务、独立库，只依赖 dts-pg，进入交付和升级 | 2 Task | IN_PROGRESS |
| [Sprint110](sprint-110-202611-open-mdm-api/README.md) | [F3 外部应用接入控制](sprint-110-202611-open-mdm-api/features/F3-外部应用接入控制/README.md) | 外部应用、令牌、接口授权、IP、限额、审计补送 | 4 Task | IN_PROGRESS |
| [Sprint110](sprint-110-202611-open-mdm-api/README.md) | [F4 主数据快照与对外接口](sprint-110-202611-open-mdm-api/features/F4-主数据对外接口/README.md) | 本地快照 + `/openapi/mdm/v1/*`，admin 停机仍可用 | 3 Task | IN_PROGRESS |
| [Sprint110](sprint-110-202611-open-mdm-api/README.md) | [F5 联调验收与文档定稿](sprint-110-202611-open-mdm-api/features/F5-联调验收与文档定稿/README.md) | 四阶段证据齐全后接入指南定稿 | 2 Task | IN_PROGRESS |
| [Sprint110](sprint-110-202611-open-mdm-api/README.md) | [F6 对外接口合并为一套](sprint-110-202611-open-mdm-api/features/F6-对外接口合并为一套/README.md) | 数据 API 与主数据共用外部应用令牌和唯一入口 `/openapi/**`；旧入口 410（原 Sprint111，2026-11-18 并入） | 9 Task | IN_PROGRESS（1120 已构建，待统一数据 API 真实复验） |
| [Sprint110](sprint-110-202611-open-mdm-api/README.md) | [F7 数据产品重构](sprint-110-202611-open-mdm-api/features/F7-数据产品重构/README.md) | 数据产品成员按资产标识存储，后端发布/下线，详情展示真实数据 API 与授权 | 6 Task | IN_PROGRESS（1120 已构建，待完整页面验收） |
| [Sprint110](sprint-110-202611-open-mdm-api/README.md) | [F8 数据产品发布与共享](sprint-110-202611-open-mdm-api/features/F8-数据产品发布与共享/README.md) | 按数据产品批量加成员、批量生成接口、按产品授权；不限分层，放行交给上层审批系统（现只留入口）；查询改参数绑定 | 7 Task | IN_PROGRESS（84.99 有首版运行记录，1120 已构建补差镜像，待升级与真实调用） |
| [Sprint110](sprint-110-202611-open-mdm-api/README.md) | [F9 用友 ERP 接入](sprint-110-202611-open-mdm-api/features/F9-用友ERP接入与API引擎重构/README.md) | 首期按用友 OPM 方式接入项目预算执行明细：用现有“登录换令牌”加默认请求头配置，固定值由离线小工具算出；补齐精确内网准入、登录托管密钥及缓存隔离，首期按单资源完整快照发布。分页、增量、档案及指标第二阶段安排 | 4 Story / 10 Task | DRAFT |
| [Sprint110](sprint-110-202611-open-mdm-api/README.md) | [F10 全平台统一部门编码](sprint-110-202611-open-mdm-api/features/F10-全平台统一部门编码/README.md) | 承接 Sprint107/F4 剩余范围，统一组织与人员编码、鉴权和下游写入，完成存量迁移和升退验收 | 4 Story / 9 Task | DRAFT，升级风险高，待只读盘点 |
| [Sprint112](sprint-112-202612-master-data-module/README.md) | [F1 独立主数据模块](sprint-112-202612-master-data-module/features/F1-独立主数据模块/README.md) | 组织与人员主数据从 dts-admin 拆成独立模块，人员与账号分开，各消费方改从主数据模块读取；以 Sprint110/F10 统一编码为前提 | 5 Story / 14 Task | DRAFT，架构决定待确认，时间盒待定 |

需求依据：[协议复核及144项Jira](req/protocol-gap-review-20261110.md)。本期95项有界面落点、49项非界面承接，另有3项原型工程/评审Task。未给出后端排期或正式发布承诺。

Sprint109累计：5 Feature、56 Story、313 Task。F2 当前 4 DONE / 23 IN_PROGRESS / 34 DRAFT，F3 当前 61 IN_PROGRESS / 10 DRAFT。新增 [F3/S18](sprint-109-202611-protocol-ui-review/features/F3-数据建模完善与模块解耦/stories/S18-模型变更联动与独立试算/README.md) 第四版方案（大模块整体构建、版本号只作记录、PG 正式表全量重算、不设预备表；复制到达梦另立 Feature），6 项决策待确认，实施与验收待执行。完整联合验收与外部系统联调仍按切片执行，见 [Sprint109 交付批次及待复验项](sprint-109-202611-protocol-ui-review/it/reports/README.md)。

2026-11-14：F2新增S12三项承接状态事实、物理目标绑定与隔离验证；接入提交与质量/资产/模型发布分开，交付按实际切片判断前置。用户安排另一session实施F2，本session后续聚焦模型；详见F2实施交接。

2026-11-14 ETL/ELT补充：F2新增S13六项，按F1的12图形组件、脚本、清洗、无代码及ETL工具/服务分别承接；已有ELT底座继续复用，未选S13不阻挡接入稳定性切片。事实矩阵与源码证据见F2核查文档，新增8项测试条件未执行。

2026-11-14 模型补充：新增F3共10 Story/37 Task（DRAFT），详细描述版本、结构、唯一ELT实现、可控运行、跨模块事实及迁移验收；交互保留在F1现有Demo，不把静态成功写成产品完成。

2026-11-14 dbt补充：F3原10 Story/37 Task稳定保留，新增5 Story/20 Task，累计15/57（均DRAFT）。P0清洗/去重/更正/受控预览，P1多步骤与代码归属，P2来源与图谱；F2共享实现不重复排期。新增Demo、后台、真实测试、交付和部署NOT_RUN。

2026-11-16 Sprint110：第三方主数据接口与独立数据服务。新增 dts-dataservice（独立库 `dts_dataservice`）；服务间不跨库读写，只通过带版本的内部接口交互，消费方保存本地快照；外部应用、令牌、授权归 dataservice 管理，platform 现有 `svc_token`、`/openapi/{code}` 保留但不再扩展。关联 Sprint109 F1/S8/T05（PG-112，S10DC-358）。5 Feature / 14 Task，Q1～Q3、Q5、Q6 已确认（外部应用页签；管理端经 platform-forward-auth 复用 dts-system 统一登录；不提供身份证；默认不限流；内存足够），Q4 部门 type 固定输出"部门"（组织就是部门）。接入指南草案见 `docs/intergration/mdm/DTS主数据接口接入指南.md/.docx`。2026-11-16 代码合入 v2.2.4，84.99 正式构建、部署、首轮联调完成；2026-11-17 按评审意见修复审计时间与被拒审计重试，补齐交付基线、非功能预算、发布计划、运维手册；同日已在 84.99 实测带编码部门和人员字段，并完成所级数据管理员开通流程走查。25.38 正式验收仍待执行。

2026-11-17 Sprint110 F6（原 Sprint111，2026-11-18 按用户要求取消独立 Sprint 并入 Sprint110）：对外接口合并为一套（[README](sprint-110-202611-open-mdm-api/features/F6-对外接口合并为一套/README.md)）。数据 API 改由 dts-dataservice `/openapi/data/v1/<编码>` 对外，与主数据共用外部应用令牌、IP 白名单、授权、限额、统计和审计；platform 只执行查询；旧 `/platform/openapi/<编码>` 返回 410；“我的令牌”页签移除；外部应用可选“最高密级”。代码与本机测试完成，T09 已补接口编码规则。

2026-11-18 Sprint110 F7：数据产品重构（[README](sprint-110-202611-open-mdm-api/features/F7-数据产品重构/README.md)）。成员改为按统一资产标识存储并迁移旧文本；发布只要求至少一个成员资产，密级、部门、指标、SLA 均可选；去掉不起作用的申请/查看消费/查看审计/合同按钮，详情改为展示真实数据 API、对外地址和已授权外部应用。按用户确认删除“数据推送”菜单（原型，无推送逻辑，表保留）。代码与本机测试完成。

2026-11-25 Sprint110 F9：用友 ERP 接入（[README](sprint-110-202611-open-mdm-api/features/F9-用友ERP接入与API引擎重构/README.md)）。同日按评审改版：首期协议定为 OPM（SDK 已反编译并实测核对，28 项通过）。OPM 的签名和取令牌参数都是固定值，因此改为最小方案：不写 OPM 鉴权代码，用现有“登录换令牌”配置（已验证 6 项通过），首期同时要求精确私网准入、登录托管密钥及缓存隔离，并支持校验通过后的完整快照发布。规范草案改为 V0.7：查询参数放 URL、请求体固定 `{}`，第一阶段优先补主键/`ts`/`dr`，完整快照发布须核对业务成功与真实总数。F9 引用 Sprint 109 PG-107 / S10DC-353 的业务对账。4 Story / 10 Task（DRAFT）。

2026-11-25 新增 Sprint110/F10，沿用 Sprint107/F4 稳定标识。已完成的手工调部门修复列为回归基线，剩余编码收口、存量处理和正式升退归入 F10。当前只有方案与风险评估。 [F10 发布计划](sprint-110-202611-open-mdm-api/features/F10-全平台统一部门编码/assets/release-plan.md)

Sprint110 累计 10 Feature、55 Task（含 F9 的 4 Story / 10 Task 和 F10 的 4 Story / 9 Task）。F6～F8 已纳入 `fd3523ea6` 的 1120 正式镜像。各版本的部署记录、路由与凭据迁移、页面和真实调用待验收项见 [Sprint110 集成验收证据](sprint-110-202611-open-mdm-api/it/README.md)。

2026-11-25 新建 Sprint112（Sprint111 已并入 Sprint110/F6，不再复用该编号）：独立主数据模块（[README](sprint-112-202612-master-data-module/README.md)）。同日用户确认部门编码全局唯一，不论多少分支机构或集团，已记入 F10。1 Feature、5 Story、14 Task，均为 DRAFT；架构决定 M-1～M-7 为草案，待用户确认后定稿。

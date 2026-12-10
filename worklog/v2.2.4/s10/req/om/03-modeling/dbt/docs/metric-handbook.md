# 运维与信息化年度工作成果大屏指标口径手册 (v2.0)

本模型工程服务 **运维与信息化年度工作成果大屏**（1 张全域总览 + 5 张专题下钻大屏），全部数据源采用「离线全量文件追加落库 + 自动选取最近一次非空执行批次 (`APPEND_FULL_FILE_SELECT_LATEST_EXECUTION`)」机制。

## 一、四大战略方向与队伍底座核心指标口径

| 板块 | 指标名称 | 编码 | 来源应用表 | 计算口径 |
| --- | --- | --- | --- | --- |
| ① 系统建设 | 年度建设核心系统 | `OM_BUILD_SYSTEM_CNT` | `biz_ads_om_build_milestone` | `count(distinct system_code)`（ERP三期、PLM二期、BI平台） |
| ① 系统建设 | 已验收建设里程碑 | `OM_BUILD_ACCEPTED_MILESTONE_CNT` | `biz_ads_om_build_milestone` | `acceptance_status = 'ACCEPTED'` 的已验收里程碑总数，按实际验收月/季归期 |
| ① 系统建设 | 跨系统贯通标准接口 / 主数据 / 报表 | `OM_BUILD_INTERFACE_CNT` 等 | `biz_ads_om_build_empower` | PLM→ERP→BI 跨系统标准接口数、同源主数据治理万条数及已投用主题分析报表数 |
| ② 信息安全 | 安全工单年度办结 | `OM_SEC_CLOSED_TICKET_CNT` | `biz_ads_om_ticket` | `workstream_code = 'SECURITY' and is_closed`（例行安全检查 + 隐患整改加固复核） |
| ② 信息安全 | 防火墙拦截 / 合规审计 / SIEM 关闭 | `OM_SEC_FW_BLOCK_CNT` 等 | `biz_ads_om_security_log` | 按来源设备记录去重后的边界拦截条数、已完成审计复核条数及已关闭 SIEM 事件起数 |
| ③ 运维支撑 | 运维与技术支撑办结 | `OM_OPS_CLOSED_TICKET_CNT` | `biz_ads_om_ticket` | `workstream_code = 'OPS' and is_closed`（一线技术支撑 + 例行预防巡检 + 故障应急恢复） |
| ③ 运维支撑 | 装机交付终端(台) / 服务台次 | `OM_OPS_INSTALL_DEVICE_CNT` 等 | `biz_ads_om_ops_ledger` | 对 `asset_code` 去重计终端台数，按完成记录数计累计装机服务台次 |
| ③ 运维支撑 | 设备与 Key 借还 / 配置变更 | `OM_OPS_LOAN_SERVICE_CNT` 等 | `biz_ads_om_ops_ledger` | 每次已确认借出或归还各计 1 次；已验证通过的生产配置变更每单计 1 单 |
| ③ 运维支撑 | 核心系统全年综合可用率 | `OM_OPS_CORE_AVAILABILITY_PCT` | `biz_ads_om_team_governance` | 纳入核心 SLA 系统全年 `sum(available_minutes) / sum(service_window_minutes) * 100` |
| ④ 专网科研 | 重大项目 / 子课题 / 阶段任务 / 成果 | `OM_RES_*` | `biz_ads_om_research_task` | 项目、子课题、已完成阶段任务与经专家评审通过的技术规范成果分别独立去重计量 |
| ⑤ 队伍保障 | 团队总人数 / AB 角双岗覆盖率 | `OM_TEAM_*` | `biz_ads_om_team_governance` | 按主归属专业组统计在岗人数；关键系统同时具备有效主责与备岗协同机制的比例 |

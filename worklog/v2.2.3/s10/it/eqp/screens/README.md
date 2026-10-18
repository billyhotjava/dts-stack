# EQP 当前设备大屏交付

导入文件：[gpmc-eqp-tracking-20261018.json](gpmc-eqp-tracking-20261018.json)，[SHA256](gpmc-eqp-tracking-20261018.json.sha256)。内容与历史兼容路径 `../../pjm/screens/current/eqp/gpmc-eqp-tracking-1014.json` 逐字节一致，已包含设备层级甘特修复。

使用独立 EQP 模型生成的设备表；12 处数据库配置仍为 `{{DATABASE_ID}}`，导入时选择目标环境的数据源。层级模式、无节点父级、筛选祖先保留和节点明细依赖应用构建提交 `c01b0c4aa` 的前端能力。完整规则、截图和分阶段状态见 [大屏说明](../../pjm/screens/README.md)。

该目录是便于按 EQP 业务查找的交付副本，不是第二套大屏实现。修改主线来源后通过正式交付同步，并核对 `../../delivery-manifest.json` 的哈希；不手改两份 JSON。前端现已从 `287e2833b` 正式构建并直接部署，Chromium 95 真实页面验收通过，见 [部署验收记录](../../pjm/screens/evidence/eqp-gantt-deployed-20261017/deployment-verification.json)。

2026-10-18（S10DC-188）：已按参考图移除下方采购跟踪明细，左侧甘特扩展至画布底部，右侧逾期任务、资金计划和节点执行区域保持原布局。设备层级模式的甘特背景调整为更亮的蓝色；对应源码、正式镜像和页面验收分别记录，旧版部署证据不代替本次验收。

本次正式构建与页面验收已于 2026-10-18 完成，应用源码提交为 `9b3474bb81c0ad5c855f4555b2436621ded1e630`。设备大屏已另存为[设备采购项目跟踪驾驶舱（修订版）](https://bi.test.yuzhicloud.com/#/bi/screens/17/preview)，仍为未发布草稿；原有用户草稿保留。S10DC-188 与 S10DC-177 已验收并改为“已解决 / 完成”。

| 阶段 | 本次证据 |
| --- | --- |
| 源码 / 测试 | 设备层级及项目甘特 13 项 Vitest 通过，TypeScript 通过；Biome 四项既有诊断与 HEAD 同路径基线一致，无新增诊断。 |
| 正式构建 | 正式入口 `bash builds/dts-build.sh --image dts-platform-webapp --legacy --no-save`；27 项构建契约通过，ARM64 镜像 `sha256:ec90e1e10fd27794a331294396afb31a57488553f399274399174659f3e368bc`。纯镜像交付，未生成升级包或镜像归档。 |
| 部署 | 既有部署 Compose 仅更新前端一次；其他 18 个容器及部署配置不变。 |
| 页面 | Chromium 95.0.4638.0，1366 / 390 宽度；真实数据 20 台设备、五级层次，收起后 2 个根设备，节点明细可打开。 |

[完整验收参数](evidence/20261018-s10dc188/188-delivery-verification.json)、[桌面预览](evidence/20261018-s10dc188/188-delivered-preview-1366.png)、[窄屏预览](evidence/20261018-s10dc188/188-preview-390.png)、[窄屏节点明细](evidence/20261018-s10dc188/188-details-390.png)。完整构建与部署记录在鲲鹏 `builds/offline/release-records/jira-batch5-20261018-9b3474bb8`；应用镜像始终对应上述源码提交，后续仅验收文档变化不要求重新构建镜像。

## 2026-10-18 按截图统一加高版交付

最新导入文件为 `gpmc-eqp-tracking-20261018.json`，28 个组件、12 个 SQL 数据源。左侧甘特高 696 像素，背景区高 772 像素；主屏不显示下方采购明细，右侧保持逾期任务、资金计划、节点执行三个区域。原 20261017 文件与历史兼容路径同步为相同内容。

当前新版组件布局已与此前真实页面验收一致；本次修正过期描述并增加明确日期的导入文件。06patch 文件同时适配到相同布局，旧版继续使用其支持的设备汇总及缩进显示。两版数据源和模型不因本次布局调整变更。

本次仅更新内容文件与校验清单，没有重新构建前端、部署容器或写入已有用户草稿。[配置验证](evidence/20261018-reference-layout/layout-verification.json) 与既有整页验收分别记录。导入或更新现有大屏时仍应保留站点实际数据库绑定。

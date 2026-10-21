# 项目管理与设备大屏资产

| 目录 | 数量 | 状态 |
|---|---:|---|
| current/project-management/ | 12 JSON | 原 v4 项目管理屏，适配 schemaVersion 2 |
| current/eqp/ | 1 JSON | 独立 EQP 设备层级、节点与资金驾驶舱；仅沿用历史路径 |
| candidates/ | 2 JSON | v5 战略总览浅色/深色候选，未选作默认 |
| prototypes/ | HTML | 固定数据视觉原型 |

15 份 JSON 的数据库均为 `{{DATABASE_ID}}` 占位符，187 条 SQL 的引用表已核对历史合包中的 77 模型；新交付按 PJM/EQP 独立包归属，设备屏的四张查询表由 EQP 包提供。前一阶段通过当前服务端 ScreenSpecValidator 本地格式检查；设备层级甘特后续已单独完成部署后的 Chromium 95 页面验收，见下文。上述静态检查仅覆盖格式与引用关系，其他屏的查询列及交互仍需分别验收。

新导入时在副本中绑定实际数据库 ID，并检查导入产生的页面 ID/导航目标。更新现有屏时先备份并校对版本，仅合并本次组件配置及经核对的数据库绑定，保留客户名称、布局、密级、数据域和其他配置。主线先使用 current/，候选只供选版。原 v4 战略页的白底白字、表格空间及导航问题仍见 ../../REVIEW.md，未在本次 ODS 功能中静默关闭。

HTML 原型使用固定 2026-10-14 数据，筛选项可能只是展示；vendor 缺失时还会访问 CDN。历史 Chrome 154 截图不能当作 Chrome 95 验收。其他历史页面仍按各自状态验收；设备层级甘特的隔离组件检查及后续真实部署页面证据见下文。

当前 EQP 设备屏可直接从 [eqp/screens/gpmc-eqp-tracking-20261018.json](../../eqp/screens/gpmc-eqp-tracking-20261018.json) 获取；它与本目录历史兼容路径的主线设备屏逐字节一致，文件哈希见 [交付清单](../../delivery-manifest.json)。

## 2026-10-17 设备层级甘特

设备甘特按设备编号和父设备编号建树，可逐级展开/收起并点击设备查看节点明细。优先保留有效的原表行号；缺少行号时按一、（一）、1、4.1、4.1.1 等客户序号排序。同名设备按编号区分，没有节点计划的父级设备保留。查询保留筛选命中的祖先节点，甘特共用时间轴和明细能力，设备模式单独启用。

源码与验证：34 项设备/时间轴/项目兼容/屏配置组件测试通过，另有 5 项既有甘特辅助测试通过。实际隔离数据库返回 20 台设备、89 条节点/占位行；责任单位和一级设备筛选均保留祖先。设备金额与节点业务对账 528 项断言通过。

实际 Chromium 95.0.4638.0 在 1366×768 和 390×844 检查通过，覆盖五级层级、展开收起、横向滚动时的固定设备列、纵向固定表头、设备节点弹窗和关闭；无脚本错误、失败请求或页面横向溢出。这里是实际源码组件使用隔离数据库查询结果的验收，不是已部署平台页面验收。

- [五级设备层级截图](evidence/eqp-gantt-tree-20261017/five-levels-1366.png)
- [窄屏设备明细截图](evidence/eqp-gantt-tree-20261017/details-390.png)
- [浏览器检查记录](evidence/eqp-gantt-tree-20261017/chrome95.json)

### 首次正式包记录（c01b0c4aa，历史）

已从干净、已提交且已推送的应用提交 `c01b0c4aa4aa8c7447e63362e8454ad8205e658e` 执行正式入口：

```sh
bash builds/dts-build.sh --image dts-platform-webapp --legacy \
  --opmanager-output builds/offline/releases/eqp-gantt-tree-c01b0c4aa/dts-eqp-gantt-frontend-c01b0c4aa.tar.gz
```

- 正式包：`dts-eqp-gantt-frontend-c01b0c4aa.tar.gz`，架构 `linux/arm64`。
- 包 SHA256：`8763c87a0d3c11ec197e455796f0e7d22fced086af85e144a0eab8dacb0789bc`。
- 前端镜像 ID：`sha256:3af96f8de9ef97df057c216d7ff274856e80c4a40d3b42b147ef142881be12b5`。
- [交付与验证记录](evidence/eqp-gantt-tree-20261017/release-verification.json) 包含屏 JSON、镜像归档与截图的校验和、查询检查、构建限制及现场待办。原始构建日志保留在开发目录 `builds/offline/release-records/eqp-gantt-tree-20261017/`。

该次隔离 Chromium 95 记录及截图已同步到正式镜像内提取的全局 CSS；浏览器加载的是实际源码组件和隔离查询数据，未宣称在浏览器运行整个正式镜像或完成现场页面验收。

首次现场只读核对：设备屏 ID `10` 的 13 个 SQL 组件仍保留 `{{DATABASE_ID}}`。唯一候选“数据湖（数仓）”（数据库 ID `1`）的元数据包含 `biz_ads_eqp_tracking_board`、`biz_dwd_eqp_milestone`、`biz_dws_eqp_payment_monthly`、`biz_dws_eqp_milestone_progress`；后续已通过临时验收草稿执行实际 SQL，返回 20 台设备、89 行。ID 仅用于该现场的待处理记录，通用模板继续保留占位符。

### 后续直接部署与真实页面验收

用户确认后，已从干净、已提交且已推送的 `287e2833b74a669101452fda8b582170236f87bd` 构建并直接发布前端：

```sh
bash builds/dts-build.sh --image dts-platform-webapp --legacy --no-save
docker-compose --env-file /data/dts-stack/.env -p dts-stack \
  -f /data/dts-stack/docker-compose.legacy.yml up -d --no-deps dts-platform-webapp
```

镜像 ID：`sha256:7ee21521a5e90447ee5ca98e4e34b1fed440fcabc464bb14f810227d04ae9338`，架构 `linux/arm64`。此次未制作升级包或镜像归档；版本清单、镜像身份和实际部署结果见 [部署验收记录](evidence/eqp-gantt-deployed-20261017/deployment-verification.json)。其他 21 个容器及部署配置保持不变。

实际已部署的完整前端在 Chromium 95.0.4638.0 的 1366×768、390×844 下检查通过：真实 SQL 返回 89 行、20 台设备；五级层级保留客户序号，无节点父级可见；分支及全部展开收起、第五级设备节点明细和关闭正常。两种尺寸均无脚本错误、失败请求或 HTTP 错误。

- [实际部署的设备层级](evidence/eqp-gantt-deployed-20261017/desktop-hierarchy.png)
- [第五级设备](evidence/eqp-gantt-deployed-20261017/five-levels.png)
- [窄屏节点明细](evidence/eqp-gantt-deployed-20261017/mobile-details.png)
- [实际页面浏览器记录](evidence/eqp-gantt-deployed-20261017/chrome95.json)

验收使用临时未发布草稿绑定现场设备数仓，完成后已归档；原屏的名称、布局、密级、数据域及组件配置保持原样。通用模板仍保留 13 处数据库占位符，导入时选择实际数据源。已导入新模板的浏览器需要刷新以加载新前端。

全栈预检未通过：预检脚本要求的 `docker compose` 插件在该服务器不可用，开发根配置也缺少现场必填环境值；不能把正式前端构建成功描述成全栈预检通过。现有部署目录的 Compose 已使用现场环境文件完成只读配置校验。

S10DC-189 的两张项目管理大屏修复、统一指标定义及验证记录见 [S10DC-189.md](S10DC-189.md)。

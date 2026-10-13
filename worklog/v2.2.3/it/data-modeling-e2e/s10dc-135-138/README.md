# S10DC-135～138 修复与交付验收（2026-10-13）

## 根因与修改

| Ticket | 根因 | 修复 |
| --- | --- | --- |
| S10DC-135 | 已授权的 `/data-modeling/standards/fields` 跳转到 `/governance/standards/elements` 后，菜单守卫不认识两者是同一页面。 | 两个精确路径复用已有菜单授权与角色限制；直接授权优先，未授权、停用、隐藏或撤销的菜单继续拒绝访问。 |
| S10DC-136 / 137 | 弹窗关闭时递增的刷新标记被用于 React `key`，导致目录组件重建，页码、筛选、勾选重新初始化。 | 按规划维持组件身份，通过 `refreshKey` 请求当前页与当前页模型状态。总页数收缩时使用既有最后有效页处理。 |
| S10DC-138 | 指标计算及固定版本查询读取建模快照，但两个执行接口未进入当前建模身份过滤器，缺少请求内身份。 | 仅把精确的 `POST /api/governance/indicators/calculate`、`POST /api/governance/indicators/query` 纳入现有身份链，按稳定用户 ID 重读当前目录角色与部门，保留可见性检查和 finally 清理。 |

S10DC-138 与建模字段类型无关。未修改公式、字段类型、模型版本、数据库结构或 API 返回契约。

## 源码与测试

- 测试提交：`81293e1591911808160f5c13286e8b2c9b1588b6`；运行源码提交：`30bcc6b69d83bdda24e7a2bb53f8c295648a9894`，分支 `v2.2.3`，已推送。
- 遵循本次明确确认的服务器规则：在 `/opt/prod/s10/v2.2.3` 提交、测试、正式构建；`/data/dts-stack` 仅通过既有 Compose 部署。本地产品仓库未修改。
- 先运行失败回归：前端 17 项中 9 项失败；身份过滤器 21 项中 16 项失败/异常，均落在上述根因路径。
- 修复后前端 8 个测试文件共 73 项通过；后端 5 个测试类共 65 项通过，无跳过、失败或错误。
- 回归包含第 4 页关闭构建与发布弹窗、保留筛选和勾选、结果状态刷新、页数收缩、新搜索回到第一页、原菜单角色与父菜单限制、双菜单直接授权优先、撤销菜单、停用账号、目录不可用、角色撤销、旧会话、上下文路径、异常和嵌套身份恢复、相似接口不误纳入。
- GitNexus 编辑前完成影响分析，提交前执行 `detect_changes`。工具对 Spring 安全链和部分 React 入口没有完整调用边，已补查框架接线；权限链按高风险进行拒绝访问回归。

## 正式构建与交付包

通过正式入口 `builds/dts-build.sh --image dts-platform dts-platform-webapp --legacy --opmanager-output …` 构建。构建前已确认 Git 工作区干净、提交与远端一致。

- 正式包：`/opt/prod/s10/releases/s10dc135-138/dts-opmanager-upgrade-s10dc135-138.tar.gz`。
- 包 SHA256：`232999331af593e6d881aac2df7426e2406cbd69ebf2a5f9d84500655e14d741`，大小 606,613,398 字节。
- 校验 2,566 个运行文件及两个镜像归档校验和；清单提交、镜像内 revision 和 ARM64 架构一致。
- 后端镜像：`sha256:7e2509e0e165a00f527d0c6b973fff47ff2fe4449a0cd0b9634acb6efec6f0dd`。
- 前端镜像：`sha256:b2d035d476a22dbfd86e97c0903de8b084480360a50e2742f60a2b9e453eb4f5`。
- 正式镜像内 `/app/app.jar` 与构建产物、部署后容器 JAR 校验和一致。
- 包含 dbt 声明路径 `models`、`dbt_model/models`、运行脚本和驱动；模型 DAG 按构建由包内 `DbtDagService` 生成。部署端既有挂载入口及 dbt 脚本与交付包一致。

## 容器部署

从已校验的正式镜像归档执行 `docker load`，使用既有 `/data/dts-stack/docker-compose.legacy.yml`、项目 `dts-stack`，仅重建 `dts-platform`、`dts-platform-webapp`。

后端健康检查通过；前端运行并经页面/API 验收。其余 19 个容器 ID、状态、挂载未变；Compose 文件和平台挂载配置未变。已保存上一版本的 `dts-platform:s10dc135-138-rollback` 与 `dts-platform-webapp:s10dc135-138-rollback` 镜像引用。

## 真实页面验收

已打开的 Chrome 154 使用测试账号登录，完成 10 项检查；真实 Chrome 95.0.4638.0 完成 9 项检查。两个浏览器均检查 1366×768 与 390×844，脚本错误 0、失败 API 请求 0。

- 135：点击已授权“字段标准”菜单与直接打开规范路由均显示数据元页面；[Chrome 95 截图](135-fields-chrome95.png)。
- 136 / 137：第 4 页关闭构建弹窗（右上角与取消）、发布弹窗（右上角与底部关闭）后仍在第 4 页，模型顺序和勾选保留；网络证据显示重新获取 `page=3` 及当前页摘要。搜索 `dim_quality`、勾选两模型后关闭批量弹窗，筛选与两项勾选保留；窄屏发布关闭同样通过。[第 4 页](136-137-page4-chrome95.png)、[窄屏弹窗](137-modal-mobile-chrome95.png)。
- 138：在真实原子指标页面勾选两项，点击“提交计算（2）”，HTTP 200、成功 2、失败 0，两项值均为 10；[页面结果](138-ui-calculation.png)。
- 计算请求：`metric-calc-dc30c6aa-184f-437f-8d91-f1fc5b3a24aa`。已核对数据库成功记录：v3/v1、值 10、有 queryId/dataAsOf、错误为空。
- Chrome 95 再次查询固定版本 v3/v1，HTTP 200，两个指标均为 10；与物理源表 `biadmin.public.dws_dept_project` 的 `SUM(project_count)=10` 一致。

本轮 136 / 137 的页面验收执行弹窗打开、关闭及结果刷新，未新增模型构建/版本发布；完成状态变化和总页数收缩由回归测试覆盖。平台容器已正式重建。离线包已做内容与镜像一致性校验，未在独立离线环境执行安装；未进行运行环境回滚演练。

机器可读证据见 [verification.json](verification.json)。服务器完整执行日志、交付清单、镜像校验与运行记录位于 `/opt/prod/s10/releases/s10dc135-138/`。本目录为交付后证据，不改变已部署源码提交。

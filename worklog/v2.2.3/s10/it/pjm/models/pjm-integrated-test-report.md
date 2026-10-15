# PJM 一体化 ZIP 测试记录（2026-10-15）

测试包：`pjm-dbt-model-20261015-integrated.zip`。这是现有镜像的测试候选，页面应用尚未通过，不能作为“全部导入成功”的交付结论。

## 包内容与范围

- 13 张 SOURCE/ODS 空表结构 + 54 个业务模型 + 23 个技术模型，共 90 个 dbt 模型；逆向建模识别 67 个可选模型。
- 保留原项目名 `pm_analytics_v3` 和全部 77 个原模型 unique_id，新增同项目的 13 个 ODS unique_id。原独立 ODS 工程的 unique_id 不与新增 ODS 相同，涉及已有模型时应在平台确认冲突处理。
- 13 个 STG 文件仅将 `source()` 改为包内 `ref()`，其余 79 个原 SQL 文件逐字一致；指标注册文件逐字一致。外部来源从 13 个变为 0，catalog 覆盖全部 90 个模型。
- 数据域代码保留为业务分类建议，没有任何目标数据域、业务过程、集市、主题域或租户记录 ID。模型配置未指定 database/schema，二者由 profile 决定。manifest/catalog 的 biadmin/public 是隔离构建快照。
- 不修改应用程序，不构建或更新镜像，不修改 `/data/dts-stack`，不通过 API 写入来源或修复导入配置；原 ZIP 保留。

## 源码与隔离 dbt 验证

输入及生成工具提交：`76302a2498bae82cca52b185a60fc3b0fe6cc9eb`。在授权开发目录内的独立、干净、已提交 `v2.2.3` 快照运行，避免把其他会话的改动用于打包。

使用现有 ARM64 dbt 镜像，dbt-core 1.10.22 / dbt-postgres 1.10.0。临时 PostgreSQL 使用 network-none 和独立内存数据目录，测试后已删除，没有连接部署数据库。

| 验证 | 结果 |
|---|---|
| dbt parse（禁用 partial parse） | 通过 |
| dbt build | 90 个模型 + 202 个数据测试 + 1 个 hook 通过 |
| 13 张 ODS 重复 run | 通过，核验并复用兼容结构 |
| dbt docs generate | 通过，catalog 90/90 |
| 原业务 SQL 计算、指标注册与模型名称保持 | 通过 |

ODS 为空，以上数据测试不代表客户实际数据的业务数值验收。未验证不兼容旧 ODS 表的迁移，也没有执行线上建表、灌数或模型发布。

## 现有镜像的 Chrome 页面验收

使用真实 Google Chrome 154.0.8037.97，通过界面上传新 ZIP，操作者显式确认发布密级“秘密”。没有执行 Chrome 95 验收。

1. 识别完整包：67 个可选模型；页面识别为可导入 36、待补充 31、阻断 0。待补充项含 `MISSING_SOURCE`，ODS 的说明中仍显示 `ODS_STRUCTURE_SOURCE_FREE` / `CUSTOM_MATERIALIZATION` 为“需处理”，说明页面检查提示仍有程序层限制。
2. 未选择数仓规划时，“生成预览”不可用；当前镜像仍要求域、过程、集市/主题域等映射。未创建新规划，也没有把不同业务域统一映射为一个域来规避校验。此次没有实际构造空规划租户，结论限于现有界面的未选择规划状态。
3. 选择既有“部门公共层”规划、项目管理域和设备采购跟踪过程，仅选择设备链的 6 个完整依赖模型：两张 ODS、两个维度、设备事实、节点事实。未匹配或登记外部来源。
4. 预检通过：可处理 6/6，新建 2、更新 2、跳过 2、冲突 0、阻断 0。包内 ODS 引用被当前预检接受，原先外部来源未确认问题在这条链的预检中不再出现。
5. 点击“生成模型”后结果 `PARTIAL`：新建 0、更新 0、跳过 2、失败 1、阻断 3。第一张 ODS 的草稿应用失败，后续依赖被阻断，因此不能宣称页面导入成功。

首个失败对象：`model.pm_analytics_v3.ods_eqp_node_plan_import`。

- 页面错误：`MODEL_IMPORT_CANDIDATE_FAILED`
- 关联号：`d112ddc5-eeac-45cc-ac90-e604bad26737`
- 导入批次：`af255ffc-040d-48b2-ba5c-d1d710429905`
- apply attempt：`9dc91c7e-8137-438c-b30f-bb32c30c4cf8`
- 服务端异常：`Applied ModelSpec does not match the frozen preview pins`
- 位置：`ModelSpecImportCandidateTransactionWorker.requireExpectedModel:310`

没有通过 API 绕过或修补该错误，没有继续重试。程序处理由用户的另一个会话负责。服务端仅显示预览与应用结果不一致，具体哪一项 pin 不一致尚未判定。

## 交付与证据

ZIP SHA-256：`5ae55d02b55d558bd6c916c815d2f4742e60bdb4770eb742ee30696b9fb92bf2`。

- 构建证据：`pjm-integrated-build-evidence.json`（包内同名内容为 `package-build-evidence.json`）
- Chrome 结果：`pjm-integrated-browser-acceptance.json`
- Chrome 截图：开发目录 `builds/offline/pjm-package-browser-evidence/`，不含登录密码。
- 完整构建摘要：开发目录 `builds/offline/pjm-integrated-package-build.log`。
- 原业务/ODS 包校验和与使用的镜像 ID 均记录在 JSON 中。当前平台、前端和 dbt 镜像 ID 与测试前一致，容器启动时间未变化。

本次没有执行应用交付包构建、容器部署、全 67 模型应用或运行环境认证。后续程序修复后，应使用相同 ZIP 重新通过 Chrome 验证“预览→应用”，并再验证未规划现场的草稿导入行为。

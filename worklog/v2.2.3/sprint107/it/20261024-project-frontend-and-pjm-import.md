# 项目前端发布与 PJM 页面导入验收（2026-10-24）

## 本轮范围

用户授权：先发布已有前端修复，再手动操作 Chrome 导入 worklog/v2.2.3/s10/it 下的项目模型包，继续校验。目标为 116.204.84.99；开发 /opt/prod/s10/v2.2.3，部署 /data/dts-stack。重点为现有项目总览、项目执行、项目执行-三级。未修改财务报表或独立设备报表。

## 分阶段结果

| 阶段 | 结果 | 证据和边界 |
|---|---|---|
| 源码与测试 | PASS | 复用已提交修复，不新增应用代码；数字卡片真实组件与旧字段选择回归 22/22；正式入口 27 项检查通过；正式构建包含 TypeScript 检查与 legacy bundle |
| 正式构建和交付 | PASS | 干净的 v2.2.3，源提交 0979cc5bcc04caf593de56550c0110b7cb0c521d；仅构建 dts-platform-webapp:1.0.0，linux/arm64 |
| 容器部署 | PASS | 仅通过部署目录既有 Compose 重建前端；另外 19 个 Compose 容器的 ID/Image ID 和部署配置哈希保持不变 |
| 前端错误态 Chrome | PASS | 原有查询失败的总览卡片显示“查询失败”，不再显示模板中的 67.5% 等数字 |
| PJM ZIP 实际导入 | PASS | Chrome 上传、识别、配置映射、预览、生成模型；53 个新建，0 失败/阻断；工作台及只读 SQL 确认 53 个 DRAFT，全部绑定数据域 |
| 两条缺表链构建 | FAILED_WITH_EVIDENCE | 实际启动 7 模型依赖计划：2 个维度 DBT_SUCCEEDED、2 个 ODS FAILED、3 个下游 SKIPPED_DEPENDENCY_FAILED |
| 项目三屏完整数据验收 | PARTIAL | 风险和预算目标关系仍不存在；三级页 dateFrom 参数错误保留；完成率口径与风险筛选尚未同步修复 |

## 正式发布身份与回退

- 镜像：dts-platform-webapp:1.0.0，严格取自根目录 imgversion.conf。
- 新 Image ID：sha256:4cbd199f08701b32cbbd48f63c80f2af9a8b8f5989fe0277ec67f58b46d6e88a。
- 新容器：c3b52f0a245262ff5c619812c79f6168a3d724ffe14af853277f7f27994ce8d6。
- 旧镜像：sha256:c84c2461a132b4ffa1710b1da0d917ada43804ee61a39d09f5a93ebb4d5bbc00，源提交 cfadb82eec88a5d83d99302028339419c529eafe。
- 发布目录：/data/dts-releases/s107-project-frontend-20261024-8xnvkcl_。
- 包：dts-project-frontend-upgrade.tar.gz。
- 包 SHA256：6e9e592d37712e6a87f0afeeff2bc327863f7bca65e5ae62f12edf69ce2f14cf。
- 构建清单：builds/legacy-dist/build-manifest-20261024110224.conf。
- 正式入口：DTS_BUILD_EXPECTED_SHA=0979cc5bcc04caf593de56550c0110b7cb0c521d bash builds/dts-build.sh --image dts-platform-webapp --legacy --opmanager-output <发布包>。
- 部署命令在 /data/dts-stack 执行：docker-compose -p dts-stack -f docker-compose.legacy.yml up -d --no-deps --no-build --force-recreate dts-platform-webapp。
- 未覆盖部署目录宿主文件，未运行 init，未更新其他应用镜像。
- backup/ 已保存旧前端同标签镜像归档、现场配置、dts_platform / dts_analytics / biadmin 一致性逻辑备份，pg_restore --list 与 SHA256 检查通过。各库独立备份，不冒充整个集群同一快照。
- 已实际演练加载旧归档恢复旧标签/Image ID，再加载正式新包恢复新 Image ID；运行中旧前端在演练期间未替换。完整应用回退未演练，记为 GAP。
- 所选服务没有开发目录挂载；没有 docker cp、容器补丁、临时镜像或重新打标签。

## Chrome 模型导入

- 使用用户提供的 gaoxin 账号正常登录，没有绕过认证或修改账号角色、人员密级。
- 文件：[pjm-dbt-model-20261020-r2-integrated.zip](../../s10/datagovernance/06-delivery/packages/pjm/pjm-dbt-model-20261020-r2-integrated.zip)。
- ZIP SHA256：6870a52309ebd5f43a4cf050b60652610d891cdcd218f9988ca26f7019811395。
- 模型包原始正式构建源提交：bee8dacaa1631fd81229114afa49a85be199e870；本轮未改写 ZIP。模型原始源提交与本轮应用构建提交分别记录。
- 首次识别：53 个可导入模型，192 个含测试的技术节点，结构阻断 0。SQL 模型节点总数为 73，不能把 192 当成 SQL 模型数。
- 当前账号所属信息部（1203）；该部门没有公共层，使用页面创建公共层，planId=c0b115c2-6f27-4b39-8e1c-8ec0049bc770。
- 按 it/planning 与 it/pjm/planning/asset-map.json 的既有建议，通过页面建立 S10_PRJ 分类及项目管理、质量管理、技术状态、物料供应和项目预算所用的财务管理五个数据域；只导入 PJM 包，没有导入财务报表模型包。
- 逐模型映射数量：项目管理 22、质量 11、技术状态 11、物料供应 4、项目预算 5，共 53。
- 显式确认 SECRET 发布密级，与当前项目屏级别一致；未降低任何既有对象的密级。八个维度使用包内定义新建。
- 成功 runId：9054f2f8-048d-4e1a-aaca-10b46429429d。53 个模型均为 r1 草稿、未发布，草稿导入不代表物理建表或数据加工完成。

### 首次失败与确定根因

首次 runId=ba009167-2d2b-408b-a54f-27d1e4f90034，在未绑定数据域时，预览允许新建 53、阻断 0；执行为 9 FAILED、44 BLOCKED、0 CREATED。候选事务失败回滚，审计中的 SUCCESS 日志不能当成导入提交成功。

日志栈：ModelSpecImportCandidateTransactionWorker.execute → ModelLifecycleService.saveImportedDbtImplementation → ModelSpecAccessService.requireEdit → visibleRows。后者强制 domainId 非空，因此导入允许的未绑定草稿在实现保存时被过滤，返回“模型不存在或不可见”。

补齐正常业务归属后重新预览、重新应用成功；没有修改权限检查。允许未绑定草稿的预览与实际权限读取不一致，作为待修缺陷保留，不能写成已修复产品代码。

## 实际依赖构建

在 Chrome 的“构建本次导入模型”中，只选择：
- biz_dwd_budget_v2。
- biz_dws_risk_monthly_v2。

默认目标环境 dev；选择缺失上游一并构建，页面编译及依赖计划接口成功，确认启动 7 个模型。candidateId=688aa5ed-58ff-459a-94d8-2a76ce2966be，终态 BUILD_FAILED，v3。

| 对象 | 实际 dbt 结果 |
|---|---|
| dim_risk_level_v2、dim_risk_category_v2 | DBT_SUCCEEDED，属于失败批次内成功节点，不冒充整批 VERIFIED |
| ods_budget_v2、ods_risk_info_v2 | MODEL_SCHEMA_STRUCTURE_MISMATCH: column count |
| biz_dwd_budget_v2、biz_dwd_risk_info_v2、biz_dws_risk_monthly_v2 | SKIPPED_DEPENDENCY_FAILED |

两张旧 ODS 都是 0 行，均缺少 10 个 _dts_* 导入追踪字段；现有包要求的结构与它们不同。没有手工 ALTER/DROP/TRUNCATE 源表，也没有重复执行失败构建。两个目标关系仍为 NULL。已询问后续使用 it 配套 Excel 样例还是真实数据，本轮等待数据选择后再决定源表修复与接入步骤。

构建使用了现有运行时，真正执行了 dbt；不是 Liquibase 等锁，也不是 SQL 无法识别。SOURCE 结构检查失败属于执行条件，不应通过将数据质量测试降为 WARN 来绕过。

## 页面与数据保留

- Chrome 154 正常登录及实际页面验收。1366×768 与 390×844 检查执行页均非空白，窄屏 documentWidth=390，无页面水平溢出；固定画布整体缩放不等于手机可读性验收。
- 浏览器 Runtime 未捕获异常。本轮网络捕获的 9 次 HTTP 400 对应总览 8 次缺表与三级页 1 次 dateFrom 参数问题，没有写为全通过。
- 本轮没有重新运行实际 Chrome 95。正式包已构建 legacy 资源；仓库已有对应修复的历史 Chrome 95 证据，但不能代替本轮整个平台 Chrome 95 验收。
- 项目执行仍显示旧实例口径 64.52%；这里只验证取数与新错误态，不宣称三屏完成率已统一。
- 现有 8 张大屏 components_json 哈希与本轮前对照一致，未覆盖客户名称、布局、组件或权限。
- 批次进度弹窗把 SECRET、CREATED、DBT_SUCCEEDED 等部分状态显示为“未知状态”，实际 API 和数据库状态已单独核对；该显示缺口保留待修。

## 证据

发布目录 evidence/ 包含 baseline.json、frontend-tests.json、build-manifest.conf、release-manifest.json、deployment.json、rollback-rehearsal.json、model-import-receipt.json、model-delivery.json、post-import-checks.json、platform-import.log；Chrome 截图及只含接口路径/状态的网络记录放在 evidence/chrome/。密码、令牌和业务截图不入 Git。

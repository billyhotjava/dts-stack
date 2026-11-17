# F3 新流程入口收口与旧执行退役

日期：2026-11-17。范围：用户确认架构/代码 Review 后的三项修复与直接关联的旧代码清理；不代表 F3 全部 Task 或远程业务验收完成。

## 修复结果

| 问题 | 结果 |
| --- | --- |
| 向导仍从旧候选单启动数据计算 | 向导、列表、批量与导入批次共用 `ModelPublishDialog → ModelReleaseProgressDialog → progress/build → ModelStructureBuildService`。该动作只创建表结构。 |
| 执行器允许无计划运行 | 删除 `openManual`；准备项目、领取运行规格和输入回执核验均要求已消费的运行计划。自动恢复只认关联运行计划的记录。Airflow 严格校验 purpose/command/budget/plan；Shell 拒绝旧 `build`、六参数调用和无计划 `run`。 |
| 主界面只读取旧发布单试算进度 | 统一进度服务从 `modeling_pipeline_run / modeling_operational_run_dispatch / modeling_run_plan` 批量投影。固定当前模型修订、校验和、实现修订、环境和执行目标；最近尝试与最近成功提交分别保留。 |

定义发布入口使用 `ModelDefinitionPublicationPanel`，不再串行触发质量、审核、资产登记与数据计算。批量选择中的每个模型独立确认自己的定义版本。

`ModelMaterializationBuildRepository` 只接受 `STRUCTURE_BUILD` 入队，调度器和运行规格消费端再次约束该身份。旧候选单待提交请求被拒绝；已跨外部执行边界的历史请求保留 `UNKNOWN`，不据此宣称底层进程已停止。

主界面不把旧候选单 `PUBLISHED` 或试算成功当作新的生产提交。试算、尚未完成的提交、停止请求、失败重跑分别显示；失败尝试不会覆盖最近已提交且核验成功的记录。成功记录也不承诺当前物理数据完整覆盖业务范围。

## 删除范围

- 删除 `ModelBuildIntentService`、`ModelBuildIntentResource`、`ModelReleaseCandidateBuildService`，退役 `/build-intents` 与 `/release-candidates/builds`。
- 删除发布进度服务中的旧串行发布、质量/评审主操作、候选单数据进度投影与隐式取消旧候选单的分支，退役 `/progress/publish`。
- 删除导入批次旧 `delivery/build` 写接口与前端调用；导入选择读取当前模型后进入共用结构面板。保留批次查询、筛选、分页、导出及明确标为历史的记录。
- 删除 `ModelPublishFlow`、`useStructureBuild`、旧计算按钮、构建依赖预览、作用域汇总、旧证据组合面板、前端批量编译辅助及无调用方的配套样式/类型。
- 删除只验证上述退役流程的测试；用新入口、运行计划强制约束、批量事实投影、历史保留和浏览器用例替换。历史读取、质量模块与原有定义发布测试继续保留。

历史中经过物理核验且仍匹配当前修订与实现的结构证据继续可读，避免表已存在时反复得到无操作的构建请求。旧发布单的数据状态不会因此进入新的运行进度。

未删除历史数据表、已保存版本、共享结构部署台账、取消/停止所需的运行底座；未更改 F2 的接入执行或其他模块入口。历史保留的读写接口不作为新数据计算的旁路。

## 进入运行环境前

1. 在本机完成源码、代码级测试与浏览器组件验证，按路径提交并推送。
2. `.84.99` 开发目录快进至目标 SHA，在干净工作区按 `imgversion.conf` 正式构建/打包。
3. 通过正式部署流程更新运行环境后，再验收真实页面与整栈功能。部署/升级/init 仍需用户确认。

本目录的组件浏览器使用生产组件与固定 API 数据，未连接业务后台。源码通过不能替代真实页面验收；旧 `b2c70a966` 交付包不含本次修复，不得据此视作本次最终交付。

## 验证记录

统一结果记录于 [verification.json](verification.json)。未执行的阶段保持 `NOT_RUN`；失败、跳过和已知基线缺陷单独记录。

最终本机结果：建模前端 173 文件 / 1020 PASS / 5 SKIP；后端与真实 PostgreSQL 145 PASS / 0 SKIP；Airflow 58 PASS；执行包装器 15 PASS 与输出隔离脚本 PASS；Chrome 156、Chromium 95 各 2 PASS；前端旧浏览器构建及实际 CSS 检查 PASS。历史发布审核的既有单测失败另存于 [基线摘录](known-baseline-failure.txt)，不将本轮定向回归说成全仓后端清零。

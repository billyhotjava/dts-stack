# EQP 异步导入身份上下文修复 r5

r4 的真实 Chrome 95 验证已通过旧失败批次取消和 14 个归档模型的导入关联重置；原 ZIP 的新预览为 CREATE 14 / BLOCKED 0。但异步应用最终 FAILED 3 / BLOCKED 11，未生成新模型。服务日志关联号 `5f35af82-f9f5-4015-ba01-f70ba1bb7223` 显示后台 `model-import-apply-1` 线程在 `ModelSpecAccessService.canReadPlan` 调用 `ModelingIdentity.current()` 时没有当前身份。反复重新登录不能为已排队的后台线程建立身份；这是异步执行程序问题。

修复仅在 `ModelSpecImportApplyService.runCandidates` 写入每个对象前，通过 `ModelingIdentityService.openCurrentUser`，按服务端已确认的操作者稳定 ID 重新读取目录信息并打开身份作用域；结束或异常时关闭。逐对象重新校验账号停用、角色/部门变更和对象权限，保留租约、幂等、事务、依赖阻断及重试。身份服务为必需注入项，不提供绕过权限的回退。普通编辑、发布和数据权限规则不变。

红灯测试用真实单线程执行器与身份服务证明后台身份为空。新增用例验证排队后读取最新用户信息、账号停用和角色撤销阻止写入、两个独立对象之间撤权立即生效、异常后复用线程不残留身份。最终后端回归见 `regression-r5.json`；前端及接口代码与已验证 r4 相同，沿用其 75 项前端、5 项接口契约和类型检查结果。

影响范围为 ZIP 导入与失败重试的对象写入，权限风险按 HIGH 处理。GitNexus 已刷新并执行方法/类影响检查，但此类返回空 UID，部分方法未索引；不把未解析到调用者当作无影响。补充源码调用核对：`apply/retry → execute → runCandidates → candidateWorker.execute`。提交前执行 staged detect_changes 和人工差异审查。

正式发布版本 `2.2.3-eqp-import-20261018-r5`，在干净已提交 SHA 上使用 `builds/dts-build.sh --image dts-platform dts-platform-webapp --legacy` 构建两个正式 ARM64 镜像和导出清单，检查实际 JAR 中的身份调用与归档恢复代码、前端资源、镜像 ID、源码 SHA、TAR 和清单校验和。通过原 `/data/dts-stack/docker-compose.legacy.yml`、项目 `dts-stack` 部署，仅更新两个应用服务，沿用用户既有部署授权。不重跑 init、不改 ZIP、不替换 dbt 运行环境、不修改现有 ODS 数据表。

本次无数据库迁移或回填；部署前备份数据库及版本配置。健康检查失败时使用原 Compose 恢复 r4 镜像与配置。既有 r3 发布已实际执行过镜像回退；r5 不额外重建环境演练，记录为 GAP。通过界面执行的导入恢复和新草稿是独立业务操作，镜像回退不会自动撤销。容器部署和真实页面的重试、导入、构建结果单独记录在正式构建目录与部署审计目录，源码测试不代表业务验收已完成。

最终验证已包含并行提交 `cf502348b` 的默认 2,000 模型额度和 `4b9f0460e` 的离线维护边界，以及对应的安全、编排和接口测试；后端 470 项、38 个测试类通过。

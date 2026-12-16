# F6/S3/T03 打通Notebook归档与后台运行衔接

[在脚本开发页集成工作台与承载节点切换](README.md) · 平台开发 · 1.5 人日 · `IN_PROGRESS`

**输入**　T01 会话接口、`ScriptStudioService.java`、`DevScriptAsset.java`、`AirflowScriptExecutionRunner.java`。遵循 [Sprint 共同约定](../../../../README.md#共同约定)。

**工作内容**　
1. 扩展 `DevScriptAsset` 的 `scriptType` 白名单，新增 `NOTEBOOK` 类型（支持存储 `.ipynb` 文件路径引用与 JSON 快照版本），在「我的脚本」筛选器与列表中可查看已归档的 Notebook 资产及版本号。
2. 在平台侧提供「将工作区 `.ipynb` 归档为脚本版本」接口。校验开发权限、会话归属和文件路径，在会话运行期间经该用户的 Jupyter Server Contents API 读取已保存内容，调用 `ScriptStudioService` 创建或保存版本，并记录来源节点、镜像和提交说明。流程为保存、归档、核对版本、停止会话。
3. 设计并预留长时训练后台执行衔接契约：针对归档后的 `NOTEBOOK` 版本，定义经 Airflow + `papermill` 在指定海光节点无头执行并回写 `DevScriptRun`（状态、日志、输出 `.ipynb`/HTML 产物路径）的执行器接口与配置项，避免长时训练受浏览器关闭影响。

**完成条件**　用户可将工作台中的 `.ipynb` 一键归档到「我的脚本」形成可回溯版本；`DevScriptAsset` 兼容历史 `SQL / PYTHON / SHELL / SPARK` 数据无迁移破坏；后台无头执行契约文档与接口骨架通过单测评审。

**验证记录**　2026-12-15　已验证模拟 Contents API 读取并调用脚本资产服务创建 NOTEBOOK。待核对真实归档版本、跨用户拒绝、历史脚本兼容和后台无头执行契约。 现场结果登记到 [C15](../../../../it/README.md#c15)。

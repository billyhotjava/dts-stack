# 交付与验收

- packages/：四个当前正式模型包、校验和及原构建依据。
- content-index.json：业务输入、模型包、大屏和字段映射清单，候选屏带独立状态。
- delivery-manifest.json：正式包、源码快照、来源提交及文件哈希。
- provenance/：大屏来源。
- acceptance/：静态检查和业务验收记录，已通过与未执行的阶段分开说明。

本次不重新打包，不替换历史验收结论。历史技术日志、旧编译元数据和回归输入放在 [技术目录](../../_tools/datagovernance/README.md)。

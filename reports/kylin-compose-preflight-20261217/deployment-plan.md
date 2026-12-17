# 172.10.2.103 首次部署验证计划

源码/镜像批次：`af948b678b8bd69ae3d68814e4bfca45b367ed94` / `20261217105230`。

已准备与镜像同提交的正式配置包：`dts-stack-af948b678-config.tar.gz`，SHA256 `4ce640a568f5ee2e200bfac35ef7490ae07bacf0da78fa143d31e47b61ad4871`。

目标路径：`/data/dts-stack`，目前不存在。使用原始 `docker-compose.legacy.yml` 和正式 `init.sh legacy app` 入口。

默认建议：基础域名 `dts.local`，独立随机初始化密码；服务域名按仓库脚本生成。三员账户的首次登录策略沿用产品初始化逻辑。

服务：`dts-admin`, `dts-admin-webapp`, `dts-airflow-init`, `dts-airflow-scheduler`, `dts-airflow-triggerer`, `dts-airflow-webserver`, `dts-analytics`, `dts-dataservice`, `dts-dbt`, `dts-elasticsearch`, `dts-ingestion`, `dts-kafka`, `dts-kafka-ui`, `dts-keycloak`, `dts-mdm`, `dts-openmetadata`, `dts-openmetadata-ingestion`, `dts-openmetadata-init`, `dts-pg`, `dts-platform`, `dts-platform-webapp`, `dts-proxy`

已检查的宿主端口：80、443、5432、8585、18090、18092、38012，以及仅本机的 19092；已有 httpd 使用 58080，未发现端口冲突。

当前 11 个 DTS 镜像保留；正式版本配置要求的 8 个基础镜像已在本机冻结 ID/digest、导出并传至服务器，正在逐项验证导入及基础运行。

初始化会生成证书、站点配置、数据库、Keycloak realm 和持久化目录，并启动 Compose 管理的服务。没有已有 DTS 数据需要迁移；保留当前归档和镜像身份作为重现依据。

dbt 镜像现有 `NOT_CERTIFIED` 限制保持有效；部署验证不会绕过认证门禁，不能将基础运行通过等同于 dbt 模型业务通过。

按 AGENTS.md，首次部署和运行 init 前需要用户确认；当前只完成准备和诊断，尚未运行 init。

# ODS 旧文件表默认值兼容与重建保护发布计划

## 范围

基线：dbebe52ab。只更新 dts-platform 及交付包中的 services/dts-dbt/macros/dts_schema_only.sql。
镜像名称与标签只读取已提交的 imgversion.conf，平台仍使用 dts-platform:1.0.0。
不修改接入写入器、Compose、现场凭据或业务数据；不执行删表、DROP DEFAULT、回填或数据库迁移。

## 修复与边界

- 八个保留技术文本字段在模型未声明默认值时，可复用接入留下的完整字符串字面量默认值。
- 仅 ODS 的 _dts_import_time 无时区时间字段接受接入生成的上海时间表达式。
- 业务字段、未知表达式、非上海时区、字段结构和权限检查继续阻断。
- Java 与 dbt 宏应用同样的正反例；运行宏的精确 SHA 许可保留历史版本。
- 已归档模型若仍有 ACTIVE 重建，普通接入不能修改该目标。
- 原表和数据保持原样，旧预览可能因默认值分类产生新指纹；升级后重新检查和发起构建。
- 旧表仍须由有权限的管理员确认归属；有数据的旧表仍须独立确认数据就绪。
- 本轮不修改绑定接入任务的技术追溯上下文写入方式，不能把本次兼容修复宣称为该独立缺口的修复。

## 验证

证据目录：builds/offline/ods-default-fix-20261105/。
RED：Java/真实 PostgreSQL 31 项测试中 3 项按预期失败；真实 dbt 45 例暴露默认值错误放行。
GREEN：同一 31 项通过，真实 dbt 45 例通过，原 OID、行内容、列结构和 DEFAULT 均不改变。
额外运行既有 ModelOdsRuntimeCompatibilityTest、OdsPreparationServiceTest、内部请求测试，核对宏许可和历史 ZIP。
索引已按要求执行 impact/detect-changes；原索引损坏且落后，限额刷新 180 秒未完成，不以其不相干调用图宣称安全；另按 Git diff 和真实调用入口核对。
源目录的默认 Compose 预检受 Docker Compose v2 缺失和未配置开发密钥影响；实际 legacy Compose 已用节点现有 Compose v1 与现场 .env 解析通过。

## 正式构建和升级

1. 提交、推送修复；临时保存原有未跟踪资料目录，构建前确认 v2.2.3 工作区干净和源码 SHA。
2. 通过 builds/dts-build.sh --image dts-platform --legacy --opmanager-output 正式构建并打包。
3. 核对镜像标签、镜像 ID、源码标签、构建清单、交付清单和文件校验和。
4. 用正式包的 dts-upgrade-lite plan 核对风险，再 apply 更新 /data/dts-stack；保留现场 Compose/config/env。
5. 升级包含停机和 PostgreSQL 冷备，由正式升级器管理容器；不做容器内补丁。
6. 核对容器健康、平台只读健康接口、部署宏与包校验；页面业务验收单独报告。

## 回滚

旧平台镜像和运行宏已保存到 /opt/prod/s10/releases/ods-default-fix-20261105/rollback/。
previous-platform-image.tar 保留原正式标签，previous-platform.json 记录旧 ID 和 dbebe52ab 源码版本。
发布前演练加载旧镜像后核对标签 ID，再加载本次正式镜像，运行容器在演练期间不变。
运行文件回滚使用本次 dts-upgrade-lite 的 backup 目录，经其 rollback 入口恢复，不手工覆盖部署文件。
本次没有 schema/data migration，代码回滚不要求撤销业务 DDL；若升级后另有业务写入，不能盲目恢复数据库冷备。
镜像加载演练和实际升级证据以交付目录日志记录为准，未执行部分不得记为 PASS。

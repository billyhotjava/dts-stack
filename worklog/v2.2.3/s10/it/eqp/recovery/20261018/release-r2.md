# 设备模型导入修复 r2 发布计划

授权：用户确认“按照你建议开始重建和部署”。开发、构建固定在远程 `/opt/prod/s10/v2.2.3`；部署固定在 `/data/dts-stack`，原 Compose 项目 `dts-stack`。

## 构建范围

- 源码基线 `82c569e0b67ed48486cc9b0bace12f9196ca7b55`；最终 Git SHA 以正式构建清单为准。
- 镜像：`dts-platform:2.2.3-eqp-import-20261018-r2`、`dts-platform-webapp:2.2.3-eqp-import-20261018-r2`，ARM64。
- 下载接口改用现有 quietRequest 和固定 blob 响应类型；影响 LOW，一个直接调用点。
- 后端 213 项、前端 65 项、接口源码契约 5 项、TypeScript 检查通过；[记录](regression-r2.json)。
- 通过 `builds/dts-build.sh --image dts-platform dts-platform-webapp --legacy` 构建并导出，`--pack --no-images --legacy` 生成正式运行文件包；不制作 OpManager 升级包。

## 迁移与回退

4 项追加式 Liquibase 迁移：包暂存、分组映射、重导差异、维护方式字段和已导入实现的维护方式回填。启动前备份 dts_platform，保护备份权限，记录校验和。保留现有 14 个模型；不执行模型删除、重置、旧库 ODS 对齐或 init。
[迁移及逆序回退演练](migration-r2-qa.json)使用网络隔离、内存存储的独立 PostgreSQL 和合成记录，验证有效导入回填、SKIPPED/已重置/平台模型保持原方式，以及回退后的基线数据指纹。
应用回退使用原镜像及两个版本配置文件备份，从原部署目录 Compose 重建两个服务。生产默认保留新增数据库结构，不自动删除新导入、暂存及审计数据。旧版对离线维护方式的限制较少，回退期间停止编辑/重导这些模型并评估前向修复。
生产应用镜像切回演练未执行，记录 GAP；SQL 逆序回退已在隔离库通过。发布前校验原镜像和配置备份可用。

## 部署及验收

遵照仓库正常发布手册中的 Compose 手动发布方式，仅应用两个正式镜像版本。正式包解压到 `/opt/prod/s10/releases`，与部署目录分开，先核验包清单及相关挂载文件兼容性。
1. 保存容器身份、挂载、镜像 ID、版本配置和数据库备份。
2. 核验正式镜像源码标签、ARM64、导出 tar 配置 ID、SHA-256 和编译后的修复代码。
3. `.env` 与 `imgversion.conf` 仅更新 `IMAGE_DTS_PLATFORM`、`IMAGE_DTS_PLATFORM_WEBAPP`；核对其他配置字节一致。无应用代码或运行文件的单文件覆盖。
4. 从 `/data/dts-stack` 沿用原项目和 `docker-compose.legacy.yml`，先后端健康再前端，使用 `--no-deps`；不执行 down，不重建其他服务。
5. 核验运行镜像身份、后端健康、4 项迁移、原有模型、挂载与其他容器身份。
6. Chrome 95 真实页面登录，验证逆向建模、现有模型及导入检查，记录请求、控制台和截图。
若挂载运行文件存在本次必需但不兼容的变化，先按正式交付流程处理；不执行容器内补丁。


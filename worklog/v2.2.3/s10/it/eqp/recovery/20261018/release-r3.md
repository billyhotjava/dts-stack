# 设备模型导入修复 r3 发布

用户在其他开发会话推送完成后确认核对最新版本并立即部署。源码基线为 `3dbf6154240f936f649dd0661a5ee9e84dd5822b`，包含来源资产键匹配和 Excel/CSV 配置往返；最终构建 SHA 以正式清单为准。

- 正式构建两个 ARM64 镜像：`dts-platform:2.2.3-eqp-import-20261018-r3`、`dts-platform-webapp:2.2.3-eqp-import-20261018-r3`。
- 使用 `builds/dts-build.sh --image dts-platform dts-platform-webapp --legacy`；交付导出的镜像 tar、正式构建清单和完整验证/校验和记录。
- 相关宿主机运行文件与旧后端提交相比未变化，本次不更新这些文件，不制作运行文件升级包。此前 r2 制包因远端新增提交触发 SHA 保护而停止，未部署。
- [最终回归记录](regression-r3.json)：来源资产键映射、CSV 往返、实际设备包完整依赖、构建、预览、应用、恢复、离线开发包导出。接口契约及 TypeScript 通过。
- 4 项追加式迁移沿用同一份 SQL；[迁移及回退演练](migration-r2-qa.json)已通过。

部署从 `/data/dts-stack` 使用原项目 `dts-stack`、原 `docker-compose.legacy.yml`。先备份当前 `dts_platform`、`.env` 和 `imgversion.conf`，保存模型 ID、挂载和容器身份；两个版本文件仅更新对应镜像键，其他字节一致。加载正式镜像 tar 并核对 ID，先后端健康再前端，均使用 `--no-deps`。
不执行 init、模型删除/重置、旧库 ODS 对齐或数据卷操作，不重建其他服务。验收确认 4 项迁移、现有模型和挂载保留、其他服务容器 ID 不变、运行镜像源码 SHA 一致，以及 Chrome 95 真实页面。

应用失败时用已保留的原镜像与版本配置恢复两个服务，默认保留追加的数据库结构和审计记录。生产镜像切回演练未执行，记录 GAP；数据库迁移逆序回退已在隔离库演练。发布和真实页面结果写入该次正式构建的 deployment-verification 文件。


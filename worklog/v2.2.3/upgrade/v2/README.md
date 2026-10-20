# v2 升级操作入口

- [第一阶段：启动全部 DTS 容器](phase1/README.md)。新版本已部署、旧 PG 已拷入；包括镜像备份恢复、PG 权限修复、容器启动和诊断。
- [第二阶段：保留业务数据并接续现场配置](phase2/README.md)。包括大屏/用户/查询依赖对账、旧配置副本、`.env`/MDM/资源迁移预览、受控应用和回滚、现场业务验收。

现场使用完整正式附件中的 `upgrade/`，两阶段共用根目录的 Shell 工具与 SQL。第一阶段入口为 `/data/dts-upgrade-tools/upgrade/v2/phase1`；第二阶段入口为 `/data/dts-upgrade-tools/upgrade/v2/phase2`。原外部设置文件和维护回执保留，不迁入交付目录。

# v2 升级操作入口

> 现场升级请使用 [v3](../v3/README.md)：只保留新节点拷库测试与生产原地升级两种方式实际用到的脚本。本目录其余内容为历史记录。

- [第一阶段：启动全部 DTS 容器](phase1/README.md)。新版本已部署、旧 PG 已拷入；包括镜像备份恢复、PG 权限修复、容器启动和诊断。
- [第二阶段：保留业务数据并接续现场配置](phase2/README.md)。包括大屏/用户/查询依赖对账、旧配置副本、`.env`/MDM/资源迁移预览、受控应用和回滚、现场业务验收。

现场使用完整正式附件中的 `upgrade/`，两阶段共用根目录的 Shell 工具与 SQL。第一阶段入口为 `/data/dts-upgrade-tools/upgrade/v2/phase1`；第二阶段入口为 `/data/dts-upgrade-tools/upgrade/v2/phase2`。原外部设置文件和维护回执保留，不迁入交付目录。

- [platform / ingestion 退役迁移一键处理](phases3/README.md)。拷入旧库后 ingestion 卡在 `20260801_03`、platform 卡在 `20260801_05/07` 或未被创建时使用；先按其中一节在第一次启动前迁入旧站点密钥，再 check、apply，并按 `screen-clearance.tsv` 处理大屏密级。
- [生产服务器原地升级](inplace/README.md)。在同一部署目录升级：备份镜像/目录/命名卷，替换产品文件与 compose，保留 `.env` 值和 `config/`，补齐新增 `.env` 键，加载新镜像；启动后按 phases3 处理退役迁移；支持一键回滚。

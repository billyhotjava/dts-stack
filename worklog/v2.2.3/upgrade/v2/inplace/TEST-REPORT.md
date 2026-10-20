# 原地升级工具验证记录

位置：116.204.84.99 `/opt/prod/s10/v2.2.3`，分支 v2.2.3。

## 离线测试（2026-10-21）

`tests/test-inplace.sh` 使用伪 Docker/Compose（容器、镜像标签、命名卷保存在状态目录），真实文件、tar、sha256 及仓库 `bin/lib/dts-runtime-files.sh`。12 例通过：help、backup 缺少确认、backup 成功（容器停止、目录逐项一致、按标签保存镜像、只备份项目命名卷、校验和）、备份目录已存在、plan（保留每一行现场 `.env`、IMAGE 更新与新增、项目名、fernet/AES 形态、字面默认与引用、出站=入站令牌、密钥不写入 env-plan.tsv、MDM KEEP_SITE、新文件 ADD、旧 DAG 归档、目标不变）、未知 `.env` 规则停止、项目未停拒绝、apply（文件、权限、`.env`、镜像、DAG 归档、dbt 目录权限）、计划后漂移拒绝、缺镜像时目标不变、rollback（目录、原镜像标签、卷恢复，升级树改名保留）、备份损坏拒绝。

变异检查：取消 config/ 保留或令牌配对时，测试分别在 "mdm not kept"、"token pair differs" 失败；未改动的对照全部通过。

真实环境演练见下节。

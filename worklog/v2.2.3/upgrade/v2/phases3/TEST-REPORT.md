# phases3 源码验证记录（2026-10-20）

位置：116.204.84.99，`/opt/prod/s10/v2.2.3`，分支 `v2.2.3`；基线 `a78fe26b75db067d598eb64349da85f30cf6d8cb`。

本轮只新增 phases3 的入口、说明、测试和本记录。不修改 phase1/phase2 的函数、SQL 或应用迁移；复用既有 phase2 07 归档逻辑和 01/02 五项保留清单。没有操作两机部署目录、真实容器、数据库或镜像。

验证命令：

```bash
bash -n worklog/v2.2.3/upgrade/v2/phases3/01-fix-platform-ingestion.sh
bash -n worklog/v2.2.3/upgrade/v2/phases3/tests/test-phase3.sh
bash worklog/v2.2.3/upgrade/v2/phases3/tests/test-phase3.sh
```

24 项控制流程测试通过：help、只读检查、正常执行、缺少确认、附件缺失、Docker 读取失败、PG 未启动、项目不匹配、镜像配置不匹配、非 ARM64 镜像、备份失败、归档失败、保留清单差异、依赖未就绪、ingestion 不健康、platform 不健康、缺少迁移记录、MARK_RAN、镜像 tag 漂移、运行中的孤立服务、输出已存在、输出位于部署内、非法超时及多 Compose 文件。

测试使用真实临时目录、gzip、SHA256 和原五项清单比较；Docker/Compose 及退役归档入口使用模拟实现。验证了失败后的禁止继续执行、备份完整性、原 Airflow 保持停止、ingestion 先于 platform 启动。模拟退役入口只验证编排边界，不重新证明数据库 SQL 正确性。

当前完成的是源码语法及离线控制流程验证。新增入口未在真实 06patch 数据、完整容器启动或页面上执行，未生成包含 phases3 的正式附件，未发布变更。两台环境正在由操作者重建，待其通知后再安排只读检查与经确认的维护演练。

正式附件必须在新增文件提交、工作区干净后使用已有 `package-upgrade-tools.sh` 生成；不能用先前不含 phases3 的附件或未提交源码当正式交付。

## 补充修改（2026-10-20 晚）

依据 06patch 冷复制模拟的预演审查，入口做两处修改：

1. ingestion/platform 在 Liquibase 失败后处于重启循环，停服务时可能恰好不在 `docker ps` 中。现在无论是否列出都纳入 `compose stop`，再对其全部容器执行 `docker stop`，确认状态不是 running/restarting/paused 后才备份和清理。
2. 迁移核验后新增第 8 步：解析实际 Compose 配置的 depends_on，按依赖顺序以 `--no-deps --no-build` 启动依赖 ingestion/platform 而尚未运行的服务（v2.2.3 legacy Compose 中为 dts-platform-webapp），Airflow 及只经 Airflow 依赖的服务不启动；全部就绪才写 COMPLETE。

测试同时修正：原用例的 8 处 `! grep` 否定断言在 `set -e` 下不会失败，实际未起作用；改为显式失败的 `absent`，并拆开 `[[ ]] && (( ))` 形式的断言。新增 restart_loop_stuck、dependent_health 两例，success/override 增加"目标容器在清理前被 docker stop"和"webapp 在 platform 之后启动、Airflow 未启动"的断言。

验证：`bash -n` 两个脚本通过；`tests/test-phase3.sh` 26 例全部通过；把修改前的入口放进新测试，success 用例失败，说明新断言有效。仍为离线控制流程验证，真实容器与数据库执行待冷复制模拟。

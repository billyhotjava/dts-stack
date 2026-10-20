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

## 84.99 冷复制模拟实测与 Airflow 恢复（2026-10-21）

两轮均为：84.99 停栈、备份原 v2.2.3 PG 目录，冷拷 25.38 的 06patch PG 目录后按现场方式启动，再由操作者执行 phases3。84.99 保持自身 `.env`（PG 账号与 Keycloak 密钥与 25.38 一致，4 个加密密钥不同）。

- 第一轮：25.38 库无接入任务，ingestion 直接通过；platform 停在 `20260801_05`（MODELING_PLAN_VERSION_REVIEW_RETIREMENT_BLOCKED）。首次 check 因 07 未放行 `20260724_09` 的 binding 触发器失败，修复见 4eaad2c8e；之后 apply 写入 COMPLETE，三个退役 changeset EXECUTED，五项 MATCH，platform-webapp 就绪。
- 第二轮（复现现场）：启动前用 `upgrade/simulation/fieldsim-selectors.sql` 插入带选择器的任务。ingestion 停在 `20260801_03`（INGESTION_DIRECT_DBT_RETIREMENT_BLOCKED，02a 归档 0 行），platform 因等待 ingestion 健康未启动。check 预览含 2 条选择器任务；apply 时 ingestion 正在重启，被显式 docker stop；归档 2 条选择器及旧建模数据，177 个 changeset 全部 EXECUTED，五项 MATCH，写入 COMPLETE；空白选择器任务保留。

第二轮后 Airflow 按当时设计保持停止，需人工启动。现增加第 9 步：迁移与下游服务就绪后恢复执行前在运行的 Airflow 服务并等待就绪，DAG 暂停状态不变；`--hold-airflow` 保持停止。新增 hold_airflow、airflow_health 两例，success/override 断言 Airflow 在 webapp 之后启动、迁移期间未被启动或重建，共 28 例通过；改动前的入口在新测试的 success 用例失败。

未完成：大屏浏览器验收、加密密钥迁移后的数据源查询验证，以及第 9 步的真实环境执行。

## 第三轮模拟、站点密钥与大屏可见性（2026-10-21）

第三轮由 Claude 按现场步骤执行：84.99 停栈并移出第二轮 PG 目录，25.38 停栈冷复制（7197 个文件，内容/属主/权限清单一致）后恢复；84.99 只起 PG 插入选择器样例，再按原方式启动。ingestion 停在 `20260801_03`，`start.sh` 报 platform 依赖的 ingestion 容器 unhealthy，platform 未创建，与现场一致。check 通过；操作者执行 apply：COMPLETE，三个退役 changeset EXECUTED，五项 MATCH，platform-webapp 就绪，第 9 步恢复 Airflow 三个服务。

验收中发现两项非本入口缺陷、但现场必然遇到的问题：

1. 大屏不可见：25.38 导入的设备大屏密级为 CONFIDENTIAL，创建人 gaoxin 人员密级 GENERAL。06patch 对创建人不做密级检查，v2.2.3 要求人员密级覆盖大屏密级，大屏从列表消失、打开 403。另外该屏 12 个组件含 `{{DATABASE_ID}}`，密级迁移 FAILED。gaoxin 调为 IMPORTANT 并重新登录（令牌中的密级只在登录时签发）后可见，绑定数据源后恢复正常。
2. 站点密钥：84.99 保留自身 `.env` 时，platform 无法解密旧库数据源密码（Tag mismatch）。用 `site-secrets.sh` 迁入 25.38 的 4 个密钥后恢复；内置 biadmin 数据源会自行重新加密，自建数据源不会。

据此新增 check/apply 的两项只读提醒（screen-clearance 报告、platform 解密失败提示）及 README 的密钥迁移步骤和常见问题。测试新增 clearance_warn、clearance_unavailable、decrypt_warn，共 31 例通过；在 84.99 真实库执行 check，报告正确给出 `2 CONFIDENTIAL creator:gaoxin IMPORTANT OK`，并对启动时那次解密失败给出提示。

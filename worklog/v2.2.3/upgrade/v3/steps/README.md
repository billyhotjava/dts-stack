# steps：分步执行 platform / ingestion 退役迁移

现场操作手册是同目录的 `steps.html`（浏览器打开）。本文件给维护脚本的人看。

## 与 `fix-platform-ingestion.sh` 的关系

`fix-platform-ingestion.sh apply` 一次跑完全程，中途失败只能从头再来。这里把同样的流程拆成 10 步：每一步可以单独执行、重跑；某一步失败后，现场手工处理完，可以用 `mark-done.sh` 记录，然后接着走下一步。

`fix-platform-ingestion.sh` 保持原样，没有改动。两边的流程逻辑各有一份：修改其中一边的检查或步骤时，要同步修改另一边。共用的部分只有 `lib/`（退役脚本、保留清单采集与比对、锁状态判定、着色与汇总）和 `sql/`，两边都直接调用。两边还共用同一把项目锁（`/data/dts-upgrade-evidence/fix-platform-ingestion-locks/`），不能同时对同一套部署运行。

| 步骤 | 对应 apply 的阶段 | 改动 |
|---|---|---|
| `01-check.sh` | 预检、`[1/9]` 预览、提醒、空间 | 只读；建立运行目录 |
| `02-stop.sh --yes` | 依赖与空间复查、迁移守卫、`[2/9]` 停服务、外部客户端 | 停服务 |
| `03-backup.sh [--again]` | `[3/9]` 全量备份、保留清单基线 | 写备份 |
| `04-prepare.sh --yes` | `[4/9]` 释放残留锁、归档清理、索引修复 | 改库 |
| `05-compare.sh` | `[5/9]` 比对保留清单 | 只读 |
| `06-resume.sh` | 恢复其他服务（只等 platform/ingestion 的依赖） | 起服务 |
| `07-start.sh` | `[6/9]` 先 ingestion 后 platform；已健康的跳过 | 起服务 |
| `08-verify.sh` | `[7/9]` 核对退役 changeset | 只读 |
| `09-dependents.sh` | `[8/9]` 依赖服务、启动后比对、大屏密级快照 | 起服务 |
| `10-airflow.sh [--resume-airflow]` | `[9/9]` Airflow、COMPLETE | 可起 Airflow |
| `mark-done.sh --run DIR --step NN --note TEXT` | 记录手工完成 | 只写记录 |
| `status.sh --run DIR \| --output DIR` | 查看进度与下一条命令 | 只读 |

`common.sh` 是共用函数，由各步骤 `source`。

09 遇到单张大屏来源配置缺失（例如 `{{DATABASE_ID}}` 未替换）时，写入 `screen-classification-failures.tsv`，汇总可用和待修复数量后继续下一步。待修复大屏保留 `MISSING` 状态和访问限制；数据库/服务故障、过期快照、迁移未结束或密级降低仍停止。修复绑定后可单独重跑 09，重新生成清单。`COMPLETE` 表示升级流程已结束，有大屏例外时仍需后续验收。

和 apply 的几处不同：
- 02 在停服务之前重新检查依赖、空间和迁移状态，因为两步之间可能隔了很久。
- 02 重跑时只会往"要恢复的服务"清单里追加，不会覆盖。
- 06 除了恢复 02 停掉的服务，还会启动没有在运行的依赖服务。
- 07 跳过已经健康、镜像也正确的服务。
- 03 没有基线（由手工完成）时，05 会停下，09 会跳过比对并给出 WARN。

## 运行目录

01 在 `--output` 下新建 `fix-platform-ingestion-steps-<时间>-<进程号>`：

- `run.env`：01 的选项（目标、项目、Compose 文件、`--timeout`、是否 `--drop-old-models`、Airflow 选择），由后面各步 `source`。
- `steps/NN-名称.log`、`.attention.txt`：每一步的输出和需要关注的行；`.done`（`how=script` 或 `how=manual note=…`）、`.failed`（时间、退出码、阶段）。每一步都要求上一步有 `.done`。
- 其余文件与 apply 的证据目录相同：`console.log`、`summary.txt`、`advisories.txt`、`services.txt`、`depends-on.tsv`、`images.tsv`、`resume-services.txt`、`held-services.txt`、`pg-cluster.before.sql.gz`、`before/`、`prepare*/`、`after*/`、`comparison*`、`migrations.tsv`、`runtime.tsv`、`dependents.tsv`、`airflow.tsv`、`COMPLETE` 等。

## 测试

`tests/test-steps.sh` 用 `tests/test-fix-platform-ingestion.sh` 里的 Docker/Compose/退役脚本替身（运行时读取，两边保持一致），覆盖以下情况：
- 完整流程，以及步骤顺序和 `--yes` 的要求；
- 失败后重跑，失败后手工记录再继续；
- 02 重跑、03 重复备份、07 跳过已健康的服务、platform 修复后重跑；
- 验收后再启动 Airflow；
- 项目锁被占、空间不够、依赖不健康；
- `status.sh` 的输出，以及 01 失败时的提示。

`bash tests/run-tests.sh` 会自动包含它。

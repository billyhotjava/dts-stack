# F2 Review 修复 ARM64 交付记录（2026-11-17）

本批修复源码为 `2f215bc21104d9a930e1b159eb64dd590ff9a154`，已 commit/push。84.99 `/opt/prod/s10/v2.2.4` 已 fetch 并快进到同一 SHA，构建前后分支为 `v2.2.4`、工作区干净。修复与删除范围见 [实施记录](../../features/F2-数据集成完善与稳定性治理/assets/review-fixes-20261117.md)，本机验证见 [verification.json](review-fix-20261117/verification.json)。这份交付记录后续单独提交，不改变受测与构建源码。

## 正式构建与编译产物

```sh
DTS_BUILD_EXPECTED_SHA=2f215bc21104d9a930e1b159eb64dd590ff9a154 bash builds/dts-build.sh --legacy --image dts-admin dts-platform dts-ingestion dts-platform-webapp dts-addax dts-airflow-om --no-save
```

| 正式配置标签 | ARM64 镜像 ID 前缀 | 结果 |
| --- | --- | --- |
| `dts-admin:1.0.0` | `0407ed1bfefe` | PASS |
| `dts-platform:1.0.0` | `17dd4715a3b6` | PASS |
| `dts-ingestion:1.0.0` | `7de862358817` | PASS |
| `dts-platform-webapp:1.0.0` | `15eaceb15ed1` | PASS |
| `dts-addax:6.0.8` | `b72e00a92088` | PASS |
| `dts-airflow-om:2.9.3-om` | `1d51a9ab1587` | PASS |

6 个标签逐字匹配受测 SHA 的 imgversion.conf；所有镜像的源码 label 均为该完整 SHA，Addax 额外具有运行协议 label `com.yuzhi.dts.ingestion.runtime-contract=1`。前台正式构建启用 `LEGACY_BROWSER_BUILD=1`。正式清单为 `builds/legacy-dist/build-manifest-20261117110354.conf`，完整镜像 ID、配置摘要和编译 JAR 证据见 [images.json](review-fix-20261117/images.json)。

直接检查正式 ingestion JAR：包含新提交路径、版本漂移/调度恢复校验、执行 DAG 冲突与镜像协议字段；不存在旧批量 DAG 重建、旧定时登记和专用模型作业方法。JAR SHA256 为 `1fefc6c94f6c7eae18124b27c9b4fd7d2dee73a0049b50ab37d586f4524a2f2a`。这证明新代码进入正式编译产物，尚不代表运行实例已切换。

## 运行文件包与升级预览

```sh
DTS_BUILD_EXPECTED_SHA=2f215bc21104d9a930e1b159eb64dd590ff9a154 DTS_BUILD_TIMESTAMP=20261117110354 bash builds/dts-build.sh --pack --legacy --no-images --output /tmp/f2-runtime-2f215bc21.tar.gz
```

包大小为 101584027 字节，SHA256 为 `1c875a090e0f15ab7376ac2475f1bcd585a97f64bcac18e243b001cd758834cc`。使用本次正式构建清单，未混用旧批次。该包不含镜像 tar；6 个已核验镜像在 84.99 本机，完整离线镜像交付仍为 NOT_RUN。

解包后核对 imgversion.conf 和 `ingestion_operator.py` 与同 SHA 源码一致。运行模块 SHA256 为 `4b589e591c70b98073b321e5a2bc55f61bb3bb8b321981b9cb285628be9a488c`。Airflow 运行模块通过部署目录挂载，必须与新后端、writer 镜像一起更新，镜像 label 不能替代挂载文件校验。

正式 `dts-upgrade-lite plan` 预览位于 `/tmp/f2-upgrade-plan-2f215bc21/report.html`；运行文件校验和与 PostgreSQL 17→17 兼容检查通过，风险列表为空。唯一需更新的产品运行模块是上述 `ingestion_operator.py`，处置为 BACKUP_AND_UPDATE；现场业务模型与定制配置保留。包、模块和计划详情见 [package-and-plan.json](review-fix-20261117/package-and-plan.json)。本轮未执行 apply、init 或容器重启。

## 实际运行与下一步

本轮前后核对 7 个相关容器 ID、image ID、启动时间完全不变；它们仍运行 `36cc36af5a346c36cb290a187202e937f9cb3aed`。当前挂载模块 SHA256 为 `324c34141ce23a4951357253d86f23df34e14ed3b92a1a7a6f8764c24d3ab63a`，与本批新模块不同。不能把当前页面或旧运行结果作为本批修复的功能验收。

部署、整栈功能测试与真实页面验收均为 NOT_RUN。下一步按正式升级计划备份并升级 84.99 `/data/dts-stack`、重启相关服务，再用独立合成数据验证新 submissions、版本漂移重试、暂停恢复、真实 writer 镜像身份和取消停止回执。升级前再次核对运行收敛，升级后核对容器实际 image ID 与挂载模块摘要；存量父调度通过草稿/准入重新发布。

该运行环境操作须用户确认，因为 [AGENTS.md](../../../../../AGENTS.md) 明确要求：“部署、升级或重跑 init 前须经用户确认”。此前只读检查 running/queued 为 0，不能替代实际升级时的再次检查。

# 密级检查失败后的修复与收尾

适用现场：数据库结构升级和服务启动已完成，`fix-platform-ingestion.sh apply` 在
`classification-check` 失败，原证据目录没有 `COMPLETE`。保留原库、备份和证据，
通过正式交付包更新应用；不要重跑 init、旧模型清理或整段 apply，也不要手写完成标记。

## 应用补丁

- analytics 新迁移不纳入已归档大屏；旧任务中的归档项记为 `SKIPPED_ARCHIVED/SKIPPED`。
  失败项按数据库游标轮转，服务重启后仍会访问后面的项；每个实例的后台和管理调用串行。
- platform 为消费者 SQL 复用现有 AST 校验，单独支持 `MAKE_DATE` 和带排序的 `ARRAY_AGG`；
  检查所有参数和排序表达式中的函数、子查询和来源。建模与质量检测策略保持原规则。
- 原 06patch 密级仍作为下限；不会把解析失败、无数据库绑定或未知来源当作“无需校验”。

先在远程开发目录的 `v2.2.3` 分支完成测试、提交和推送，再从干净提交构建。
正式入口为 `builds/dts-build.sh`；本修复只需 `dts-platform`、`dts-analytics` 的 legacy 镜像
及本工具包。标签取已提交的根目录 `imgversion.conf`。同标签会更新镜像指向，构建前保存
原镜像和 ID；源码 SHA、镜像 ID、清单、归档校验和都必须保留。部署按正式交付流程进行，
发布到 `/data/dts-stack` 前须经现场负责人确认。不要用容器内覆盖文件或开发目录挂载代替发布。

## 明确修复导入占位符

`fix-platform-ingestion.sh bindings` 只将选定大屏 JSON 中 **键为 `databaseId` / `database_id` 且值恰为
`{{DATABASE_ID}}`** 的位置改为明确指定的数据库 ID。不会修改 SQL 字符串、现有数值绑定、
密级、用户权限或历史版本。目标数据库必须有平台数据源身份；数据库映射不会自动猜测。

宿主机只需原 v3 的 Bash/GNU 命令、Docker/Compose，不需要 Python、jq 或 psql。
递归 JSON 处理、预览、事务和审计均在现有正式 PG 容器中执行；不增加容器或联网安装依赖。

先核实数据库及其平台数据源，再对照预览中的大屏 ID、组件路径和绑定数量。
所有命令都在远程鲲鹏服务器执行；`V3` 指向正式发布的完整工具目录，`E` 在部署目录之外：

```bash
bash "$V3/fix-platform-ingestion.sh" bindings preview --target /data/dts-stack \
  --screen 32 --screen 40 --screen 47 --database-id <已核实的数据库ID> \
  --output "$E/binding-preview"
```

预览生成权限受限的 `plan.json` 及校验和，包含原始配置，按数据库备份等级保管。
`plan.json` 里的 `paths` 可定位每一处修改；发布版本中的占位符只作提示，不改写历史。
确认计划并冻结大屏编辑后，执行：

```bash
bash "$V3/fix-platform-ingestion.sh" bindings apply --target /data/dts-stack \
  --from-evidence "$E/binding-preview" --output "$E/binding-apply" --yes
```

整批操作在一个 PostgreSQL 事务内锁定和核对原记录及数据源身份，写入既有 `UPDATE` 审计。
任意一条已变化则整批不改；重做预览，不要改校验和绕过检查。修改后清除旧快照，后台旧迁移
按同一任务重试生成快照。已发布版本若仍含占位符，通过现有应用发布流程发布修复后的草稿，
保留历史版本；本次已知大屏 40 需要此步骤。大屏 32、47 是否发布以预览为准。

在内容未被后续编辑时，可按批次回退：

```bash
bash "$V3/fix-platform-ingestion.sh" bindings rollback --target /data/dts-stack \
  --from-evidence "$E/binding-apply" --output "$E/binding-rollback" --yes
```

回退同样有事务、变化检查和审计；保留后台可能已经提高的密级，清除快照等待重新计算。
自动密级补算不算内容编辑；用户编辑、发布或记录变化需要先审查，工具拒绝强行覆盖。
命令被中断且提交结果不明时，先核查审计和证据，不能直接重复 apply。

## 只复查与收尾

新入口 `recover-classification.sh` 不部署、不启动/停止服务、不改库、不重做数据准备。
需要原 apply 完整证据、有效备份和保留清单；新输出目录不能与部署或原证据重叠。
正式工具包中的 `CLASSIFICATION_IMAGE_COMMIT` 必须与两个修复镜像的 revision 一致；
`SOURCE_COMMIT` 记录工具自身提交，允许只更新运维工具而继续使用已验证的正式修复镜像。

```bash
bash "$V3/fix-platform-ingestion.sh" recover-classification \
  --target /data/dts-stack --from-evidence "$OLD_EVIDENCE" \
  --output "$E/recovery-check" --classification-wait 600
```

复查核对：Compose 与 `imgversion.conf` 的镜像、运行容器镜像 ID、ARM64 架构、源码 SHA、
PG/platform/analytics/ingestion 健康状态、已执行的退役迁移、全部在用大屏快照与平台一致且
上游有效、当前发布版本没有数据库占位符。Airflow 必须保持停止。

复查后保留清单的差异在 `comparison/*.diff` 中。绑定修复会产生预期的大屏差异，必须和
绑定修复计划/审计逐项对应；用户、权限、身份及其他内容变化也要核实。
目录中的 `preservation-review.sha256` 是稳定差异摘要。冻结编辑、核实差异后才能收尾：

```bash
bash "$V3/fix-platform-ingestion.sh" recover-classification \
  --target /data/dts-stack --from-evidence "$OLD_EVIDENCE" \
  --output "$E/recovery-complete" --classification-wait 600 \
  --complete --yes --accept-preservation-sha256 <已审查的差异摘要>
```

没有差异时省略 `--accept-preservation-sha256`。有新的差异则摘要改变，工具拒绝完成。
完成标记只写入新的恢复证据；原失败记录不变。默认检查不写 `COMPLETE`。
技术复查通过后仍须验证 21 个原大屏的查询、显示、发布版本、创建人及授权用户访问，
确认原密级不降低。最后经用户确认，仅恢复原证据 `held-services.txt` 中的 Airflow 服务。

540 个无可信历史密级的平台对象保留为独立定级待办，不能统一赋予低密级来消除告警。

## 验证入口

```bash
bash "$V3/tests/run-tests.sh"
DTS_RUN_PG_TEST=1 bash "$V3/tests/integration-classification-check.sh"
DTS_RUN_PG_TEST=1 bash "$V3/tests/integration-screen-bindings.sh"
```

集成测试使用已加载的 `postgres:17.6`，无网络、无端口、无部署或宿主机数据挂载，
仅用临时文件系统保存测试数据，结束后删除专用测试容器。不会启动另一套应用服务。

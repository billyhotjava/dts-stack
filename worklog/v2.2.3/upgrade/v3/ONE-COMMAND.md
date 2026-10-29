# 一条命令执行 06patch → v2.2.3 原地升级

`upgrade-all.sh` 统一调用 v3 现有的备份、安装和 `steps/`，数据库迁移 SQL 不另写一套。
开发服务器是新鲲鹏 `116.204.84.99`（`192.168.0.87`）；旧版测试服务器是
`116.204.25.38`（`192.168.0.20`）。现场操作仍以实际目标服务器为准。

## 准备交付物

本次工具包放在 `/data/dtsbackup/20261029`。日期目录是这次操作的固定标识，跨过零点也不改。
目录结构如下，部署包必须通过正式构建入口生成，镜像与部署包的源码提交一致：

```text
/data/dtsbackup/20261029/
  dts-upgrade-v3/             # 完整工具包，含 SOURCE_COMMIT 和 SHA256SUMS
  pkg/
    dts-stack/               # 正式 v2.2.3 no-images 部署包内容
    extra/                   # release-manifest.json、files-checksums.txt 等
  images/
    *.tar                    # 正式构建入口逐镜像导出的 Docker save 归档
    SHA256SUMS
  evidence/                  # 总入口自动建立，每次 apply 使用一个新运行目录
```

工具包提交由 `dts-upgrade-v3/SOURCE_COMMIT` 标记；应用版本取
`pkg/extra/release-manifest.json` 的 `sourceCommit`。工具可单独更新，应用镜像必须与应用部署包一致。
昨天构建的两个 **06patch** 镜像不能混作 **v2.2.3** 的整套升级镜像。

新流程不需要修改或 source `dts-upgrade.vars`。它从 `--bundle` 取 pkg/images，默认在其 evidence 下留档。

## 预检

```bash
bash /data/dtsbackup/20261029/dts-upgrade-v3/upgrade-all.sh check --target /data/dts-stack --bundle /data/dtsbackup/20261029
```

预检只读，临时文件写在系统临时目录，退出后清理。检查正式工具校验和、部署路径和 Compose 项目、
容器实际镜像与标签、数据挂载覆盖范围、部署包文件校验和、归档校验和与配置 digest、
Linux/ARM64 架构、正式标签、DTS 镜像源码提交。已有第三方镜像可以复用，DTS 镜像若复用也须有匹配的 revision。
现场 Compose 与产品文件不同时只打印差异提示和文件 SHA，不把可能含明文凭据的原文件差异写到控制台。

只有工具包、尚未放齐部署包/镜像时，可先检查主机：

```bash
bash /data/dtsbackup/20261029/dts-upgrade-v3/upgrade-all.sh check --target /data/dts-stack --host-only
```

`HOST ONLY` 通过只代表目标和挂载检查通过，**不代表交付物齐全或可以升级**。
工具接受部署目录内的数据、项目命名卷，以及 Docker socket、dbt 临时运行目录、只读系统时区等特殊挂载。
Kafka 等镜像声明的空匿名卷会先验证为空，并在停服务后复查；不会删除数据卷。目录外业务 bind mount、外部或非空匿名数据卷、作为独立挂载点的部署根目录会停止，须先明确备份恢复方案。

## 执行全部阶段

维护窗口内冻结用户入口及外部写入，确认旧建模流程不再使用。核对现场端口、主机名和挂载差异后，执行：

```bash
bash /data/dtsbackup/20261029/dts-upgrade-v3/upgrade-all.sh apply --target /data/dts-stack --bundle /data/dtsbackup/20261029 --accept-compose --yes
```

`--yes` 确认停机、冻结外部写入及旧建模流程不再使用；`--accept-compose` 确认用正式产品 Compose 替换现场文件。
如果不指定后者且确有 Compose 差异，会在冷备和生成计划后停止。完整差异保存在运行目录的
`plan/compose.diff`（权限受限），核对后以 `resume --accept-compose --yes` 继续。
不要在执行期间并行手工操作同一项目的其他升级入口或修改交付物。

默认仅执行 v3 必需的旧建模退役；只有确认全部旧模型都要归档清空并重新导入时，才另外加 `--drop-old-models`。
默认不恢复 Airflow。可用 `--timeout 600`、`--classification-wait 600` 调整等待时间。

执行顺序：

1. 完成上述预检，再创建 `evidence/upgrade-all-<时间>-<进程号>`。
2. 保存实际容器镜像 ID 和原始引用映射；停栈并冷备部署目录及项目命名卷，校验备份。
3. 生成并保留产品文件、配置和 DAG 变化计划。
4. 加载已核验镜像；在替换文件前核对实际加载 ID、架构和 revision，再安装产品文件并合并 `.env`。
5. 核对最终 Compose 的服务到镜像映射，按依赖顺序启动基础服务；暂不启动 ingestion/platform 及其消费者和 Airflow。
6. 顺序执行 `steps/01..10`：数据库/角色备份、保留清单、旧建模归档、顺序启动 ingestion/platform、迁移和密级检查、依赖服务收尾。
7. 输出 `TECHNICAL COMPLETE`、待修复大屏例外、证据目录和原先运行的 Airflow 服务清单。

目录与数据库备份会占用较多空间；备份脚本会在停栈前估算冷备空间，迁移步骤另检查数据库备份和迁移空间。
归档中的旧镜像即使已经没有标签也会保留；回滚只恢复备份清单中原有的引用，不生成新的 DTS 版本标签。

## 状态、续跑及回滚

把下面的 `<RUN>` 换成终端打印的完整运行目录：

```bash
bash /data/dtsbackup/20261029/dts-upgrade-v3/upgrade-all.sh status --run <RUN>
bash /data/dtsbackup/20261029/dts-upgrade-v3/upgrade-all.sh resume --run <RUN> --yes
bash /data/dtsbackup/20261029/dts-upgrade-v3/upgrade-all.sh rollback --run <RUN> --yes
```

续跑校验原工具、部署包、镜像和运行清单，保留首次冷备，跳过已经完成的迁移步骤。
修改交付物后不能直接继续原运行；需要恢复原输入或安排新的升级。
产品文件安装中断不盲目重做，须先检查或回滚。未完成的冷备同样不会被覆盖或冒充完整备份。
回滚通过原 `inplace-upgrade.sh rollback` 恢复目录、原始镜像映射及命名卷，服务保持停止；
核对恢复结果后再用旧版本正式启动入口启动。脚本不会自动恢复整个数据库。

保留 `<RUN>/console.log`、`FAILED`、`backup/`、`plan/` 和 `migration.path` 指向的迁移证据目录。
有错误时先看失败阶段、对应步骤日志和 attention 文件，再处理原因并续跑。

## 技术完成之后

`TECHNICAL COMPLETE` 与 `COMPLETE` 不是页面验收。已知单张大屏来源配置异常会列在
`screen-classification-failures.tsv`，该屏仍受访问限制；系统错误、过期快照和密级降低仍停止。
验收原有大屏、查询、资源和用户权限，处理待修复项后，再通过部署目录 Compose 恢复原先运行的 Airflow 服务。
不要用不带服务名的 `up -d` 或 `start.sh` 提前恢复全栈调度。

## 开发与离线测试

```bash
bash worklog/v2.2.3/upgrade/v3/tests/run-tests.sh
```

工具包内同样执行 `bash tests/run-tests.sh`。正式 package.sh 会附带同一提交的
`tests/fixtures/dts-runtime-files.sh`，原地升级用例不会因缺少开发仓库而跳过。
这些测试使用真实文件、归档和校验和，以及 Docker/Compose/迁移入口替身；不代替真实整栈升级和恢复演练。

## 本次验证记录（2026-10-29）

新鲲鹏开发目录执行正式 `tests/run-tests.sh`：15 组全部通过，代码文件在测试前后未变。
其中新增总入口 31 个场景、原地升级 19 个场景；51 个 Shell 文件通过 `bash -n`。
真实新鲲鹏 `--host-only` 预检通过；时区只读挂载和 Kafka 空匿名卷均有回归。
测试覆盖校验和与源码版本不一致、服务到镜像映射错误、标签漂移、从镜像 ID 创建的旧容器、
非空匿名卷拦截、损坏备份、安装前 ID 校验、失败续跑及模拟回滚。
GitNexus 未索引这些 Shell 函数，符号影响为 UNKNOWN，以入口调用链、Git 文件范围和上述运行测试补证；
全量索引刷新成功，但已有全文检索存在 Invalid UTF-8 降级，不将图谱空结果当成无影响。
真实整栈升级、真实数据库回滚和浏览器验收未执行，均为待验证项，不能由模拟通过替代。

## 从 node1 收集正式交付物并备份 node2

在 node2 的工具目录运行 `bash prepare-node.sh 192.168.0.87`。
标准 OpenSSH 在终端提示主机指纹及 root 密码；已有免密登录时不再询问密码。
脚本不保存密码。使用 SSH 连接复用完成后续传输。
node1 必须先准备好同日期目录的正式 `pkg/`、`images/` 和完整工具包。
`--source-bundle /绝对路径` 可以指定 node1 上其他已核验正式交付目录。

脚本首先保存 node2 当前正在运行的 DTS Compose 项目镜像至 `rollback/`，按实际镜像 ID 导出，
保留 containers.tsv、images.tsv 原始标签映射及 SHA256SUMS；不备份其他项目（如 Portainer），
不停止容器、不加载新镜像。已有完整 rollback 只校验并保留，绝不覆盖。
单独备份当前运行镜像可执行 `bash prepare-node.sh --backup-only`。
这只是镜像回退点；完整数据库/配置回滚仍需升级时生成的冷备。

随后 node1 在开发构建目录导出正式交付清单中的镜像，核对标签、实际 ID、源码 SHA、
架构和导出结果；传输后先校验归档和文件路径，再将 pkg/images 发布到 node2 日期目录。
任一错误保留临时目录供排查，不把不完整交付物标记为准备完成；不会直接开始升级。
node1 的工具及源交付物先由新鲲鹏统一正式构建、打包和发布；混合提交镜像会被拒绝。

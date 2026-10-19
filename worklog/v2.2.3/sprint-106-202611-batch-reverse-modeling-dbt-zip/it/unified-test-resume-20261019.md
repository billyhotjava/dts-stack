# Sprint-106 续测与启动故障排查（2026-10-19）

## 结果与受测版本

远端鲲鹏 `/opt/prod/s10/v2.2.3`、分支 `v2.2.3`；
源码基线 `408631087b4017b874c9841ebcde47145c9ba6dc`，另含本会话的发布权限测试修正。
Sprint 仍为 IN_PROGRESS，不代表正式镜像或页面验收完成。

- 后端相关 100 个测试类、550 项：548 通过、0 断言失败、2 错误、0 跳过。
  主源码 1631 文件及测试源码 831 文件编译完成；Maven 因两个错误退出 1。
  [按测试类汇总的原始结果](unified-test-results-20261019.json)。
- 两个错误均来自 `ModelArchiveDeliveredPackagesTest` 的历史 integrated ZIP：
  EQP 清单声明业务 54、技术 23，实际业务 11、技术 3；
  PJM 同样声明业务 54、技术 23，实际业务 43、技术 20。
  历史 ZIP 的 SHA 与 HEAD 相同；没有放松严格校验、改写样例或跳过用例。
- 501 根模型限制 3 项、发布动作 4 项、真实 Spring 对象创建 1 项均通过。
  已审批批次夹具补齐独立发布人 charlie 的规划维护权；
  新增“有发布角色但无维护权仍不可发布”的拒绝用例。生产权限逻辑未放宽。
- 正式构建入口 `bash tests/run-contract-tests.sh`：27 / 27 通过。
  `python3 builds/test_write_release_metadata.py`：5 / 5 通过。
  这些隔离契约测试不能视作真实部署或回滚演练。

日志：`/tmp/s106-resume-unified-final.log`、`/tmp/s106-resume-contracts.log`。
数据库用例使用本会话独有、带任务标签的临时 PostgreSQL，不使用正式数据库。

## Spring 对象创建失败

对象为 `modelSpecImportPreviewJobService`。修复前的真实 Spring 上下文测试复现：
`BeanCreationException` → `No default constructor found` →
`NoSuchMethodException: ModelSpecImportPreviewJobService.<init>()`。

服务同时存在生产构造器与带 Clock 的测试构造器，Spring 未能确定注入入口。
另一会话已提交并推送 `408631087`：为生产构造器标注 `@Autowired`，
新增 `ModelSpecImportPreviewJobServiceSpringTest`，真实上下文回归由红变绿。
本会话核对该修复，将其纳入上述整批回归。其余本轮变更的多构造器 Spring 组件
已检查，均有显式注入入口。此前直接 new 对象的单测没有覆盖构造器注入选择。

12:56（Asia/Shanghai）只读核对时，部署容器 `48ae867bad57…` 为 healthy、0 次重启，
实际镜像 ID 为 `sha256:219a64198d1a1715e67b5aae6209e320269bf0dce049f4f9938fa0b1ac862e5e`，
OCI revision 为旧提交 `ba34dc7f80419a7178a7c48b017d3f3db1e1e895`。
旧镜像健康不能证明修复后的新镜像已启动。
本会话没有重启、升级或修改部署目录、运行容器及 imgversion.conf。

## 规模检查探针

以下均使用默认限额、进一步字段选择后的源码，结果全部 OK：

| ZIP | 原始 dbt 模型 | 转换业务模型 | 技术节点 | 列数 | inspect ms | heapPeak MiB |
|---|---:|---:|---:|---:|---:|---:|
| pjm-x4.zip | 252 | 172 | 633 | 3888 | 1293 | 170 |
| pjm-x8.zip | 504 | 344 | 1253 | 7776 | 1169 | 285 |
| pjm-x16.zip | 1008 | 688 | 2493 | 15552 | 1779 | 468 |
| pjm-x32.zip | 2016 | 1376 | 4973 | 31104 | 3656 | 874 |
| pjm-wide-1500.zip | 63 | 43 | 168 | 2463 | 166 | 75 |

wide 档为单模型 1500 列。heapPeak 是各堆池 MXBean 峰值之和，不是 RSS 或同步总堆峰值。
928 → 874 MiB 是两次观察值，不能据此宣称满足内存优化预算或真实导入 SLA。
选择性读取与完整 PJM 读取的转换结果、包校验和一致性回归已通过。
日志：`/tmp/s106-resume-scale.log`。

## 既有独立工具产物的断网验证

使用用户另行构建产生的 `builds/dts-platform/dts-dbt-check.zip`，本会话没有重新构建。
在 Java 21、1 GiB 工具堆、`--network none` 环境执行原始 shell launcher，
不连接平台或数据库。

- ZIP SHA256：`7b06c74fd00ddff53e7f4d7d67a2ff95d349aa7309ec31e409a1bfd2c6ddedcb`。
- 原始平台 JAR SHA256：`b1d9a9e33c080f5e7aff10c30d08bfc266f1240634a7adab33fc043cb7bcc352`。
- 工具 JAR SHA256：`60cab241a0ff5cfbc301b2b10b0a2f31b0bb80e77b5df7629db6a91a01d3b4a0`。
- 外层 sidecar、distribution.json、内层 SHA256SUMS 均核对一致。
- PJM JSON：43 个业务模型、168 个技术节点、0 ERROR、0 WARNING，退出 0。
- XLSX 为有效 OOXML，包含“汇总”“问题明细”，标准输出未混入日志。
- 工程目录校验后 --pack 退出 0，产出 83 条目 ZIP，SHA256 为
  `4b622ad86b2d495d01c5960b41617bd10a232b1f07641443504f8267afc78d3e`。
- 原 ZIP、目录打包报告、打包后回读的 packageChecksum 一致：
  `1029a55a36674c8f68c30c63ed4b0d10d2625fa2d05147369ab472c50553629d`。
- 无 kitVersion 的空 JSON 按预期退出 2；有效旧版 kit 回读产生
  MODEL_IMPORT_KIT_SNAPSHOT_UNAVAILABLE 警告，仍以 0 错误退出 0。
- DBT_RUNTIME_NOT_CERTIFIED 为现有 INFO，不能解释为完成 dbt 运行认证。

工具报告 toolVersion=2.2.3-SNAPSHOT、toolCommit=unknown，既有 JAR 无 git.properties。
因此只用 SHA256 证明其与原平台二进制对应，不能认定来自 408631087 或后续受测提交；
正式交付还须核对构建清单。没有重打标签或向 JAR 注入元数据。Windows launcher 未执行。
日志及提取目录位于 `/tmp/s106-resume-offline-*`。

## 其他记录与验收边界

首次整批续测因共享 target/classes 在测试编译时消失而中断，发现另一会话同期运行 Maven；
该次不计业务失败或通过。最终整批等待另一会话结束后执行，并持有正式构建的 Maven 工作区锁。

额外探索了未纳入正式 runner 的 5 个历史构建脚本测试：Addax runner、磁盘、
legacy、Maven 环境、多镜像与 git pull。原样运行均因临时仓库漏复制 runtime helper 失败。
补依赖的探索又暴露旧 Git/离线依赖/容器调用/交付清单夹具不兼容现行入口。
本轮已撤回这些探索修改，原测试与断言均保留，未将它们计为通过；日志留在 /tmp。

前端 153 项、tsc、15 个新增 TS/TSX 的 Biome、Python 生成器 2 项，沿用之前完成的记录；
本轮没有前端源码变更，未重复报告为新一轮测试。

另一会话的 5a339b0d8 已提交忽略历史 OpManager 输出目录，本轮开始时工作区干净；
本会话没有删除该目录或修改忽略规则，此处更新之前检查点的 clean 阻塞记录。

正式交付包/镜像构建：本会话 NOT_RUN，仅核对上述既有独立工具。
修复后容器发布与启动、真实页面、Chrome 95、500 模型实际构建、
300/295 实际审核发布、连续重导和真实回滚：NOT_RUN。
仍须沿正式构建/交付流程发布，升级或 init 遵守用户确认边界。

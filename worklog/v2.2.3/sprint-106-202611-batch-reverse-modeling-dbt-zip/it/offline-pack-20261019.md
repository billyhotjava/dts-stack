# S106 F1-T03 校验后打包实现记录

环境：远程鲲鹏 root@116.204.84.99，/opt/prod/s10/v2.2.3，分支 v2.2.3。

## 实现

- --pack 校验目录的不可变内存快照，错误时不生成 ZIP。输出必须在工程外，CREATE_NEW 防覆盖，写入失败清理本次文件；源工程不改写。
- 排除隐藏文件、各层 profiles.yml/profiles.yaml、logs、run_results.json 及清单声明的相对排除路径。跳过符号链接；扫描深度/数量、单文件、展开总量及压缩量有界，使用共享 ModelImportLimits。目录与 ZIP 同类超限返回相同错误码。
- PackageContractInventory 同时接入平台上传检查与离线工具；核对来源、来源列、模型、模型列、dbt 测试，以及技术模型/业务分类数量。数值类型错误或计数不符阻断；声明计数却无 manifest 时拒绝静默转成源码解析。
- PJM 实际口径：10 来源/405 来源列，63 模型/1329 模型列，135 测试；20 技术模型、43 业务模型（8 维度/10 事实/10 汇总/15 应用）。技术模型计数不包含宏、测试等其他技术对象。
- 新包生成 package-contract.yml；已有清单保留并核验、追加 checkedBy。SOURCE_AND_OFFLINE_ARTIFACTS 的自有模型文件与 manifest raw SQL 不一致时阻断，兼容换行和首尾空白。输出 archiveSha256 是最终 ZIP SHA256，与内部 packageChecksum 分开。
- findings 保留原字段与四参数构造方式，增加可选文件、行号及修复建议；rootCauses 按级别/错误码/原因/建议合并。无法可靠确定的行号留空。
- CLI 参数严格校验，stdin 有界并清理临时输入；镜像命令使用专属 Logback 配置将日志写 stderr，stdout 只输出文本结果或一个 JSON 文档。JSON 模式 pack 返回 PackResult，普通 check 维持 Report 结构。
- 共享 ArchiveInspectionException 影响分析 HIGH、16 个使用点，保留原构造方法与错误码；仅增加可选文件/模型上下文。HTTP 状态处理方式不变。检查入口为 LOW；反射启动入口和测试调用另做人工核查。

## 验证

- RED a0bd667d7：清单 6 项在旧实现上失败；--pack/run 测试因缺少入口编译失败，日志 /tmp/s106-contract-counts-red.log、/tmp/s106-pack-red.log。
- 最终 Maven：PackageContractInventoryTest、ModelPackageOfflinePackTest、ModelPackageOfflineCheckTest、ModelPackageCheckCommandTest、ModelPackageDirectorySnapshotTest、DbtModelArchiveInspectServiceTest、LegacyTsvModelPackageAdapterTest、SafeZipExtractorTest、PackageConventionRulesTest、PackageRetirementReaderTest，54 项全部通过，无跳过。日志 /tmp/s106-pack-final.log。
- 初次三次完整链路的用例超过 JUnit 默认 15 秒，被中断。为这个含多次 PJM 校验的用例类设置 120 秒后通过；生产 SQL 解析预算未改变，尚未据此证明 2,000 模型性能目标。
- 额外独立 JVM 证据：非默认 archive-bytes=60000000 时旧配置的 stdout 含日志、JSON 解析失败；新配置 stdout 可解析、错误数 1，日志在 stderr。以编译后的源码类路径及资源执行，未打交付 JAR。
- GitNexus 影响分析与提交前变化检测证据位于 /tmp/s106-gitnexus-evidence。源码 diff 检查通过。

## 尚未完成

源码 YAML 字段声明与产物的额外逐字段比对、--kit 快照匹配与旧工具版本提示、xlsx、独立分发、2,000 模型/60 秒性能验收。S105 F2-T04 错误码目录仍为 DRAFT，无统一目录可接入。F1-T03 保持 IN_PROGRESS。

源码/测试：PASS。正式构建/交付包：NOT_RUN。容器部署：NOT_RUN。真实页面：NOT_RUN。

工作区另有来源未确认的未跟踪 builds/opmanager-legacy-dist/，未修改、未纳入提交。正式构建需先满足用户要求的干净工作区；本切片未操作 /data/dts-stack。

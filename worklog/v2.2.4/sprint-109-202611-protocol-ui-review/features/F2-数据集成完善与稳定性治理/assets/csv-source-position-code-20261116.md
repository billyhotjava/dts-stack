# CSV 导入原始记录位置（2026-11-16）

归属 F2/S6/T02，保持 IN_PROGRESS；F2 仍为 4 DONE / 20 IN_PROGRESS / 33 DRAFT。本文补充[原文件行查询](file-source-row-implementation-20261116.md)的 CSV 运行位置生产，不代表完整类型兼容、历史数据追溯或 F3 联调完成。

## 实现行为

受管 CSV 文件在最终 Addax 作业中使用 `dtscsvreader`，为每条输出追加原 CSV 记录序号，显式写入 `_dts_row_number`。记录从 1 开始并包含表头、空记录与被跳过的记录；引号内换行属于同一记录。短记录补 NULL，多余字段明确失败，重复内容分别保留。只有受管文件启用，原任务的公开连接器类型及普通 CSV 作业保持现有行为。

解析仍使用 Addax 6.0.8 自带 Commons CSV，字段类型转换复用其 StorageReaderUtil。写入回调放在转换器的异常捕获范围之外，避免写入失败被错误当作坏行跳过。I/O 失败保留 cause 并按读取边界呈现；输入和解析器使用 try-with-resources 释放，不增加重试。业务清洗、码表转换、去重仍由 F3 统一实现。

作业冻结 `CSV_RECORD`、规则版本 1、源列宽及接入服务的 FileParsingLimits：50 MiB、100000 数据记录、1024 列、2000000 数据单元格、单字段 32767 字符、文本总量 32000000 字符；任务自带的 sourceLimits 不能放宽服务端预算。CSV 预解析同时补上稀疏行按表头补齐后的单元格上限检查，避免短行绕过内存预算；支持 BOM 后的带引号表头和文件末尾的空引号记录，拒绝字段中间起引号、结束引号后拼接非分隔字符等歧义格式。

正式 Addax Dockerfile 包含读取器源码、描述文件、固定版本 txtfilereader 依赖及原生测试；没有新增镜像名或标签。部署时须同时交付已验证的接入服务与 Addax 镜像。旧镜像不具备新插件，禁止将本机 Java 测试当作镜像已交付的证明。

## 本机验证

编码和单测均在 `/opt/prod/s10/s10-stack`，分支 `v2.2.4`。

- Java 21：CsvParseServiceTest 5 项、ManagedExcelRowPlanTest 5 项、AddaxJobServiceTest 57 项、FileSourceRowServiceTest 12 项，共 79 项通过，无跳过。
- Java `--release 17`：固定 Addax 6.0.8 依赖编译读取器并打出独立测试 JAR，8 组原生检查通过，覆盖空记录、引号换行、BOM、跳过记录、超预算/超宽失败、写入失败与文件释放、Job.prepare/split 到 Task 的配置传递。
- 开发中两项失败已修复并重新执行：作业生成的 reader 外层为不可变 Map，改为在 content 中替换副本；原生测试按真实 Job 生命周期补上 prepare 后再 split。写入失败回归还发现原字段转换工具会捕获下游回调异常，已将回调移出该范围并验证异常原样传播。

命令、源码摘要和影响分析见[结构化证据](../../../it/f2-data-integration/csv-source-position-verification-20261116.json)。本批没有前端改动，没有重复执行上一批前端检查。

## 影响与待完成项

修改前 AddaxJobService 为 MEDIUM（8 处直接依赖，包括任务服务、表操作、回滚和 REST 入口）；CsvParseService 为 MEDIUM（6 处，包含上传、预检、任务和原值查询）。F2 README 为 CRITICAL（75 处文档引用），已在追加记录前告警；任务文档为 MEDIUM。Dockerfile/JUnit 入口的 UNKNOWN 通过正式构建脚本、COPY/编译入口及实际执行测试补证，不能解释为无影响。

提交前在本机仅用于校验的临时副本对本批源码独立建索引，防止其他 session 未完成改动混入分析；源码摘要与编码目录核对。最终 scope=all 为 13 个文件、69 个变化符号，无 partial/truncated=true；4 个运行 Java 文件均被识别。新类的影响查询为 UNKNOWN，已通过真实作业调用、插件描述文件、Addax SPI 和实际测试 JAR 补证；流程枚举仍有全局预算及跨语言推断限制，0 个受影响流程不表示无调用。完整统计与限制记录在结构化证据中。

旧 CSV 批次的技术序号可能来自原写入顺序，不能自动认定为新规则的原始记录位置。历史来源核验、完整目标类型兼容、F3 消费、其余 F2 编码仍待完成；本批不提升 Task 状态。远程功能测试、Chrome95 页面验收、ARM64 正式构建、交付包、部署及业务验收均未执行。

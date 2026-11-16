# Excel原始行号代码与本机验证（2026-11-16）

归属：F2/S6/T02，状态IN_PROGRESS。执行本机编码/单测、commit & push、84.99 fetch与快进到同一SHA、远程功能验证/ARM64构建的新流程；部署及镜像约束继续保留。

## 行为与范围

- 托管XLS/XLSX由ExcelReader读取时附带原Sheet的一基行号，经作业显式字段映射写入暂存表`_dts_row_number`；缺行、空白行、跳过行不导致后续来源行号重排，重复内容保留各自行号。
- 复用既有批次最终提交读取技术行号的路径，不改业务列、不增加模型DDL或清洗表达式引擎。F3继续唯一承担业务清洗与确定性去重。
- 仅托管Excel启用；原有未托管Excel和CSV作业保持原字段宽度。CSV精确来源行号、原值查询、完整类型保真及F3消费接口仍待实现，本记录不证明这些能力已完成。
- 正式交付需同一源码版本的ingestion与Addax镜像一起验证；新作业启用的读取器参数不能由旧Addax镜像执行。不得以运行容器补丁替代正式构建。

## 本机证据

工作目录`/opt/prod/s10/s10-stack`，分支`v2.2.4`。

1. `source/`执行`MAVEN_OPTS=-Xmx2g ./mvnw -q -pl dts-ingestion -am -Dtest=AddaxJobServiceTest,ManagedExcelRowPlanTest -Dsurefire.failIfNoSpecifiedTests=false test`：57+4项JUnit通过，失败/错误/跳过均0。覆盖托管XLS/XLSX映射、默认Excel与CSV作业不加字段。
2. 按Addax正式Dockerfile相同的`javac --release 17`方式编译两份读取器补丁及`ExcelHelperSparseCellTest`，运行其main：10组全部通过，含真实XSSFWorkbook缺行/空白行/重复行/跳过行及Task参数传递。
3. Addax依赖仅用于本机单测：从只读历史归档提取6.0.8固定JAR，完整归档SHA-256与本分支`builds/offline-deps.manifest`一致（`52b0c34fd2b0bdc544bbc83e147e731b6b3cccd4befe4784d7ee16805dd54775`）。未修改历史目录，临时JAR不入Git或交付产物。

开发单测不替代跨库提交、真实文件运行与ARM64验收。远程功能测试、正式镜像/交付包、容器部署及真实页面/业务验收：NOT_RUN。

## 影响分析与任务状态

修改前GitNexus：ExcelHelper为LOW，AddaxJobService为MEDIUM（8个直接依赖）；ExcelReader及测试入口为UNKNOWN，已以Reader SPI、Task调用、Dockerfile编译入口和实际执行补证，未将空调用集当作无影响。提交前对已暂存与其他session未暂存的全部变更执行detect_changes：122个符号、26个源文件，结果无partial/truncated，报告风险LOW；新类及测试已被识别。全仓流程提取存在预算上限，affected_count=0不代表无调用，风险仍以修改前impact和实际回归为依据。

本切片只提交所属文件；其他session的F3源码保留。任务汇总：4 DONE / 20 IN_PROGRESS / 33 DRAFT，不作为编码完成率。

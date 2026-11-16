# Excel读取器失败资源释放（2026-11-16）

归属F2/S5/T01，保持IN_PROGRESS，汇总仍4 DONE / 20 IN_PROGRESS / 33 DRAFT。执行本机编码/单测、提交推送、84.99同SHA验证的新流程。

## 问题与修复

ExcelReader仅在完整读取成功后关闭ExcelHelper；工作簿打开、Sheet选择、行读取或发送下游失败都会绕过关闭。新增真实坏文件用例先在旧实现上失败，`/proc/self/fd`显示对应上传文件的描述符仍未关闭。

ExcelHelper实现AutoCloseable，Task以try-with-resources覆盖打开和整个读取过程。关闭时工作簿与输入流分别受资源作用域保护，一项关闭失败仍会尝试另一项；关闭完成清空工作簿、输入流、迭代器与公式计算器引用。部分打开、重复关闭均可处理；关闭I/O错误保留cause转换为Addax错误，原读取/写入失败保留为主异常。

未引入重试、兼容框架或吞错降级；未改变字段/行号语义。本修复也不意味着已将WorkbookFactory全量加载改为流式读取。

## 本机验证

使用前批同一组经清单校验的Addax 6.0.8依赖，以`javac -proc:none --release 17`编译ExcelHelper、ExcelReader及ExcelHelperSparseCellTest，运行测试main。

- 修复前：新坏工作簿用例失败，证明文件句柄泄漏；失败后原异常沿调用链传播。
- 修复后：13组全部通过，含既有10组与下游写失败、无效Sheet、坏工作簿3组。验证失败后该文件无打开的Linux描述符，且原失败类型/对象未被清理过程覆盖。
- 未修改ingestion业务源码，不重复运行前批已通过的61项JUnit。

修改前GitNexus：ExcelHelper LOW，1个直接调用方为ExcelReader.Task.startRead；ExcelReader及测试main入口UNKNOWN，已用SPI、Dockerfile编译/测试入口与实际执行补证，未认定为无影响。提交前detect_changes(scope=all)识别193个变更符号、29个源文件（含其他session），无partial/truncated，报告风险LOW；本批close/startRead及新增失败检查已识别。全仓流程提取仍有预算上限，不以affected_count=0证明无调用。

本机临时日志：`/tmp/f2-excel-cleanup-before.log`、`/tmp/f2-excel-cleanup-after.log`；它们不是交付产物。远程功能验证、ARM64正式镜像/交付包、容器部署及页面/业务验收均NOT_RUN。

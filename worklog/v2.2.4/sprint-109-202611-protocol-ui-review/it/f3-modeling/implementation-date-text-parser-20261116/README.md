# 日期文本容错解析源码子范围（2026-11-16）

状态：源码、选择性回归与组件验证PASS；完整F3/S11/T02及正式交付未完成。

沿用原fieldExpressions与dbt编译器，新增PARSE_DATE及4个明确格式选项。严格验证年月日、闰年及空值，输出标准日期文本或NULL；目标类型与显式转换在保存规划、直接编译两条入口检查。原5函数SQL、映射、去重和独立定义发布语义保留；界面在原字段清洗内选格式，读取服务端同一白名单。未知函数/格式只读保留，删除须明确操作。

## 验证结果

最终后端38套、468项通过（Platform458、Common10），0失败/错误/跳过。包含70项真实PostgreSQL回归：定义发布24、历史恢复24、设计历史5、定义输入12、本片日期SQL5。不是把70项都称为日期新增数据库测试。新日期单元7项；原表达式、dbt编译、确定去重与执行规划回归均保留。参见[摘要](test-summary.json)、[选择清单](backend-selected-tests.json)、[最终日志](maven.log)。

前端19套、182项通过，5项原有跳过、0失败；日期新增9项。最终文案微调后，17项重叠相关回归再次通过，不与182相加。完整TypeScript及3个直接修改文件的Biome检查通过；见[前端日志](frontend.log)、[最终文案回归](frontend-final-copy.log)、[类型检查](typescript.log)、[Biome](biome.log)。

TDD包含原实现不支持日期、格式能力子集未遵循、原逻辑源键cast丢失等失败证据。8层真实PostgreSQL最初复现规划内存耗尽：不是SQL文本超限，而是输入子查询展开。加入标量SELECT OFFSET 0优化屏障后，保留8层深度和原内存条件通过。没有把OFFSET/LIMIT称作扫描预算，没有抬高内存或用重试隐藏问题。生成SQL的ref仅在QA用连接临时表替换，参数绑定原始数据并回滚；不等于完整dbt运行或千万级测试。

Chrome156.0.8078.79与Chromium95.0.4638.0均通过：1366/390宽度、服务端格式子集、修改/重开/排序、保留INPUT映射、目标类型错误反馈、未知规则只读及显式清除，JS/console/异常网络为0。窄屏保持原表格区域内横向滚动，页面不溢出。见[browser-current](browser-current/result.json)、[browser-chrome95](browser-chrome95/result.json)及对应截图。临时验证页使用实际清洗组件、表达式服务和原加工表样式，周边表格单元为固定夹具；不是认证完整页面、业务后端保存或数据验收。最初夹具favicon和遗漏样式已纠正后重跑，不把夹具修复冒充产品CSS改动。

## 范围与剩余项

[本片契约](../../../features/F3-数据建模完善与模块解耦/assets/date-text-parser-contract-20261116.md)及[source-hashes](source-hashes.json)固定语义与受测源码。非法日期转NULL不保证非空装载成功，不代表质量通过；过滤仍读原始来源。金额/单位精度、完整时间戳/时区、异常原因和分流、受控预览、运行预算及实际大数据验证继续实施。F2引擎、菜单/路由、产品DB和部署环境未修改。

GitNexus具体impact/变更检查单列；全仓目录/解析/流程预算限制继续UNRESOLVED，0个已索引流程不是无影响证明。正式构建/离线包、部署、登录完整页面、客户现场Chrome95及业务验收均NOT_RUN。57项为20 IN_PROGRESS、37 DRAFT、0 DONE，不关闭完整Task。

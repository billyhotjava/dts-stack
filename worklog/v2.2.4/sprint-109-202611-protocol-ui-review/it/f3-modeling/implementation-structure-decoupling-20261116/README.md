# 2026-11-16：结构部署不自动试算

范围：F3/S4/T02、S9/T02子范围。唯一开发目录为116.204.84.99:/opt/prod/s10/v2.2.4，分支v2.2.4。F2及F1另一session的未提交文件不纳入本次变更。

## 行为与边界

- ModelStructureBuildService的CREATE/REBUILD与KEEP分支均不登记试算等待。旧组合请求含非空waitFor时在副作用前拒绝；原返回waiting字段固定0，现有JSON形状保留。
- ModelBuildWaitService仅提供历史读取/取消与定时清理，不再持有计算Service、身份执行器、依赖规划或事务重试入口。清理每次最多100条，单SQL使用FOR UPDATE SKIP LOCKED，只将WAITING置DROPPED并记录MODEL_TRIAL_REQUIRES_EXPLICIT_ACTION。STARTED/运行候选、CANCELLED和既有DROPPED保留。
- 原/progress/build入口不再加速自动队列。进度读端不将旧等待投影为计算排队；已部署结构且没有数据运行时给出独立发起提示，避免反复部署。
- 原页面、入口、菜单和角色范围保留；提示不再承诺“建好后/接入后自动试算”。旧历史STARTED仍显示已启动事实。没有新增伪运行按钮。
- 原平台结构归属校验、版本/权限及SCHEMA_ONLY保护保持。--empty仍是SQL执行，不能据此声称无扫描或无宏副作用；结构专用规划和受控运行预算待后续Task。

## 验证记录

源码验证结果、命令与报告在本目录追加。首轮TDD证明旧结构分支会登记等待；原始fc4fba590源码/原始测试在独立JVM复现类型兼容用例缺少平台部署记录，随后仅补齐测试夹具归属证据，未放松生产校验。

旧自动调度实现及对应测试按新业务行为移除/替换。数据库用例仅在开发用postgres17.6容器的独立f3_wait_retirement库运行，各用例建唯一qa_wait_* schema后清理。测试涉及等待元数据，不读取/改写客户ODS业务数据。

## 影响与未完成

GitNexus advance和等待Repository为HIGH风险：涉及旧定时路径、进度消费和多组测试。已记录调用方并保留跨模块Repository既有读取API；未按空调用图判定无影响。HTTP入口动态调用及测试无上游时为UNKNOWN，通过注解和文本调用核对，仍保留该图限制。rename工具用于测试方法改名；其rg缺失使文本补充退化，已另以源文本确认无外部引用。

本轮未完成独立运行计划/预算、空数据结构规划、环境部署事实全面独立、定义发布/质量/资产解耦，也未验收大规模客户数据。历史等待关闭不代表已计算成功；回退旧软件前必须核对该状态变化，不能自动恢复为计算授权。

正式构建/交付包：NOT_RUN；容器部署：NOT_RUN；真实登录业务页面/Chrome95整页验收：NOT_RUN。当前仅提示文案变化，组件测试不是完整页面验收。共享工作区存在F2/F1改动，未从脏工作区构建正式包。

## 最终源码验证

- Maven离线执行7个目标测试类：76项通过，含4项真实PostgreSQL元数据与锁竞争用例，0跳过。见[test-summary.json](test-summary.json)、[backend.log](backend.log)。
- Vitest执行原结构部署、状态行、进度弹窗及发布权限组件：51项通过，见[frontend.log](frontend.log)。直接tsc --noEmit退出0。
- Biome对6个主要修改文件检查无error（2项既有字符串模板风格info）；ModelPublishDialog仅改1处提示，不顺带格式化旧代码，其[基线诊断对照](biome-baseline.json)为相同2个error/1个warning，未新增诊断。
- [独立原始提交夹具复现](baseline-fixture.log)与[最初红测试](initial-red.log)保留失败原因。最终失败已由真实业务语义修正，未降低结构归属校验。
- 日志只规范化ANSI颜色与行末空白；没有将测试输出编辑为成功。源码测试不是正式可交付构建。

[变更分析与源码review](change-review.json)：本切片staged为97个符号/2条流程/MEDIUM；all包含另一session的F1/F2工作，为HIGH。两次结果均无partial或truncated，HIGH影响未豁免；本次仅提交F3显式文件清单。未执行正式构建、部署或真实页面验收。

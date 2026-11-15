# 2026-11-16：独立定义规则校验

F3/S2/T03、T04源码子范围；开发在116.204.84.99:/opt/prod/s10/v2.2.4，分支v2.2.4，父基线b845be103。F2/F1并行改动不纳入提交。

新增GET definition-rules，读取已授权当前定义，返回固定修订与校验结果。复用旧规则及治理标准策略，增加声明密级的统一词典校验；不读取实现、编译、试算、源表可用性或质量。独立发布/撤回写入未完成，READY不是最终发布许可。

最初8项用例7失败/1通过；实现后检查发现新增严格策略用例未设置strict，按当前既有默认relaxed行为纠正fixture，并增加relaxed下声明标准仍需校验的用例，没有修改产品默认策略。

正式构建/交付包：NOT_RUN；容器部署：NOT_RUN；真实页面验收：NOT_RUN。本片无前台改动，未追加重复浏览器测试。

[195项后端测试](backend.log)全通过，0失败/错误/跳过；[汇总](test-summary.json)包含9项定义规则、3项HTTP入口与原门禁/生命周期/分类/Application/Resource/Codec回归。[最初红测试](initial-red.log)为8项7失败/1通过。源码哈希与测试时一致，见[source-hashes](source-hashes.json)。

## 图检查与Review

[复核](graph-review.json)保留StageGate的CRITICAL类风险；新增方法与共用标准策略的精确impact均MEDIUM，Resource因框架入口UNKNOWN，已用GetMapping和HTTP测试确认，不按零调用视为无影响。原门禁只抽出同一标准策略体，旧52项门禁/9项生命周期/5项分类用例均通过。

[staged](graph/detect-staged.json)、[all](graph/detect-all.json)递归没有partial/truncated=true。all包含F1/F2并行工作；全仓进程排名/深度、Java通配、目录和跨语言推断仍有限制，global_process_analysis=UNRESOLVED，零affected不代表无影响。F3文档0断链，14项IN_PROGRESS、43项DRAFT、0项DONE。

发生两session同时重建暂存CSV冲突，停止本session重复索引（exit143，不算通过），随后在无其他索引进程时完整重建成功（197123节点/501564边），再执行本片图检查。未停止或改动业务容器。

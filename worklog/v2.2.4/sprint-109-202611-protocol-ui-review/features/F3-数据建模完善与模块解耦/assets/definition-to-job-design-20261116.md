# F3 定义发布到加工任务的实施设计（2026-11-16）

状态：IN_PROGRESS。沿用S1/S3/S5/S6既有设计，补齐“定义已发布但尚未完成数据发布，也可部署加工任务”的缺口。未执行测试。

## 对象与事实

定义发布继续由modeling_model_definition_event维护；加工修订继续由modeling_model_implementation_revision维护。执行绑定及其entry是作业快照的唯一台账，不创建伪造的旧RELEASE事件，也不复制一套模型或加工版本。

执行entry显式区分LEGACY_RELEASE与DEFINITION_PUBLICATION。旧entry保留published_release_id；新entry固定definition_publication_id、modelChecksum、implementationId/revision/checksum。dbtUniqueId、targetIdentifier、artifactChecksum及依赖摘要仍随entry固定。一次部署只选择每个模型的一个定义和加工修订，上限100。

新部署只能选仍有效的定义发布；部署事务按规划及排序后的模型锁序串行核对撤回。部署完成后，定义撤回或编辑头推进不修改已部署快照。启动/恢复仍核验当前权限与固定运行范围，暂停只禁止后续触发。

## 读写路径

1. 定义部署选项从不可变定义、加工历史与已编译产物读取；不要求数据发布、质量通过或资产登记。目标表名来自固定加工配置targetPhysicalName；缺少有效目标/产物时明确不可部署，不使用最新头补造旧引用。
2. 操作员提交publicationId、implementationRevision/checksum、environment与deploymentId。服务核验规划、每个模型权限、定义未撤回、历史修订和产物完整性；部署标识的重放必须匹配整个固定请求。
3. 复用原工程组装器和独立任务修订，固定实际代码/依赖包，默认暂停。DDL、输入数据就绪、数据执行、质量和资产状态继续分开。
4. 增加只读modeling_execution_binding_entry_snapshot投影，将两种entry归一为模型、加工和来源发布的固定引用。投影不伪造生命周期事件/状态，也不追随模型或加工头。
5. 运行开启、运行工程/结果读取和来源快照统一消费该投影。记录数必须匹配原entry/run范围，不把缺失节点过滤成成功空结果。
6. 旧任务仍读取原数据发布证明。缺少固定依赖包的旧绑定明确提示重新部署，迁移与上线约束仍由S9完成。

## 完整性与兼容

数据库约束要求每条entry恰好有一种来源；定义entry的实现和checksum必须完整。只读投影核对tenant、plan、model/revision/checksum、implementation/revision/checksum、dbt节点与编译产物。应用回滚保留扩展schema；存在定义任务时禁止破坏性schema回滚。

定义任务的dependencySnapshotChecksum是带版本前缀的定义checksum/实现checksum引用摘要，表示本任务固定的依赖声明；不冒充旧F6解析器的snapshot checksum，也不跨来源类型比较二者。实际运行包仍单独保存内容checksum。

## 验证与未决实现

统一测试阶段验证：未进行数据发布即可部署暂停任务；旧r2任务在定义r3/加工头推进后保持r2；撤回/并发部署的线性化；请求幂等冲突；旧/新来源的SQL读取和记录数一致；权限撤回；暂停时已有运行恢复；失败不改旧任务。

本设计不声称已补齐初始化/增量/补数预算、输入批次或未选择上游的独立物理消费；这些仍按S5/S6后续代码推进。现场认证和迁移验证完成前不得直接上线。

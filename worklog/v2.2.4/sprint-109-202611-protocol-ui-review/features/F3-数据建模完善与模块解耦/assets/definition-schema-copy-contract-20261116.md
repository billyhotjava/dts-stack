# 目录结构复制与运行来源的边界（2026-11-16）

状态：IN_PROGRESS；F3/S2/T01、S2/T02、S10/T01的源码子范围，不关闭完整Task。

## 本片操作

原字段来源预览的CATALOG_TABLE只复制已授权的目录字段结构，canAssociate保持false。已知本地元数据可供模型设计参考，采集STALE、连接故障或API落地失败不应单独否决结构复制。目录表/数据集及其字段仍由原目录维护，不复制到另一份元数据仓库，不查询业务数据或创建接入任务。

新增CatalogSourceReferenceReadPort.readDefinitionSchema，由原JpaCatalogSourceReferenceReadAdapter查询目录表和字段。实际资产读取权限和部门范围继续通过原AccessChecker执行；无权限不读取字段、不返回结构。定义读取没有赋予数据访问或运行权限。

模型字段来源服务只在CATALOG_TABLE分支使用该读取，继续执行真实身份、所选模型修订/checksum、字段类型转换、最大500字段和expectedVersion检查。字段名、类型、可空性、状态、所属表身份、注释和密级等复制相关元数据应进入预览指纹；字段/密级改变仍使旧预览失效。指纹不以采集、API执行、落地或连接可用性作为定义版本。

普通元数据为空、不存在或不可读与存储访问故障分别处理。存储异常沿调用链传播，不能返回空集合或正常空预览。新代码不增加捕获、重试或容错默认值。

## 旧读取与待实施边界

SourceReferenceResolverAdapter、PHYSICAL_ASSET绑定、执行与发布所用原目录读取继续执行原可用性、源版本和运行证据校验。其持久化结构指纹须保持字节一致，避免旧绑定和任务失效。不能拿目录结构复制成功当作数据已接入、当前物理结构可写、来源可运行或质量通过。

物理来源的保存映射仍经ModelDefinitionInputsService -> ModelSourceFieldsService/ModelFieldSourcePreviewService -> ModelSpecSourceValidationPort.readFields的旧绑定检查。现有resolvedVersion混入可用性epoch和API落地证据；完整拆分前必须建立可独立固定的字段元数据版本，不能跳过版本或改读最新字段来宣称解耦。这部分继续是S1/S2后续范围。

本片不恢复/共享actor私有映射草稿，不补全其不可变历史；ModelSpec历史恢复的既有范围不扩大。逻辑上游设计引用沿用已保存的精确修订/校验和，不要求实现或数据完成。

## 验证安排

新增行为用例使用实际目录适配器和实际字段预览服务，JPA目录存储及权限依赖为受控单元fixture。验证STALE/API失败时复制、原执行读取仍拒绝、版本变化、密级和字段状态、权限拒绝、真实空字段、异常传播及旧运行指纹黄金值。再执行既有来源绑定、上游引用、定义映射真实PostgreSQL、规则/发布/恢复/版本/生命周期回归。执行结果、图分析及正式交付阶段在本片证据中分开记录。

未改变前端路由、菜单或页面结构；完整登录页面、真实大数据画像、正式构建/包、部署与业务验收未因本片源码测试而完成。

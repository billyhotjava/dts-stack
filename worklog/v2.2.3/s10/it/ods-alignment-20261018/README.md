# 文件接入与一体化 dbt 包结构一致性修复

本次受影响的当前交付为 EQP（3 张 ODS）、PJM（10 张 ODS）和 Finance（4 张 ODS）。Patent 没有 ODS 模型，保留现有包及哈希。历史合包和分体包是正式构建的不可变输入，不作为本次重建环境的导入入口。

程序修复：
- 文件接入启用自动 ID 时，JDBC 预建表直接创建自增 id 主键，避免后续 Addax 只追加序列列却没有主键。文件本身含 id 时保留为独立业务列。
- Addax 的 DTS 技术字段类型复用现有 DtsOdsTechnicalColumns 定义，与 JDBC 建表保持一致。共用字段定义和业务字段映射规则保持原值；数据库接入新增同名技术列时也采用平台既有类型，相关用例已覆盖。
- 通过 FileOdsContractTest 调用真实生产建表方法，导出 17 张表的 JDBC 和 Addax SQL，以及实际字段类型和源码哈希；打包入口核验导出记录的提交和源码哈希。

模型交付：
- 业务原始字符串按默认 varchar(500) 落地，技术字段采用平台规范的长度、整数及时间类型。接入样例启用自动 ID。
- 来源文件、批次等默认值由每次接入生成；ODS 模型不再要求固定为 excel。id 主键、字段类型和列集合仍严格校验。
- 仅更新 ODS 结构及对应 SQL/YAML/结构清单，业务计算、设备独立边界及稳定指标编码沿用原基线。
- ZIP 内携带 file-ods-contract.json 供构建审计；其中的 SQL 用于隔离测试，不是现场人工修表脚本。

正式构建次序：在 v2.2.3 分支提交源码并保持工作区干净；运行仓库 Maven 入口中的 FileOdsContractTest 导出结构；通过既有 build_integrated_package.py 构建 PJM/EQP，通过 build_other_domain_packages.py 构建 Finance。所有产物必须来自同一固定提交，文件名采用 20261018，旧 ZIP 不原地覆盖。

隔离验收以程序实际生成的 DDL 先建表并写入 CSV 样例，再运行 dbt parse、build、重复 build、ODS 结构核验及业务对账，确认已接入的行未被模型构建改写。当前源码回归见 source-regression.json；正式构建和现场空库 Chrome 验收将分别记录，不能相互替代。

正式交付就绪后，现场步骤为：确认备份和环境重建范围 → 初始化正式镜像 → 页面接入 Excel（启用自动 ID）→ 导入各自的新 ZIP → 构建 → 导入并绑定大屏。再验证重复导入的正常跳过、归档后的恢复重新导入及重复构建。数据库清空与 init 需在交付就绪后单独确认。

当前正式模型交付已完成：EQP/PJM/Finance 三个 20261018 ZIP、SHA256、源码快照和构建证据已同步，源提交 `2fc320dbd92ac69a9485a0f76f14c89b77e82f7c`。三包的实际建表、接入后构建、重复构建、docs/catalog 和业务对账均通过，原始 364 行保留。EQP 有 3 项既有异常样例警告，详见 [空库手测](MANUAL-TEST.md)。[model-delivery-verification.json](model-delivery-verification.json) 记录此阶段；三个程序镜像已从同一提交正式构建并核验归档，见 [镜像证据](application-build-verification.json)；当前未部署，未清空数据库，现场空库页面验收待执行。

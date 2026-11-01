# 专利资产验证

源码阶段：新增验收测试先执行为 RED（6 项：1 通过、2 失败、3 因缺少本次资产报错），记录于 v2.2.3 的 checkpoint `309b651c6`；实现后同一组 6 项全部通过。既有 IT 回归测试 31 项已执行，规划清单扩展后也已全部通过。

文件接入：使用仓库正式 Maven/JDK21 测试入口执行 FileOdsContractTest，5 项通过。导出的实际 JDBC/Addax 建表及技术列 SQL 用于隔离数据库，未手写替代部署 DDL。

数据与查询：已使用 imgversion.conf 声明的 ARM64 dts-dbt:1.10.0 / postgres:17.6，在无网络、一次性 PostgreSQL 上执行 parse、两次 build、ODS 重建、重复接入、空表、非法日期/未知枚举、恢复原始输入、docs generate。19 项 dbt 数据测试中 18 PASS、1 WARN；该 WARN 对应源表 61 条首次公开日晚于授权日记录。WARN 不等于业务核对完成。

独立对账直接读取原始 Sheet1，不以模型输出反推期望：基线、重复接入、恢复原始输入各执行 101 组筛选 × 15 条查询；空表执行 15 条查询，共 4560 次查询核对通过。重复接入原始层 200 行，明细及大屏保持 100 件；ODS 重建前后原始行指纹一致。无效日期返回空值并提示，未知枚举保留待核对。

平台模型导入解析：新增 PatentOfflineDeliveredPackageTest 读取交付清单中的真实 ZIP 和校验和，调用本分支实际 DbtModelArchiveInspectService / SafeZipExtractor / DbtCompatibilityEvaluator。1 项通过，识别 6 个可导入模型、0 个外部来源，导入兼容性不为 BLOCKED；该检查未写入现场平台。

大屏导入：`node patent/verify/check_screen.cjs` 使用本分支实际 screenSpec 函数；输入 v2、保存格式 v1、51 组件、15 查询，零校验警告，配置、SQL 和组件 ID 保留，再次保存稳定。

正式交付包：已由仓库正式入口在远程开发目录下的干净 v2.2.3 检出构建；源码提交 5998ce9811cff556c9862659682b0c8e54b3ddaa。正式包 patent-dbt-model-20261101-r2-integrated.zip，SHA256 为 3ab204f059685db59868b54a763dd1f5561455fc7df9cb18098bccb6719c1841。manifest/catalog 各包含 7 个模型节点，6 个可导入模型，0 个外部 source；源码快照 18 文件与 ZIP 逐字节一致，target 元数据仅保留在 ZIP 内。完整证据见 ../models/patent-integrated-build-evidence-20261101-r2.json。没有构建或发布应用镜像，使用 imgversion.conf 声明的既有正式工具镜像。

- dbt 镜像：dts-dbt:1.10.0，ID sha256:7cfbc3e1b190e11a8897ee7e8bfbca0bba78cf0c252ae806e917c08fa60dc546。
- PostgreSQL 镜像：postgres:17.6，ID sha256:fd0bfa08287c27c8dc5187c93e041d60e6dac623a65117d3ac7f7e7988e01608。
- 正式构建重复执行了上述 4560 次查询核对和异常场景，全部符合预期；空表时 19 项 dbt 测试 PASS，正常输入为 18 PASS / 1 预期 WARN。
- 当前大屏 JSON 同样取自该提交，六条指标刷新提示已改为专利台账说明；实际导入/保存检查零警告。

容器部署：未执行；部署、升级或重跑 init 须经用户确认。

真实页面验收：未执行。离线渲染预览即使通过，也不能替代实际平台导入后的筛选、权限、保存与发布验收。


GitNexus 记录：阶段提交前 detect-changes 识别 40 文件/73 符号，LOW；提示语修正前 impact 返回 CRITICAL（904 符号/72 流程），但节点包含 NUL、乱码和空路径。全仓引用搜索核实生成函数仅由本脚本 main 调用，Java 和前端无调用入口；修正严格限定六条显示说明，SQL 和组件 ID 差异断言通过。修正提交前 detect-changes 为 3 文件/1 符号、LOW。图索引完整性问题未作为本次模型功能修复，不据该异常图宣称全仓影响认证。

交付总清单：check_content.py --origins 通过；本分支 check_screens.cjs 检查 26 张现有及新增大屏全部通过；CONTENT-SHA256SUMS 已复核。新增专利部分为 7 个 SQL 节点、1 份工作簿（100 条）、1 张大屏、15 条数据查询。

## 2026-11-01 r3 交付复核

当前仅保留 patent-dbt-model-20261101-r3-integrated.zip；源码输入提交 5f61a71550933ff109f0814897a5b2652ced191a，SHA256 a6a068ef855d2e1d6fe28207ad34a1fe5fde8e22c768e63695f50319923e925d。通过正式 ARM64 工具镜像在隔离 PostgreSQL 完成 parse、重复 build、ODS 重建保留数据、Excel 独立对账、重复接入、空表、无效日期与未知枚举、docs generate。应用表已声明消费场景。旧包与旧旁挂证据按用户要求移出当前目录，以上旧记录仅为历史结果。未构建/部署应用镜像或执行现场导入。

# 专利包审查、草稿可见性与重复导入修复

本轮按用户要求同时修改专利 ZIP 和程序。包只补齐应用表消费场景；程序修复未归域草稿访问、部门公共层归属判定和失败内容查看。没有直接修现场数据或修改部署目录。

## 根因与处理

| 现象 | 已核实根因 | 本次处理 |
|---|---|---|
| 第一次导入失败，目录没有草稿 | 预览允许未绑定数据域；应用事务创建模型后保存 dbt 实现时，requireEdit 的 visibleRows 强制要求非空数据域，候选事务回滚。失败批次保留预览，却没有内容查看入口。 | 所属部门 DRAFT 的读/编辑与目录允许缺域；仍校验租户、部门、角色与应用表责任人。构建/发布明确拒绝缺域。失败和阻断条目均可查看保留的定义/字段，不能伪装成已保存模型。 |
| 专利模型在规划部出现，财务也有专利“维度” | 成功的物理模型属于规划部公共层；逻辑维度定义按数据域复用，没有部门所有者。已有公共层的目录 SQL 原先错误地把无 planId 的定义排除，而尚无公共层的前端目录会显示共享定义。 | 统一按可见数据域展示共享定义，模型仍受所选部门公共层限制；目录标明“维度定义（共享）”并解释区别。不会移动财务或规划部现有对象。 |
| 第二次预览报告缺基线、维度不可替换 | 在信息部公共层重导规划部已拥有的同一 dbt 节点；系统先按错误公共层查基线，又把本次未选维度映射产生的空引用误当作替换。 | 先判定归属，外部归属不参与本部门三方合并，也不额外报虚假的基线/维度冲突。同一归属下保留已固定维度引用；未绑定维度的草稿可补首次合法引用，已有固定引用仍不能替换。 |
| KEEP_CURRENT 后执行提示 PREVIEW_STALE | 预检把不同公共层误归为模型或实现修订改变。 | 返回明确的 MODEL_IMPORT_NODE_ALREADY_OWNED；真实修订变化仍返回 MODEL_IMPORT_PREVIEW_STALE。不会自动重置导入归属或删除检查点。 |
| 应用模型元数据不全 | 最新旧包的 ADS 模型未声明 consumptionScenarios。 | r3 补齐消费场景，保留 dbt 项目、uniqueId、维度定义编码和全部业务 SQL。 |

只读数据库证据：成功草稿 f5fc88b9-a23d-3ae0-bfd3-d07e0f88973f 为规划部1204公共层 324fe76e-0dd4-4581-ada9-1e467a4cc97d 下的 DRAFT r1；重导批次 79564d20-c0ea-45dd-acbe-ec88995b6202 选中信息部1203公共层 bad0ca08-48b8-4e25-8e4c-7a5dca28cac7。逻辑维度定义 89b157ad-afb6-4a4c-b64f-179207530243 r2 与该草稿的物理模型是两个对象。历史草稿没有被本轮搬迁、清理或改写。

## 当前唯一专利交付包

[patent-dbt-model-20261101-r3-integrated.zip](../../../s10/datagovernance/06-delivery/packages/patent/patent-dbt-model-20261101-r3-integrated.zip)

- 包源码提交：5f61a71550933ff109f0814897a5b2652ced191a。
- SHA256：a6a068ef855d2e1d6fe28207ad34a1fe5fde8e22c768e63695f50319923e925d。
- 7个SQL模型节点，6个可导入模型（SOURCE1、DIMENSION2、FACT1、SUMMARY1、APPLICATION1），另1个STG技术视图。
- 用正式入口 build_other_domain_packages.py --domain patent --package-date 20261101-r3 和 deliver_model_packages.py 生成、交付；干净已提交源码，ARM64工具镜像严格取 imgversion.conf。
- 删除三个旧专利ZIP及配套旧校验和/构建证据，见[退役清单](retired-packages.json)。历史可从Git追溯，其他领域交付保持原样。同步更新 manifest、delivery-manifest、content-index 与 CONTENT-SHA256SUMS。

正式隔离QA证据：[包构建清单](../../../s10/datagovernance/06-delivery/packages/patent/patent-integrated-build-evidence-20261101-r3.json)。network-none临时PostgreSQL完成parse、重复build、ODS单独重建保留原始行、100行Excel独立对账、重复接入200行、空表、异常日期/枚举和docs。19项dbt测试为18 PASS、1预期WARN，所有命令退出0；平台自身解析器读取6个可导入模型，无阻断性元数据诊断。没有向现场ODS执行DDL/DML。

## 验证

| 阶段 | 结果 | 证据与边界 |
|---|---|---|
| 包元数据TDD | RED 1失败/1通过；GREEN 8通过 | package-metadata-red.log、package-metadata-green.log |
| 后端TDD | RED 8失败+1业务错误/70；GREEN扩大到272通过，另目录查询3通过，共275项 | backend-red.log、backend-green.log、catalog-query-green.log；包含真实隔离PG权限/目录测试，未使用部署数据库 |
| 前端TDD | RED 5失败/20；GREEN扩大到35项全部通过 | frontend-red.log、frontend-green.log；修正新测试表格替身后另核验真实字段文字 |
| 正式模型包 | PASS | formal-package.log、platform-package-inspection.log；delivery-content-check.json覆盖交付清单/源文件/校验和 |
| 后端JAR | PASS | production-jar-build.log；正式Maven入口离线构建，测试另行执行 |
| 前端生产静态文件 | PASS | production-static-build.log；Node20 ARM64，npm run build含tsc和legacy构建，无联网补装 |
| 外部Chrome隔离页面检查 | 4场景PASS | browser-evidence.json和4张截图；真正使用远程生产静态文件，所有API由测试替身响应，禁止转发到真实业务接口 |
| 应用镜像/交付包、容器部署 | NOT_RUN | 本轮没有重建应用镜像、发布或重启容器 |
| 真实ZIP应用/构建、Chrome95、HTTP现场、离线业务验收 | NOT_RUN | Chrome156页面检查和legacy编译不代替Chrome95或真实业务验收 |

源码构建提交：7e8b31f1e01e13fed7569bc8a9b6d3d0999adc58。在远程 /opt/prod/s10/v2.2.3、v2.2.3 分支的干净工作区完成正式静态/JAR编译。完整文件校验和与工具镜像ID见[source-build-manifest.json](source-build-manifest.json)。JAR SHA256：60b2c96d26e5277bcf20df2cfa676bb91459a1d190d3d6a68836cbbc06132623。

275项后端测试包含导入应用、冲突处理、三方合并、模型生命周期、未归域集成、包解析、目录查询及真实PG授权/分页SQL。既有目录查询单测补上其缺失的计划权限端口替身；没有为通过测试给生产代码增加权限绕过。35项前端测试包含失败/阻断/成功/内容缺失、目录分页及共享定义、来源登记、主题域与大列表。

浏览器场景：

1. 失败候选没有modelSpecId，能查看定义/字段和失败原因；不会启用不存在的模型编辑链接。
2. 768×900下弹窗与字段表可访问，文档宽768，没有页面横向溢出。
3. 尚未执行应用的阻断预览同样可查看内容。
4. 规划部目录显示未归域草稿和共享逻辑定义，草稿“编辑”按钮可用，共享定义显示独立类型。

归档日志仅清除行尾空白，测试结果与错误正文保留；原始命令输出保留在远程 /tmp/dts-patent-*20261101.log。影响分析文件保留CLI原文，使用.txt扩展名。

## 影响审查与发布边界

visibleRows 为CRITICAL（62个上游节点、5个直接调用），requireOperation 为HIGH；编辑前已向用户说明，并用真实PG负向测试核验外部门、不可见数据域、非DRAFT、应用表非责任人及缺域执行限制。其余生产修改的upstream影响为LOW；图索引有流程裁剪，未把“无图流程”当作没有调用。提交前 detect-changes：15文件/60符号，风险LOW；逐文件审查仅为本轮范围。

本轮未写现场数据库。运行环境仍为后端提交5a4b023f0a576b72349b648f96ab3bb467e90f19、前端提交90fb74ddf8b65bb002c159c41deb454b22d01cda，因此当前网站尚不能作为本次修复验收版本。后续正式发布需从已提交干净源码按 imgversion.conf 构建 dts-platform 与 dts-platform-webapp，再走 /data/dts-stack 的正式部署流程。部署阶段另外记录应用镜像ID及真实导入结果。

发布后以规划部公共层重导现有专利节点；其他部门遇归属冲突时应返回原部门处理。可暂不绑定数据域保存草稿，再在模型工作区补齐；构建/发布仍需完整业务归属。失败批次可从导入历史打开并查看保留内容，是否存在草稿以执行结果中的模型ID和目录为准。

本记录只补充F2前置缺陷修复。S0/T02保持IN_PROGRESS；完整F2、ODS-TC01–22和DM-TC01–24的状态不据此改为完成。

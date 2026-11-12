# 已发布 ODS 创建新草稿失败修复（2026-11-12）

现场模型 ods_quality_measure_v2 已发布 r1，点击创建新草稿版本返回 DBT_DRAFT_SOURCE_BUNDLE_UNAVAILABLE。用户提供关联 ID：5bb20e7a-2e6a-4e41-ab6e-08f2b3595392。

开发位置：116.204.84.99 /opt/prod/s10/v2.2.4，分支 v2.2.4，核对源码基线 2f8d8c018，交付父提交 6374d61fc（独立接入功能提交，不涉及本次后端文件）。本修复仅提交下述文件与验证记录。

## 根因

同一模型的运行日志显示编辑权限检查通过，随后源码草稿创建返回 412。数据库只读核对：模型仍为 PUBLISHED/r1，草稿记录为0；原模型修订、实现修订以及 SQL/SCHEMA/CONFIG/DEPENDENCY 四类产物都存在，精确版本关联有效。

旧静态校验不支持现场已有的几种合法配置：identity 自增列、固定默认值、timestamp 类型别名、嵌套 meta.dts 业务元数据（含44项字段角色和布尔值）。模板结束位置还会把嵌套字典相邻括号误认作 Jinja 结束符。最后，源码恢复将系统注册的结构建表物化宏与模型/数据源关系一起比较，造成另一处不一致。

## 修改

生产代码仅涉及 AdvancedDbtDraftStaticValidator、SourceOnlyJinjaGuard、DbtCanonicalProjectReconstructor。

两处校验继续使用既有物理类型白名单，接受字面量 identity=True 和 CURRENT_TIMESTAMP/EXCEL_SOURCE 固定默认值，拒绝冲突列选项。业务元数据仅支持有深度、数量和重复键约束的静态字典、字符串列表、布尔值；不执行表达式。模板边界共用同一个识别函数，处理引号和嵌套字典。源码恢复仅从数据依赖比较中剔除同项目已注册的 dts_schema_only 物化宏；未知宏依然阻止创建。

原 SQL、版本与校验和校验、维护权限、事务边界和离线维护策略保持。没有空 SQL 降级、重试或新的异常捕获，没有修改生产模型、物理表或业务数据。

编辑前影响分析：reconstruct 为 LOW（1个直接调用、4个上游方法）；两处列和元数据校验方法均 LOW，各1个直接调用；inspect 为 LOW、2个直接调用，findEnd 为 LOW、1个直接调用。测试和 MAX_METADATA_ENTRIES 返回 UNKNOWN，已用 @Test/@MethodSource 与常量文本引用核对入口，没有据空调用图认定未使用。

## 验证

- 新增用例先复现未知列属性和嵌套业务元数据失败。
- 最终159项定向测试通过，0失败、0跳过。完整 createAuthoring 调用验证 r2 草稿使用准确的 r1 实现源码，返回 DRAFT，SQL 字节和校验和不变。
- 校验和伪造、未知宏、动态表达式、任意默认 SQL、重复键、过深元数据、角色超限和未闭合表达式均被拒绝；源码不可信时不写入草稿。
- 一个旧 unsafe 用例原本将纯字面量嵌套元数据判为非法，现改为嵌套 env_var，继续验证动态输入被拒绝。保留既有字面量中的模板标记限制。
- 现场完整四类产物只读离线回放通过：44字段、原 SQL 不变，源码包恢复、冻结和还原均通过。源模型修订1、实现修订1，见 it/site-verification.json。回放没有向生产后端发送业务写入。
- 扩大回归中 DbtImplementationDraftServiceSecurityTest 的5项失败，在未修改的 2f8d8c018 干净检出完整复现（43项中38通过），名称与失败类型逐一一致，见 it/baseline-verification.json。本次未修改这五项旧测试。

测试使用现有 maven:3.9.9-eclipse-temurin-21 工具镜像，从 source 根项目执行 -o -pl dts-platform -am test。具体测试及结果见 it/test-verification.json。日志：/tmp/published-draft-final-tests.log、/tmp/published-draft-baseline-tests.log。现场回放工具和仅供核对的源码快照在 /tmp/published-ods-draft-review，完整现场 SQL 没有提交进仓库。

## 交付边界

本记录对应源码验证阶段。正式构建使用已提交版本以及 imgversion.conf 声明的 dts-platform:1.0.0，经 dts-build.sh 生成；具体镜像 ID、源码 SHA、清单和包校验和在单独交付记录中核对，不凭固定标签判断新旧。

运行环境升级须用户确认并经 /data/dts-stack 正式交付流程。本阶段没有部署或覆盖容器文件，没有宣称真实页面创建草稿已验收。

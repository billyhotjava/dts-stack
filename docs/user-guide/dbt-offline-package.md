# 离线 dbt 工程导入规范（v1）

**适用版本**：v2.2.3（Sprint-106 起）<br>
**机器可读规范**：`source/dts-platform/src/main/resources/modeling/` 下的 `dts-meta-v1.schema.json`、`dts-project-v1.schema.json`、`dts-retire-v1.schema.json`。三份 Schema 由测试 `DtsMetaSchemaConsistencyTest` 与导入代码逐键核对，二者不一致时构建失败。

本文面向线下编写 dbt 模型、再以 ZIP 导入平台的实施人员。平台只读取工程中的声明，**不执行 SQL 或宏**。

## 1. 工程中可放置的平台文件

| 文件 | 位置 | 作用 | 必需 |
|---|---|---|---|
| `meta.dts` | 每个模型的 `meta.dts` 或 `config.meta.dts` | 模型语义：类型、分层、粒度、包内分组键等 | 否（可由 `dts_project.yml` 批量给出） |
| 列级 `meta.dts` | 模型列的 `meta.dts` | 维度属性编码 | 否 |
| `dts_project.yml` | dbt 项目根目录 | 按目录、名称前缀、tag 批量声明语义 | 否 |
| `dts_retire.yml` | dbt 项目根目录 | 显式声明要下线的模型 | 否 |

`dts_project.yml`、`dts_retire.yml` 每个 ZIP 至多一份，放在项目根目录（ZIP 内最多 4 层目录内查找）。

### 来源与离线开发包

从平台下载的离线开发包（逆向建模首页“下载离线开发包”）中，`models/sources/dts_sources.yml` 的每张来源表带有 `meta.dts.asset_key`（平台资产标识）。导入时带此标识的来源只按该资产精确对应规划内已确认的来源，同名多库也不会混淆；资产不在规划内时会提示确认来源或重新导出开发包。请勿手工修改该文件。

### dbt 依赖包（`packages.yml`）

部署现场离线，平台运行时从不执行 `dbt deps`，只提供随交付包下发、版本锁定的依赖包：

| 依赖包 | 版本 |
|---|---|
| `dbt-labs/dbt_utils` | 1.4.1 |

- **可以声明**：工程的 `packages.yml` 或 `dependencies.yml` 只能声明上表中的包，版本要求必须包含平台提供的版本，例如 `version: [">=1.3.0", "<2.0.0"]` 或 `version: 1.4.1`。
- **导入时拒绝**：声明其他包、版本要求不包含平台版本、通过 `git`/`local`/`tarball` 声明依赖，或在 `dependencies.yml` 中声明 `projects`。错误码为 `MODEL_IMPORT_DBT_PACKAGE_UNSUPPORTED`，整个包不能应用。
- **ZIP 中的 `dbt_packages/`**：平台不使用，运行时始终使用平台下发的版本，打包时可以排除。
- **模型 SQL 直接调用依赖包的宏**（如 `{{ dbt_utils.generate_surrogate_key(...) }}`）：目前仍会被构建前读表核验拦截（见第 7 节）。需要的逻辑请写成包内 `macros/` 下的宏，并加业务前缀命名。

## 2. 模型级 `meta.dts`

键名使用 camelCase；括号内为等价的 snake_case 别名。

| 键 | 取值 | 说明 |
|---|---|---|
| `modelType`（`model_type`） | SOURCE / FACT / DIMENSION / SUMMARY / APPLICATION | 模型类型 |
| `layer`（`target_layer`） | ODS / STG / DWD / DWS / ADS | 分层 |
| `grain` | `{statement, keys[]}` | 粒度说明与粒度键 |
| `factShape`（`fact_shape`） | TRANSACTION / PERIODIC_SNAPSHOT / ACCUMULATING_SNAPSHOT | 事实形态 |
| `timeSemantics`（`time_semantics`） | `{type: EVENT_TIME / SNAPSHOT_DATE / PERIOD / MILESTONE_DATES, fields[]}` | 时间语义 |
| `domainCode`（`domain_code`） | 文本 | **包内**数据域键 |
| `businessProcessKey`（`business_process_key`） | 文本 | **包内**业务过程键（事实模型） |
| `dataMartKey`（`data_mart_key`） | 文本 | **包内**数据集市键（应用模型） |
| `subjectDomainKey`（`subject_domain_key`） | 文本 | **包内**主题域键（应用模型） |
| `sourceRefs`（`source_refs`） | `[{kind: TABLE / DBT_MODEL / DATASET, ref, layer}]` | 来源引用 |
| `consumptionScenarios`（`consumption_scenarios`） | 文本数组 | 消费场景 |
| `fieldRoles`（`field_roles`） | `{字段名: KEY / BUSINESS_KEY / ATTRIBUTE / DIMENSION / TIME / DATE / TIMESTAMP / MEASURE / METRIC}` | 字段角色 |
| `dimensionStrategy`（`dimension_strategy`） | 文本，平台识别 TYPE1 / TYPE2 | 维度缓慢变化策略 |
| `dimensionDefinitionCode`（`dimension_definition_code`） | 文本 | 维度定义编码 |
| `dimensionDefinition`（`dimension_definition`） | `{name, abbreviation, definition, attributes[]}` | 内嵌维度定义 |
| `technicalOnly`（`technical_only`） | true / false | 技术节点（如 STG、维度别名），不作为业务模型导入 |
| `previousKeys`（`previous_keys`） | 文本数组，最多 20 个 | 改名前的 dbt unique_id，见下方“模型改名” |
| `overrideSource`（`override_source`） | 文本 | 语义来源说明，一般无需填写 |

列级 `meta.dts` 只有 `dimensionAttributeCode`（`dimension_attribute_code`）。

### 模型改名

dbt 模型改名（unique_id 变化）时，在新模型的 `meta.dts.previousKeys` 中列出旧 unique_id。导入时，若恰好一个旧 id 在本规划中已由同一 dbt 项目导入、且新 id 尚未被占用，预览显示“将把旧 id 的模型身份迁移到新 id”（`MODEL_IMPORT_RENAMED`），应用时迁移身份并记录审计：模型、版本历史、发布与构建记录都保留，只是此后以新 id 识别。条件不满足时按新模型导入，旧模型显示在“本包未包含”中。导入向导中也可以手工填写改名映射，手工映射优先。

### 包内键不是平台编码

`domainCode`、`businessProcessKey`、`dataMartKey`、`subjectDomainKey` 只在本包内分组。导入时向导列出包内出现的每个键及其模型数，由操作人逐键选择目标对象；**同名对象也不会被自动选中**。未确认的数据域键，其模型作为未绑定数据域的草稿导入。已确认的映射按“规划 + dbt 项目”保存，重导时只需确认新出现的键。

取值优先级：向导中对单个模型的设置 > 按键映射 > 整包统一设置。发布密级同理：单个模型 > 数据域键的发布密级 > 整包发布密级。

## 3. `dts_project.yml`：目录与命名约定

```yaml
# yaml-language-server: $schema=dts-project-v1.schema.json
version: 1
rules:
  - match: { path: "models/dwd/finance/**" }
    set: { layer: DWD, domainCode: FINANCE }
  - match: { namePrefix: "biz_dwd_" }
    set: { modelType: FACT }
  - match: { tag: "mart_pm" }
    set: { dataMartKey: PM, subjectDomainKey: COST }
```

- 匹配条件：`path`（模型文件路径 glob）、`namePrefix`（模型名前缀）、`tag`（dbt tag），同一规则内为“且”。不支持正则或表达式。
- 可设置：`layer`、`modelType`、`domainCode`、`businessProcessKey`、`dataMartKey`、`subjectDomainKey`。
- 每个字段取**第一条**命中的规则；**只填写 `meta.dts` 未声明的字段**，模型自身的声明始终优先。
- 命中的规则编号记录在模型语义的 `overrideSource` 中（如 `dts_project.yml#rules[1, 2]`）。
- 上限：200 条规则，单个值 256 字符，文件 128 KiB。

## 4. `dts_retire.yml`：显式下线

```yaml
# yaml-language-server: $schema=dts-retire-v1.schema.json
version: 1
retire:
  - unique_id: model.pm.biz_dwd_budget_old
    reason: 已合并到 biz_dwd_budget_v2
```

- 只接受 dbt 模型标识（`model.项目.模型名`），也可写作 `model:`。
- 重导时，包中缺少但**未声明**的模型只提示“本包未包含”，不做任何改动。
- 已声明的模型在预览中单独列出，需操作人“预览下线”→ 填写原因 →“确认下线”，不随导入执行。仍被其他模型引用、处于未结束或已发布的发布单、或存在执行绑定的模型会被阻断并列出原因。下线的模型归档，历史版本保留。

## 5. 导入后的维护边界

从离线工程导入的模型标记为“离线 dbt 维护”：加工逻辑（SQL、字段定义、依赖）请在工程中修改后重新导入，平台内只修改业务与治理信息。确需在平台内维护时，在模型代码视图执行“转为平台维护”（单向、需填写原因并记录审计）；之后再导入该模型会显示为冲突，默认保留平台版本，选择“采用导入版本”则以包覆盖并恢复为离线维护。

## 6. 规模与限额

默认限额按单包约 2,000 个 dbt 模型（含测试）设定，管理员可在硬上限内调整（配置项 `dts.modeling.import.limits.*`，环境变量 `DTS_MODEL_IMPORT_*`），超限时报错会给出配置项、当前值与实际值：

| 配置项 | 默认值 | 硬上限 | 说明 |
|---|---|---|---|
| `archive-bytes` | 64 MiB | 256 MiB | ZIP 大小 |
| `archive-entries` | 10,000 | 20,000 | ZIP 文件数 |
| `manifest-bytes` | 128 MiB | 256 MiB | 解压后 manifest.json 大小（2,000 个模型约 62 MiB） |
| `graph-nodes` | 8,000 | 20,000 | manifest 节点数（**含测试与来源**，约为模型数的 3 倍） |
| `graph-edges` | 40,000 | 200,000 | 依赖边数 |
| `columns` | 150,000 | 200,000 | manifest 与 catalog 中全部节点的字段数（含技术节点） |
| `schema-files` | 2,000 | 4,000 | 工程内 schema yml 文件数 |
| `package-bytes` | 64 MiB | 256 MiB | 转换后模型包大小（约 36 KB/业务模型） |
| `preview-plan-bytes` | 512 MiB | 2 GiB | 单个规划内有效预览的存储总量，也是单次预览上限 |

**资源要求**：检查一个 2,000 个 dbt 模型的包，后端堆内存峰值约 0.9 GiB（单请求），后端容器按可用内存的 75% 设置堆，部署主机应保证后端可用堆 ≥ 4 GiB。预览按规划和租户配额保存在数据库中，到期后清理。

完整列表见 `application.yml` 中 `dts.modeling.import.limits`。上传检查后的模型包暂存在服务端，单次预览与应用最多 5,000 个模型；应用在后台执行，页面显示进度。

## 7. 离线校验

平台提供与导入、构建前核验同一套规则的离线检查（`ModelPackageOfflineCheck`）：解压安全与限额、模型包转换与校验、导入可投影性，以及构建前读表核验（模型 SQL 及其所用宏只允许 ref/source/config、平台安全宏与建模函数白名单）。打包前对 ZIP 或工程目录运行，按“级别 错误码 模型 说明”输出问题，有错误时退出码为 1。依赖平台状态的检查（来源是否已确认、身份冲突、权限）只在平台导入时执行。

平台镜像内置命令 `dts-model-check`，使用当前部署版本的规则和 `DTS_MODEL_IMPORT_*` 限额配置，不访问数据库：

```bash
docker compose exec -T dts-platform dts-model-check - < project.zip
docker compose exec -T dts-platform dts-model-check --format json - < project.zip
```

`-` 表示从标准输入读取 ZIP，无需把文件复制进容器。退出码：0 无错误，1 有错误，2 用法或输入错误。检查进程默认最大堆 2 GiB，可用环境变量 `DTS_MODEL_CHECK_HEAP` 调整。

### 校验后生成导入包

工程目录可访问检查命令时，执行以下命令，输出文件放在工程目录外：

```bash
dts-model-check --format json --pack /output/project.zip /path/to/project
```

检查通过才生成 ZIP；不会修改工程文件或覆盖已有输出。请先生成 target/manifest.json；缺少 catalog.json 时会警告。密码配置、隐藏文件、日志和运行结果不会进入 ZIP，已有 package-contract.yml 的排除项也会生效。

打包会生成或核对清单中的实际数量，并检查模型 SQL 文件与产物中保存的源码是否一致。陈旧产物需重新生成后再试；平台上传时也会核对清单计数。结果中的 archiveSha256 是 ZIP 文件校验和，packageChecksum 是转换后的内部模型包校验和，两者用途不同。

文本结果按相同原因合并并列出受影响模型、文件和修复建议；JSON 保留 findings 逐项详情及 rootCauses 合并结果。不能可靠定位的行号不提供。运行日志写入标准错误，标准输出只包含结果。

## 8. IDE 中使用 Schema

- `dts_project.yml`、`dts_retire.yml`：在文件首行加 `# yaml-language-server: $schema=<schema 路径>`，VS Code 的 YAML 插件即可补全与校验。
- 开发包包含 dts-dbt-schema-v1.schema.json 和 .vscode/settings.json。用 VS Code 打开开发包根目录、启用 YAML 插件后，models/**/*.yml 和 models/**/*.yaml 自动关联本地 Schema；模型 meta.dts、config.meta.dts、列级元信息以及来源表元信息均可补全。其他 dbt 属性保持开放，不替代 dbt 自身的完整 Schema。
- 也可在 models/schema.yml 首行写：# yaml-language-server: $schema=../schemas/dts-dbt-schema-v1.schema.json；更深目录按实际相对位置调整。引用的模型级、列级和来源级定义都随包提供；不需要访问 dts.local。
- 模型键首选 camelCase，Schema 兼容读取器已支持的 snake_case 别名。来源表的 asset_key、classification 是来源快照，与模型语义分开定义。
- 规范版本在 kit-manifest.json 和 dts_project.yml 的 schemaVersion 声明，当前为整数 1；不要求每个模型重复声明。省略按 v1 处理，平台以 dts_project.yml 的声明为检查依据；较新版本给 WARNING 并继续检查已知规则，未知规则字段仍拒绝。dbt 自身的 version/config-version 和模型包 schemaVersion 属于各自格式，不应混用。

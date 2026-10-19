# 2026-10-20 dbt ZIP 宏归属与依赖包复核

按 2026-10-19 的 dbt 运行时重构复核四个数据域的最新 ZIP，并从同一提交重新正式生成。重构内容：平台运行时随交付包提供锁定版本的 `dbt-labs/dbt_utils` 1.4.1，模型包只能声明平台提供的依赖包；钩子和系统宏归平台所有，业务宏必须带业务前缀。

## 复核结论

| 检查项 | EQP 20261019 | PJM 20261019 | Finance 20261018 | 专利 20261015 |
|---|---|---|---|---|
| packages.yml / dependencies.yml / dbt_packages/ | 无 | 无 | 无 | 无 |
| 模型或测试调用依赖包宏（`dbt_utils.*`） | 无 | 无 | 无 | 无 |
| 随包的平台系统宏是否与平台逐字节一致 | 一致 | 一致 | 一致 | 不携带 |
| 业务宏与平台宏重名 | `parse_date_safe`（未使用） | `parse_date_safe`（10 个 STG 模型 51 处调用） | 无 | 无 |
| on-run-start 钩子 | `ensure_date_helpers()` | `ensure_date_helpers()` | 无 | 无 |

- **需要整改**：平台在每个部署工作区生成自己的 `parse_date_safe`（`DbtConfigService` 初始化），实现与包内版本不同。PJM 包的同名宏在构建时会替换平台版本；同一次构建中如果混入使用平台版本的模型，结果会被悄悄改变；若两者路径不同，dbt 会因重名宏直接解析失败。
- **无需改动**：
  - 随包的 `dts_schema_only`、`ensure_date_helpers`、`get_custom_schema`、`nullif_placeholder`、`parse_numeric_safe` 与平台运行时完全一致，只供包自身的隔离构建使用。
  - 包内 `on-run-start` 平台运行时不读取；平台用自己的同名钩子创建 `public.dts_try_to_date`。
  - 包内 yml 测试在导入时只按测试节点名记录，不进入平台构建，所以没有改成 `dbt_utils` 测试。

## 本轮改动

源提交 `fd1f52f90a73583b425325044f94da2c0216ef3d`：

- **PJM**：`parse_date_safe` 改名为 `pjm_parse_date`，宏体不变；10 个 STG 模型的 51 处调用同步改名。业务模型 SQL 未改。
- **EQP**：去掉未使用的 `macros/parse_date_safe.sql`，其余文件不变。
- **Finance / 专利**：内容不变，只从同一提交、同一镜像重新生成，使四个包成为一致的一组。
- **生成脚本**：
  - 新增 `platform_macros.check()`：随包的平台宏必须与 `services/dts-dbt/macros` 逐字节一致；业务宏和通用测试不得与平台宏重名；一体化包不得声明 dbt 依赖包。违反任一项，生成失败。
  - 构建证据记录 `platformMacroCopies`、`renamedBusinessMacros` 和 `dbtPackageDependencies`。
  - 包日期改为参数，已有输出一律不覆盖。
- **dbt 镜像**：原先固定的镜像 `75f1a4cd1f4d` 已不在鲲鹏上，改为固定当前正式构建并部署的 `dts-dbt:1.10.0`（`a2406e7623651c4ea0c96a5dd6c2d211f9809fb55e4e20a323ca5b328fe31b22`，ARM64，dbt 1.10.22）。PostgreSQL 镜像不变。

## 生成结果

在鲲鹏开发目录 `/opt/prod/s10/v2.2.3` 生成（v2.2.3 分支，工作区干净，HEAD = `fd1f52f90`）：先在一次性 Maven 容器中运行 `FileOdsContractTest`，在同一提交导出 ODS 接入契约；再运行 `pjm/models/build_integrated_package.py --domain all --package-date 20261020` 和 `build_other_domain_packages.py --domain all --package-date 20261020`。输出目录为 `builds/offline/model-packages/macro-ownership-20261020/`。每个包都在 network-none 的临时 PostgreSQL 中完成以下步骤：真实 parse、样例接入、两次 build、ODS 重建、docs 生成和业务对账。

| 包 | SHA256 | 模型 / 可导入 / 技术 / ODS | 两次 build | 业务对账 |
|---|---|---|---|---|
| pjm-dbt-model-20261020-integrated.zip | `70b5dffc8a211eeed6c9e58aad315bb37216f71a6f6b115caf18d8d1da68031b` | 73 / 53 / 20 / 10 | 155 pass, 74 success | 11 项 PASS |
| eqp-dbt-model-20261020-integrated.zip | `b3af90b5f09fc54f7f36788795f98830039cc67d25e5b07521b58c0666ac7cc1` | 17 / 14 / 3 / 3 | 44 pass, 18 success, 3 warn | 528 项 PASS |
| finance-dbt-model-20261020-integrated.zip | `decd2c7d61be939056dfce4acb8a018163b2db6ac80033e3f3f8adae2ac8faac` | 28 / 24 / 4 / 4 | 83 pass, 28 success | 93 项 PASS |
| patent-dbt-model-20261020-integrated.zip | `06b5d4046ee3759f9e541b5b248ad8a679775256f5e11f05d29e26e5c3ebbd3a` | 1 / 1 / 0 / 0 | 5 pass, 1 success | 静态维度 PASS |

- 各项结果与上一版正式构建证据一致。EQP 的 3 个 warn 来自刻意构造的异常样例，与上一版相同。
- 与上一版 ZIP 逐成员比对：
  - PJM 只变了 `macros/parse_date_safe.sql` → `macros/pjm_parse_date.sql` 和 10 个 STG 模型；
  - EQP 只少了 `macros/parse_date_safe.sql`；
  - 财务、专利源码无变化；
  - 其余变化仅为契约、证据中的源提交和构建元数据。

## 平台侧检查

用 `fd1f52f90` 的平台代码（已含依赖包导入校验）对四个新包运行离线校验 `ModelPackageOfflineCheck`：

| 包 | 可导入模型 | 技术节点 | 错误 | 说明 |
|---|---|---|---|---|
| PJM | 53 | 192 | 0 | 与 20261019 包相同 |
| EQP | 14 | 67 | 0 | 与 20261019 包相同 |
| Finance | 24 | 100 | 3 | 构建前读表核验 `MODELING_SOURCE_READ_SET_UNVERIFIABLE`：biz_dwd_aux_balance、biz_dwd_aux_balance_personal、biz_dwd_project_fund，与 20261018 包相同 |
| 专利 | 1 | 12 | 0 | — |

- 财务的 3 项属于原有问题，与宏和依赖包无关：两处 `substring(x from a for b)` 是解析误报，一处 `split_part` 不在建模函数白名单。按既有原则，没有通过改写业务 SQL 或放宽读表规则来绕过，需另行修复平台或作出白名单决定。
- 平台测试 `ModelArchiveDeliveredPackagesTest` 已改为校验四个 20261020 包，4 项全部通过。原先它引用清单已过期的 20261018 包，在基线上就有 2 项报错。

## 验证边界

- **源码/测试**：通过。生成脚本、资产回归和平台检查情况见上；`it/` 资产回归新增 2 项。
- **正式生成/交付包**：通过。产物来自干净的已提交源码，经正式入口生成，`.sha256` 和构建证据随包登记。
- **容器部署**：不涉及。这一轮没有构建或部署平台镜像，没有修改部署目录或运行中的数据库。
- **真实页面验收**：未执行。新包尚未在运行中的平台上导入、应用或构建。

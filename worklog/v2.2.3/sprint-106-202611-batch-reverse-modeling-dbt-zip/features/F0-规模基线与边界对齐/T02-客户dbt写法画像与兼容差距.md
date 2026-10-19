# F0-T02：客户 dbt 写法画像与兼容差距

**状态**：IN_PROGRESS（PJM 样例画像完成；平台侧逐项核实与差距清单未做）；**类型**：设计；**优先级**：P0；**估算**：S
**负责人**：建模实施 + 后端，人员待定
**依赖**：现场模拟样例 `worklog/v2.2.3/s10/v4/pjm/pjm-dbt-model.zip`（用户确认基本满足客户要求）；**消费方**：F1-T01 模板、F1-T03 校验规则

## 目标

线下 dbt 写法千差万别。先统计真实写法，决定哪些由平台支持、哪些在规范里禁止、哪些在离线校验时提示改写。

## 工作内容

1. 收集样例：至少一个客户工程或实施团队按客户业务写的工程；PJM 包（43 个模型）作为已知可用样例。
2. 统计：物化方式（table/view/incremental/ephemeral/snapshot）、宏和 Jinja 用法（`ref`/`source`/`var`/自定义宏/`dbt_utils`）、`packages.yml` 依赖、seeds、tests、`schema.yml` 结构、`meta` 用法、目录组织。
3. 对照平台现有支持（`AdvancedDbtDraftStaticValidator`、`SourceOnlyJinjaGuard`、`DbtCompatibilityEvaluator`）逐项标注：支持 / 不支持需规范禁止 / 可支持需开发。
4. 输出兼容差距清单，排序依据为"受影响模型数"。

## 完成标准（DoD）

- [ ] 差距清单每项有受影响模型数和处置结论。
- [ ] 结论同步到 F1-T01（模板）和 F1-T03（离线规则）。

## 实际结果

2026-10-13：完成 PJM 包的只读画像，见 [PJM 样例画像](../../assets/PJM样例画像-20261013.md)。结论：写法平台已能导入，差距在规模与目标映射、字段密级的确认方式；据此修正了 F2（按键映射、新增 T05 字段密级批量确认）和 F1（导出 ODS 建表 DDL、产品化打包脚本）。

2026-10-13 测试环境实测：导入成功，但 DWD/DWS/ADS 构建全部被 `MODELING_SOURCE_READ_SET_UNVERIFIABLE` 拦截（宏与函数白名单），根因、离线复现与修复方案见画像 §7。修复合入并重新构建部署后，需在测试环境重跑 PJM 全部 43 个业务模型的构建与发布。

待完成：平台侧核实 dbt 测试是否导入和执行、`package-contract.yml` 清单是否被校验、`models.tsv` 与 manifest 并存时的取舍；同目录 `pjm-dbt-model.zip.sha256` 已过期，需重新生成。

## 交接：剩余工作（2026-10-19）

- **剩余**：对照平台规则逐项标注“支持 / 规范禁止 / 需开发”，输出带受影响模型数的差距清单，并把结论写入 F1-T03 与开发包模板。
- **已知线索**：读表核验（`ModelingSqlReadSetGuard` + `ModelingSafeMacroLibrary`）拒绝调用含正则与日期转换的自定义宏的 STG，例如 PJM 20261015 包的 `stg_eqp__node_plan`（宏 `eqp_parse_date`：`coalesce`、`public.dts_try_to_date`、`case when ~ regex`、`regexp_replace`、`::int`、`to_date`、`concat`），见 F1-T03 切片 21。需要判断这些函数是否应进入建模函数白名单，或在规范中禁止并给出替代写法。
- **做法**：用镜像内 `dts-model-check --format json - < 包.zip` 或测试探针 `ModelPackageOfflineCheckProbe`（`-Dcheck.archives=…`）对样例包跑出问题清单，按错误码和模型统计。
- **验收**：差距清单每项有受影响模型数和处置结论；白名单若调整，需单独评审（安全相关）。

## 2026-10-19 续写（待统一验证）

兼容处置与安全白名单边界见 assets/dbt兼容处置-20261019.md。完整受影响数量待统一检查；不伪造客户规则确认。

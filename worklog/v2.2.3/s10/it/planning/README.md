# 数仓规划对应关系

本目录按当前平台实际规划功能组织，状态为 TEST_BASELINE_NOT_APPLIED。它是可审查的测试规划清单，尚未在平台创建对应记录；实际 ID、所属组织、目标数仓、权限及来源映射由目标环境确认。

| 平台功能 | 清单 | 本次基线 |
|---|---|---|
| 业务分类与数据域 | [business-categories-and-domains.json](business-categories-and-domains.json) | 研究所业务 S10_PRJ；项目、质量、技术状态、物料、财务、专利共 6 域 |
| 业务过程 | [business-processes.json](business-processes.json) | 16 个过程，绑定所属数据域 |
| 数仓分层 | [warehouse-layers.json](warehouse-layers.json) | ODS_RAW、ODS_STANDARDIZED、STG、DWD、DWS、ADS |
| 数据集市 | [data-marts.json](data-marts.json) | PJM_MART、FINANCE_MART，属于业务分类 |
| 主题域 | [subject-domains.json](subject-domains.json) | 13 个主题域，归属相应数据集市 |

pjm/finance/patent 是交付业务包，不是把包名机械转换成平台数据域。既有 PJM 包跨项目管理、质量、技术状态、物料、财务五个域；预算及设备付款使用 FINANCE，与财务包共享该域。保留既有 meta.dts.domainCode，避免重新导入造成数据域分裂。

当前平台兼容契约允许 DIMENSION 放在 DWD，STG 是技术层；不新增独立 DIM 层。ODS 结构模型是 SOURCE，放在 ODS_RAW，后续按业务过程组织 FACT/SUMMARY，APPLICATION 绑定数据集市和主题域。专利目前只有静态维度，没有事实/应用链路，因此不虚构专利集市和大屏。

每个业务目录内的 planning/asset-map.json 与 model-map.csv 对应既有模型、ODS 输入文件和大屏。新 ODS 完整结构在 ../pjm/models/ods/dbt_model/ods-tables.json 与财务对应路径。映射清单保留来源语义证据和未应用状态；原 ZIP 的语义元数据未被静默重写。

建议平台配置顺序：业务分类/数据域 → 分层 → 业务过程 → 数据集市 → 主题域 → ODS 结构模型 → 文件接入 → 下游模型 → 大屏。数据集市属于业务分类，主题域属于集市，不把集市错误绑定为单一数据域。

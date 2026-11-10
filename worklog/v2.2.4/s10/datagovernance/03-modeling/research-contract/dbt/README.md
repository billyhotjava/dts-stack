# 科研采购合同执行情况独立模型包

此项目只服务“科研采购合同执行情况”报表，独立于现有财务综合包。dbt 项目名为 `research_contract_analytics`；业务归属仍可选择财务数据域。

## 模型范围

| 模型 | 用途 | 导入选择 |
|---|---|---|
| ods_finance_research_contract | 科研采购合同原始数据 | 来源模型 |
| stg_fin__research_contract | 年份、金额及空值转换 | 技术节点，随依赖自动携带 |
| biz_dwd_research_contract | 年度×合同的有效执行记录 | 明细模型 |
| biz_dws_research_contract_by_unit | 年度×责任单位汇总 | 汇总模型 |

ZIP 中共 4 个 SQL 模型、3 个可选模型、0 个外部来源，不包含旧财务预算、科研项目经费、合同余额或个人余额模型。数值解析、占位符和空表结构宏均随包携带；无 packages.yml，无需联网安装 dbt 依赖。

## 数据与统计口径

- 使用 `02-ingestion/finance/ods_finance_research_contract.xlsx` 接入；Excel 中文列与同名 CSV 的英文 ODS 列一一对应。金额均为万元。
- 年份为统计年度。同一合同每年可以各有一条记录；同年度同合同重复接入时，以接入时间最新、再按 ODS 行 ID 最大的记录为准。最新批次未出现的合同保留其最后一次记录。
- 大屏不选年度时取最新年度；其他筛选沿用下午修正版大屏。
- 为适配当前 1107 platform，两个加工模型的 `etl_time` 明确为上海时间的普通 timestamp；无需部署今天下午的 platform 镜像。
- `dts_schema_only` 只准备或复用 ODS 结构；接入任务写数据，dbt 加工不重建原始数据。

## 导入与使用

1. 在逆向建模中使用独立建设方案导入本 ZIP。选择本包的来源、明细和汇总三个模型，并确认财务数据域及科研采购合同业务过程映射。
2. 如之前导入的财务综合包已留下这三个同名草稿，核对其所属方案，避免把两套同名目标同时投入加工。本包保持下午大屏的物理表名，不能在同一数仓重复部署两套同名目标。
3. 创建新 ODS，接入上述新合同工作簿，确认数据就绪，再加工本包模型。
4. 大屏文件仍是 `05-applications/finance/current/s10-fin-research-contract.json`，无需因拆包改 SQL 或表名；选择实际数仓连接后导入。

本次无需执行 `finance-06patch-expand.sql`，无需接管、重新接入或重算旧四张财务屏。不要导入此前的财务综合 ZIP。后续综合财务包待需求与 platform 优化明确后再统一构建，届时须明确复用本报表已存在的模型与目标。

## 交付与验证

正式 ZIP 带源码、manifest/catalog、ODS 定义、文件接入 DDL、构建证据及包清单；工作簿与大屏 JSON 单独交付，不向模型 ZIP 填入数据。包内没有客户模型 ID、数据源 ID、账号或 profiles.yml。manifest/catalog 中 biadmin/public 是隔离验证快照，运行连接由现场 profile 决定。

数据质量测试与当前交付策略一致记为 WARN；正式制包还执行独立金额、粒度、重复接入和空数据校验。隔离 dbt、旧版离线检查与 SQL 验证不代表已经部署或完成真实页面验收。

## 正式构建入口

在远程 `/opt/prod/s10/v2.2.3` 的 `v2.2.3` 分支提交全部输入，保持工作区干净。先用仓库 Maven 入口执行 `dts-ingestion` 的 `FileOdsContractTest`，导出与当前源码 SHA 一致的文件接入 DDL，然后运行：

```bash
python3 -B worklog/v2.2.3/s10/_tools/datagovernance/generators/research_contract/build_standalone_package.py \
  --output-dir builds/offline/research-contract-delivery-20261109 \
  --package-date 20261109
```

入口使用 `imgversion.conf` 已声明的 ARM64 dbt/PostgreSQL 镜像进行隔离验证，并使用当前 1107 platform 镜像中的原生离线检查器检查生成的 ZIP；不会修改 `/data/dts-stack` 或运行中的服务。

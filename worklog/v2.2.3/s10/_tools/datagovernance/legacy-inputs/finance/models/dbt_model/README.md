# Finance dbt Model

财务管理域 dbt 项目（2.0.0），对应 Jira S10DC-195/196/197/198 四张大屏。可以独立运行，也可以打包后从 DTS“逆向建模”导入。

## 目录结构

```text
dbt_model/
├── dbt_project.yml          # profile=dts，数据域=FINANCE，on-run-start 创建日期解析函数
├── macros/                  # 平台宏逐字节副本 + fin_parse.sql（周期/日期/是否解析）
├── models/
│   ├── fin_sources.yml      # 4 张 ODS 源表
│   ├── fin_stg.yml / fin_dimensions.yml / fin_dwd.yml / fin_dws.yml / fin_ads.yml
│   ├── stg/                 # 标准化视图
│   ├── dwd/                 # 维度 + 明细事实（table）
│   ├── dws/                 # 主题汇总（table）
│   └── ads/                 # 应用视图（按查询当天计算）
└── ods_ddl/create_finance_tables.sql  # Excel 字段与 ODS 列对照（参考，不执行）
```

## 模型清单（21 个）

| 主题 | STG | DIM | DWD | DWS | ADS |
|---|---|---|---|---|---|
| 预算执行（195） | `stg_fin__budget` | | `biz_dwd_budget` | `biz_dws_budget_by_project`、`biz_dws_budget_by_dept` | `biz_ads_budget_project_progress` |
| 科研项目经费（196） | `stg_fin__research_fund` | `dim_research_project_phase` | `biz_dwd_research_fund` | `biz_dws_research_fund_by_channel` | `biz_ads_research_fund_status` |
| 个人往来（197） | `stg_fin__aux_balance_personal` | `dim_balance_direction`、`dim_personal_subject_code_prefix`、`dim_personal_subject_category`、`dim_personal_attention_level` | `biz_dwd_aux_balance_personal` | `biz_dws_aux_balance_personal_by_dept` | |
| 合同余额（198） | `stg_fin__contract_balance` | `dim_contract_balance_type` | `biz_dwd_contract_balance` | `biz_dws_contract_balance_by_dept` | |

逆向建模识别 17 个业务模型；4 个 STG 只保留依赖链路。

## 口径

- **预算执行**：
  - 已执行 = 账面成本；
  - 执行率 = 账面成本 ÷ 总预算 × 100；
  - 序时进度 = (当前日期 − 研制开始) ÷ (研制结束 − 研制开始) × 100，限制在 0–100。
- **科研经费**：
  - 剩余经费 = 总经费 − 总支出（可为负）；
  - 待收经费 = 总经费 − 累计收款，不小于 0；
  - 欠拨费用取 Excel 原值。
  - Excel 没有项目状态，阶段按研制结束日期推算：早于本年 1 月 1 日为“截止上一年度已结题”，本年内已结束为“本年度已结题”，尚未开始为“未开始”，其余为“在研”。
- **合同余额**：
  - 款项类型按科目首位：1 为预付，2 为应付，其余为其他；
  - 费用类别取科目名称“一级科目-明细”中的明细部分。
- **个人往来**：源数据只有带符号的余额。借方余额 = 正余额，贷方余额 = 负余额的绝对值，净余额 = 原值。
  - 财务关注规则见 `dim_personal_attention_level`：借款类余额 ≥ 20000 元为“大额借款”，借款类正余额为“借款未还”，其他科目借方余额为“核实是否多付”，负余额为“单位应付个人”，零为“已结清”。阈值在维度表里调整。
- **研制周期**：优先用 ODS 预留的“研制开始/研制结束”两列（现在的 Excel 没有，为空），为空时从“研制周期”文本解析，见 `macros/fin_parse.sql`；两条路径由 `tests/assert_fin_cycle_parsing.sql` 覆盖。
- **金额单位**：预算和经费为万元，合同和个人余额为元。

## 编写约束（平台构建前读表核验）

v2.2.3 平台构建前会核验每个模型读了哪些表，不通过的模型不构建（`MODELING_SOURCE_READ_SET_UNVERIFIABLE`）。改模型时遵守：

- 函数只用白名单：count、sum、min、max、avg、round、coalesce、nullif、btrim/trim、lower/upper、substring/substr（逗号参数，不用 FROM/FOR 写法）、length、regexp_replace、replace、translate、concat、greatest、least、date_trunc、to_date、to_char、now、md5、abs、public.dts_try_to_date 等；不用 string_agg、bool_or、regexp_match、make_date。CAST 只用 numeric、text、integer、bigint、boolean、date、timestamp、varchar、decimal。
- 宏必须是纯表达式宏：宏文件里只有宏定义（宏之间不能有 Jinja 注释），宏体里没有 {% %} 语句块，调用别的宏时参数只能是字符串字面量或本宏的参数名。所以研制周期先在 CTE 里用 fin_cycle_part 拆成两段，再交给 fin_cycle_start/fin_cycle_end。
- 允许 CTE、标量子查询、CASE、~ 正则运算和 interval。

## 运行与打包

```bash
dbt build --profile dts            # ODS 表已存在时；ODS 不在 public 时设置 DTS_FIN_ODS_SCHEMA
../build-deploy.sh                 # 生成 finance-dbt-model-reverse-import.zip
```

现场使用 `it/finance/models/` 下的一体化包：包里带 ODS 结构模型，先导入、构建，再接入 Excel。

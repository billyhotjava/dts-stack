# xycyl finance ODS table info

## Architecture Rule

Finance ADS tables are built by dbt in `dts-stack`. The application MySQL schema `rs_cloud_flower` is an ingestion source only. Copilot/BI should query DWS/ADS outputs after dbt build, not the application MySQL tables directly.

## ODS Source Mapping

| Source database | Source table | Warehouse schema | ODS table | dbt source |
| --- | --- | --- | --- | --- |
| `rs_cloud_flower` | `a_month_accounting` | `public` | `ods_ptr_mysql_a_month_accounting` | `source('xycyl_finance_ods', 'month_accounting')` |
| `rs_cloud_flower` | `a_collection_record` | `public` | `ods_ptr_mysql_a_collection_record` | `source('xycyl_finance_ods', 'collection_record')` |

## `ods_ptr_mysql_a_month_accounting`

Grain: one row per project settlement month.

Status: 1待确认/2已对账/3开票中/4待回款/5已回款.

Amount caliber:

| Column | Type | Business meaning | dbt usage |
| --- | --- | --- | --- |
| `id` | bigint | 月结算记录 ID | DWD primary key |
| `company_name` | varchar | 公司名称 | passthrough |
| `project_id` | bigint | 项目 ID | settlement and collection matching |
| `project_name` | varchar | 项目名称 | ADS project display |
| `settlement_year` | int | 结算年份 | business month derivation |
| `settlement_month` | int | 结算月份 | business month derivation |
| `year_and_month` | varchar | 结算年月, usually `YYYYMM` or `YYYY-MM` | fallback business month derivation |
| `status` | int | 结算状态 | DWD fact field |
| `start_time` | datetime | 应收开始时间 | DWD fact field |
| `end_time` | datetime | 应收结束时间 | DWD fact field |
| `total_day` | int | 结算天数 | DWD fact field |
| `project_manage_user_id` | bigint | 项目经理 ID | DWD fact field |
| `project_manage_user_name` | varchar | 项目经理名称 | DWD fact field |
| `supervise_user_id` | bigint | 监管人员 ID | DWD fact field |
| `supervise_user_name` | varchar | 监管人员名称 | DWD fact field |
| `biz_user_id` | bigint | 业务经理 ID | DWD fact field |
| `biz_user_name` | varchar | 业务经理名称 | DWD fact field |
| `discount_rate` | double | 折扣率 | DWD fact field |
| `bit_number` | int | 结算小数点位数 | DWD fact field |
| `rent_type` | int | 收租类型: 1实摆租金/2固定租金 | DWD fact field |
| `regular_rent` | decimal | 固定总租金 | DWD fact field |
| `receivable_total_amount` | decimal | 总租金, 应收折前口径 | ADS `应收折前` |
| `net_receipt_total_amount` | decimal | 应收总金额, 实时总租金 | ADS `净收金额` |
| `folding_after_total_amount` | decimal | 折扣总租金, 折后实收口径 | ADS `折后实收` |
| `period_total_amount` | decimal | 期初总租金 | DWS support amount |
| `period_receivable_total_amount` | decimal | 期初应收租金 | ADS `本期应收` |
| `period_net_receivable_total_amount` | decimal | 期初折后总租金 | DWS support amount |
| `add_total_amount` | decimal | 本月加花总租金 | DWS support amount |
| `add_receivable_total_amount` | decimal | 本月加花应收租金, 折扣前 | ADS `加摆应收` |
| `add_net_receipt_total_amount` | decimal | 本月加花实收租金, 折扣后 | DWS support amount |
| `cut_total_amount` | decimal | 本月减花总租金 | DWS support amount |
| `cut_receivable_total_amount` | decimal | 本月减花应收租金, 折扣前 | ADS `撤摆应收` |
| `cut_net_receipt_total_amount` | decimal | 本月减花实收租金, 折扣后 | DWS support amount |
| `adjust_total_amount` | decimal | 本月调花总租金 | DWS support amount |
| `adjust_receivable_total_amount` | decimal | 本月调花应收租金, 折扣前 | ADS `调整应收` |
| `adjust_net_receipt_total_amount` | decimal | 本月调花实收租金, 折扣后 | DWS support amount |
| `sale_total_amount` | decimal | 销售总租金 | DWS support amount |
| `sale_receipt_total_amount` | decimal | 销售总金额, 折扣前 | ADS `售卖回款` |
| `sale_net_receipt_total_amount` | decimal | 销售总金额, 折扣后 | DWS support amount |
| `update_time` | datetime | 更新时间 | DWD fact field |
| `total_amount` | decimal | 实收金额 | fallback paid amount when collection data is absent |

Optional application fields: the application entity contains `department_id`, `department_name`, and `contract_id`, but the checked `rs_cloud_flower.sql` table definition does not declare them. The v1 dbt model documents this in source metadata but does not query these fields, so the build can run against the conservative ODS contract.

## `ods_ptr_mysql_a_collection_record`

Grain: one row per collection record.

Status: -1已作废/1草稿/2已确认.

| Column | Type | Business meaning | dbt usage |
| --- | --- | --- | --- |
| `id` | bigint | 收款记录 ID | DWD primary key |
| `code` | varchar | 收入流水号 | DWD fact field |
| `income_type` | int | 收入类型: 1租摆收入/2项目点销售收入/3个人销售收入/4其他 | DWD fact field |
| `project_id` | bigint | 项目 ID | settlement and collection matching |
| `project_name` | varchar | 项目名称 | ADS project display |
| `status` | int | 收款状态 | DWD fact field |
| `with_invoice` | int | 是否存在已开发票: 1开过/2未开过 | DWD fact field |
| `payment_type` | int | 收款类型: 1对公账号/2个人账号 | DWD fact field |
| `pay_mode` | varchar | 收款银行 | DWD fact field |
| `colloection_name` | varchar | 收款账号名称, source spelling preserved | DWD fact field |
| `colloection_bank_account` | varchar | 收款账号, source spelling preserved | DWD fact field |
| `pay_time` | datetime | 收款时间 | collection month derivation |
| `pay_amoney` | decimal | 收款金额, source spelling preserved | ADS `收款金额` |
| `create_by` | bigint | 创建人 ID | DWD fact field |
| `create_time` | datetime | 创建时间 | DWD fact field |
| `update_by` | bigint | 更新人 ID | DWD fact field |
| `update_time` | datetime | 更新时间 | DWD fact field |
| `remark` | varchar | 备注 | DWD fact field |
| `tenant_id` | bigint | 租户 ID | DWD fact field |

## Runtime Prerequisite

The current local dts-stack warehouse check did not find the two finance ODS tables yet. Before running the dbt build in UI, run or configure the ingestion task that lands the two source tables above into `public.ods_ptr_mysql_*`.

## dbt Outputs

| Layer | Model |
| --- | --- |
| STG | `xycyl_stg_finance_month_accounting` |
| STG | `xycyl_stg_finance_collection_record` |
| DWD | `xycyl_dwd_finance_month_settlement` |
| DWD | `xycyl_dwd_finance_collection` |
| DWS | `xycyl_dws_finance_monthly_summary` |
| ADS | `xycyl_ads_finance_month_settlement` |
| ADS | `xycyl_ads_finance_collection` |

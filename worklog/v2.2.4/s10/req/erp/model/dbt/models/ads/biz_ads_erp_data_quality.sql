{{ config(materialized='table', tags=['erp', 'biz', 'ads', 'finance', 'quality']) }}

-- 用友 ERP 源数据质量与联调缺口监控表（每行一项质量规则统计，供数据治理与用友整改对账使用）

SELECT
  'DQ-01'::text AS check_code,
  '未出库行携带幽灵出库单价（out_code为空但out_price非空）'::text AS check_name,
  count(*)::bigint AS issue_cnt,
  '已在 STG/DWD 过滤屏蔽，需用友修正 queryData SQL 列映射'::text AS handling_note,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('stg_erp__budget_exec') }}
WHERE is_out_ghost_price

UNION ALL

SELECT
  'DQ-02'::text AS check_code,
  '合同金额非空但合同号缺失（ct_code为空）'::text AS check_name,
  count(*)::bigint AS issue_cnt,
  '合同单据数与合同金额暂缓展示，待用友补齐 ct_code 及分摊口径'::text AS handling_note,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('stg_erp__budget_exec') }}
WHERE is_ct_code_missing

UNION ALL

SELECT
  'DQ-03'::text AS check_code,
  '跨项目领料记录（out_project_code ≠ budget_code）'::text AS check_name,
  count(*)::bigint AS issue_cnt,
  '需甲方确认领用金额归属采购预算项目还是实际领料项目'::text AS handling_note,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dwd_erp_out_line') }}
WHERE is_cross_project_out

UNION ALL

SELECT
  'DQ-04'::text AS check_code,
  '需求部门缺失（req_dept为空）'::text AS check_name,
  count(*)::bigint AS issue_cnt,
  '部门维度分析暂缓，待用友补齐需求部门编码与名称'::text AS handling_note,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dwd_erp_pray_line') }}
WHERE req_dept IS NULL

UNION ALL

SELECT
  'DQ-05'::text AS check_code,
  '计量单位缺失（meas_name为空）'::text AS check_name,
  count(*)::bigint AS issue_cnt,
  '物料数量进度单列“缺失单位”，不与其他单位混加'::text AS handling_note,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dwd_erp_pray_line') }}
WHERE meas_name IS NULL

UNION ALL

SELECT
  'DQ-06'::text AS check_code,
  '同时命中项目树与PBS树的重码节点（TS-BOTH）'::text AS check_name,
  count(*)::bigint AS issue_cnt,
  '若大于0须向用友核实项目树与PBS树是否存在编码重叠'::text AS handling_note,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dwd_erp_budget') }}
WHERE tree_scope_code = 'TS-BOTH'

UNION ALL

SELECT
  'DQ-07'::text AS check_code,
  '未匹配项目树或PBS树的预算节点（TS-UNMAPPED）'::text AS check_name,
  count(*)::bigint AS issue_cnt,
  '全量接入 queryProject/queryPBS 后应收敛至 0'::text AS handling_note,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dwd_erp_budget') }}
WHERE tree_scope_code = 'TS-UNMAPPED'

UNION ALL

SELECT
  'DQ-08'::text AS check_code,
  '请购金额超过预算金额的节点数（参考诊断）'::text AS check_name,
  count(*)::bigint AS issue_cnt,
  '需用友确认 queryData 是否含未审批/作废请购单及预算占用环节'::text AS handling_note,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dws_erp_node_exec') }}
WHERE is_pray_over_budget_ref

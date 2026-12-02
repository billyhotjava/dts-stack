{{ config(materialized='table', tags=['erp', 'biz', 'ads', 'finance']) }}

-- ERP 项目预算与采购执行大屏应用宽表（粒度：pk_org × budget_code）：
-- 面向主展示大屏的 KPI 卡片、项目/业务分类对比柱状图、经费类型结构与节点明细表，
-- 所有金额字段均已通过 DWD 独立事实去重，杜绝宽表扇出重算。

SELECT
  n.budget_node_id,
  n.pk_group,
  n.pk_org,
  n.budget_code,
  n.budget_name,
  n.tree_scope_code,
  n.tree_scope_label,
  n.project_busi_code,
  n.project_busi_name,
  coalesce(n.root_project_code, n.root_pbs_code, n.budget_code) AS display_root_code,
  coalesce(n.root_project_name, n.root_pbs_name, n.budget_name) AS display_root_name,
  n.root_project_code,
  n.root_project_name,
  n.root_pbs_code,
  n.root_pbs_name,
  n.expense_type_code,
  n.expense_type_label,

  n.budget_mny,
  n.budget_mny_wan,
  n.pray_mny,
  n.pray_mny_wan,
  n.po_mny,
  n.po_mny_wan,
  n.in_mny,
  n.in_mny_wan,
  n.linked_in_mny,
  n.linked_in_mny_wan,
  n.out_mny,
  n.out_mny_wan,
  n.net_in_out_mny_ref,
  round(n.net_in_out_mny_ref / 10000.0, 4) AS net_in_out_mny_ref_wan,

  n.pray_bill_cnt,
  n.po_bill_cnt,
  n.in_bill_cnt,
  n.out_bill_cnt,
  n.material_cnt,
  n.supplier_cnt,
  n.cross_project_out_cnt,

  n.order_receipt_amount_rate,
  n.budget_po_exec_rate_ref,
  n.budget_in_exec_rate_ref,
  n.is_pray_over_budget_ref,
  n.is_po_over_budget_ref,
  n.etl_time
FROM {{ ref('biz_dws_erp_node_exec') }} n

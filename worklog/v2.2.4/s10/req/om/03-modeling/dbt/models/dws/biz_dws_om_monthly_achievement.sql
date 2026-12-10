with months as (
    select
        cast(column1 as integer) as month_no,
        cast(column2 as text) as month_label,
        cast(column3 as text) as quarter_code
    from (values
        (1, '1月', 'Q1'),
        (2, '2月', 'Q1'),
        (3, '3月', 'Q1'),
        (4, '4月', 'Q2'),
        (5, '5月', 'Q2'),
        (6, '6月', 'Q2'),
        (7, '7月', 'Q3'),
        (8, '8月', 'Q3'),
        (9, '9月', 'Q3'),
        (10, '10月', 'Q4'),
        (11, '11月', 'Q4'),
        (12, '12月', 'Q4')
    ) as m
),
build_m as (
    select
        accepted_month as month_no,
        count(*) as build_total_cnt,
        count(*) filter (where system_code = 'ERP3') as build_erp_cnt,
        count(*) filter (where system_code = 'PLM2') as build_plm_cnt,
        count(*) filter (where system_code = 'BI') as build_bi_cnt
    from {{ ref('biz_dwd_om_build_milestone') }}
    group by accepted_month
),
ticket_m as (
    select
        closed_month as month_no,
        count(*) filter (where workstream_code = 'SECURITY') as sec_ticket_cnt,
        count(*) filter (where workstream_code = 'SECURITY' and ticket_type_code = 'INSPECTION') as sec_inspection_cnt,
        count(*) filter (where workstream_code = 'SECURITY' and ticket_type_code = 'REMEDIATION') as sec_remediation_cnt,
        count(*) filter (where workstream_code = 'OPS') as ops_ticket_cnt,
        count(*) filter (where workstream_code = 'OPS' and ticket_type_code = 'REQUEST') as ops_support_cnt,
        count(*) filter (where workstream_code = 'OPS' and ticket_type_code = 'MAINTENANCE') as ops_patrol_cnt,
        count(*) filter (where workstream_code = 'OPS' and ticket_type_code = 'INCIDENT') as ops_recovery_cnt
    from {{ ref('biz_dwd_om_ticket') }}
    where is_closed
    group by closed_month
),
seclog_m as (
    select
        month_no,
        coalesce(sum(record_count) filter (where log_domain_code = 'FW_BLOCK'), 0) as fw_block_cnt,
        coalesce(sum(record_count) filter (where log_domain_code = 'AUDIT_REVIEW'), 0) as audit_review_cnt,
        coalesce(sum(record_count) filter (where log_domain_code = 'SIEM_CLOSED'), 0) as siem_closed_cnt
    from {{ ref('biz_dwd_om_security_log') }}
    group by month_no
),
ops_m as (
    select
        completed_month as month_no,
        count(*) filter (where ledger_domain_code = 'INSTALL') as install_run_cnt,
        count(*) filter (where ledger_domain_code in ('DEVICE_LOAN', 'KEY_LOAN')) as loan_service_cnt,
        count(*) filter (where ledger_domain_code = 'CONFIG_CHANGE') as config_change_cnt
    from {{ ref('biz_dwd_om_ops_ledger') }}
    group by completed_month
),
res_task_m as (
    select
        completed_month as month_no,
        count(*) as research_task_cnt
    from {{ ref('biz_dwd_om_research_task') }}
    group by completed_month
),
res_deliv_m as (
    select
        deliverable_month as month_no,
        count(*) as research_deliverable_cnt
    from {{ ref('biz_dwd_om_research_task') }}
    where has_deliverable and deliverable_month is not null
    group by deliverable_month
),
joined as (
    select
        m.month_no,
        m.month_label,
        m.quarter_code,
        cast(coalesce(b.build_total_cnt, 0) as bigint) as build_total_cnt,
        cast(coalesce(b.build_erp_cnt, 0) as bigint) as build_erp_cnt,
        cast(coalesce(b.build_plm_cnt, 0) as bigint) as build_plm_cnt,
        cast(coalesce(b.build_bi_cnt, 0) as bigint) as build_bi_cnt,
        cast(coalesce(t.sec_ticket_cnt, 0) as bigint) as sec_ticket_cnt,
        cast(coalesce(t.sec_inspection_cnt, 0) as bigint) as sec_inspection_cnt,
        cast(coalesce(t.sec_remediation_cnt, 0) as bigint) as sec_remediation_cnt,
        cast(coalesce(s.fw_block_cnt, 0) as bigint) as fw_block_cnt,
        cast(coalesce(s.audit_review_cnt, 0) as bigint) as audit_review_cnt,
        cast(coalesce(s.siem_closed_cnt, 0) as bigint) as siem_closed_cnt,
        cast(coalesce(t.ops_ticket_cnt, 0) as bigint) as ops_ticket_cnt,
        cast(coalesce(t.ops_support_cnt, 0) as bigint) as ops_support_cnt,
        cast(coalesce(t.ops_patrol_cnt, 0) as bigint) as ops_patrol_cnt,
        cast(coalesce(t.ops_recovery_cnt, 0) as bigint) as ops_recovery_cnt,
        cast(coalesce(o.install_run_cnt, 0) as bigint) as install_run_cnt,
        cast(coalesce(o.loan_service_cnt, 0) as bigint) as loan_service_cnt,
        cast(coalesce(o.config_change_cnt, 0) as bigint) as config_change_cnt,
        cast(coalesce(rt.research_task_cnt, 0) as bigint) as research_task_cnt,
        cast(coalesce(rd.research_deliverable_cnt, 0) as bigint) as research_deliverable_cnt
    from months m
    left join build_m b on m.month_no = b.month_no
    left join ticket_m t on m.month_no = t.month_no
    left join seclog_m s on m.month_no = s.month_no
    left join ops_m o on m.month_no = o.month_no
    left join res_task_m rt on m.month_no = rt.month_no
    left join res_deliv_m rd on m.month_no = rd.month_no
)
select
    month_no,
    month_label,
    quarter_code,
    build_total_cnt,
    build_erp_cnt,
    build_plm_cnt,
    build_bi_cnt,
    cast(sum(build_total_cnt) over (order by month_no) as bigint) as cum_build_total_cnt,
    cast(sum(build_erp_cnt) over (order by month_no) as bigint) as cum_build_erp_cnt,
    cast(sum(build_plm_cnt) over (order by month_no) as bigint) as cum_build_plm_cnt,
    cast(sum(build_bi_cnt) over (order by month_no) as bigint) as cum_build_bi_cnt,
    sec_ticket_cnt,
    sec_inspection_cnt,
    sec_remediation_cnt,
    fw_block_cnt,
    audit_review_cnt,
    siem_closed_cnt,
    cast(sec_ticket_cnt + audit_review_cnt as bigint) as sec_check_and_audit_cnt,
    ops_ticket_cnt,
    ops_support_cnt,
    ops_patrol_cnt,
    ops_recovery_cnt,
    install_run_cnt,
    loan_service_cnt,
    config_change_cnt,
    cast(install_run_cnt + loan_service_cnt as bigint) as install_and_loan_cnt,
    research_task_cnt,
    research_deliverable_cnt,
    cast(sum(research_task_cnt) over (order by month_no) as bigint) as cum_research_task_cnt,
    cast(sum(research_deliverable_cnt) over (order by month_no) as bigint) as cum_research_deliverable_cnt,
    cast(build_total_cnt + research_task_cnt as bigint) as build_and_research_cnt
from joined
order by month_no

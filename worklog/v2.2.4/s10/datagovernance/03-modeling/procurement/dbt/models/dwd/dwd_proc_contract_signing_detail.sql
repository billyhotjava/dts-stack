-- 采购合同签订进度明细事实表（DWD）：每行一条采购合同立项/审批/签订/付款跟踪记录。
-- 遵循 dim-code-design 规范输出稳定 ASCII 标准码，保留 resp_dept_code 及金额/份数分子分母列。
with normalized as (
    select
        s.*,
        upper(btrim(translate(
            regexp_replace(coalesce(s.contract_type_raw, ''), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
            '（）　', '() '
        ))) as contract_type_norm,
        upper(btrim(translate(
            regexp_replace(coalesce(s.signing_stage_raw, ''), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
            '（）　', '() '
        ))) as signing_stage_norm
    from {{ ref('stg_proc_contract_progress') }} s
),
mapped as (
    select
        n.*,
        case
            when n.contract_type_norm in ('CT-PURCHASE', '采购合同', '设备合同', '物资合同', '物资设备采购合同', 'PURCHASE') then 'CT-PURCHASE'
            when n.contract_type_norm in ('CT-OUTSOURCE', '外协合同', '科研外协', '科研外协合同', 'OUTSOURCE') then 'CT-OUTSOURCE'
            when n.contract_type_norm in ('CT-TECH_SERVICE', '技术服务', '服务合同', '技术服务合同', 'TECH_SERVICE') then 'CT-TECH_SERVICE'
            when n.contract_type_norm in ('CT-FRAMEWORK', '框架协议', '框架合同', '年度框架协议', 'FRAMEWORK') then 'CT-FRAMEWORK'
            else 'CT-OTHER'
        end as contract_type_code,
        case
            when n.signing_stage_norm in ('SS-INIT', '待起草', '立项', '需求已立项待起草', 'INIT') then 'SS-INIT'
            when n.signing_stage_norm in ('SS-REVIEW', '评审中', '合同评审中', '法务审核', '技术审查', 'REVIEW') then 'SS-REVIEW'
            when n.signing_stage_norm in ('SS-APPROVING', '审批中', '会签中', '会签审批中', '用印中', 'APPROVING') then 'SS-APPROVING'
            when n.signing_stage_norm in ('SS-SIGNED', '已签订', '已正式签订', '已签署', '生效', '执行中', 'SIGNED') then 'SS-SIGNED'
            when n.signing_stage_norm in ('SS-ARCHIVED', '已归档', '已履行归档', '已完成', 'ARCHIVED') then 'SS-ARCHIVED'
            when n.signing_stage_norm in ('SS-TERMINATED', '中止', '取消', '作废', '已中止/取消', 'TERMINATED') then 'SS-TERMINATED'
            when n.actual_sign_date is not null then 'SS-SIGNED'
            else 'SS-REVIEW'
        end as signing_stage_code
    from normalized n
)
select
    coalesce(m.contract_req_code, m.contract_no, 'CREQ-' || m.ods_id::text) as contract_key,
    m.ods_id,
    coalesce(m.contract_req_code, 'CREQ-' || m.ods_id::text) as contract_req_code,
    m.contract_no,
    coalesce(m.contract_name, '未命名采购合同') as contract_name,
    m.plan_code,
    m.project_code,
    m.contract_year,
    m.contract_type_code,
    case m.contract_type_code
        when 'CT-PURCHASE' then '物资设备采购合同'
        when 'CT-OUTSOURCE' then '科研外协合同'
        when 'CT-TECH_SERVICE' then '技术服务合同'
        when 'CT-FRAMEWORK' then '年度框架协议'
        else '其他合同'
    end as contract_type_label,
    m.signing_stage_code,
    case m.signing_stage_code
        when 'SS-INIT' then '待起草'
        when 'SS-REVIEW' then '评审中'
        when 'SS-APPROVING' then '会签审批中'
        when 'SS-SIGNED' then '已签订'
        when 'SS-ARCHIVED' then '已归档'
        when 'SS-TERMINATED' then '已中止'
        else '评审中'
    end as signing_stage_label,
    case m.signing_stage_code
        when 'SS-INIT' then 1
        when 'SS-REVIEW' then 2
        when 'SS-APPROVING' then 3
        when 'SS-SIGNED' then 4
        when 'SS-ARCHIVED' then 5
        else 9
    end as signing_stage_order,
    m.supplier_code,
    m.supplier_name,
    m.resp_dept_code,
    m.resp_dept_name,
    m.resp_person,
    greatest(m.estimated_amount_wan, 0::numeric(18, 4)) as estimated_amount_wan,
    case
        when m.signing_stage_code in ('SS-SIGNED', 'SS-ARCHIVED') then greatest(m.signed_amount_wan, 0::numeric(18, 4))
        else 0::numeric(18, 4)
    end as signed_amount_wan,
    greatest(m.paid_amount_wan, 0::numeric(18, 4)) as paid_amount_wan,
    m.submit_date,
    m.target_sign_date,
    m.actual_sign_date,
    (m.signing_stage_code <> 'SS-TERMINATED') as is_effective_contract,
    (m.signing_stage_code in ('SS-SIGNED', 'SS-ARCHIVED')) as is_signed,
    (
        m.signing_stage_code in ('SS-SIGNED', 'SS-ARCHIVED')
        and (
            m.target_sign_date is null
            or m.actual_sign_date is null
            or m.actual_sign_date <= m.target_sign_date
        )
    ) as is_on_time_signed,
    (
        m.signing_stage_code in ('SS-INIT', 'SS-REVIEW', 'SS-APPROVING')
        and m.target_sign_date is not null
        and m.target_sign_date < current_date
    ) as is_overdue_unsigned,
    case
        when m.signing_stage_code in ('SS-INIT', 'SS-REVIEW', 'SS-APPROVING')
             and m.target_sign_date is not null
             and m.target_sign_date < current_date
            then (current_date - m.target_sign_date)
        else 0
    end as overdue_days,
    m.delay_reason,
    m._dts_task_id,
    m._dts_batch_id,
    m._dts_ingested_at,
    cast(now() at time zone 'Asia/Shanghai' as timestamp) as etl_time
from mapped m

-- 全口径采购计划执行明细事实表（DWD）：每行一条采购计划执行记录。
-- 遵循 dim-code-design 规范输出稳定 ASCII 标准码，并保留 resp_dept_code 及计划/执行分子分母列。
with normalized as (
    select
        s.*,
        upper(btrim(translate(
            regexp_replace(coalesce(s.plan_category_raw, ''), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
            '（）　', '() '
        ))) as plan_category_norm,
        upper(btrim(translate(
            regexp_replace(coalesce(s.plan_status_raw, ''), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
            '（）　', '() '
        ))) as plan_status_norm,
        upper(btrim(translate(
            regexp_replace(coalesce(s.is_major_project_raw, ''), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
            '（）　', '() '
        ))) as is_major_project_norm
    from {{ ref('stg_proc_purchase_plan') }} s
),
mapped as (
    select
        n.*,
        case
            when n.plan_category_norm in ('PC-EQUIP', '设备', '仪器设备', '设备采购', '设备仪器采购', 'EQUIP') then 'PC-EQUIP'
            when n.plan_category_norm in ('PC-MATERIAL', '物资', '材料', '元器件', '物料采购', '元器件及物资采购', 'MATERIAL') then 'PC-MATERIAL'
            when n.plan_category_norm in ('PC-OUTSOURCE', '外协', '外协加工', '外协加工采购', '委托加工', 'OUTSOURCE') then 'PC-OUTSOURCE'
            when n.plan_category_norm in ('PC-SERVICE', '服务', '技术服务', '技术服务采购', '咨询服务', 'SERVICE') then 'PC-SERVICE'
            else 'PC-OTHER'
        end as plan_category_code,
        case
            when n.plan_status_norm in ('PS-DRAFT', '草稿', '编制中', '未提交', 'DRAFT') then 'PS-DRAFT'
            when n.plan_status_norm in ('PS-APPROVED', '已批复', '已批复待执行', '已审批', '待执行', 'APPROVED') then 'PS-APPROVED'
            when n.plan_status_norm in ('PS-IN_PROGRESS', '执行中', '进行中', '采购中', 'IN_PROGRESS') then 'PS-IN_PROGRESS'
            when n.plan_status_norm in ('PS-COMPLETED', '已完成', '已结项', '完成', 'CLOSED', 'COMPLETED') then 'PS-COMPLETED'
            when n.plan_status_norm in ('PS-DELAYED', '逾期', '逾期未完成', '延期', '超期', 'DELAYED') then 'PS-DELAYED'
            when n.plan_status_norm in ('PS-CANCELLED', '取消', '已取消', '终止', '已取消/终止', 'CANCELLED') then 'PS-CANCELLED'
            else 'PS-IN_PROGRESS'
        end as plan_status_code,
        case
            when n.is_major_project_norm in ('是', 'Y', 'YES', 'TRUE', '1', '重点', '重大') then true
            else false
        end as is_major_project
    from normalized n
)
select
    coalesce(m.plan_code, 'PLAN-' || m.ods_id::text) as plan_key,
    m.ods_id,
    coalesce(m.plan_code, 'PLAN-' || m.ods_id::text) as plan_code,
    coalesce(m.plan_name, '未命名采购计划') as plan_name,
    m.plan_year,
    m.plan_quarter,
    m.plan_category_code,
    case m.plan_category_code
        when 'PC-EQUIP' then '设备仪器采购'
        when 'PC-MATERIAL' then '元器件及物资采购'
        when 'PC-OUTSOURCE' then '外协加工采购'
        when 'PC-SERVICE' then '技术服务采购'
        else '其他采购'
    end as plan_category_label,
    coalesce(m.procurement_method, '未注明') as procurement_method,
    m.project_code,
    m.resp_dept_code,
    m.resp_dept_name,
    m.resp_person,
    m.is_major_project,
    greatest(coalesce(m.planned_amount_wan, 0::numeric(18, 4)), 0::numeric(18, 4)) as planned_amount_wan,
    greatest(coalesce(m.executed_amount_wan, 0::numeric(18, 4)), 0::numeric(18, 4)) as executed_amount_wan,
    greatest(
        coalesce(m.planned_amount_wan, 0::numeric(18, 4)) - coalesce(m.executed_amount_wan, 0::numeric(18, 4)),
        0::numeric(18, 4)
    ) as remaining_amount_wan,
    m.plan_status_code,
    case m.plan_status_code
        when 'PS-DRAFT' then '编制中'
        when 'PS-APPROVED' then '已批复待执行'
        when 'PS-IN_PROGRESS' then '执行中'
        when 'PS-COMPLETED' then '已完成'
        when 'PS-DELAYED' then '逾期未完成'
        when 'PS-CANCELLED' then '已取消/终止'
        else '执行中'
    end as plan_status_label,
    m.planned_finish_date,
    m.actual_finish_date,
    (m.plan_status_code <> 'PS-CANCELLED') as is_effective_plan,
    (m.plan_status_code = 'PS-COMPLETED') as is_completed,
    (
        m.plan_status_code <> 'PS-CANCELLED'
        and (
            m.plan_status_code = 'PS-COMPLETED'
            or (m.planned_finish_date is not null and m.planned_finish_date <= current_date)
        )
    ) as is_due,
    (
        m.plan_status_code = 'PS-COMPLETED'
        and (
            m.planned_finish_date is null
            or m.actual_finish_date is null
            or m.actual_finish_date <= m.planned_finish_date
        )
    ) as is_on_time_completed,
    (
        m.plan_status_code = 'PS-DELAYED'
        or (
            m.plan_status_code not in ('PS-COMPLETED', 'PS-CANCELLED')
            and m.planned_finish_date is not null
            and m.planned_finish_date < current_date
        )
    ) as is_overdue,
    m.remark,
    m._dts_task_id,
    m._dts_batch_id,
    m._dts_ingested_at,
    cast(now() at time zone 'Asia/Shanghai' as timestamp) as etl_time
from mapped m

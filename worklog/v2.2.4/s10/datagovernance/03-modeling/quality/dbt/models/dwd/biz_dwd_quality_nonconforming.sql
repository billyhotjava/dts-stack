-- 不合格品明细事实表：每行一条不合格品记录。
-- resp_unit 表示责任单位（部门名称）；dept_contact 表示科室联系人。
-- 严格按 dim-code-design 规范对枚举字段做零宽/全角/空白清洗后关联静态维度，输出稳定 ASCII 编码与展示名。
with normalized as (
    select
        s.*,
        upper(btrim(translate(
            regexp_replace(coalesce(s.inspection_type_raw, ''), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
            '（）　', '() '
        ))) as inspection_type_norm,
        upper(btrim(translate(
            regexp_replace(coalesce(s.characteristic_class_raw, ''), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
            '（）　', '() '
        ))) as characteristic_class_norm,
        upper(btrim(translate(
            regexp_replace(coalesce(s.is_closed_raw, ''), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
            '（）　', '() '
        ))) as is_closed_norm,
        upper(btrim(translate(
            regexp_replace(coalesce(s.is_contract_deviation_raw, ''), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
            '（）　', '() '
        ))) as is_contract_deviation_norm
    from {{ ref('stg_quality__nonconforming') }} s
),
resolved_codes as (
    select
        n.*,
        case
            when n.inspection_type_norm in ('过程检验', '过程检', '制程检验') then 'IT-PROCESS'
            when n.inspection_type_norm in ('入所检验', '入厂检验', '进货检验', '入所复验') then 'IT-INCOMING'
            when n.inspection_type_norm in ('最终检验', '终检', '出所检验', '出厂检验') then 'IT-FINAL'
            else 'IT-UNKNOWN'
        end as mapped_inspection_type_code,
        case
            when n.characteristic_class_norm in ('一般件', '一般') then 'CC-GENERAL'
            when n.characteristic_class_norm in ('重要件', '重要', '关键件') then 'CC-IMPORTANT'
            else 'CC-UNKNOWN'
        end as mapped_characteristic_class_code,
        case
            when n.is_closed_norm in ('是', '已闭环', '闭环', '已完成', 'Y', 'YES', 'TRUE', '1') then 'CS-CLOSED'
            when n.is_closed_norm in ('否', '未闭环', '未完成', '进行中', '处理中', 'N', 'NO', 'FALSE', '0') then 'CS-OPEN'
            else 'CS-UNKNOWN'
        end as mapped_closure_status_code,
        case
            when n.is_contract_deviation_norm in ('是', 'Y', 'YES', 'TRUE', '1') then true
            when n.is_contract_deviation_norm in ('否', 'N', 'NO', 'FALSE', '0') then false
            else null
        end as is_contract_deviation
    from normalized n
),
joined as (
    select
        r.*,
        coalesce(it.inspection_type_code, 'IT-UNKNOWN') as inspection_type_code,
        coalesce(it.inspection_type_name, '未识别') as inspection_type_name,
        coalesce(it.type_order, 99) as inspection_type_order,
        coalesce(cc.characteristic_class_code, 'CC-UNKNOWN') as characteristic_class_code,
        coalesce(cc.characteristic_class_name, '未识别') as characteristic_class_name,
        coalesce(cc.class_order, 99) as characteristic_class_order,
        coalesce(cs.closure_status_code, 'CS-UNKNOWN') as closure_status_code,
        coalesce(cs.closure_status_name, '未识别') as closure_status_name,
        coalesce(cs.is_closed, false) as is_closed
    from resolved_codes r
    left join {{ ref('dim_quality_inspection_type') }} it
        on r.mapped_inspection_type_code = it.inspection_type_code
    left join {{ ref('dim_quality_characteristic_class') }} cc
        on r.mapped_characteristic_class_code = cc.characteristic_class_code
    left join {{ ref('dim_quality_closure_status') }} cs
        on r.mapped_closure_status_code = cs.closure_status_code
),
checked as (
    select
        j.*,
        concat_ws('；',
            case when j.initiated_at_raw is not null and j.initiated_date is null then '发起时间格式无效' end,
            case when j.product_name is null then '产品名称未填写' end,
            case when j.project_code is null then '产品/项目代号未填写' end,
            case when j.resp_unit is null then '责任单位（部门）未填写' end,
            case when j.inspection_type_code = 'IT-UNKNOWN' then '检验类别未识别' end,
            case when j.characteristic_class_code = 'CC-UNKNOWN' then '产品特性分类未识别' end,
            case when j.closure_status_code = 'CS-UNKNOWN' then '是否闭环未识别' end,
            case when j.economic_loss_wan_raw is not null and j.economic_loss_wan is null then '经济损失格式无效' end,
            case when j.economic_loss_wan < 0 then '经济损失为负数' end,
            case when j.inspected_qty is not null and j.nonconforming_qty is not null
                      and j.nonconforming_qty > j.inspected_qty then '不合格品数量大于送检数' end
        ) as quality_issue
    from joined j
)
select
    'QNCR-' || md5(concat_ws('|',
        coalesce(initiated_at_raw, ''),
        coalesce(project_code, ''),
        coalesce(resp_unit, ''),
        coalesce(dept_contact, ''),
        coalesce(product_name, ''),
        coalesce(contract_no, ''),
        coalesce(ncr_desc, ''),
        row_number() over (
            partition by
                coalesce(initiated_at_raw, ''),
                coalesce(project_code, ''),
                coalesce(resp_unit, ''),
                coalesce(dept_contact, ''),
                coalesce(product_name, ''),
                coalesce(contract_no, ''),
                coalesce(ncr_desc, '')
            order by ods_id
        )::text
    )) as ncr_key,
    ods_id,
    initiated_date,
    initiated_at_raw,
    extract(year from initiated_date)::integer as initiated_year,
    date_trunc('month', initiated_date)::date as initiated_month,
    coalesce(resp_unit, '未分配部门') as resp_unit,
    coalesce(project_code, '未归类项目') as project_code,
    project_stage,
    product_name,
    ncr_desc,
    inspected_qty,
    nonconforming_qty,
    matching_target,
    characteristic_class_code,
    characteristic_class_name,
    characteristic_class_raw,
    dept_contact,
    contract_name,
    contract_no,
    supplier_name,
    impact_analysis,
    nature_assessment,
    disposition_suggestion,
    is_contract_deviation,
    is_contract_deviation_raw,
    root_cause_analysis,
    secondary_cause,
    corrective_action,
    disposition_and_implementation,
    effectiveness_evaluation,
    round(coalesce(economic_loss_wan, 0::numeric), 3)::numeric(18, 3) as economic_loss_wan,
    economic_loss_wan_raw,
    inspection_type_code,
    inspection_type_name,
    inspection_type_raw,
    inspection_type_order,
    closure_status_code,
    closure_status_name,
    is_closed,
    (not is_closed) as is_open,
    is_closed_raw,
    (quality_issue <> '') as is_quality_issue,
    quality_issue,
    imported_at,
    source_file,
    source_sheet,
    cast(now() AT TIME ZONE 'Asia/Shanghai' as timestamp) as etl_time
from checked

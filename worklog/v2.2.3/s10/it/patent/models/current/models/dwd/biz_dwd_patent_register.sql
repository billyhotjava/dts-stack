with ranked as (
    select *,
        row_number() over (
            partition by coalesce(patent_no, '__missing__' || ods_id::text)
            order by import_time desc nulls last, ods_id desc
        ) as record_rank,
        count(*) over (partition by coalesce(patent_no, '__missing__' || ods_id::text)) as source_record_count
    from {{ ref('stg_patent__register') }}
), mapped as (
    select r.*,
        coalesce(t.patent_type_code, 'PT-UNKNOWN') as patent_type_code,
        coalesce(t.patent_type_name, r.patent_type, '未填写') as patent_type_name,
        s.patent_status_code,
        coalesce(s.patent_status_name, r.patent_status, '未填写') as patent_status_name
    from ranked r
    left join {{ ref('dim_patent_type') }} t on r.patent_type = t.source_value
    left join {{ ref('dim_patent_lifecycle_status') }} s
      on case r.patent_status when '已受理' then 'FORMALLY_ACCEPTED'
          else null end = s.patent_status_code or r.patent_status = s.patent_status_name
    where r.record_rank = 1
), checked as (
    select *,
        concat_ws('；',
            case when patent_no is null then '专利号未填写' end,
            case when patent_name is null then '专利名称未填写' end,
            case when application_date is null then '申请日缺失或格式无效' end,
            case when nullif(btrim(authorization_date_raw), '') is not null and authorization_date is null
                then '授权日格式无效' end,
            case when nullif(btrim(first_publication_date_raw), '') is not null and first_publication_date is null
                then '首次公开日格式无效' end,
            case when authorization_date < application_date then '授权日早于申请日' end,
            case when first_publication_date < application_date then '首次公开日早于申请日' end,
            case when first_publication_date > authorization_date then '首次公开日晚于授权日，待核对' end,
            case when patent_type_code = 'PT-UNKNOWN' then '专利类型未识别' end,
            case when patent_status_code is null then '专利状态未识别' end,
            case when patent_status_code in ('AUTHORIZED', 'MAINTAINED') and authorization_date is null
                then '授权状态缺少有效授权日' end,
            case when patent_status_code in ('APPLICATION_SUBMITTED', 'FORMALLY_ACCEPTED', 'UNDER_EXAMINATION')
                      and authorization_date is not null then '未授权状态已填写授权日' end
        ) as quality_issue
    from mapped
)
select
    'PAT-' || md5(coalesce(patent_no, '__missing__' || ods_id::text)) as patent_key,
    ods_id, patent_no, patent_name, patent_type_code, patent_type_name, patent_type as patent_type_raw,
    patent_status_code, patent_status_name, patent_status as patent_status_raw,
    coalesce(department_name, '未填写') as department_name, patentee, inventors, agency_name,
    application_date, authorization_date, first_publication_date,
    authorization_date is not null as is_authorized,
    coalesce(patent_status_code = 'FORMALLY_ACCEPTED' and authorization_date is null, false) as is_accepted_pending,
    quality_issue <> '' as is_quality_issue, quality_issue, source_record_count,
    import_time, source_file, source_sheet
from checked

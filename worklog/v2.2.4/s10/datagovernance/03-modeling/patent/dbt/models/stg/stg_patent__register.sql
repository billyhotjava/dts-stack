-- 日期解析复用平台函数；原文件和日期文本均可追溯。
with cleaned as (
    select
        id as ods_id,
        {{ nullif_placeholder("seq_no") }} as seq_no,
        {{ nullif_placeholder("patent_name") }} as patent_name,
        {{ nullif_placeholder("patent_type") }} as patent_type,
        {{ nullif_placeholder("patent_no") }} as patent_no,
        {{ nullif_placeholder("patentee") }} as patentee,
        {{ nullif_placeholder("inventors") }} as inventors,
        {{ nullif_placeholder("department_name") }} as department_name,
        {{ nullif_placeholder("agency_name") }} as agency_name,
        {{ nullif_placeholder("patent_status") }} as patent_status,
        application_date as application_date_raw,
        authorization_date as authorization_date_raw,
        first_publication_date as first_publication_date_raw,
        _dts_import_time as import_time,
        cast(_dts_source_file as text) as source_file,
        cast(_dts_source_sheet as text) as source_sheet
    from ({{ dts_latest_snapshot(ref('ods_patent_register'), ['department_name']) }}) snapshot_rows
)
select *,
    public.dts_try_to_date(application_date_raw) as application_date,
    public.dts_try_to_date(authorization_date_raw) as authorization_date,
    public.dts_try_to_date(first_publication_date_raw) as first_publication_date
from cleaned

with events as (
    select application_date as event_date, 'APPLICATION' as event_type,
           extract(year from application_date)::integer as application_year, department_name, patent_type_code
    from {{ ref('biz_dwd_patent_register') }} where application_date is not null
    union all
    select authorization_date, 'AUTHORIZATION', extract(year from application_date)::integer, department_name, patent_type_code
    from {{ ref('biz_dwd_patent_register') }} where authorization_date is not null
    union all
    select first_publication_date, 'PUBLICATION', extract(year from application_date)::integer, department_name, patent_type_code
    from {{ ref('biz_dwd_patent_register') }} where first_publication_date is not null
), grouped as (
    select date_trunc('month', event_date)::date as event_month,
           application_year, department_name, patent_type_code,
           count(*) filter (where event_type = 'APPLICATION') as application_count,
           count(*) filter (where event_type = 'AUTHORIZATION') as authorization_count,
           count(*) filter (where event_type = 'PUBLICATION') as publication_count
    from events group by 1, 2, 3, 4
)
select 'PAT-M-' || md5(json_build_array(event_month, application_year, department_name, patent_type_code)::text) as patent_month_key,
       event_month, application_year, department_name, patent_type_code,
       application_count, authorization_count, publication_count
from grouped

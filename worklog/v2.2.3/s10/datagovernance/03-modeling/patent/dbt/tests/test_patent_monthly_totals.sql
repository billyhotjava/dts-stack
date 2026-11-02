{{ config(severity='warn') }}
with detail as (
    select count(application_date) as applications, count(authorization_date) as authorizations,
           count(first_publication_date) as publications
    from {{ ref('biz_dwd_patent_register') }}
), monthly as (
    select coalesce(sum(application_count), 0) as applications,
           coalesce(sum(authorization_count), 0) as authorizations,
           coalesce(sum(publication_count), 0) as publications
    from {{ ref('biz_dws_patent_monthly') }}
)
select * from detail d cross join monthly m
where d.applications <> m.applications or d.authorizations <> m.authorizations or d.publications <> m.publications

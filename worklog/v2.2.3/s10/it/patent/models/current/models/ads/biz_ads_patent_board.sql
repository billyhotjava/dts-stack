select *,
    extract(year from application_date)::integer as application_year,
    extract(year from authorization_date)::integer as authorization_year,
    extract(year from first_publication_date)::integer as publication_year
from {{ ref('biz_dwd_patent_register') }}

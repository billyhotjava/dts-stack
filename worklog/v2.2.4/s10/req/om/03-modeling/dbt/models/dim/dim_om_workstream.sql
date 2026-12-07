select
    cast(column1 as text) as workstream_code,
    cast(column2 as text) as workstream_name
from (values
    ('BUILD', '系统建设'),
    ('SECURITY', '信息安全'),
    ('OPS', '系统运维')
) as workstreams

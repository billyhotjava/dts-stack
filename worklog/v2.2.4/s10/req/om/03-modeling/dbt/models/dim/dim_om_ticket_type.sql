select
    cast(column1 as text) as ticket_type_code,
    cast(column2 as text) as ticket_type_name,
    cast(column3 as text) as workstream_code
from (values
    ('REQUIREMENT', '需求', 'BUILD'),
    ('DELIVERY', '交付', 'BUILD'),
    ('INSPECTION', '检查', 'SECURITY'),
    ('REMEDIATION', '整改', 'SECURITY'),
    ('INCIDENT', '故障', 'OPS'),
    ('REQUEST', '服务请求', 'OPS'),
    ('MAINTENANCE', '例行维护', 'OPS')
) as ticket_types

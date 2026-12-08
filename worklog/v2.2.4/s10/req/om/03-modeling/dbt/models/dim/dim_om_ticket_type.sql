select
    cast(column1 as text) as ticket_type_code,
    cast(column2 as text) as ticket_type_name,
    cast(column3 as text) as workstream_code
from (values
    ('REQUIREMENT', '需求分析', 'BUILD'),
    ('DELIVERY', '实施交付', 'BUILD'),
    ('INSPECTION', '例行安全检查', 'SECURITY'),
    ('REMEDIATION', '隐患整改加固', 'SECURITY'),
    ('REQUEST', '一线技术支撑', 'OPS'),
    ('MAINTENANCE', '例行预防巡检', 'OPS'),
    ('INCIDENT', '故障应急恢复', 'OPS')
) as ticket_types

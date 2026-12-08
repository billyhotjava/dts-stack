select
    cast(column1 as text) as workstream_code,
    cast(column2 as text) as workstream_name
from (values
    ('BUILD', '系统建设'),
    ('SECURITY', '信息安全'),
    ('OPS', '运维与技术支撑'),
    ('RESEARCH', '专用网络科研课题'),
    ('TEAM', '队伍与职责保障')
) as workstreams

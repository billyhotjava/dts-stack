select
    cast(column1 as text) as status_code,
    cast(column2 as text) as status_name,
    cast(column3 as boolean) as is_open,
    cast(column4 as boolean) as is_closed
from (values
    ('OPEN', '待处理', true, false),
    ('IN_PROGRESS', '处理中', true, false),
    ('RESOLVED', '已解决', false, true),
    ('CLOSED', '已关闭', false, true),
    ('CANCELLED', '已取消', false, false)
) as statuses

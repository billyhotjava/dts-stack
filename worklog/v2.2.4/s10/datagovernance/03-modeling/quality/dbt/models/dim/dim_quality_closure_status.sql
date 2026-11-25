-- 不合格品闭环状态维度（稳定大写 ASCII 编码，遵循 dim-code-design 规范）
select
    cast(column1 as text) as closure_status_code,
    cast(column2 as text) as closure_status_name,
    cast(column3 as boolean) as is_closed,
    cast(column4 as integer) as status_order
from (values
    ('CS-CLOSED',  '已闭环', true,  10),
    ('CS-OPEN',    '未闭环', false, 20),
    ('CS-UNKNOWN', '未识别', false, 99)
) as closure_statuses

-- 检验类别维度（稳定大写 ASCII 编码，遵循 dim-code-design 规范）
select
    cast(column1 as text) as inspection_type_code,
    cast(column2 as text) as inspection_type_name,
    cast(column3 as text) as source_value,
    cast(column4 as integer) as type_order
from (values
    ('IT-PROCESS',  '过程检验', '过程检验', 10),
    ('IT-INCOMING', '入所检验', '入所检验', 20),
    ('IT-FINAL',    '最终检验', '最终检验', 30),
    ('IT-UNKNOWN',  '未识别',   '',         99)
) as inspection_types

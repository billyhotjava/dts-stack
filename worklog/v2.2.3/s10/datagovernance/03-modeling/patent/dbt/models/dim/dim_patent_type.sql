select cast(column1 as text) as patent_type_code,
       cast(column2 as text) as patent_type_name,
       cast(column3 as text) as source_value,
       cast(column4 as integer) as type_order
from (values
    ('PT-INVENTION', '发明', '发明', 10),
    ('PT-PRACTICAL', '实用类型', '实用类型', 20),
    ('PT-NEW', '新型', '新型', 30),
    ('PT-OTHER', '其他', '其他', 40),
    ('PT-UNKNOWN', '未识别', '', 99)
) as patent_types

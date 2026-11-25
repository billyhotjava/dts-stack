-- 产品特性分类维度（稳定大写 ASCII 编码，遵循 dim-code-design 规范）
select
    cast(column1 as text) as characteristic_class_code,
    cast(column2 as text) as characteristic_class_name,
    cast(column3 as text) as source_value,
    cast(column4 as integer) as class_order
from (values
    ('CC-GENERAL',   '一般件', '一般件', 10),
    ('CC-IMPORTANT', '重要件', '重要件', 20),
    ('CC-UNKNOWN',   '未识别', '',       99)
) as characteristic_classes

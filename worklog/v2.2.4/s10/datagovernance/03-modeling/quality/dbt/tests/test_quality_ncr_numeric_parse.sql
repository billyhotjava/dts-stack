{{ config(severity='error') }}
with input_values(raw_value, expected_qty, expected_loss) as (
    values
        (null::text, null::numeric, null::numeric),
        ('0', 0, 0),
        ('50%', null, null),
        ('-2', null, -2),
        ('-1e-10', null, -0.0000000001),
        ('21件', 21, null),
        ('2天', null, null),
        ('4元', null, 0.0004),
        ('¥1,234.56', null, 0.123456),
        ('（１２０元）', null, -0.012),
        ('7.125万元', null, 7.125),
        ('2.5亿元', null, 25000),
        ('999999999999999.9995', null, 999999999999999.9995),
        ('1e15', null, null),
        ('1e9000', null, null),
        ('1e9999999', null, null)
), parsed as (
    select
        *,
        {{ parse_numeric_safe('i.raw_value') }} as parsed_qty,
        {{ parse_numeric_safe('i.raw_value', '万元') }} as parsed_loss
    from input_values i
)
select raw_value, expected_qty, parsed_qty, expected_loss, parsed_loss
from parsed
where parsed_qty is distinct from expected_qty or parsed_loss is distinct from expected_loss

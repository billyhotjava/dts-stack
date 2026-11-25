{{ config(severity='error') }}
{% set ods = ref('ods_quality_nonconforming') %}

-- 空表也必须经过结构检查。物理表的 id 为 bigint 自增主键，接入写入时省略此列。
select '{{ ods }}' as relation_name, 'ODS id 必须是非空 bigint 自增主键' as issue
where not exists (
    select 1
    from pg_catalog.pg_attribute a
    left join pg_catalog.pg_attrdef d
        on d.adrelid = a.attrelid and d.adnum = a.attnum
    where a.attrelid = pg_catalog.to_regclass('{{ ods }}')
      and a.attname = 'id' and not a.attisdropped
      and a.atttypid = 'bigint'::regtype and a.attnotnull
      and pg_catalog.pg_get_serial_sequence(a.attrelid::regclass::text, 'id') is not null
      and (
          a.attidentity in ('a', 'd')
          or pg_catalog.pg_get_expr(d.adbin, d.adrelid) like 'nextval(%'
      )
      and exists (
          select 1 from pg_catalog.pg_constraint k
          where k.conrelid = a.attrelid and k.contype = 'p'
            and k.conkey = array[a.attnum]
      )
)

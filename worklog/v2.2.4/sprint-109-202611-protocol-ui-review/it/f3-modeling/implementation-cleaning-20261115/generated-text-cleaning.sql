begin;
create temp table f3_text_input(record_id text, amount numeric(18,2), batch_time timestamp, row_id text);
insert into f3_text_input values ('A',1,null,' 000123 '),('B',1,null,''),('C',1,null,null),('D',1,null,' AbC ');
create temp table f3_text_0 as with source_0 as (
    select *
    from f3_text_input
),
transformed as (
    select
        src_0.record_id as record_id,
        src_0.amount as amount,
        src_0.batch_time as batch_time,
        trim(cast(src_0.row_id as text)) as row_id
    from source_0 src_0
),
ranked as (
    select transformed.*, row_number() over (partition by record_id order by batch_time desc nulls last, row_id asc nulls last) as __dts_row_number
    from transformed
)
select
    record_id,
    amount,
    batch_time,
    row_id
from ranked
where __dts_row_number = 1
;
create temp table f3_text_1 as with source_0 as (
    select *
    from f3_text_input
),
transformed as (
    select
        src_0.record_id as record_id,
        src_0.amount as amount,
        src_0.batch_time as batch_time,
        coalesce(nullif(trim(cast(src_0.row_id as text)), ''), E'0001') as row_id
    from source_0 src_0
),
ranked as (
    select transformed.*, row_number() over (partition by record_id order by batch_time desc nulls last, row_id asc nulls last) as __dts_row_number
    from transformed
)
select
    record_id,
    amount,
    batch_time,
    row_id
from ranked
where __dts_row_number = 1
;
create temp table f3_text_2 as with source_0 as (
    select *
    from f3_text_input
),
transformed as (
    select
        src_0.record_id as record_id,
        src_0.amount as amount,
        src_0.batch_time as batch_time,
        lower(upper(cast(src_0.row_id as text))) as row_id
    from source_0 src_0
),
ranked as (
    select transformed.*, row_number() over (partition by record_id order by batch_time desc nulls last, row_id asc nulls last) as __dts_row_number
    from transformed
)
select
    record_id,
    amount,
    batch_time,
    row_id
from ranked
where __dts_row_number = 1
;
create temp table f3_text_3 as with source_0 as (
    select *
    from f3_text_input
),
transformed as (
    select
        src_0.record_id as record_id,
        src_0.amount as amount,
        src_0.batch_time as batch_time,
        coalesce(cast(src_0.row_id as text), E'O''Reilly\\x') as row_id
    from source_0 src_0
),
ranked as (
    select transformed.*, row_number() over (partition by record_id order by batch_time desc nulls last, row_id asc nulls last) as __dts_row_number
    from transformed
)
select
    record_id,
    amount,
    batch_time,
    row_id
from ranked
where __dts_row_number = 1
;
do $$ begin
if (select row_id from f3_text_0 where record_id='A') is distinct from '000123' or (select row_id from f3_text_0 where record_id='B') is distinct from '' or (select row_id from f3_text_0 where record_id='C') is not null then raise exception 'trim/null/leading-zero mismatch'; end if;
if (select row_id from f3_text_1 where record_id='A') is distinct from '000123' or (select count(*) from f3_text_1 where row_id='0001') <> 2 then raise exception 'explicit fallback mismatch'; end if;
if (select row_id from f3_text_2 where record_id='D') is distinct from ' abc ' or (select row_id from f3_text_2 where record_id='C') is not null then raise exception 'case conversion or implicit trim mismatch'; end if;
if (select row_id from f3_text_3 where record_id='C') is distinct from E'O''Reilly\\x' then raise exception 'literal escaping mismatch'; end if;
end $$;
rollback;

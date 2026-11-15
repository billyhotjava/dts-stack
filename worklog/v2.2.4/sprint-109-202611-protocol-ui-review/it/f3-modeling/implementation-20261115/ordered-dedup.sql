begin;
create temp table f3_payment(record_id text, amount numeric(18,2), batch_time timestamp, row_id text);
insert into f3_payment values ('A',10,'2026-11-01','old'),('A',20,'2026-11-02','b'),('A',25,'2026-11-02','a'),('B',5,null,'d'),('B',7,'2026-11-01','c');
create temp table f3_result as with source_0 as (
    select *
    from f3_payment
),
transformed as (
    select
        src_0.record_id as record_id,
        src_0.amount as amount,
        src_0.batch_time as batch_time,
        src_0.row_id as row_id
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
do $$ begin if (select count(*) from f3_result) <> 2 or (select sum(amount) from f3_result) <> 32 or (select row_id from f3_result where record_id='A') <> 'a' then raise exception 'deterministic selection mismatch'; end if; end $$;
create temp table f3_reversed as select * from f3_payment order by row_id desc; truncate f3_payment; insert into f3_payment select * from f3_reversed; drop table f3_result; create temp table f3_result as with source_0 as (
    select *
    from f3_payment
),
transformed as (
    select
        src_0.record_id as record_id,
        src_0.amount as amount,
        src_0.batch_time as batch_time,
        src_0.row_id as row_id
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
do $$ begin if (select count(*) from f3_result) <> 2 or (select sum(amount) from f3_result) <> 32 or (select row_id from f3_result where record_id='A') <> 'a' then raise exception 'deterministic selection mismatch'; end if; end $$;
rollback;

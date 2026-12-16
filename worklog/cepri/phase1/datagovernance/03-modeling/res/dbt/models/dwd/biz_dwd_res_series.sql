select
    cast(e.case_id as text) as case_id, e.case_key,
    cast(e.revision_id as text) as revision_id, e.revision_no, e.source_file_name,
    e.confirmed_condition, e.dictionary_version, e.task_id, e.execution_id,
    s.time_s, s.source_line,
    s.wind1velx, s.genpwr, s.rtspeed, s.twrbsmyt, s.twrbsmxt,
    s.rootmyb1, s.rootmyb2, s.rootmyb3, s.lsshftmxa, s.gentq
from {{ source('res_input', 'res_series') }} s
join {{ source('res_input', 'res_effective_revision') }} e
    on s.revision_id = e.revision_id
    and s._dts_task_id = e.task_id
    and s._dts_execution_id = e.execution_id
    and s._dts_file_id = e.file_id
    and s._dts_file_sha256 = e.file_sha256
    and s._dts_batch_id is not distinct from e.batch_id

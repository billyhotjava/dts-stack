select id
from {{ ref('ods_om_ticket') }}
where nullif(btrim(_dts_execution_id), '') is null
    and nullif(btrim(_dts_batch_id), '') is null
    and _dts_import_time is null

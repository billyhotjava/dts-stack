\set ON_ERROR_STOP on
-- Run in the project warehouse as its owner. Supply all four psql variables.
-- registry_schema can contain project-scoped foreign relations for a separate registry DB.
BEGIN;
CREATE SCHEMA cepri_res_input;
REVOKE ALL ON SCHEMA cepri_res_input FROM PUBLIC;

CREATE VIEW cepri_res_input.res_effective_revision AS
SELECT e.case_id, e.case_key, e.revision_id, e.revision_no, e.source_file_name,
       nullif(btrim(e.review->>'condition'), '') AS confirmed_condition,
       e.template_version, e.dictionary_version, e.task_id, e.execution_id,
       e.file_id, e.file_sha256, e.batch_id, e.start_time_s, e.end_time_s, e.row_count,
       CASE WHEN jsonb_typeof(q.profile->'channels') = 'array' THEN (
           SELECT count(*)::integer
           FROM jsonb_array_elements(q.profile->'channels') AS channel
           WHERE (channel->>'count')::integer > 0
             AND (channel->>'zeros')::integer = (channel->>'count')::integer
       ) END AS all_zero_channels,
       CASE WHEN jsonb_typeof(q.profile->'notProvided') = 'array'
            THEN jsonb_array_length(q.profile->'notProvided')
       END AS not_provided_channels
FROM :"registry_schema".wind_res_effective_revision e
JOIN :"registry_schema".wind_res_quality_report q ON q.revision_id = e.revision_id
WHERE e.target_datasource_id = :'source_id'::uuid
  AND e.target_table = (:'target_schema' || '.' || :'target_table')
  AND e.template_version = 'RES-01' AND e.dictionary_version = 'RES-01-v1';

CREATE VIEW cepri_res_input.res_series AS
SELECT revision_id, time_s, source_line, _dts_task_id, _dts_execution_id,
       _dts_file_id, _dts_file_sha256, _dts_batch_id,
       wind1velx, wind1vely, wind1velz, rootfxc1, rootfyc1, rootfzc1, rootmxc1,
       rootmyc1, rootmzc1, rootfxc2, rootfyc2, rootfzc2, rootmxc2, rootmyc2,
       rootmzc2, rootfxc3, rootfyc3, rootfzc3, rootmxc3, rootmyc3, rootmzc3,
       rootfxb1, rootfyb1, rootfzb1, rootmxb1, rootmyb1, rootmzb1, rootfxb2,
       rootfyb2, rootfzb2, rootmxb2, rootmyb2, rootmzb2, rootfxb3, rootfyb3,
       rootfzb3, rootmxb3, rootmyb3, rootmzb3, spn1flxb1, spn1flyb1, spn1flzb1,
       spn1mlxb1, spn1mlyb1, spn1mlzb1, spn1flxb2, spn1flyb2, spn1flzb2, spn1mlxb2,
       spn1mlyb2, spn1mlzb2, spn1flxb3, spn1flyb3, spn1flzb3, spn1mlxb3, spn1mlyb3,
       spn1mlzb3, spn2flxb1, spn2flyb1, spn2flzb1, spn2mlxb1, spn2mlyb1, spn2mlzb1,
       spn2flxb2, spn2flyb2, spn2flzb2, spn2mlxb2, spn2mlyb2, spn2mlzb2, spn2flxb3,
       spn2flyb3, spn2flzb3, spn2mlxb3, spn2mlyb3, spn2mlzb3, tipclrnc1, ptchpmzc1,
       ptchpmzc2, ptchpmzc3, tipdxc1, tipdyc1, tipdzc1, tipdxb1, tipdyb1,
       tipdzb1, tiprdxb1, tiprdyb1, tiprdzb1, tipalxb1, tipalyb1, tipalzb1,
       twrbsfxt, twrbsfyt, twrbsfzt, twrbsmxt, twrbsmyt, twrbsmzt, twht1flxt,
       twht1flyt, twht1flzt, twht1mlxt, twht1mlyt, twht1mlzt, twht2flxt, twht2flyt,
       twht2flzt, twht2mlxt, twht2mlyt, twht2mlzt, twrtptdxi, twrtptdyi, twrtptdzi,
       yawbrtdxt, yawbrtdyt, yawbrtdzt, yawbrrdxt, yawbrrdyt, yawbrtdxp, yawbrtdyp,
       yawbrtdzp, yawbrtvxp, yawbrtvyp, yawbrtvzp, yawbrrvxp, yawbrrvyp, yawbrrvzp,
       yawbrtaxp, yawbrtayp, yawbrtazp, yawbrraxp, yawbrrayp, yawbrrazp, lsshftfxa,
       lsshftfya, lsshftfza, lsshftmxa, lsstipmya, lsstipmza, lsshftfxs, lsshftfys,
       lsshftfzs, lsshftmxs, lsstipmys, lsstipmzs, rotpwr, yawbrfxn, yawbrfyn,
       yawbrfzn, yawbrmxn, yawbrmyn, yawbrmzn, yawbrfxp, yawbrfyp, yawbrfzp,
       yawbrmxp, yawbrmyp, yawbrmzp, lssgagmya, lssgagmza, lssgagmys, lssgagmzs,
       lssgagp, lssgaga, hsshfttq, hssbrtq, hsshftpwr, genspeed, genaccel,
       b1azimuth, rtspeed, rttsr, rtvavgxh, rtvavgyh, rtvavgzh, rtaerofxh,
       rtaerofyh, rtaerofzh, rtaeromxh, rtaeromyh, rtaeromzh, rtarea, rtaerocp,
       rtaerocq, rtaeroct, rtaeropwr, rtskew, gentq, genpwr
FROM :"target_schema".:"target_table";

-- Resolve exact peaks in the project warehouse before exposing the authorized source to dbt.
-- The field and value arrays use RES-01-v1 field order, independent of the order in a file header.
CREATE VIEW cepri_res_input.res_channel_profile AS
WITH profile AS MATERIALIZED (
    SELECT e.revision_id,
           channel->'variable'->>'code' AS channel_code,
           channel->'variable'->>'field' AS channel_field,
           channel->'variable'->>'group' AS channel_group,
           channel->'variable'->>'status' AS channel_status,
           channel->'variable'->>'description' AS channel_name,
           trim(both '()' from channel->'variable'->>'unit') AS unit,
           (channel->>'count')::bigint AS point_count,
           (channel->>'zeros')::bigint AS zero_count,
           (channel->>'mean')::double precision AS mean_value,
           (channel->>'min')::double precision AS min_value,
           (channel->>'max')::double precision AS max_value
    FROM cepri_res_input.res_effective_revision e
    JOIN :"registry_schema".wind_res_quality_report q USING (revision_id)
    CROSS JOIN LATERAL jsonb_array_elements(q.profile->'channels') AS channel
    WHERE channel->'variable'->>'code' <> 'Time'
),
indexed_profile AS MATERIALIZED (
    SELECT p.*,
           greatest(abs(p.min_value), abs(p.max_value)) AS absolute_peak,
           array_position(ARRAY[
        'wind1velx', 'wind1vely', 'wind1velz', 'rootfxc1', 'rootfyc1', 'rootfzc1', 'rootmxc1',
        'rootmyc1', 'rootmzc1', 'rootfxc2', 'rootfyc2', 'rootfzc2', 'rootmxc2', 'rootmyc2',
        'rootmzc2', 'rootfxc3', 'rootfyc3', 'rootfzc3', 'rootmxc3', 'rootmyc3', 'rootmzc3',
        'rootfxb1', 'rootfyb1', 'rootfzb1', 'rootmxb1', 'rootmyb1', 'rootmzb1', 'rootfxb2',
        'rootfyb2', 'rootfzb2', 'rootmxb2', 'rootmyb2', 'rootmzb2', 'rootfxb3', 'rootfyb3',
        'rootfzb3', 'rootmxb3', 'rootmyb3', 'rootmzb3', 'spn1flxb1', 'spn1flyb1', 'spn1flzb1',
        'spn1mlxb1', 'spn1mlyb1', 'spn1mlzb1', 'spn1flxb2', 'spn1flyb2', 'spn1flzb2', 'spn1mlxb2',
        'spn1mlyb2', 'spn1mlzb2', 'spn1flxb3', 'spn1flyb3', 'spn1flzb3', 'spn1mlxb3', 'spn1mlyb3',
        'spn1mlzb3', 'spn2flxb1', 'spn2flyb1', 'spn2flzb1', 'spn2mlxb1', 'spn2mlyb1', 'spn2mlzb1',
        'spn2flxb2', 'spn2flyb2', 'spn2flzb2', 'spn2mlxb2', 'spn2mlyb2', 'spn2mlzb2', 'spn2flxb3',
        'spn2flyb3', 'spn2flzb3', 'spn2mlxb3', 'spn2mlyb3', 'spn2mlzb3', 'tipclrnc1', 'ptchpmzc1',
        'ptchpmzc2', 'ptchpmzc3', 'tipdxc1', 'tipdyc1', 'tipdzc1', 'tipdxb1', 'tipdyb1', 'tipdzb1',
        'tiprdxb1', 'tiprdyb1', 'tiprdzb1', 'tipalxb1', 'tipalyb1', 'tipalzb1', 'twrbsfxt',
        'twrbsfyt', 'twrbsfzt', 'twrbsmxt', 'twrbsmyt', 'twrbsmzt', 'twht1flxt', 'twht1flyt',
        'twht1flzt', 'twht1mlxt', 'twht1mlyt', 'twht1mlzt', 'twht2flxt', 'twht2flyt', 'twht2flzt',
        'twht2mlxt', 'twht2mlyt', 'twht2mlzt', 'twrtptdxi', 'twrtptdyi', 'twrtptdzi', 'yawbrtdxt',
        'yawbrtdyt', 'yawbrtdzt', 'yawbrrdxt', 'yawbrrdyt', 'yawbrtdxp', 'yawbrtdyp', 'yawbrtdzp',
        'yawbrtvxp', 'yawbrtvyp', 'yawbrtvzp', 'yawbrrvxp', 'yawbrrvyp', 'yawbrrvzp', 'yawbrtaxp',
        'yawbrtayp', 'yawbrtazp', 'yawbrraxp', 'yawbrrayp', 'yawbrrazp', 'lsshftfxa', 'lsshftfya',
        'lsshftfza', 'lsshftmxa', 'lsstipmya', 'lsstipmza', 'lsshftfxs', 'lsshftfys', 'lsshftfzs',
        'lsshftmxs', 'lsstipmys', 'lsstipmzs', 'rotpwr', 'yawbrfxn', 'yawbrfyn', 'yawbrfzn',
        'yawbrmxn', 'yawbrmyn', 'yawbrmzn', 'yawbrfxp', 'yawbrfyp', 'yawbrfzp', 'yawbrmxp',
        'yawbrmyp', 'yawbrmzp', 'lssgagmya', 'lssgagmza', 'lssgagmys', 'lssgagmzs', 'lssgagp',
        'lssgaga', 'hsshfttq', 'hssbrtq', 'hsshftpwr', 'genspeed', 'genaccel', 'b1azimuth', 'rtspeed',
        'rttsr', 'rtvavgxh', 'rtvavgyh', 'rtvavgzh', 'rtaerofxh', 'rtaerofyh', 'rtaerofzh',
        'rtaeromxh', 'rtaeromyh', 'rtaeromzh', 'rtarea', 'rtaerocp', 'rtaerocq', 'rtaeroct',
        'rtaeropwr', 'rtskew', 'gentq', 'genpwr'
           ]::text[], p.channel_field) AS channel_index
    FROM profile p
),
peak_limits AS MATERIALIZED (
    SELECT r.revision_id, ARRAY(
        SELECT p.absolute_peak
        FROM generate_series(1, 188) AS channel(position)
        LEFT JOIN indexed_profile p ON p.revision_id = r.revision_id AND p.channel_index = channel.position
        ORDER BY channel.position
    ) AS absolute_peaks
    FROM (SELECT DISTINCT revision_id FROM indexed_profile) r
),
samples AS (
    SELECT s.revision_id, s.time_s, s.source_line, ARRAY[
        s.wind1velx, s.wind1vely, s.wind1velz, s.rootfxc1, s.rootfyc1, s.rootfzc1, s.rootmxc1,
        s.rootmyc1, s.rootmzc1, s.rootfxc2, s.rootfyc2, s.rootfzc2, s.rootmxc2, s.rootmyc2,
        s.rootmzc2, s.rootfxc3, s.rootfyc3, s.rootfzc3, s.rootmxc3, s.rootmyc3, s.rootmzc3,
        s.rootfxb1, s.rootfyb1, s.rootfzb1, s.rootmxb1, s.rootmyb1, s.rootmzb1, s.rootfxb2,
        s.rootfyb2, s.rootfzb2, s.rootmxb2, s.rootmyb2, s.rootmzb2, s.rootfxb3, s.rootfyb3,
        s.rootfzb3, s.rootmxb3, s.rootmyb3, s.rootmzb3, s.spn1flxb1, s.spn1flyb1, s.spn1flzb1,
        s.spn1mlxb1, s.spn1mlyb1, s.spn1mlzb1, s.spn1flxb2, s.spn1flyb2, s.spn1flzb2, s.spn1mlxb2,
        s.spn1mlyb2, s.spn1mlzb2, s.spn1flxb3, s.spn1flyb3, s.spn1flzb3, s.spn1mlxb3, s.spn1mlyb3,
        s.spn1mlzb3, s.spn2flxb1, s.spn2flyb1, s.spn2flzb1, s.spn2mlxb1, s.spn2mlyb1, s.spn2mlzb1,
        s.spn2flxb2, s.spn2flyb2, s.spn2flzb2, s.spn2mlxb2, s.spn2mlyb2, s.spn2mlzb2, s.spn2flxb3,
        s.spn2flyb3, s.spn2flzb3, s.spn2mlxb3, s.spn2mlyb3, s.spn2mlzb3, s.tipclrnc1, s.ptchpmzc1,
        s.ptchpmzc2, s.ptchpmzc3, s.tipdxc1, s.tipdyc1, s.tipdzc1, s.tipdxb1, s.tipdyb1, s.tipdzb1,
        s.tiprdxb1, s.tiprdyb1, s.tiprdzb1, s.tipalxb1, s.tipalyb1, s.tipalzb1, s.twrbsfxt,
        s.twrbsfyt, s.twrbsfzt, s.twrbsmxt, s.twrbsmyt, s.twrbsmzt, s.twht1flxt, s.twht1flyt,
        s.twht1flzt, s.twht1mlxt, s.twht1mlyt, s.twht1mlzt, s.twht2flxt, s.twht2flyt, s.twht2flzt,
        s.twht2mlxt, s.twht2mlyt, s.twht2mlzt, s.twrtptdxi, s.twrtptdyi, s.twrtptdzi, s.yawbrtdxt,
        s.yawbrtdyt, s.yawbrtdzt, s.yawbrrdxt, s.yawbrrdyt, s.yawbrtdxp, s.yawbrtdyp, s.yawbrtdzp,
        s.yawbrtvxp, s.yawbrtvyp, s.yawbrtvzp, s.yawbrrvxp, s.yawbrrvyp, s.yawbrrvzp, s.yawbrtaxp,
        s.yawbrtayp, s.yawbrtazp, s.yawbrraxp, s.yawbrrayp, s.yawbrrazp, s.lsshftfxa, s.lsshftfya,
        s.lsshftfza, s.lsshftmxa, s.lsstipmya, s.lsstipmza, s.lsshftfxs, s.lsshftfys, s.lsshftfzs,
        s.lsshftmxs, s.lsstipmys, s.lsstipmzs, s.rotpwr, s.yawbrfxn, s.yawbrfyn, s.yawbrfzn,
        s.yawbrmxn, s.yawbrmyn, s.yawbrmzn, s.yawbrfxp, s.yawbrfyp, s.yawbrfzp, s.yawbrmxp,
        s.yawbrmyp, s.yawbrmzp, s.lssgagmya, s.lssgagmza, s.lssgagmys, s.lssgagmzs, s.lssgagp,
        s.lssgaga, s.hsshfttq, s.hssbrtq, s.hsshftpwr, s.genspeed, s.genaccel, s.b1azimuth, s.rtspeed,
        s.rttsr, s.rtvavgxh, s.rtvavgyh, s.rtvavgzh, s.rtaerofxh, s.rtaerofyh, s.rtaerofzh,
        s.rtaeromxh, s.rtaeromyh, s.rtaeromzh, s.rtarea, s.rtaerocp, s.rtaerocq, s.rtaeroct,
        s.rtaeropwr, s.rtskew, s.gentq, s.genpwr
    ] AS channel_values
    FROM cepri_res_input.res_series s
    JOIN cepri_res_input.res_effective_revision e
      ON s.revision_id = e.revision_id AND s._dts_task_id = e.task_id
     AND s._dts_execution_id = e.execution_id AND s._dts_file_id = e.file_id
     AND s._dts_file_sha256 = e.file_sha256 AND s._dts_batch_id IS NOT DISTINCT FROM e.batch_id
),
peak_points AS MATERIALIZED (
    SELECT DISTINCT ON (s.revision_id, point.channel_index)
           s.revision_id, point.channel_index, point.value AS peak_value,
           s.time_s AS peak_time_s, s.source_line AS peak_source_line
    FROM samples s
    JOIN peak_limits limits USING (revision_id)
    CROSS JOIN LATERAL unnest(s.channel_values, limits.absolute_peaks)
        WITH ORDINALITY AS point(value, absolute_peak, channel_index)
    WHERE abs(point.value) = point.absolute_peak
    ORDER BY s.revision_id, point.channel_index, s.time_s, s.source_line
)
SELECT p.revision_id, p.channel_code, p.channel_field, p.channel_group, p.channel_status, p.channel_name,
       p.unit, p.point_count, p.zero_count, p.mean_value, p.min_value, p.max_value, p.absolute_peak,
       peak.peak_value, peak.peak_time_s, peak.peak_source_line
FROM indexed_profile p
LEFT JOIN peak_points peak ON peak.revision_id = p.revision_id AND peak.channel_index = p.channel_index;

REVOKE ALL ON cepri_res_input.res_effective_revision, cepri_res_input.res_series,
              cepri_res_input.res_channel_profile FROM PUBLIC;
COMMIT;

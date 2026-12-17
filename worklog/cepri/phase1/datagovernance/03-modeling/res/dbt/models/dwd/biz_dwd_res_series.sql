select
    cast(e.case_id as text) as case_id, e.case_key,
    cast(e.revision_id as text) as revision_id, e.revision_no, e.source_file_name,
    e.confirmed_condition, e.dictionary_version, e.task_id, e.execution_id,
    s.time_s, s.source_line,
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
from {{ source('res_input', 'res_series') }} s
join {{ source('res_input', 'res_effective_revision') }} e
    on s.revision_id = e.revision_id
    and s._dts_task_id = e.task_id
    and s._dts_execution_id = e.execution_id
    and s._dts_file_id = e.file_id
    and s._dts_file_sha256 = e.file_sha256
    and s._dts_batch_id is not distinct from e.batch_id

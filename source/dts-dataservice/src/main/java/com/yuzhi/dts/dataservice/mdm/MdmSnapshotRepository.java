package com.yuzhi.dts.dataservice.mdm;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Snapshot tables of dts_dataservice. Replacement methods must run inside one transaction. */
@Repository
public class MdmSnapshotRepository {

    private static final Pattern NUMERIC_SORT = Pattern.compile("^-?\\d{1,18}(\\.\\d{1,6})?$");
    private static final int BATCH_SIZE = 500;

    private final JdbcTemplate jdbc;

    public MdmSnapshotRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<SnapshotState> findState(MdmDataset dataset) {
        List<SnapshotState> rows = jdbc.query(
            "select dataset, as_of, last_success_at, last_attempt_at, last_error, row_count, payload_sha256 " +
            "from ds_snapshot_state where dataset = ?",
            (rs, n) -> mapState(rs),
            dataset.key()
        );
        return rows.stream().findFirst();
    }

    public List<SnapshotState> findAllStates() {
        return jdbc.query(
            "select dataset, as_of, last_success_at, last_attempt_at, last_error, row_count, payload_sha256 " +
            "from ds_snapshot_state order by dataset",
            (rs, n) -> mapState(rs)
        );
    }

    public void replaceDepts(List<MdmDept> items, Instant asOf, String sha256, Instant now) {
        jdbc.update("delete from ds_mdm_dept_snapshot");
        for (int start = 0; start < items.size(); start += BATCH_SIZE) {
            List<MdmDept> chunk = items.subList(start, Math.min(items.size(), start + BATCH_SIZE));
            List<Object[]> args = new ArrayList<>(chunk.size());
            for (MdmDept d : chunk) {
                args.add(new Object[] {
                    d.deptCode(),
                    nz(d.diepId()),
                    nz(d.type()),
                    nz(d.deptName()),
                    nz(d.shortName()),
                    nz(d.parentCode()),
                    d.status(),
                    nz(d.sort()),
                    sortNumber(d.sort()),
                    nz(d.orgCode()),
                    nz(d.createTime()),
                    nz(d.changeTime()),
                });
            }
            jdbc.batchUpdate(
                "insert into ds_mdm_dept_snapshot (dept_code, diep_id, type, dept_name, short_name, parent_code, status, sort, " +
                "sort_num, org_code, create_time, change_time) values (?,?,?,?,?,?,?,?,?,?,?,?)",
                args
            );
        }
        upsertSuccess(MdmDataset.DEPTS, asOf, sha256, items.size(), now);
    }

    public void replaceUsers(List<MdmUser> items, Instant asOf, String sha256, Instant now) {
        jdbc.update("delete from ds_mdm_user_snapshot");
        for (int start = 0; start < items.size(); start += BATCH_SIZE) {
            List<MdmUser> chunk = items.subList(start, Math.min(items.size(), start + BATCH_SIZE));
            List<Object[]> args = new ArrayList<>(chunk.size());
            for (MdmUser u : chunk) {
                args.add(new Object[] {
                    u.userCode(),
                    nz(u.diepId()),
                    nz(u.userName()),
                    u.status(),
                    nz(u.sort()),
                    sortNumber(u.sort()),
                    u.securityLevel(),
                    nz(u.orgCode()),
                    nz(u.deptCode()),
                    nz(u.createTime()),
                    nz(u.updateTime()),
                    nz(u.partnerCodes()),
                });
            }
            jdbc.batchUpdate(
                "insert into ds_mdm_user_snapshot (user_code, diep_id, user_name, status, sort, sort_num, security_level, " +
                "org_code, dept_code, create_time, update_time, partner_codes) values (?,?,?,?,?,?,?,?,?,?,?,?)",
                args
            );
        }
        upsertSuccess(MdmDataset.USERS, asOf, sha256, items.size(), now);
    }

    /** The payload is identical to the stored one: only confirm freshness. */
    public void markUnchanged(MdmDataset dataset, Instant asOf, Instant now) {
        jdbc.update(
            "update ds_snapshot_state set as_of = ?, last_success_at = ?, last_attempt_at = ?, last_error = null where dataset = ?",
            ts(asOf),
            ts(now),
            ts(now),
            dataset.key()
        );
    }

    public void markFailure(MdmDataset dataset, String error, Instant now) {
        String bounded = error == null ? "UNKNOWN" : (error.length() > 512 ? error.substring(0, 512) : error);
        jdbc.update(
            "insert into ds_snapshot_state (dataset, last_attempt_at, last_error) values (?, ?, ?) " +
            "on conflict (dataset) do update set last_attempt_at = excluded.last_attempt_at, last_error = excluded.last_error",
            dataset.key(),
            ts(now),
            bounded
        );
    }

    public List<MdmDept> findDepts(String status, String orgCode) {
        StringBuilder sql = new StringBuilder(
            "select diep_id, type, dept_name, short_name, dept_code, parent_code, status, sort, org_code, create_time, change_time " +
            "from ds_mdm_dept_snapshot where 1 = 1"
        );
        List<Object> args = new ArrayList<>();
        if (status != null) {
            sql.append(" and status = ?");
            args.add(status);
        }
        if (orgCode != null) {
            sql.append(" and org_code = ?");
            args.add(orgCode);
        }
        sql.append(" order by sort_num asc nulls last, sort asc, dept_code asc");
        return jdbc.query(
            sql.toString(),
            (rs, n) ->
                new MdmDept(
                    rs.getString("diep_id"),
                    rs.getString("type"),
                    rs.getString("dept_name"),
                    rs.getString("short_name"),
                    rs.getString("dept_code"),
                    rs.getString("parent_code"),
                    rs.getString("status"),
                    rs.getString("sort"),
                    rs.getString("org_code"),
                    rs.getString("create_time"),
                    rs.getString("change_time")
                ),
            args.toArray()
        );
    }

    public List<MdmUser> findUsers(Integer status, String orgCode) {
        StringBuilder sql = new StringBuilder(
            "select diep_id, user_code, user_name, status, sort, security_level, org_code, dept_code, create_time, update_time, " +
            "partner_codes from ds_mdm_user_snapshot where 1 = 1"
        );
        List<Object> args = new ArrayList<>();
        if (status != null) {
            sql.append(" and status = ?");
            args.add(status);
        }
        if (orgCode != null) {
            sql.append(" and org_code = ?");
            args.add(orgCode);
        }
        sql.append(" order by sort_num asc nulls last, sort asc, user_code asc");
        return jdbc.query(
            sql.toString(),
            (rs, n) ->
                new MdmUser(
                    rs.getString("diep_id"),
                    rs.getString("user_code"),
                    rs.getString("user_name"),
                    rs.getInt("status"),
                    rs.getString("sort"),
                    rs.getString("security_level"),
                    rs.getString("org_code"),
                    rs.getString("dept_code"),
                    rs.getString("create_time"),
                    rs.getString("update_time"),
                    rs.getString("partner_codes")
                ),
            args.toArray()
        );
    }

    private void upsertSuccess(MdmDataset dataset, Instant asOf, String sha256, int rowCount, Instant now) {
        jdbc.update(
            "insert into ds_snapshot_state (dataset, as_of, last_success_at, last_attempt_at, last_error, row_count, payload_sha256) " +
            "values (?, ?, ?, ?, null, ?, ?) on conflict (dataset) do update set as_of = excluded.as_of, " +
            "last_success_at = excluded.last_success_at, last_attempt_at = excluded.last_attempt_at, last_error = null, " +
            "row_count = excluded.row_count, payload_sha256 = excluded.payload_sha256",
            dataset.key(),
            ts(asOf),
            ts(now),
            ts(now),
            rowCount,
            sha256
        );
    }

    static BigDecimal sortNumber(String sort) {
        if (sort == null) {
            return null;
        }
        String trimmed = sort.trim();
        return NUMERIC_SORT.matcher(trimmed).matches() ? new BigDecimal(trimmed) : null;
    }

    private static SnapshotState mapState(ResultSet rs) throws SQLException {
        int rowCount = rs.getInt("row_count");
        Integer boxedRowCount = rs.wasNull() ? null : rowCount;
        return new SnapshotState(
            rs.getString("dataset"),
            instant(rs.getTimestamp("as_of")),
            instant(rs.getTimestamp("last_success_at")),
            instant(rs.getTimestamp("last_attempt_at")),
            rs.getString("last_error"),
            boxedRowCount,
            rs.getString("payload_sha256")
        );
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static Timestamp ts(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }
}

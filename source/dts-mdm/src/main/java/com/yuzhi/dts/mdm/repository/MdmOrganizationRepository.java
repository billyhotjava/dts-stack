package com.yuzhi.dts.mdm.repository;

import com.yuzhi.dts.mdm.domain.MdmOrganization;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MdmOrganizationRepository {

    private static final String SELECT_COLS =
        "id, dept_code, parent_dept_code, mdm_parent_code, dept_name, short_name, org_code, diep_id, mdm_type, " +
        "source_type, maintenance_owner, enabled, sort_order, data_level, contact, phone, description, created_at, updated_at";

    private final JdbcTemplate jdbc;

    public MdmOrganizationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long countAll() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM mdm_organization", Long.class);
        return count == null ? 0L : count;
    }

    public List<MdmOrganization> findAllOrderedById() {
        return jdbc.query("SELECT " + SELECT_COLS + " FROM mdm_organization ORDER BY id ASC", MdmOrganizationRepository::mapRow);
    }

    public List<MdmOrganization> search(Boolean enabled, String parentDeptCode, String keyword) {
        StringBuilder sql = new StringBuilder("SELECT " + SELECT_COLS + " FROM mdm_organization WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (enabled != null) {
            sql.append(" AND enabled = ?");
            args.add(enabled);
        }
        if (parentDeptCode != null && !parentDeptCode.isBlank()) {
            sql.append(" AND LOWER(parent_dept_code) = ?");
            args.add(parentDeptCode.trim().toLowerCase(Locale.ROOT));
        }
        if (keyword != null && !keyword.isBlank()) {
            String pattern = "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%";
            sql.append(" AND (LOWER(dept_code) LIKE ? OR LOWER(dept_name) LIKE ? OR LOWER(COALESCE(short_name, '')) LIKE ?)");
            args.add(pattern);
            args.add(pattern);
            args.add(pattern);
        }
        sql.append(" ORDER BY id ASC");
        return jdbc.query(sql.toString(), MdmOrganizationRepository::mapRow, args.toArray());
    }

    public Optional<MdmOrganization> findByDeptCodeIgnoreCase(String deptCode) {
        if (deptCode == null || deptCode.isBlank()) {
            return Optional.empty();
        }
        List<MdmOrganization> rows = jdbc.query(
            "SELECT " + SELECT_COLS + " FROM mdm_organization WHERE LOWER(dept_code) = LOWER(?)",
            MdmOrganizationRepository::mapRow,
            deptCode.trim()
        );
        return rows.stream().findFirst();
    }

    public MdmOrganization insert(MdmOrganization org) {
        Instant createdAt = org.createdAt() != null ? org.createdAt() : Instant.now();
        Instant updatedAt = org.updatedAt() != null ? org.updatedAt() : createdAt;
        return jdbc.queryForObject(
            "INSERT INTO mdm_organization (" +
            "dept_code, parent_dept_code, mdm_parent_code, dept_name, short_name, org_code, diep_id, mdm_type, " +
            "source_type, maintenance_owner, enabled, sort_order, data_level, contact, phone, description, created_at, updated_at" +
            ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING " +
            SELECT_COLS,
            MdmOrganizationRepository::mapRow,
            org.deptCode(),
            org.parentDeptCode(),
            org.mdmParentCode(),
            org.deptName(),
            org.shortName(),
            org.orgCode(),
            org.diepId(),
            org.mdmType(),
            org.sourceType(),
            org.maintenanceOwner(),
            org.enabled(),
            org.sortOrder(),
            org.dataLevel(),
            org.contact(),
            org.phone(),
            org.description(),
            Timestamp.from(createdAt),
            Timestamp.from(updatedAt)
        );
    }

    public MdmOrganization update(MdmOrganization org) {
        Instant updatedAt = org.updatedAt() != null ? org.updatedAt() : Instant.now();
        return jdbc.queryForObject(
            "UPDATE mdm_organization SET " +
            "parent_dept_code = ?, mdm_parent_code = ?, dept_name = ?, short_name = ?, org_code = ?, diep_id = ?, mdm_type = ?, " +
            "source_type = ?, maintenance_owner = ?, enabled = ?, sort_order = ?, data_level = ?, contact = ?, phone = ?, " +
            "description = ?, updated_at = ? " +
            "WHERE id = ? RETURNING " +
            SELECT_COLS,
            MdmOrganizationRepository::mapRow,
            org.parentDeptCode(),
            org.mdmParentCode(),
            org.deptName(),
            org.shortName(),
            org.orgCode(),
            org.diepId(),
            org.mdmType(),
            org.sourceType(),
            org.maintenanceOwner(),
            org.enabled(),
            org.sortOrder(),
            org.dataLevel(),
            org.contact(),
            org.phone(),
            org.description(),
            Timestamp.from(updatedAt),
            org.id()
        );
    }

    public int deleteByDeptCodeIgnoreCase(String deptCode) {
        return jdbc.update("DELETE FROM mdm_organization WHERE LOWER(dept_code) = LOWER(?)", deptCode.trim());
    }

    private static MdmOrganization mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new MdmOrganization(
            rs.getLong("id"),
            rs.getString("dept_code"),
            rs.getString("parent_dept_code"),
            rs.getString("mdm_parent_code"),
            rs.getString("dept_name"),
            rs.getString("short_name"),
            rs.getString("org_code"),
            rs.getString("diep_id"),
            rs.getString("mdm_type"),
            rs.getString("source_type"),
            rs.getString("maintenance_owner"),
            rs.getBoolean("enabled"),
            rs.getString("sort_order"),
            rs.getString("data_level"),
            rs.getString("contact"),
            rs.getString("phone"),
            rs.getString("description"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at"))
        );
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}

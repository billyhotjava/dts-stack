package com.yuzhi.dts.mdm.repository;

import com.yuzhi.dts.mdm.domain.MdmPerson;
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
public class MdmPersonRepository {

    private static final String SELECT_COLS =
        "id, person_code, account, full_name, dept_code, org_code, diep_id, title, grade, email, phone, " +
        "security_level, raw_mdm_security_level, partner_codes, source_type, maintenance_owner, mdm_enabled, status, created_at, updated_at";

    private final JdbcTemplate jdbc;

    public MdmPersonRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long countAll() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM mdm_person", Long.class);
        return count == null ? 0L : count;
    }

    public List<MdmPerson> findAllOrderedById() {
        return jdbc.query("SELECT " + SELECT_COLS + " FROM mdm_person ORDER BY id ASC", MdmPersonRepository::mapRow);
    }

    public List<MdmPerson> search(String deptCode, Integer status, String account, String keyword) {
        StringBuilder sql = new StringBuilder("SELECT " + SELECT_COLS + " FROM mdm_person WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (deptCode != null && !deptCode.isBlank()) {
            sql.append(" AND LOWER(dept_code) = ?");
            args.add(deptCode.trim().toLowerCase(Locale.ROOT));
        }
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        if (account != null && !account.isBlank()) {
            sql.append(" AND LOWER(account) = ?");
            args.add(account.trim().toLowerCase(Locale.ROOT));
        }
        if (keyword != null && !keyword.isBlank()) {
            String pattern = "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%";
            sql.append(" AND (LOWER(person_code) LIKE ? OR LOWER(full_name) LIKE ? OR LOWER(COALESCE(account, '')) LIKE ?)");
            args.add(pattern);
            args.add(pattern);
            args.add(pattern);
        }
        sql.append(" ORDER BY id ASC");
        return jdbc.query(sql.toString(), MdmPersonRepository::mapRow, args.toArray());
    }

    public Optional<MdmPerson> findByPersonCode(String personCode) {
        if (personCode == null || personCode.isBlank()) {
            return Optional.empty();
        }
        List<MdmPerson> rows = jdbc.query(
            "SELECT " + SELECT_COLS + " FROM mdm_person WHERE person_code = ?",
            MdmPersonRepository::mapRow,
            personCode.trim()
        );
        return rows.stream().findFirst();
    }

    public Optional<MdmPerson> findByAccountIgnoreCase(String account) {
        if (account == null || account.isBlank()) {
            return Optional.empty();
        }
        List<MdmPerson> rows = jdbc.query(
            "SELECT " + SELECT_COLS + " FROM mdm_person WHERE account IS NOT NULL AND LOWER(account) = LOWER(?)",
            MdmPersonRepository::mapRow,
            account.trim()
        );
        return rows.stream().findFirst();
    }

    public MdmPerson insert(MdmPerson person) {
        Instant createdAt = person.createdAt() != null ? person.createdAt() : Instant.now();
        Instant updatedAt = person.updatedAt() != null ? person.updatedAt() : createdAt;
        return jdbc.queryForObject(
            "INSERT INTO mdm_person (" +
            "person_code, account, full_name, dept_code, org_code, diep_id, title, grade, email, phone, " +
            "security_level, raw_mdm_security_level, partner_codes, source_type, maintenance_owner, mdm_enabled, status, created_at, updated_at" +
            ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING " +
            SELECT_COLS,
            MdmPersonRepository::mapRow,
            person.personCode(),
            person.account(),
            person.fullName(),
            person.deptCode(),
            person.orgCode(),
            person.diepId(),
            person.title(),
            person.grade(),
            person.email(),
            person.phone(),
            person.securityLevel(),
            person.rawMdmSecurityLevel(),
            person.partnerCodes(),
            person.sourceType(),
            person.maintenanceOwner(),
            person.mdmEnabled(),
            person.status(),
            Timestamp.from(createdAt),
            Timestamp.from(updatedAt)
        );
    }

    public MdmPerson update(MdmPerson person) {
        Instant updatedAt = person.updatedAt() != null ? person.updatedAt() : Instant.now();
        return jdbc.queryForObject(
            "UPDATE mdm_person SET " +
            "account = ?, full_name = ?, dept_code = ?, org_code = ?, diep_id = ?, title = ?, grade = ?, email = ?, phone = ?, " +
            "security_level = ?, raw_mdm_security_level = ?, partner_codes = ?, source_type = ?, maintenance_owner = ?, " +
            "mdm_enabled = ?, status = ?, updated_at = ? " +
            "WHERE id = ? RETURNING " +
            SELECT_COLS,
            MdmPersonRepository::mapRow,
            person.account(),
            person.fullName(),
            person.deptCode(),
            person.orgCode(),
            person.diepId(),
            person.title(),
            person.grade(),
            person.email(),
            person.phone(),
            person.securityLevel(),
            person.rawMdmSecurityLevel(),
            person.partnerCodes(),
            person.sourceType(),
            person.maintenanceOwner(),
            person.mdmEnabled(),
            person.status(),
            Timestamp.from(updatedAt),
            person.id()
        );
    }

    public int deleteByPersonCode(String personCode) {
        return jdbc.update("DELETE FROM mdm_person WHERE person_code = ?", personCode.trim());
    }

    private static MdmPerson mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new MdmPerson(
            rs.getLong("id"),
            rs.getString("person_code"),
            rs.getString("account"),
            rs.getString("full_name"),
            rs.getString("dept_code"),
            rs.getString("org_code"),
            rs.getString("diep_id"),
            rs.getString("title"),
            rs.getString("grade"),
            rs.getString("email"),
            rs.getString("phone"),
            rs.getString("security_level"),
            rs.getString("raw_mdm_security_level"),
            rs.getString("partner_codes"),
            rs.getString("source_type"),
            rs.getString("maintenance_owner"),
            rs.getInt("mdm_enabled"),
            rs.getInt("status"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at"))
        );
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}

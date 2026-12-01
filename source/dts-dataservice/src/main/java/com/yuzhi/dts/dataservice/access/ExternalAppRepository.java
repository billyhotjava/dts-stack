package com.yuzhi.dts.dataservice.access;

import com.yuzhi.dts.dataservice.access.AccessModels.AppSummary;
import com.yuzhi.dts.dataservice.access.AccessModels.AppToken;
import com.yuzhi.dts.dataservice.access.AccessModels.CounterDelta;
import com.yuzhi.dts.dataservice.access.AccessModels.DailyStat;
import com.yuzhi.dts.dataservice.access.AccessModels.ExternalApp;
import com.yuzhi.dts.dataservice.access.AccessModels.TokenAccess;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ExternalAppRepository {

    private static final String APP_COLUMNS =
        "a.id, a.app_code, a.app_name, a.owner_unit, a.contact, a.status, a.qps_limit, a.max_level, a.remark, " +
        "a.created_by, a.created_at, a.updated_by, a.updated_at";

    private final JdbcTemplate jdbc;

    public ExternalAppRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<TokenAccess> findTokenAccess(String tokenSha256) {
        List<TokenAccess> rows = jdbc.query(
            "select t.id as token_id, a.id as app_id, a.app_code, a.app_name, a.status, a.qps_limit, a.max_level, t.expires_at, t.revoked " +
            "from ds_app_token t join ds_external_app a on a.id = t.app_id where t.token_sha256 = ?",
            (rs, n) ->
                new TokenAccess(
                    rs.getObject("token_id", UUID.class),
                    rs.getObject("app_id", UUID.class),
                    rs.getString("app_code"),
                    rs.getString("app_name"),
                    rs.getString("status"),
                    nullableInt(rs, "qps_limit"),
                    rs.getString("max_level"),
                    instant(rs.getTimestamp("expires_at")),
                    rs.getBoolean("revoked")
                ),
            tokenSha256
        );
        return rows.stream().findFirst();
    }

    public List<String> findCidrs(UUID appId) {
        return jdbc.queryForList("select cidr from ds_app_ip_allow where app_id = ? order by cidr", String.class, appId);
    }

    public List<String> findGrants(UUID appId) {
        return jdbc.queryForList("select api_code from ds_app_api_grant where app_id = ? order by api_code", String.class, appId);
    }

    public List<String> findWriteGrants(UUID appId) {
        return jdbc.queryForList(
            "select api_code from ds_app_api_grant where app_id = ? and allow_write = true order by api_code",
            String.class,
            appId
        );
    }

    public long count(String keyword, String status) {
        List<Object> args = new ArrayList<>();
        String where = where(keyword, status, args);
        Long total = jdbc.queryForObject("select count(*) from ds_external_app a" + where, Long.class, args.toArray());
        return total == null ? 0 : total;
    }

    public List<AppSummary> list(String keyword, String status, int limit, int offset, LocalDate today) {
        List<Object> args = new ArrayList<>();
        args.add(Date.valueOf(today));
        String where = where(keyword, status, args);
        args.add(limit);
        args.add(offset);
        return jdbc.query(
            "select " + APP_COLUMNS + ", " +
            "coalesce((select string_agg(g.api_code, ',' order by g.api_code) from ds_app_api_grant g where g.app_id = a.id), '') as grants, " +
            "(select count(*) from ds_app_ip_allow i where i.app_id = a.id) as ip_count, " +
            "(select count(*) from ds_app_token t where t.app_id = a.id and not t.revoked and t.expires_at > now()) as active_tokens, " +
            "coalesce((select sum(c.calls) from ds_call_counter_daily c where c.app_id = a.id and c.day = ?), 0) as today_calls " +
            "from ds_external_app a" + where + " order by a.created_at desc, a.app_code asc limit ? offset ?",
            (rs, n) ->
                new AppSummary(
                    mapApp(rs),
                    splitCodes(rs.getString("grants")),
                    rs.getInt("ip_count"),
                    rs.getInt("active_tokens"),
                    rs.getLong("today_calls")
                ),
            args.toArray()
        );
    }

    public Optional<ExternalApp> findById(UUID id) {
        List<ExternalApp> rows = jdbc.query("select " + APP_COLUMNS + " from ds_external_app a where a.id = ?", (rs, n) -> mapApp(rs), id);
        return rows.stream().findFirst();
    }

    public boolean existsByCode(String appCode) {
        Integer n = jdbc.queryForObject("select count(*) from ds_external_app where lower(app_code) = lower(?)", Integer.class, appCode);
        return n != null && n > 0;
    }

    public void insertApp(ExternalApp app) {
        jdbc.update(
            "insert into ds_external_app (id, app_code, app_name, owner_unit, contact, status, qps_limit, max_level, remark, created_by, " +
            "created_at, updated_by, updated_at) values (?,?,?,?,?,?,?,?,?,?,?,?,?)",
            app.id(),
            app.appCode(),
            app.appName(),
            app.ownerUnit(),
            app.contact(),
            app.status(),
            app.qpsLimit(),
            app.maxLevel(),
            app.remark(),
            app.createdBy(),
            ts(app.createdAt()),
            app.updatedBy(),
            ts(app.updatedAt())
        );
    }

    public void updateApp(ExternalApp app) {
        jdbc.update(
            "update ds_external_app set app_name = ?, owner_unit = ?, contact = ?, status = ?, qps_limit = ?, max_level = ?, remark = ?, " +
            "updated_by = ?, updated_at = ? where id = ?",
            app.appName(),
            app.ownerUnit(),
            app.contact(),
            app.status(),
            app.qpsLimit(),
            app.maxLevel(),
            app.remark(),
            app.updatedBy(),
            ts(app.updatedAt()),
            app.id()
        );
    }

    public void insertToken(UUID id, UUID appId, String sha256, String hint, Instant expiresAt, String createdBy, Instant createdAt) {
        jdbc.update(
            "insert into ds_app_token (id, app_id, token_sha256, token_hint, expires_at, revoked, created_by, created_at) " +
            "values (?,?,?,?,?,false,?,?)",
            id,
            appId,
            sha256,
            hint,
            ts(expiresAt),
            createdBy,
            ts(createdAt)
        );
    }

    public List<AppToken> findTokens(UUID appId) {
        return jdbc.query(
            "select id, app_id, token_hint, expires_at, revoked, revoked_at, revoked_by, created_by, created_at from ds_app_token " +
            "where app_id = ? order by created_at desc",
            (rs, n) -> mapToken(rs),
            appId
        );
    }

    public Optional<AppToken> findToken(UUID appId, UUID tokenId) {
        List<AppToken> rows = jdbc.query(
            "select id, app_id, token_hint, expires_at, revoked, revoked_at, revoked_by, created_by, created_at from ds_app_token " +
            "where app_id = ? and id = ?",
            (rs, n) -> mapToken(rs),
            appId,
            tokenId
        );
        return rows.stream().findFirst();
    }

    /** @return true when the token changed from active to revoked. */
    public boolean revokeToken(UUID tokenId, String revokedBy, Instant revokedAt) {
        return jdbc.update(
            "update ds_app_token set revoked = true, revoked_at = ?, revoked_by = ? where id = ? and not revoked",
            ts(revokedAt),
            revokedBy,
            tokenId
        ) > 0;
    }

    public void replaceGrants(UUID appId, Collection<String> apiCodes) {
        jdbc.update("delete from ds_app_api_grant where app_id = ?", appId);
        List<Object[]> args = apiCodes.stream().map(code -> new Object[] { appId, code }).toList();
        if (!args.isEmpty()) {
            jdbc.batchUpdate("insert into ds_app_api_grant (app_id, api_code) values (?, ?)", args);
        }
    }

    public void replaceGrants(UUID appId, Collection<String> apiCodes, Collection<String> writeApiCodes) {
        jdbc.update("delete from ds_app_api_grant where app_id = ?", appId);
        java.util.Set<String> writable = writeApiCodes == null ? java.util.Set.of() : java.util.Set.copyOf(writeApiCodes);
        List<Object[]> args = apiCodes
            .stream()
            .map(code -> new Object[] { appId, code, writable.contains(code) })
            .toList();
        if (!args.isEmpty()) {
            jdbc.batchUpdate("insert into ds_app_api_grant (app_id, api_code, allow_write) values (?, ?, ?)", args);
        }
    }

    public void replaceCidrs(UUID appId, Collection<String> cidrs) {
        jdbc.update("delete from ds_app_ip_allow where app_id = ?", appId);
        List<Object[]> args = cidrs.stream().map(cidr -> new Object[] { UUID.randomUUID(), appId, cidr }).toList();
        if (!args.isEmpty()) {
            jdbc.batchUpdate("insert into ds_app_ip_allow (id, app_id, cidr) values (?, ?, ?)", args);
        }
    }

    public List<DailyStat> stats(UUID appId, LocalDate from) {
        return jdbc.query(
            "select day, api_code, calls, denied from ds_call_counter_daily where app_id = ? and day >= ? order by day desc, api_code",
            (rs, n) -> new DailyStat(rs.getDate("day").toLocalDate(), rs.getString("api_code"), rs.getLong("calls"), rs.getLong("denied")),
            appId,
            Date.valueOf(from)
        );
    }

    /** Rows of {apiCode, app} for the apps that hold a grant on any of {@code apiCodes}. */
    public List<GrantedApp> grantedApps(Collection<String> apiCodes) {
        if (apiCodes.isEmpty()) {
            return List.of();
        }
        return jdbc.query(
            "select g.api_code, a.id, a.app_code, a.app_name, a.status from ds_app_api_grant g " +
            "join ds_external_app a on a.id = g.app_id where g.api_code in (" + placeholders(apiCodes.size()) + ") " +
            "order by g.api_code, a.app_code",
            (rs, n) -> new GrantedApp(
                rs.getString("api_code"),
                rs.getObject("id", UUID.class),
                rs.getString("app_code"),
                rs.getString("app_name"),
                rs.getString("status")
            ),
            apiCodes.toArray()
        );
    }

    /** Rows of {apiCode, calls, denied} summed over all apps since {@code from}. */
    public List<DailyStat> callTotals(Collection<String> apiCodes, LocalDate from) {
        if (apiCodes.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>(apiCodes);
        args.add(Date.valueOf(from));
        return jdbc.query(
            "select api_code, sum(calls) as calls, sum(denied) as denied from ds_call_counter_daily " +
            "where api_code in (" + placeholders(apiCodes.size()) + ") and day >= ? group by api_code",
            (rs, n) -> new DailyStat(from, rs.getString("api_code"), rs.getLong("calls"), rs.getLong("denied")),
            args.toArray()
        );
    }

    public record GrantedApp(String apiCode, UUID id, String appCode, String appName, String status) {}

    public void addCounters(List<CounterDelta> deltas) {
        if (deltas.isEmpty()) {
            return;
        }
        List<Object[]> args = deltas
            .stream()
            .map(d -> new Object[] { d.appId(), d.apiCode(), Date.valueOf(d.day()), d.calls(), d.denied() })
            .toList();
        jdbc.batchUpdate(
            "insert into ds_call_counter_daily (app_id, api_code, day, calls, denied) values (?,?,?,?,?) " +
            "on conflict (app_id, api_code, day) do update set calls = ds_call_counter_daily.calls + excluded.calls, " +
            "denied = ds_call_counter_daily.denied + excluded.denied",
            args
        );
    }

    private static String where(String keyword, String status, List<Object> args) {
        StringBuilder sql = new StringBuilder(" where 1 = 1");
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim().toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            sql.append(" and (lower(a.app_code) like ? or lower(a.app_name) like ? or lower(coalesce(a.owner_unit, '')) like ?)");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" and a.status = ?");
            args.add(status);
        }
        return sql.toString();
    }

    private static ExternalApp mapApp(ResultSet rs) throws SQLException {
        return new ExternalApp(
            rs.getObject("id", UUID.class),
            rs.getString("app_code"),
            rs.getString("app_name"),
            rs.getString("owner_unit"),
            rs.getString("contact"),
            rs.getString("status"),
            nullableInt(rs, "qps_limit"),
            rs.getString("max_level"),
            rs.getString("remark"),
            rs.getString("created_by"),
            instant(rs.getTimestamp("created_at")),
            rs.getString("updated_by"),
            instant(rs.getTimestamp("updated_at"))
        );
    }

    private static AppToken mapToken(ResultSet rs) throws SQLException {
        return new AppToken(
            rs.getObject("id", UUID.class),
            rs.getObject("app_id", UUID.class),
            rs.getString("token_hint"),
            instant(rs.getTimestamp("expires_at")),
            rs.getBoolean("revoked"),
            instant(rs.getTimestamp("revoked_at")),
            rs.getString("revoked_by"),
            rs.getString("created_by"),
            instant(rs.getTimestamp("created_at"))
        );
    }

    private static String placeholders(int count) {
        return String.join(",", java.util.Collections.nCopies(count, "?"));
    }

    private static List<String> splitCodes(String joined) {
        if (joined == null || joined.isBlank()) {
            return List.of();
        }
        return Arrays.stream(joined.split(",")).filter(s -> !s.isBlank()).toList();
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static Timestamp ts(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    public List<ManagementDtos.ProductGrant> productGrants(UUID appId) {
        return jdbc.query("select product_id,product_code,expires_at from ds_app_product_grant where app_id=? order by product_code",
            (rs, n) -> new ManagementDtos.ProductGrant(rs.getObject(1, UUID.class), rs.getString(2), instant(rs.getTimestamp(3))), appId);
    }

    public void grantProduct(UUID appId, ManagementDtos.ProductGrant grant, String actor, Instant now) {
        jdbc.update("insert into ds_app_product_grant(app_id,product_id,product_code,granted_by,granted_at,expires_at) values (?,?,?,?,?,?) " +
            "on conflict(app_id,product_id) do update set granted_by=excluded.granted_by,granted_at=excluded.granted_at,expires_at=excluded.expires_at",
            appId, grant.productId(), grant.productCode(), actor, ts(now), ts(grant.expiresAt()));
    }

    public void revokeProduct(UUID appId, UUID productId) {
        jdbc.update("delete from ds_app_product_grant where app_id=? and product_id=?", appId, productId);
    }


    public List<GrantedApp> productApps(UUID productId, Instant now) {
        return jdbc.query("select g.product_code,a.id,a.app_code,a.app_name,a.status from ds_app_product_grant g " +
            "join ds_external_app a on a.id=g.app_id where g.product_id=? and (g.expires_at is null or g.expires_at>?) order by a.app_code",
            (rs,n) -> new GrantedApp(rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5)),
            productId, ts(now));
    }

}

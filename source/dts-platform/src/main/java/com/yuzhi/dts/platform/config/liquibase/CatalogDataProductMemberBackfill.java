package com.yuzhi.dts.platform.config.liquibase;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.OpenMetadataAssetCache;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetContractMapper;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetKey;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetType;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import liquibase.Scope;
import liquibase.change.custom.CustomTaskChange;
import liquibase.database.Database;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.CustomChangeException;
import liquibase.exception.ValidationErrors;
import liquibase.resource.ResourceAccessor;

/**
 * Sprint110 F7: moves the prototype member text of {@code catalog_data_product.dataset_ids} and
 * {@code indicator_codes} into {@code catalog_data_product_member}. Asset keys come from the same
 * {@link CatalogAssetContractMapper} the asset portal uses, so there is one key rule. Values that match no catalog
 * asset or indicator are not migrated; they are listed in the log and the old columns are left untouched.
 */
public class CatalogDataProductMemberBackfill implements CustomTaskChange {

    private int migrated;
    private final List<String> unresolved = new ArrayList<>();

    @Override
    public void execute(Database database) throws CustomChangeException {
        Connection connection = ((JdbcConnection) database.getConnection()).getUnderlyingConnection();
        try (
            PreparedStatement select = connection.prepareStatement(
                "select id, dataset_ids, indicator_codes from catalog_data_product order by id"
            );
            ResultSet rs = select.executeQuery()
        ) {
            while (rs.next()) {
                UUID productId = rs.getObject("id", UUID.class);
                int order = 0;
                for (String token : tokens(rs.getString("dataset_ids"))) {
                    Member member = resolveAsset(connection, token);
                    order = insertOrRecord(connection, productId, member, token, order);
                }
                for (String token : tokens(rs.getString("indicator_codes"))) {
                    Member member = resolveIndicator(connection, token);
                    order = insertOrRecord(connection, productId, member, token, order);
                }
            }
        } catch (SQLException e) {
            throw new CustomChangeException("catalog_data_product_member backfill failed", e);
        }
        if (!unresolved.isEmpty()) {
            Scope.getCurrentScope()
                .getLog(getClass())
                .warning("catalog_data_product members not migrated (no matching asset or indicator): " + String.join("; ", unresolved));
        }
    }

    private int insertOrRecord(Connection connection, UUID productId, Member member, String token, int order) throws SQLException {
        if (member == null) {
            unresolved.add(productId + ":" + token);
            return order;
        }
        try (
            PreparedStatement insert = connection.prepareStatement(
                "insert into catalog_data_product_member (id, product_id, asset_type, asset_key, ref_id, sort_order) " +
                "values (?, ?, ?, ?, ?, ?) on conflict (product_id, asset_type, asset_key) do nothing"
            )
        ) {
            insert.setObject(1, UUID.randomUUID());
            insert.setObject(2, productId);
            insert.setString(3, member.assetType());
            insert.setString(4, member.assetKey());
            insert.setObject(5, member.refId());
            insert.setInt(6, order);
            migrated += insert.executeUpdate();
        }
        return order + 1;
    }

    private static Member resolveAsset(Connection connection, String token) throws SQLException {
        UUID id = uuidOrNull(token);
        if (id == null) {
            return null;
        }
        CatalogDataset legacy = loadDataset(connection, id);
        if (legacy != null) {
            return new Member(CatalogAssetType.DATASET.name(), CatalogAssetContractMapper.legacyAssetKey(legacy), id);
        }
        String fqn = null;
        boolean found = false;
        try (PreparedStatement ps = connection.prepareStatement("select fqn from om_asset_cache where id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    found = true;
                    fqn = rs.getString("fqn");
                }
            }
        }
        if (!found) {
            return null;
        }
        // Same precedence as the asset portal: extension link first, then the fqn mapping.
        UUID legacyId = firstUuid(
            connection,
            "select legacy_dataset_id from catalog_asset_extension where om_asset_id = ? and legacy_dataset_id is not null",
            id
        );
        if (legacyId == null && fqn != null) {
            try (
                PreparedStatement ps = connection.prepareStatement(
                    "select legacy_dataset_id from catalog_asset_mapping where lower(fqn) = lower(?) and legacy_dataset_id is not null"
                )
            ) {
                ps.setString(1, fqn);
                try (ResultSet rs = ps.executeQuery()) {
                    legacyId = rs.next() ? rs.getObject(1, UUID.class) : null;
                }
            }
        }
        CatalogDataset linked = legacyId == null ? null : loadDataset(connection, legacyId);
        if (linked != null) {
            return new Member(CatalogAssetType.DATASET.name(), CatalogAssetContractMapper.legacyAssetKey(linked), id);
        }
        OpenMetadataAssetCache asset = new OpenMetadataAssetCache();
        asset.setId(id);
        asset.setFqn(fqn);
        return new Member(CatalogAssetType.DATASET.name(), CatalogAssetContractMapper.openMetadataAssetKey(asset), id);
    }

    private static Member resolveIndicator(Connection connection, String token) throws SQLException {
        try (
            PreparedStatement ps = connection.prepareStatement(
                "select id, code from gov_indicator_definition where lower(code) = lower(?) or id::text = ? order by code limit 1"
            )
        ) {
            ps.setString(1, token);
            ps.setString(2, token);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String code = rs.getString("code");
                return new Member(
                    CatalogAssetType.GOV_INDICATOR.name(),
                    CatalogAssetKey.codeAsset(CatalogAssetType.GOV_INDICATOR, "default", code),
                    rs.getObject("id", UUID.class)
                );
            }
        }
    }

    private static CatalogDataset loadDataset(Connection connection, UUID id) throws SQLException {
        try (
            PreparedStatement ps = connection.prepareStatement(
                "select id, source_id, hive_database, hive_table, name from catalog_dataset where id = ?"
            )
        ) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                CatalogDataset dataset = new CatalogDataset();
                dataset.setId(id);
                dataset.setSourceId(rs.getObject("source_id", UUID.class));
                dataset.setHiveDatabase(rs.getString("hive_database"));
                dataset.setHiveTable(rs.getString("hive_table"));
                dataset.setName(rs.getString("name"));
                return dataset;
            }
        }
    }

    private static UUID firstUuid(Connection connection, String sql, UUID arg) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setObject(1, arg);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getObject(1, UUID.class) : null;
            }
        }
    }

    /** The prototype page stored a JSON array or text split by newlines, commas or semicolons. */
    static List<String> tokens(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String text = raw.trim();
        if (text.startsWith("[") && text.endsWith("]")) {
            text = text.substring(1, text.length() - 1).replace("\"", "");
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String part : text.split("[\\n,，;；]+")) {
            String value = part.trim();
            if (!value.isEmpty()) {
                out.add(value);
            }
        }
        return List.copyOf(out);
    }

    private static UUID uuidOrNull(String token) {
        try {
            return UUID.fromString(token);
        } catch (IllegalArgumentException notUuid) {
            return null;
        }
    }

    @Override
    public String getConfirmationMessage() {
        return "catalog_data_product_member backfill: " + migrated + " members migrated, " + unresolved.size() + " values not matched";
    }

    @Override
    public void setUp() {}

    @Override
    public void setFileOpener(ResourceAccessor resourceAccessor) {}

    @Override
    public ValidationErrors validate(Database database) {
        return new ValidationErrors();
    }

    private record Member(String assetType, String assetKey, UUID refId) {}
}

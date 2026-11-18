package com.yuzhi.dts.platform.config.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.OpenMetadataAssetCache;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetContractMapper;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetKey;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetType;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Sprint110 F7: the prototype member text is moved into member rows with the asset portal's own keys. */
@Testcontainers
class CatalogDataProductMemberBackfillPostgresIT {

    private static final String CHANGELOG = "config/liquibase/changelog/20261118_02_catalog_data_product_member.xml";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("data_product_member_it")
        .withUsername("data_product_member_test")
        .withPassword("data_product_member_test");

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    private final UUID productId = UUID.randomUUID();
    private final UUID datasetId = UUID.randomUUID();
    private final UUID sourceId = UUID.randomUUID();
    private final UUID linkedOmId = UUID.randomUUID();
    private final UUID plainOmId = UUID.randomUUID();
    private final UUID indicatorId = UUID.randomUUID();

    @BeforeEach
    void prepare() {
        dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        for (String table : List.of(
            "catalog_data_product_member",
            "catalog_data_product",
            "catalog_dataset",
            "om_asset_cache",
            "catalog_asset_extension",
            "catalog_asset_mapping",
            "gov_indicator_definition",
            "databasechangeloglock",
            "databasechangelog"
        )) {
            jdbc.execute("drop table if exists " + table + " cascade");
        }
        // Only the columns the backfill reads; the real tables come from earlier changelogs.
        jdbc.execute(
            "create table catalog_data_product (id uuid primary key, name varchar(128) not null, code varchar(64), " +
            "dataset_ids text, indicator_codes text, status varchar(32))"
        );
        jdbc.execute("create table catalog_dataset (id uuid primary key, source_id uuid, hive_database varchar(128), hive_table varchar(256), name varchar(256))");
        jdbc.execute("create table om_asset_cache (id uuid primary key, fqn varchar(1024))");
        jdbc.execute("create table catalog_asset_extension (id uuid primary key, om_asset_id uuid, legacy_dataset_id uuid)");
        jdbc.execute("create table catalog_asset_mapping (id uuid primary key, fqn varchar(1024), legacy_dataset_id uuid)");
        jdbc.execute("create table gov_indicator_definition (id uuid primary key, code varchar(64))");

        jdbc.update("insert into catalog_dataset values (?, ?, 'dws', 'contract', '合同表')", datasetId, sourceId);
        jdbc.update("insert into om_asset_cache values (?, 'pg.dts.dws.contract_om')", linkedOmId);
        jdbc.update("insert into catalog_asset_mapping values (?, 'PG.DTS.DWS.CONTRACT_OM', ?)", UUID.randomUUID(), datasetId);
        jdbc.update("insert into om_asset_cache values (?, 'pg.dts.ods.orders')", plainOmId);
        jdbc.update("insert into gov_indicator_definition values (?, 'CONTRACT_AMOUNT')", indicatorId);
        jdbc.update(
            "insert into catalog_data_product values (?, 'test', 'test', ?, ?, 'DRAFT')",
            productId,
            datasetId + "\n" + linkedOmId + "，" + plainOmId + "\n手填的报表",
            "[\"contract_amount\",\"NOT_A_METRIC\"]"
        );
    }

    @Test
    void migratesKnownMembersWithPortalKeysAndLeavesOldColumnsUntouched() throws Exception {
        runChangelog();

        List<Map<String, Object>> rows = jdbc.queryForList(
            "select asset_type, asset_key, ref_id, sort_order from catalog_data_product_member where product_id = ? order by sort_order",
            productId
        );
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setSourceId(sourceId);
        dataset.setHiveDatabase("dws");
        dataset.setHiveTable("contract");
        dataset.setName("合同表");
        OpenMetadataAssetCache plain = new OpenMetadataAssetCache();
        plain.setId(plainOmId);
        plain.setFqn("pg.dts.ods.orders");

        // The OpenMetadata row mapped to the dataset is the same asset, so it is kept once.
        assertThat(rows).extracting(row -> row.get("ref_id")).containsExactly(datasetId, plainOmId, indicatorId);
        assertThat(rows).extracting(row -> row.get("asset_key")).containsExactly(
            CatalogAssetContractMapper.legacyAssetKey(dataset),
            CatalogAssetContractMapper.openMetadataAssetKey(plain),
            CatalogAssetKey.codeAsset(CatalogAssetType.GOV_INDICATOR, "default", "CONTRACT_AMOUNT")
        );
        assertThat(rows).extracting(row -> row.get("asset_type")).containsExactly("DATASET", "DATASET", "GOV_INDICATOR");
        assertThat(jdbc.queryForObject("select indicator_codes from catalog_data_product where id = ?", String.class, productId))
            .isEqualTo("[\"contract_amount\",\"NOT_A_METRIC\"]");
    }

    @Test
    void membersAreRemovedWithTheirProduct() throws Exception {
        runChangelog();

        jdbc.update("delete from catalog_data_product where id = ?", productId);

        assertThat(jdbc.queryForObject("select count(*) from catalog_data_product_member", Integer.class)).isZero();
    }

    @Test
    void tokensAcceptJsonArraysAndMixedSeparators() {
        assertThat(CatalogDataProductMemberBackfill.tokens("[\"a\",\"b\"]")).containsExactly("a", "b");
        assertThat(CatalogDataProductMemberBackfill.tokens("a\nb，c;a")).containsExactly("a", "b", "c");
        assertThat(CatalogDataProductMemberBackfill.tokens("  ")).isEmpty();
    }

    private void runChangelog() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }
}

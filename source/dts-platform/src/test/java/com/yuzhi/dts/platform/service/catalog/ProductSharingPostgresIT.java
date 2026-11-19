package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.security.SharingApproval;
import com.yuzhi.dts.platform.domain.catalog.*;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.domain.service.SvcApi;
import com.yuzhi.dts.platform.repository.catalog.*;
import com.yuzhi.dts.platform.repository.service.*;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.infra.InfraSecretService;
import com.yuzhi.dts.platform.service.query.JdbcQueryGateway;
import com.yuzhi.dts.platform.service.security.*;
import com.yuzhi.dts.platform.service.services.*;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import java.util.*;
import liquibase.*;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.*;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ProductSharingPostgresIT {
    @Container static final PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:17.6");
    static DriverManagerDataSource dataSource;
    static JdbcTemplate jdbc;
    static LocalContainerEntityManagerFactoryBean factory;
    TransactionTemplate tx;
    ProductSharingService sharing;
    AuditService audit;
    SvcApiQueryService query;
    SvcApiRepository apis;
    CatalogDatasetRepository datasets;
    CatalogClassificationSnapshotRepository levels;
    CatalogDataProductMemberRepository members;
    CatalogAssetPortalService assets;
    CatalogDataProduct product;
    InfraDataSource source;

    @BeforeAll static void migrate() throws Exception {
        dataSource = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table catalog_data_product_member(id uuid primary key, product_id uuid, asset_type text, asset_key text, ref_id uuid, sort_order integer)");
        for (String name : List.of("20251008_02_services_module.xml", "20261119_01_product_sharing.sql")) {
            var db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(dataSource.getConnection()));
            try (var lb = new Liquibase("config/liquibase/changelog/" + name, new ClassLoaderResourceAccessor(), db)) {
                // The first historical change creates svc_api; subsequent changes cover unrelated services.
                lb.update(1, new Contexts(), new LabelExpression());
            }
        }
        jdbc.execute("create table invoices(id uuid primary key, organization text not null, private_note text)");
        jdbc.execute("create unique index partial_org on invoices(organization) where private_note is not null");
        jdbc.execute("create table receipts(id integer primary key)");
        jdbc.execute("insert into invoices values ('00000000-0000-0000-0000-000000000001',' Acme ',null), ('00000000-0000-0000-0000-000000000002',' Acme ',null), ('00000000-0000-0000-0000-000000000003','ACME',null)");
        factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(dataSource);
        factory.setManagedTypes(PersistenceManagedTypes.of(SvcApi.class.getName(), CatalogDataProductMember.class.getName()));
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.afterPropertiesSet();
    }

    @AfterAll static void close() { if (factory != null) factory.destroy(); }

    @BeforeEach void prepare() {
        jdbc.execute("truncate svc_api, catalog_data_product_member cascade");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("tester", null, List.of()));
        var emf = factory.getObject();
        var repos = new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(emf));
        tx = new TransactionTemplate(new JpaTransactionManager(emf));
        apis = repos.getRepository(SvcApiRepository.class);
        members = repos.getRepository(CatalogDataProductMemberRepository.class);
        datasets = mock(CatalogDatasetRepository.class);
        assets = mock(CatalogAssetPortalService.class);
        product = new CatalogDataProduct();
        product.setId(UUID.randomUUID());
        product.setCode("finance");
        source = new InfraDataSource();
        source.setId(UUID.randomUUID());
        source.setType("POSTGRESQL");
        source.setStatus("ACTIVE");
        source.setJdbcUrl(pg.getJdbcUrl());
        source.setUsername(pg.getUsername());
        var sources = mock(InfraDataSourceRepository.class);
        when(sources.findById(source.getId())).thenReturn(Optional.of(source));
        var secrets = mock(InfraSecretService.class);
        when(secrets.readSecrets(source)).thenReturn(Map.of("password", pg.getPassword()));
        var mapper = new ObjectMapper();
        var gateway = new JdbcQueryGateway(new JdbcSqlExecutor(secrets, null, mapper, 10), sources);
        var masking = mock(CatalogMaskingService.class);
        when(masking.resolveContext(any(), any())).thenReturn(new CatalogMaskingService.Context(false, Map.of(), List.of()));
        var catalog = new ApiCatalogService(apis, mock(SvcApiMetricHourlyRepository.class), datasets, mapper, null);
        var products = mock(CatalogDataProductRepository.class);
        when(products.findById(product.getId())).thenReturn(Optional.of(product));
        levels = mock(CatalogClassificationSnapshotRepository.class);
        audit = mock(AuditService.class);
        sharing = new ProductSharingService(products, members, assets, datasets, levels, sources,
            null, gateway, new DatasetSqlBuilder(null,null), masking, apis, catalog, new SharingApproval(), audit);
        var metadata = mock(DatasetSecurityMetadataResolver.class);
        query = new SvcApiQueryService(apis, datasets, metadata, new DatasetSqlBuilder(null,metadata), gateway, masking,
            mock(SvcApiMetricService.class), mapper);
    }

    @AfterEach void clearActor() { SecurityContextHolder.clearContext(); }

    private UUID member(String table, int order, String... fields) {
        var dataset = new CatalogDataset();
        dataset.setId(UUID.randomUUID());
        dataset.setSourceId(source.getId());
        dataset.setType(source.getType());
        dataset.setHiveDatabase("public");
        dataset.setHiveTable(table);
        dataset.setName(table);
        when(datasets.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        var asset = mock(CatalogAssetPortalService.AssetSummary.class);
        when(asset.legacyDatasetId()).thenReturn(dataset.getId());
        when(asset.assetType()).thenReturn("DATASET");
        when(asset.displayName()).thenReturn(table);
        var snapshot = new CatalogClassificationSnapshot();
        snapshot.setPropagationStatus(CatalogClassificationService.STATUS_PROPAGATED);
        when(levels.findBySubjectTypeAndSubjectKey("ASSET", CatalogAssetKey.dataset(dataset))).thenReturn(Optional.of(snapshot));
        when(asset.assetKey()).thenReturn(CatalogAssetKey.dataset(dataset));
        var ref = UUID.randomUUID();
        when(assets.findVisibleAsset(ref,null)).thenReturn(Optional.of(asset));
        when(assets.getAsset(ref, null)).thenReturn(new CatalogAssetPortalService.AssetDetail(asset, List.of(), null, null));
        var row = new CatalogDataProductMember(product.getId(), "DATASET", CatalogAssetKey.dataset(dataset), ref, order);
        row.configureSharing(fields.length == 0 ? null : fields, null, null);
        tx.executeWithoutResult(status -> members.save(row));
        return ref;
    }

    @Test void publishesSelectedFieldsPagesByUuidAndTakesAllMembersOffline() {
        var ref = member("invoices", 0, "organization", "id");
        member("receipts", 1);
        assertThat(sharing.fields(ref, null)).filteredOn(ProductSharingService.Field::automatic)
            .extracting(ProductSharingService.Field::name).containsExactly("id");
        tx.executeWithoutResult(s -> sharing.publish(product, null, SharingApproval.Action.PUBLISH));
        assertThat(jdbc.queryForObject("select count(*) from svc_api where status='PUBLISHED'", Integer.class)).isEqualTo(2);
        var caller = new DataApiCaller("consumer",null);
        var filter = Map.of("organization"," Acme ");
        var first = tx.execute(s -> query.query("finance.invoices", Map.of("filters",filter,"limit",1),caller).payload());
        assertThat(first.get("headers")).isEqualTo(List.of("id","organization"));
        assertThat(first.get("nextAfter")).isEqualTo("00000000-0000-0000-0000-000000000001");
        var second = tx.execute(s -> query.query("finance.invoices", Map.of("filters",filter,"after",first.get("nextAfter")),caller).payload());
        assertThat(second).doesNotContainKey("nextAfter");
        assertThat(second.get("rowCount")).isEqualTo(1L);
        assertThat(second.toString()).contains("00000000-0000-0000-0000-000000000002").doesNotContain("private_note");
        tx.executeWithoutResult(s -> sharing.offline(product.getId()));
        assertThat(jdbc.queryForObject("select count(*) from svc_api where status='PUBLISHED'", Integer.class)).isZero();
    }

    @Test void rechecksDesignatedSortAndUpdatesAlreadyPublishedMembership() {
        UUID ref = member("invoices", 0);
        tx.executeWithoutResult(s -> {
            var row = members.findByProductIdOrderBySortOrderAsc(product.getId()).getFirst();
            row.configureSharing(null, "organization", null);
        });
        assertThat(sharing.check(product.getId(), null)).singleElement().satisfies(c -> assertThat(c.reason()).contains("重复值"));
        tx.executeWithoutResult(s -> members.findByProductIdOrderBySortOrderAsc(product.getId()).getFirst().configureSharing(null, "id", null));
        tx.executeWithoutResult(s -> sharing.publish(product, null, SharingApproval.Action.PUBLISH));
        jdbc.update("delete from catalog_data_product_member where ref_id=?",ref);
        member("receipts", 1);
        tx.executeWithoutResult(s -> sharing.publish(product, null, SharingApproval.Action.CHANGE_MEMBERS));
        assertThat(jdbc.queryForList("select code from svc_api where status='PUBLISHED'",String.class)).containsExactly("finance.receipts");
        assertThat(jdbc.queryForList("select code from svc_api where status='DISABLED'",String.class)).containsExactly("finance.invoices");
        var decisions = org.mockito.ArgumentCaptor.forClass(SharingApproval.Request.class);
        verify(audit, times(2)).auditActionStrict(eq("PRODUCT_SHARING_DECISION"), any(), eq(product.getId().toString()), decisions.capture());
        assertThat(decisions.getValue().change()).isInstanceOfSatisfying(ProductSharingService.PublicationChange.class, change -> {
            assertThat(change.removedApis()).containsExactly("finance.invoices");
            assertThat(change.members()).extracting(ProductSharingService.Check::code).containsExactly("finance.receipts");
        });
    }

    @Test void reportsUnavailableClassificationForEachTableBeforePublishing() {
        member("receipts", 0);
        member("invoices", 1);
        var rows = members.findByProductIdOrderBySortOrderAsc(product.getId());
        when(levels.findBySubjectTypeAndSubjectKey("ASSET", rows.getFirst().getAssetKey())).thenReturn(Optional.empty());
        var pending = new CatalogClassificationSnapshot();
        pending.setPropagationStatus("PENDING");
        when(levels.findBySubjectTypeAndSubjectKey("ASSET", rows.getLast().getAssetKey())).thenReturn(Optional.of(pending));

        var checks = sharing.check(product.getId(), null);
        assertThat(checks).extracting(ProductSharingService.Check::memberName).containsExactly("receipts", "invoices");
        assertThat(checks).allSatisfy(check -> assertThat(check.reason()).contains("资产密级"));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> sharing.publish(product, null, SharingApproval.Action.PUBLISH)))
            .hasMessageContaining("receipts");
        assertThat(apis.count()).isZero();
    }

    @Test void rejectsMissingTablesAndRollsBackWhenSecondMemberCannotBeWritten() {
        member("invoices", 0);
        member("receipts", 1);
        var missing = member("absent", 2);
        assertThat(sharing.check(product.getId(), null)).filteredOn(c -> c.reason() != null)
            .extracting(ProductSharingService.Check::member).containsExactly(missing);
        jdbc.update("delete from catalog_data_product_member where ref_id=?",missing);
        jdbc.execute("alter table svc_api add constraint it_second_member_failure check (code <> 'finance.receipts')");
        try {
            assertThatThrownBy(() -> tx.executeWithoutResult(s -> sharing.publish(product,null,SharingApproval.Action.PUBLISH)))
                .hasStackTraceContaining("it_second_member_failure");
            assertThat(jdbc.queryForObject("select count(*) from svc_api",Integer.class)).isZero();
        } finally {
            jdbc.execute("alter table svc_api drop constraint it_second_member_failure");
        }
    }
}

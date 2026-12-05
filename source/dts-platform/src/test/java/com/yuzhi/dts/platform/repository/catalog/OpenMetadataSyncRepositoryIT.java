package com.yuzhi.dts.platform.repository.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging;
import com.yuzhi.dts.platform.domain.catalog.OpenMetadataAssetCache;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest(
    properties = {
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.liquibase.change-log=classpath:config/liquibase/changelog/openmetadata-sync-test.xml",
    }
)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class OpenMetadataSyncRepositoryIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("openMetadataSyncRepositoryIT")
        .withUsername("openmetadata_sync_test")
        .withPassword("openmetadata_sync_test");

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private OpenMetadataAssetCacheRepository assetRepository;

    @Autowired
    private CatalogMetadataStagingRepository stagingRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void syncIdentitiesCarryTheNameAndStatusOfEveryCachedTable() {
        String fqn = "svc.db.public.orders_" + UUID.randomUUID();
        OpenMetadataAssetCache asset = new OpenMetadataAssetCache();
        asset.setFqn(fqn);
        asset.setSyncStatus("SOURCE_MISSING");
        UUID id = assetRepository.saveAndFlush(asset).getId();

        assertThat(assetRepository.findAllSyncIdentities())
            .filteredOn(identity -> id.equals(identity.getId()))
            .singleElement()
            .satisfies(identity -> {
                assertThat(identity.getFqn()).isEqualTo(fqn);
                assertThat(identity.getSyncStatus()).isEqualTo("SOURCE_MISSING");
            });
    }

    @Test
    void theSyncLockIsHeldUntilTheOwningTransactionEnds() throws Exception {
        String lockKey = "dts:openmetadata-sync-it:" + UUID.randomUUID();
        assertThat(assetRepository.tryLockSync(lockKey)).isTrue();

        ExecutorService other = Executors.newSingleThreadExecutor();
        try {
            Boolean acquiredElsewhere = other
                .submit(() -> new TransactionTemplate(transactionManager).execute(status -> assetRepository.tryLockSync(lockKey)))
                .get();
            assertThat(acquiredElsewhere).isFalse();
        } finally {
            other.shutdownNow();
        }
    }

    @Test
    void theNewestOpenBatchOfASourceIsFound() {
        String sourceType = "IT_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase() + "_SNAPSHOT";
        stagingRepository.saveAndFlush(batch(sourceType, "APPROVED", Instant.parse("2026-12-01T00:00:00Z")));
        stagingRepository.saveAndFlush(batch(sourceType, "PENDING", Instant.parse("2026-12-02T00:00:00Z")));
        CatalogMetadataStaging newest = stagingRepository.saveAndFlush(
            batch(sourceType, "PENDING", Instant.parse("2026-12-03T00:00:00Z"))
        );

        assertThat(stagingRepository.findFirstBySourceTypeAndStatusOrderBySubmittedAtDesc(sourceType, "PENDING"))
            .get()
            .extracting(CatalogMetadataStaging::getBatchNo)
            .isEqualTo(newest.getBatchNo());
        assertThat(stagingRepository.findFirstBySourceTypeAndStatusOrderBySubmittedAtDesc(sourceType, "REJECTED")).isEmpty();
    }

    private CatalogMetadataStaging batch(String sourceType, String status, Instant submittedAt) {
        CatalogMetadataStaging batch = new CatalogMetadataStaging();
        batch.setId(UUID.randomUUID());
        batch.setBatchNo("META-IT-" + batch.getId());
        batch.setSourceType(sourceType);
        batch.setActionType("SYNC");
        batch.setStatus(status);
        batch.setSubmittedBy("system");
        batch.setSubmittedAt(submittedAt);
        return batch;
    }
}

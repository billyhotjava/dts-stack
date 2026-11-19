package com.yuzhi.dts.platform.repository.permission;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.domain.permission.AssetGrant;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest(
    properties = {
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.liquibase.change-log=classpath:config/liquibase/changelog/asset-grant-order-test.xml",
    }
)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class AssetGrantOrderRepositoryIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("assetGrantOrderIT")
        .withUsername("asset_grant_order_test")
        .withPassword("asset_grant_order_test");

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private AssetGrantRepository repository;

    @Test
    void listsNewestGrantFirstAndKeepsRowsInPlaceWhenAGrantIsEdited() {
        Instant earlier = Instant.parse("2026-11-18T08:00:00Z");
        Instant later = Instant.parse("2026-11-19T08:00:00Z");
        AssetGrant oldest = repository.saveAndFlush(grant("19", "alice", earlier));
        AssetGrant sameTimeFirst = repository.saveAndFlush(grant("19", "bob", later));
        AssetGrant sameTimeSecond = repository.saveAndFlush(grant("19", "carol", later));
        repository.saveAndFlush(grant("20", "dave", later));

        // Adding an extra department rewrites the oldest row; its position must not change.
        oldest.setExtraDeptCodes("2201");
        repository.saveAndFlush(oldest);

        assertThat(repository.findByAssetTypeAndAssetIdOrderByCreatedDateDescIdAsc("SCREEN", "19"))
            .extracting(AssetGrant::getGranteeId)
            .containsExactly("bob", "carol", "alice");
        assertThat(sameTimeFirst.getId()).isLessThan(sameTimeSecond.getId());
    }

    private static AssetGrant grant(String assetId, String grantee, Instant createdDate) {
        AssetGrant grant = new AssetGrant();
        grant.setAssetType("SCREEN");
        grant.setAssetId(assetId);
        grant.setGranteeType("USER");
        grant.setGranteeId(grantee);
        grant.setPermission("VIEWER");
        grant.setGrantedBy("owner");
        grant.setCreatedBy("owner");
        grant.setCreatedDate(createdDate);
        return grant;
    }
}

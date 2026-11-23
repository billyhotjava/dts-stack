package com.yuzhi.dts.admin.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.admin.IntegrationTest;
import com.yuzhi.dts.admin.config.JdbcWriteTransactionGuardProperties.Mode;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Verifies the primary {@code dataSource} bean in {@code dts-admin} is wrapped by
 * {@link JdbcWriteTransactionGuardDataSource} in {@link Mode#FAIL} while Liquibase boots cleanly.
 */
@IntegrationTest
@ActiveProfiles("testdev")
@TestPropertySource(
    properties = {
        "auditing.dictionary.verify-signatures=false",
        "spring.security.oauth2.client.provider.oidc.issuer-uri=http://do-not-call:9080/realms/jhipster",
    }
)
class JdbcWriteTransactionGuardIntegrationIT {

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void primaryDataSourceIsGuardedWhileLiquibaseAndTransactionalWritesSucceed() {
        assertThat(dataSource).isInstanceOf(JdbcWriteTransactionGuardDataSource.class);
        JdbcWriteTransactionGuardDataSource guarded = (JdbcWriteTransactionGuardDataSource) dataSource;
        assertThat(guarded.getMode()).isEqualTo(Mode.FAIL);
        assertThat(JdbcWriteTransactionGuardDataSource.unwrap(dataSource)).isNotSameAs(dataSource);

        Integer changeLogCount = jdbcTemplate.queryForObject("SELECT count(*) FROM databasechangelog", Integer.class);
        assertThat(changeLogCount).isNotNull().isGreaterThan(0);

        assertThatThrownBy(() ->
            jdbcTemplate.update("UPDATE databasechangelog SET id = id WHERE 1 = 0")
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("NO_ACTIVE_TRANSACTION");

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        Integer updated = tx.execute(status ->
            jdbcTemplate.update("UPDATE databasechangelog SET id = id WHERE 1 = 0")
        );
        assertThat(updated).isZero();
    }
}

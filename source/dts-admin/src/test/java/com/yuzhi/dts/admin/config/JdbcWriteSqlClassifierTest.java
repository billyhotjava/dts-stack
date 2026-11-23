package com.yuzhi.dts.admin.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.admin.config.JdbcWriteSqlClassifier.Kind;
import org.junit.jupiter.api.Test;

class JdbcWriteSqlClassifierTest {

    @Test
    void classifiesDmlDdlCteLocksAndReadsAccurately() {
        assertThat(JdbcWriteSqlClassifier.classify("INSERT INTO t VALUES (1)")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("-- c\n/* nested /* b */ */ UPDATE t SET a = 1")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("WITH x AS (SELECT 1) DELETE FROM t WHERE id IN (SELECT * FROM x)"))
            .isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("SELECT id FROM t FOR UPDATE")).isEqualTo(Kind.TRANSACTION_LOCK);
        assertThat(JdbcWriteSqlClassifier.classify("SELECT pg_advisory_xact_lock(1)")).isEqualTo(Kind.TRANSACTION_LOCK);
        assertThat(JdbcWriteSqlClassifier.classify("LOCK TABLE t IN SHARE MODE")).isEqualTo(Kind.TRANSACTION_LOCK);
        assertThat(JdbcWriteSqlClassifier.classify("SELECT 'INSERT INTO t' FROM t")).isEqualTo(Kind.READ_ONLY);
        assertThat(JdbcWriteSqlClassifier.classify("VACUUM ANALYZE t")).isEqualTo(Kind.READ_ONLY);
    }
}

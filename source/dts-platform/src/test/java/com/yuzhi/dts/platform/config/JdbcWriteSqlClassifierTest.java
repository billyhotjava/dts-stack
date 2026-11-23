package com.yuzhi.dts.platform.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.config.JdbcWriteSqlClassifier.Kind;
import org.junit.jupiter.api.Test;

class JdbcWriteSqlClassifierTest {

    @Test
    void classifiesStandardDmlAndDdlAsWrite() {
        assertThat(JdbcWriteSqlClassifier.classify("INSERT INTO foo VALUES (1)")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("  update foo set a = 1 where id = ?")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("DELETE FROM foo WHERE id = ?")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("MERGE INTO foo USING bar ON foo.id = bar.id WHEN MATCHED THEN DELETE")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("CREATE UNLOGGED TABLE tmp_x (id text)")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("ALTER TABLE foo ADD COLUMN bar text")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("DROP TABLE IF EXISTS tmp_x")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("TRUNCATE TABLE foo")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("REFRESH MATERIALIZED VIEW mv_x")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("DO $$ BEGIN INSERT INTO foo VALUES (1); END $$")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("CALL my_proc(1)")).isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("COPY foo FROM STDIN")).isEqualTo(Kind.WRITE_DML_DDL);
    }

    @Test
    void stripsLeadingSingleLineAndNestedBlockComments() {
        assertThat(JdbcWriteSqlClassifier.classify("-- comment\n/* block /* nested */ end */\nINSERT INTO foo VALUES (1)"))
            .isEqualTo(Kind.WRITE_DML_DDL);
        assertThat(JdbcWriteSqlClassifier.classify("-- insert into fake\nSELECT id FROM foo"))
            .isEqualTo(Kind.READ_ONLY);
    }

    @Test
    void classifiesWritableCteVsReadOnlyCte() {
        String writableCte = """
            WITH target AS (
                SELECT id FROM modeling_run_plan WHERE status = 'QUEUED' LIMIT 1 FOR UPDATE SKIP LOCKED
            )
            UPDATE modeling_run_plan SET status = 'RUNNING'
            FROM target WHERE modeling_run_plan.id = target.id
            RETURNING modeling_run_plan.id
            """;
        assertThat(JdbcWriteSqlClassifier.classify(writableCte)).isEqualTo(Kind.WRITE_DML_DDL);

        String readOnlyCte = """
            WITH latest AS (
                SELECT id, 'UPDATE ignored in literal' AS note FROM modeling_run_plan
            )
            SELECT id, note FROM latest
            """;
        assertThat(JdbcWriteSqlClassifier.classify(readOnlyCte)).isEqualTo(Kind.READ_ONLY);

        String lockOnlyCte = """
            WITH latest AS (SELECT id FROM modeling_run_plan)
            SELECT id FROM latest FOR UPDATE
            """;
        assertThat(JdbcWriteSqlClassifier.classify(lockOnlyCte)).isEqualTo(Kind.TRANSACTION_LOCK);
    }

    @Test
    void classifiesTransactionLocksAndIgnoresQuotedLiterals() {
        assertThat(JdbcWriteSqlClassifier.classify("SELECT id FROM foo WHERE id = ? FOR UPDATE"))
            .isEqualTo(Kind.TRANSACTION_LOCK);
        assertThat(JdbcWriteSqlClassifier.classify("SELECT id FROM foo WHERE id = ? FOR NO KEY UPDATE"))
            .isEqualTo(Kind.TRANSACTION_LOCK);
        assertThat(JdbcWriteSqlClassifier.classify("SELECT id FROM foo WHERE id = ? FOR KEY SHARE"))
            .isEqualTo(Kind.TRANSACTION_LOCK);
        assertThat(JdbcWriteSqlClassifier.classify("select pg_try_advisory_xact_lock(hashtextextended(?, 0))"))
            .isEqualTo(Kind.TRANSACTION_LOCK);
        assertThat(JdbcWriteSqlClassifier.classify("select pg_advisory_xact_lock(12345)"))
            .isEqualTo(Kind.TRANSACTION_LOCK);
        assertThat(JdbcWriteSqlClassifier.classify("lock table catalog_asset_availability in share mode"))
            .isEqualTo(Kind.TRANSACTION_LOCK);
        assertThat(JdbcWriteSqlClassifier.classify("SELECT 'FOR UPDATE' AS label, \"UPDATE\" FROM foo WHERE note = $$INSERT INTO x$$"))
            .isEqualTo(Kind.READ_ONLY);
    }

    @Test
    void doesNotMisclassifyPureReadsSetOrVacuum() {
        assertThat(JdbcWriteSqlClassifier.classify("SELECT 1")).isEqualTo(Kind.READ_ONLY);
        assertThat(JdbcWriteSqlClassifier.classify("SET TRANSACTION READ ONLY")).isEqualTo(Kind.READ_ONLY);
        assertThat(JdbcWriteSqlClassifier.classify("COPY (SELECT 1) TO STDOUT")).isEqualTo(Kind.READ_ONLY);
        assertThat(JdbcWriteSqlClassifier.classify("VACUUM ANALYZE foo")).isEqualTo(Kind.READ_ONLY);
        assertThat(JdbcWriteSqlClassifier.classify(null)).isEqualTo(Kind.READ_ONLY);
        assertThat(JdbcWriteSqlClassifier.classify("   ")).isEqualTo(Kind.READ_ONLY);
    }

    @Test
    void normalizesFingerprintAndAbbreviatesSql() {
        String a = JdbcWriteSqlClassifier.dedupFingerprint("UPDATE t SET v = 'abc', n = 123 WHERE id = 1");
        String b = JdbcWriteSqlClassifier.dedupFingerprint("  update  t\nset v = 'xyz', n = 999 where id = 2");
        assertThat(a).isEqualTo(b);
        assertThat(JdbcWriteSqlClassifier.abbreviate("SELECT   1\n  FROM   t", 12)).isEqualTo("SELECT 1 ...");
    }
}

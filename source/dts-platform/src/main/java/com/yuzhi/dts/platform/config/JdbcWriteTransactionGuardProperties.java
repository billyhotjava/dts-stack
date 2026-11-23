package com.yuzhi.dts.platform.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for guarding write SQL against silent rollback when the primary Hikari pool
 * runs with {@code auto-commit: false}.
 */
@ConfigurationProperties(prefix = "dts.platform.jdbc")
public class JdbcWriteTransactionGuardProperties {

    public enum Mode {
        OFF,
        WARN,
        FAIL,
    }

    /**
     * Action when a write/lock SQL runs on an auto-commit=false platform connection outside an active
     * read-write Spring transaction. Defaults to {@link Mode#WARN} in containers and {@link Mode#FAIL} in tests.
     */
    private Mode writeTransactionCheck = Mode.WARN;

    /**
     * Suppresses duplicate WARN logs for the same normalized SQL + caller frame within this window.
     */
    private long writeTransactionCheckWarnDedupSeconds = 300L;

    /**
     * When enabled (recommended in tests), probes PostgreSQL {@code txid_current_if_assigned()} after
     * non-transactional queries classified as read-only so mutating DB functions (e.g. {@code SELECT fn(...)})
     * cannot silently roll back.
     */
    private boolean writeTransactionCheckVerifyPgTxid = false;

    public Mode getWriteTransactionCheck() {
        return writeTransactionCheck;
    }

    public void setWriteTransactionCheck(Mode writeTransactionCheck) {
        this.writeTransactionCheck = writeTransactionCheck == null ? Mode.WARN : writeTransactionCheck;
    }

    public long getWriteTransactionCheckWarnDedupSeconds() {
        return writeTransactionCheckWarnDedupSeconds;
    }

    public void setWriteTransactionCheckWarnDedupSeconds(long writeTransactionCheckWarnDedupSeconds) {
        this.writeTransactionCheckWarnDedupSeconds = Math.max(0L, writeTransactionCheckWarnDedupSeconds);
    }

    public boolean isWriteTransactionCheckVerifyPgTxid() {
        return writeTransactionCheckVerifyPgTxid;
    }

    public void setWriteTransactionCheckVerifyPgTxid(boolean writeTransactionCheckVerifyPgTxid) {
        this.writeTransactionCheckVerifyPgTxid = writeTransactionCheckVerifyPgTxid;
    }
}

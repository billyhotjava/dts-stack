package com.yuzhi.dts.admin.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for guarding write SQL against silent rollback when the primary Hikari pool
 * runs with {@code auto-commit: false}.
 */
@ConfigurationProperties(prefix = "dts.admin.jdbc")
public class JdbcWriteTransactionGuardProperties {

    public enum Mode {
        OFF,
        WARN,
        FAIL,
    }

    private Mode writeTransactionCheck = Mode.WARN;
    private long writeTransactionCheckWarnDedupSeconds = 300L;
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

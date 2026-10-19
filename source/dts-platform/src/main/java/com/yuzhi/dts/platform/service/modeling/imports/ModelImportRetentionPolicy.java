package com.yuzhi.dts.platform.service.modeling.imports;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.stereotype.Component;

/** One bounded retention window for inspection proofs, staged packages and unapplied preview payloads. */
@Component
public final class ModelImportRetentionPolicy {
    public static final Duration DEFAULT_TTL = Duration.ofDays(7);
    private final Duration ttl;

    public ModelImportRetentionPolicy() { this.ttl = DEFAULT_TTL; }

    @Autowired
    public ModelImportRetentionPolicy(@Value("${dts.modeling.import.retention:P7D}") String configured) {
        Duration value = DurationStyle.detectAndParse(configured);
        if (value.compareTo(Duration.ofMinutes(5)) < 0 || value.compareTo(DEFAULT_TTL) > 0) {
            throw new IllegalArgumentException("dts.modeling.import.retention 必须在 5 分钟至 7 天之间");
        }
        this.ttl = value;
    }

    public Duration ttl() { return ttl; }

    /** Older signed 30-minute proofs remain valid until their own expiry, even when configuration changes. */
    public static boolean validProofWindow(long issuedAt, long expiresAt) {
        try {
            long seconds = Math.subtractExact(expiresAt, issuedAt);
            return seconds > 0 && seconds <= DEFAULT_TTL.toSeconds();
        } catch (ArithmeticException overflow) { return false; }
    }
}

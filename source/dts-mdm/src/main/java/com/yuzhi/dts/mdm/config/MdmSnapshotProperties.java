package com.yuzhi.dts.mdm.config;

import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "dts.mdm.distribution")
public record MdmSnapshotProperties(Map<String, Subscription> subscriptions) {

    private static final Pattern OBJECT_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final Pattern DEPARTMENT_CODE = Pattern.compile("[A-Z0-9][A-Z0-9._:/-]{0,63}");
    private static final Pattern FIELD_CODE = Pattern.compile("[a-z][a-z0-9_]{0,63}");

    public MdmSnapshotProperties {
        subscriptions = subscriptions == null ? Map.of() : Map.copyOf(subscriptions);
    }

    public record Subscription(
        boolean enabled, String tokenSha256, UUID domainId, String objectCode, List<String> departmentCodes,
        String maxDataLevel, List<String> fields
    ) {
        public Subscription {
            departmentCodes = immutableList(departmentCodes);
            fields = immutableList(fields);
        }

        public Grant grant(String subscriptionId) {
            DataSecurityLevel level = DataSecurityLevel.parse(maxDataLevel);
            if (!enabled || domainId == null || objectCode == null || !OBJECT_CODE.matcher(objectCode).matches()
                || !validCodes(departmentCodes, DEPARTMENT_CODE) || level == null || !level.code().equals(maxDataLevel)
                || !validCodes(fields, FIELD_CODE)) {
                return null;
            }
            return new Grant(subscriptionId, domainId, objectCode, departmentCodes, maxDataLevel, fields);
        }

        @Override
        public String toString() {
            return "Subscription[enabled=" + enabled + ", domainId=" + domainId + ", objectCode=" + objectCode + "]";
        }

        private static List<String> immutableList(List<String> values) {
            return values == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(values));
        }

        private static boolean validCodes(List<String> values, Pattern pattern) {
            return !values.isEmpty() && values.stream().allMatch(value -> value != null && pattern.matcher(value).matches());
        }
    }

    public record Grant(
        String subscriptionId, UUID domainId, String objectCode, List<String> departmentCodes, String maxDataLevel, List<String> fields
    ) {}
}

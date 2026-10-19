package com.yuzhi.dts.platform.service.modeling;

import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * dbt packages the platform runtime ships vendored in services/dts-dbt/dbt_packages; sites are offline and never run
 * {@code dbt deps} (S10DC-180). Keys are lower-case dbt Hub names. A repository contract test keeps this list equal to
 * services/dts-dbt/packages.yml, which builds/dts-dbt/vendor-dbt-packages.sh generates together with the vendored files.
 */
public final class PlatformDbtPackages {
    private PlatformDbtPackages() {}

    public static final Map<String, String> PROVIDED = Map.of("dbt-labs/dbt_utils", "1.4.1");

    /** For operator-facing messages, e.g. {@code dbt-labs/dbt_utils 1.4.1}. */
    public static String describe() {
        return new TreeMap<>(PROVIDED).entrySet().stream()
            .map(entry -> entry.getKey() + " " + entry.getValue())
            .collect(Collectors.joining("、"));
    }
}

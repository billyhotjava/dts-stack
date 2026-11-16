package com.yuzhi.dts.ingestion.service.etl;

import java.util.Arrays;
import java.util.stream.Collectors;

/** PostgreSQL error DETAIL can contain a complete failing business row. */
final class JdbcErrorPrivacy {
    private JdbcErrorPrivacy() {}
    static String connectionUrl(String url) {
        if (!url.regionMatches(true, 0, "jdbc:postgresql:", 0, "jdbc:postgresql:".length())) return url;
        int query = url.indexOf('?');
        String base = query < 0 ? url : url.substring(0, query);
        String options = query < 0 ? "" : Arrays.stream(url.substring(query + 1).split("&"))
            .filter(value -> !value.isEmpty() && !value.split("=", 2)[0].equalsIgnoreCase("logServerErrorDetail"))
            .collect(Collectors.joining("&"));
        return base + "?" + (options.isEmpty() ? "" : options + "&") + "logServerErrorDetail=false";
    }
}

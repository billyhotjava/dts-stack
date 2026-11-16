package com.yuzhi.dts.ingestion.service.etl;

import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;

/** Per-connection driver properties; never changes DriverManager/JVM global timeouts. */
final class JdbcConnectionTimeouts {
    private JdbcConnectionTimeouts() {}

    static void applyDefaults(String url, Properties properties) {
        String vendor = url.toLowerCase(Locale.ROOT);
        if (vendor.startsWith("jdbc:postgresql:")) {
            putDefault(url, properties, "connectTimeout", "10");
            putDefault(url, properties, "loginTimeout", "15");
            putDefault(url, properties, "socketTimeout", "60");
        } else if (vendor.startsWith("jdbc:mysql:")) {
            putDefault(url, properties, "connectTimeout", "10000");
            putDefault(url, properties, "socketTimeout", "60000");
        } else if (vendor.startsWith("jdbc:sqlserver:")) {
            putDefault(url, properties, "loginTimeout", "10");
            putDefault(url, properties, "socketTimeout", "60000");
        } else if (vendor.startsWith("jdbc:oracle:thin:")) {
            // Oracle properties use milliseconds for CONNECT_TIMEOUT, seconds for OUTBOUND_CONNECT_TIMEOUT.
            putDefault(url, properties, "oracle.net.CONNECT_TIMEOUT", "10000", "CONNECT_TIMEOUT", "TRANSPORT_CONNECT_TIMEOUT");
            putDefault(url, properties, "oracle.net.OUTBOUND_CONNECT_TIMEOUT", "10", "CONNECT_TIMEOUT");
            putDefault(url, properties, "oracle.jdbc.ReadTimeout", "60000");
        } else if (vendor.startsWith("jdbc:dm:")) {
            putDefault(url, properties, "connectTimeout", "5000");
            putDefault(url, properties, "socketTimeout", "60000");
        }
    }

    static int queryTimeoutSeconds(JdbcMetadataService.JdbcConnectionInfo info) {
        String value = null;
        if (info.jdbcProperties() != null) {
            value = info.jdbcProperties().entrySet().stream()
                .filter(entry -> "queryTimeout".equalsIgnoreCase(entry.getKey()))
                .map(java.util.Map.Entry::getValue).findFirst().orElse(null);
        }
        if (value == null || value.isBlank()) {
            java.util.regex.Matcher parameter = Pattern.compile("(?:[?;&]|^)queryTimeout=([^;&]*)(?:[;&]|$)",
                Pattern.CASE_INSENSITIVE).matcher(info.jdbcUrl());
            if (parameter.find()) value = java.net.URLDecoder.decode(parameter.group(1), java.nio.charset.StandardCharsets.UTF_8);
        }
        if (value == null || value.isBlank()) return 60;
        int seconds = Integer.parseInt(value.trim());
        if (seconds < 0) throw new IllegalArgumentException("JDBC queryTimeout不能小于0");
        return seconds;
    }

    private static void putDefault(String url, Properties properties, String name, String value, String... aliases) {
        if (configured(url, properties, name)) return;
        for (String alias : aliases)
            if (configured(url, properties, alias)) return;
        properties.setProperty(name, value);
    }

    private static boolean configured(String url, Properties properties, String name) {
        // Properties and URL parameters take priority, including an explicitly selected zero.
        if (properties.stringPropertyNames().stream().anyMatch(key -> key.equalsIgnoreCase(name))) return true;
        return Pattern.compile("(?:[?;&(]|^)" + Pattern.quote(name) + "\\s*=", Pattern.CASE_INSENSITIVE)
            .matcher(url).find();
    }
}

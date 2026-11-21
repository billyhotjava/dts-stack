package com.yuzhi.dts.platform.service.modeling;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/**
 * Exact platform/dbt runtime copies are dependencies, never package overrides.
 * Hashes pin reviewed schema-only macro revisions and dbt 1.10.22's individual manifest fragments.
 * A package cannot acquire this trust by naming a file or macro after a runtime dependency.
 */
public final class RuntimeProvidedDbtMacros {
    private RuntimeProvidedDbtMacros() {}
    public static final String SCHEMA_PATH = "macros/dts_schema_only.sql";
    private static final Map<String, Set<String>> CONTENT_HASHES = Map.of(
        // Retain the reviewed legacy revision so existing delivered ZIPs remain runtime dependencies.
        SCHEMA_PATH, Set.of(
            "f0a7a5e17148668225b97554f15b6c09140401af0d3ec4c93bef32bf98a0a1c9",
            "b1ec24760e4f4e6a7a8c6029fd38e215096605825a4dc089f0cdc6cf24ba0b94",
            "95bde7484e10db54503e047eb9588ef68228c15d21f332991c85085d613d142b",
            "a5e0ef7f011ab566d1660442f541b79385679111c1fdd50eb195abcd20374ceb",
            "588c0503c3f752716611c7c01b2625be13edaa3e80136be2a99a9ec702d68592",
            "a79736cde921230afa7020b07da6acff1cba912b48a79d190e6b6801dee4e0f4"),
        "macros/etc/statement.sql", Set.of(
            "591b86fe5fcb7af5a62b5707c04931c9c1be0ae7c0a947b35276a314b5489c60",
            "9a90e650fc6c6e5388a739d3c3677b9fe62dc93981e4d61a522ddcbd7b20e257",
            "bf1748daacc73ec8a36d812eb8569a22f21ba8154a1a96cb93b698bedef267cf")
    );

    public static boolean contains(String path, String content) {
        Set<String> hashes = path == null ? null : CONTENT_HASHES.get(path.replace('\\', '/'));
        if (hashes == null || content == null) return false;
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(content.getBytes(StandardCharsets.UTF_8)));
            return hashes.contains(hash);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }
}

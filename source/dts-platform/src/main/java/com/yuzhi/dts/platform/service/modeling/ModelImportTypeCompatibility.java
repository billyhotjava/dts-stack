package com.yuzhi.dts.platform.service.modeling;

/** Narrow public bridge for import checks to the canonical physical-type contract; no second alias table. */
public final class ModelImportTypeCompatibility {
    private ModelImportTypeCompatibility() {}

    public static boolean matches(String left, String right) {
        if (left == null || right == null) return left == null && right == null;
        return left.trim().equalsIgnoreCase(right.trim()) || ModelFieldPhysicalTypeContract.postgresTypesMatch(left, right);
    }
}

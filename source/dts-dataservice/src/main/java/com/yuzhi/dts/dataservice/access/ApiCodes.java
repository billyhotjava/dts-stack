package com.yuzhi.dts.dataservice.access;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Grantable open APIs and their paths. Master data (F3/T02) is served locally; built-in metadata & data dictionary
 * queries (Sprint113 S8/T02–T03) and published data APIs ({@code data.<code>}, Sprint110 F6 + Sprint113 S8/T04)
 * are served via dts-platform internal HTTP endpoints.
 */
public final class ApiCodes {

    public static final String MDM_DEPTS = "mdm.depts";
    public static final String MDM_USERS = "mdm.users";
    public static final String METADATA_ASSETS = "metadata.assets";
    public static final String METADATA_COLUMNS = "metadata.columns";
    public static final String DICT_CODES = "dict.codes";
    public static final String DICT_ITEMS = "dict.items";

    public static final String PING_PATH = "/openapi/mdm/v1/ping";
    public static final String DATA_PREFIX = "data.";
    public static final String DATA_PATH_PREFIX = "/openapi/data/v1/";
    public static final String METADATA_ASSETS_PATH = "/openapi/metadata/v1/assets";
    public static final String METADATA_ASSETS_PREFIX = "/openapi/metadata/v1/assets/";
    public static final String DICT_CODES_PATH = "/openapi/dict/v1/codes";
    public static final String DICT_CODES_PREFIX = "/openapi/dict/v1/codes/";
    /** Same characters the platform accepts for an API code or path resource key. */
    static final Pattern DATA_CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$");

    private static final String COLUMNS_SUFFIX = "/columns";
    private static final String ITEMS_SUFFIX = "/items";
    private static final String BATCH_SUFFIX = "/batch";
    private static final String WRITE_SUFFIX = "/write";

    private static final Map<String, String> PATH_TO_CODE;
    private static final Map<String, String> MDM_LABELS;
    private static final Map<String, String> METADATA_LABELS;
    private static final Map<String, String> DICT_LABELS;
    private static final Map<String, String> BUILTIN_LABELS;

    static {
        Map<String, String> paths = new LinkedHashMap<>();
        paths.put("/openapi/mdm/v1/depts", MDM_DEPTS);
        paths.put("/openapi/mdm/v1/users", MDM_USERS);
        paths.put(METADATA_ASSETS_PATH, METADATA_ASSETS);
        paths.put(DICT_CODES_PATH, DICT_CODES);
        PATH_TO_CODE = Map.copyOf(paths);

        Map<String, String> mdm = new LinkedHashMap<>();
        mdm.put(MDM_DEPTS, "组织和部门");
        mdm.put(MDM_USERS, "用户");
        MDM_LABELS = mdm;

        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put(METADATA_ASSETS, "元数据资产列表");
        metadata.put(METADATA_COLUMNS, "元数据字段明细");
        METADATA_LABELS = metadata;

        Map<String, String> dict = new LinkedHashMap<>();
        dict.put(DICT_CODES, "数据字典码表列表");
        dict.put(DICT_ITEMS, "数据字典码值明细");
        DICT_LABELS = dict;

        Map<String, String> builtin = new LinkedHashMap<>();
        builtin.putAll(mdm);
        builtin.putAll(metadata);
        builtin.putAll(dict);
        BUILTIN_LABELS = builtin;
    }

    private ApiCodes() {}

    /** Master-data API codes. */
    public static Set<String> mdm() {
        return MDM_LABELS.keySet();
    }

    /** Master-data labels, in display order. */
    public static Map<String, String> mdmLabels() {
        return new LinkedHashMap<>(MDM_LABELS);
    }

    /** Built-in metadata query labels, in display order. */
    public static Map<String, String> metadataLabels() {
        return new LinkedHashMap<>(METADATA_LABELS);
    }

    /** Built-in data dictionary query labels, in display order. */
    public static Map<String, String> dictLabels() {
        return new LinkedHashMap<>(DICT_LABELS);
    }

    /** All built-in API codes (MDM, metadata, and data dictionary). */
    public static Set<String> builtin() {
        return BUILTIN_LABELS.keySet();
    }

    /** All built-in API labels, in display order. */
    public static Map<String, String> builtinLabels() {
        return new LinkedHashMap<>(BUILTIN_LABELS);
    }

    public static boolean isMdm(String apiCode) {
        return apiCode != null && MDM_LABELS.containsKey(apiCode);
    }

    public static boolean isMetadata(String apiCode) {
        return apiCode != null && METADATA_LABELS.containsKey(apiCode);
    }

    public static boolean isDict(String apiCode) {
        return apiCode != null && DICT_LABELS.containsKey(apiCode);
    }

    public static boolean isBuiltin(String apiCode) {
        return apiCode != null && BUILTIN_LABELS.containsKey(apiCode);
    }

    public static boolean isData(String apiCode) {
        return apiCode != null && apiCode.startsWith(DATA_PREFIX);
    }

    /** A built-in code, or {@code data.<code>} with a well-formed platform code (publication is checked separately). */
    public static boolean isWellFormed(String apiCode) {
        return isBuiltin(apiCode) || (isData(apiCode) && DATA_CODE.matcher(platformCode(apiCode)).matches());
    }

    public static String dataCode(String platformCode) {
        return DATA_PREFIX + platformCode;
    }

    /** The platform code of a {@code data.<code>} grant. */
    public static String platformCode(String apiCode) {
        return apiCode.substring(DATA_PREFIX.length());
    }

    /** What a request path calls, or null when the path is not a published API. */
    public static Route route(String path) {
        if (path == null) {
            return null;
        }
        String exact = PATH_TO_CODE.get(path);
        if (exact != null) {
            return new Route(exact, "GET", false, false);
        }
        if (
            path.startsWith(METADATA_ASSETS_PREFIX) &&
            path.endsWith(COLUMNS_SUFFIX) &&
            path.length() > METADATA_ASSETS_PREFIX.length() + COLUMNS_SUFFIX.length()
        ) {
            String id = path.substring(METADATA_ASSETS_PREFIX.length(), path.length() - COLUMNS_SUFFIX.length());
            if (DATA_CODE.matcher(id).matches() && !id.contains("..")) {
                return new Route(METADATA_COLUMNS, "GET", false, false);
            }
            return null;
        }
        if (
            path.startsWith(DICT_CODES_PREFIX) &&
            path.endsWith(ITEMS_SUFFIX) &&
            path.length() > DICT_CODES_PREFIX.length() + ITEMS_SUFFIX.length()
        ) {
            String code = path.substring(DICT_CODES_PREFIX.length(), path.length() - ITEMS_SUFFIX.length());
            if (DATA_CODE.matcher(code).matches() && !code.contains("..")) {
                return new Route(DICT_ITEMS, "GET", false, false);
            }
            return null;
        }
        if (!path.startsWith(DATA_PATH_PREFIX)) {
            return null;
        }
        String rest = path.substring(DATA_PATH_PREFIX.length());
        boolean batch = rest.endsWith(BATCH_SUFFIX);
        boolean write = !batch && rest.endsWith(WRITE_SUFFIX);
        String code = batch
            ? rest.substring(0, rest.length() - BATCH_SUFFIX.length())
            : (write ? rest.substring(0, rest.length() - WRITE_SUFFIX.length()) : rest);
        if (!DATA_CODE.matcher(code).matches()) {
            return null;
        }
        return new Route(dataCode(code), "POST", batch, write);
    }

    /** {@code apiCode} is what grants and statistics use; {@code method} is the only accepted HTTP method. */
    public record Route(String apiCode, String method, boolean batch, boolean write) {
        public Route(String apiCode, String method, boolean batch) {
            this(apiCode, method, batch, false);
        }

        public boolean data() {
            return isData(apiCode);
        }

        public boolean mdm() {
            return isMdm(apiCode);
        }
    }
}

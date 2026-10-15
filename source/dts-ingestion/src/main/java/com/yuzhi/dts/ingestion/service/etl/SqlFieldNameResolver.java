package com.yuzhi.dts.ingestion.service.etl;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;

/**
 * Resolve spreadsheet headers to SQL-friendly field names.
 *
 * <p>Resolution order for Chinese headers (S10DC-173): exact header dictionary, then longest business-term match
 * (父设备编号 → parent_device_no), then a curated single-character pinyin map, and finally the pinyin initials of
 * the remaining characters derived from their GB2312 position (no external pinyin library is bundled). Characters
 * are therefore never silently dropped, so different headers stay distinguishable; collisions still get a numeric
 * suffix through {@link #ensureUnique}.
 */
public final class SqlFieldNameResolver {

    private static final int MAX_IDENTIFIER_LENGTH = 63;
    private static final Pattern CAMEL_CASE_BOUNDARY = Pattern.compile("([a-z0-9])([A-Z])");
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");
    private static final Pattern MULTI_UNDERSCORE = Pattern.compile("_+");
    private static final Pattern CHINESE_PATTERN = Pattern.compile("[\\u4E00-\\u9FFF]");
    private static final Pattern COMPACT_KEY_STRIP = Pattern.compile("[\\s_\\-()（）\\[\\]{}<>《》\"'`·、，,。:：;；/\\\\]+");

    private static final Set<String> RESERVED_KEYWORDS = Set.of(
        "all", "and", "as", "by", "case", "create", "default", "delete", "desc",
        "distinct", "drop", "else", "end", "exists", "from", "full", "group",
        "having", "in", "index", "insert", "into", "is", "join", "key", "left",
        "like", "limit", "not", "null", "on", "or", "order", "outer", "primary",
        "right", "select", "set", "table", "then", "union", "unique", "update",
        "user", "using", "values", "view", "when", "where"
    );

    private static final Map<String, String> EXACT_TRANSLATIONS = buildExactTranslations();
    private static final Map<String, String> TERM_TRANSLATIONS = buildTermTranslations();
    private static final List<String> TERM_KEYS = buildTermKeys();
    private static final Map<String, String> CHAR_PINYIN = buildCharPinyin();
    private static final Charset GB2312 = resolveGb2312();
    /** First GB2312 code of each pinyin initial in the level-1 Hanzi block (ordered by pinyin). */
    private static final int[] GB2312_INITIAL_STARTS = {
        0xB0A1, 0xB0C5, 0xB2C1, 0xB4EE, 0xB6EA, 0xB7A2, 0xB8C1, 0xB9FE, 0xBBF7, 0xBFA6, 0xC0AC, 0xC2E8,
        0xC4C3, 0xC5B6, 0xC5BE, 0xC6DA, 0xC8BB, 0xC8F6, 0xCBFA, 0xCDDA, 0xCEF4, 0xD1B9, 0xD4D1,
    };
    private static final char[] GB2312_INITIALS = "abcdefghjklmnopqrstwxyz".toCharArray();
    private static final int GB2312_LEVEL1_END = 0xD7F9;

    private SqlFieldNameResolver() {}

    /**
     * Suggest a target table name from an uploaded file name, e.g. {@code 项目1014.xlsx -> project_1014}.
     * A leading digit gets a {@code file_} prefix (never {@code col_}); empty results fall back to {@code file}.
     */
    public static String suggestTableName(String fileName) {
        String base = stripOuterQuotes(fileName);
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        String candidate = asciiToSnake(containsChinese(base) ? translateMixed(base) : base);
        if (!StringUtils.hasText(candidate)) {
            return "file";
        }
        if (Character.isDigit(candidate.charAt(0))) {
            candidate = "file_" + candidate;
        }
        if (RESERVED_KEYWORDS.contains(candidate)) {
            candidate = candidate + "_tbl";
        }
        return truncate(candidate, MAX_IDENTIFIER_LENGTH).replaceAll("_+$", "");
    }

    public static String resolve(String rawHeader, int index, Set<String> used) {
        Set<String> usedNames = used != null ? used : new LinkedHashSet<>();
        String raw = stripOuterQuotes(rawHeader);
        String candidate = EXACT_TRANSLATIONS.get(compactKey(raw));
        if (!StringUtils.hasText(candidate)) {
            candidate = containsChinese(raw) ? translateMixed(raw) : asciiToSnake(raw);
        }
        candidate = sanitizeIdentifier(candidate, index);
        candidate = ensureUnique(candidate, index, usedNames);
        if (used != null) {
            used.add(candidate);
        }
        return candidate;
    }

    private static String translateMixed(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        List<String> tokens = new ArrayList<>();
        StringBuilder segment = new StringBuilder();
        Boolean segmentChinese = null;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            boolean isChinese = isChineseChar(ch);
            boolean isAsciiAlphaNum = isAsciiAlphaNum(ch);
            if (!isChinese && !isAsciiAlphaNum) {
                flushSegment(segment, segmentChinese, tokens);
                segment.setLength(0);
                segmentChinese = null;
                continue;
            }
            if (segmentChinese == null) {
                segmentChinese = isChinese;
                segment.append(ch);
                continue;
            }
            if (segmentChinese.booleanValue() == isChinese) {
                segment.append(ch);
                continue;
            }
            flushSegment(segment, segmentChinese, tokens);
            segment.setLength(0);
            segment.append(ch);
            segmentChinese = isChinese;
        }
        flushSegment(segment, segmentChinese, tokens);
        return String.join("_", tokens);
    }

    private static void flushSegment(StringBuilder segment, Boolean segmentChinese, List<String> tokens) {
        if (segment == null || segment.isEmpty()) {
            return;
        }
        String text = segment.toString();
        if (Boolean.TRUE.equals(segmentChinese)) {
            appendChineseTokens(text, tokens);
            return;
        }
        String ascii = asciiToSnake(text);
        appendToken(tokens, ascii);
    }

    private static void appendChineseTokens(String text, List<String> tokens) {
        if (!StringUtils.hasText(text)) {
            return;
        }
        String exact = EXACT_TRANSLATIONS.get(compactKey(text));
        if (StringUtils.hasText(exact)) {
            appendToken(tokens, exact);
            return;
        }
        int idx = 0;
        StringBuilder initials = new StringBuilder();
        while (idx < text.length()) {
            String matchedTerm = matchTermAt(text, idx);
            if (matchedTerm != null) {
                flushInitials(initials, tokens);
                appendToken(tokens, TERM_TRANSLATIONS.get(matchedTerm));
                idx += matchedTerm.length();
                continue;
            }
            String one = text.substring(idx, idx + 1);
            String pinyin = CHAR_PINYIN.get(one);
            if (StringUtils.hasText(pinyin)) {
                flushInitials(initials, tokens);
                appendToken(tokens, pinyin);
            } else {
                char initial = pinyinInitial(text.charAt(idx));
                if (initial != 0) {
                    initials.append(initial);
                }
            }
            idx++;
        }
        flushInitials(initials, tokens);
    }

    private static void flushInitials(StringBuilder initials, List<String> tokens) {
        if (!initials.isEmpty()) {
            appendToken(tokens, initials.toString());
            initials.setLength(0);
        }
    }

    /** Pinyin initial of a level-1 GB2312 Hanzi, or 0 when unknown (level-2 Hanzi are not ordered by pinyin). */
    static char pinyinInitial(char ch) {
        if (GB2312 == null || !isChineseChar(ch)) {
            return 0;
        }
        byte[] bytes = String.valueOf(ch).getBytes(GB2312);
        if (bytes.length != 2) {
            return 0;
        }
        int code = ((bytes[0] & 0xFF) << 8) | (bytes[1] & 0xFF);
        if (code < GB2312_INITIAL_STARTS[0] || code > GB2312_LEVEL1_END) {
            return 0;
        }
        for (int i = GB2312_INITIAL_STARTS.length - 1; i >= 0; i--) {
            if (code >= GB2312_INITIAL_STARTS[i]) {
                return GB2312_INITIALS[i];
            }
        }
        return 0;
    }

    private static Charset resolveGb2312() {
        try {
            return Charset.isSupported("GB2312") ? Charset.forName("GB2312") : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String matchTermAt(String source, int offset) {
        if (!StringUtils.hasText(source) || offset < 0 || offset >= source.length()) {
            return null;
        }
        for (String key : TERM_KEYS) {
            if (source.startsWith(key, offset)) {
                return key;
            }
        }
        return null;
    }

    private static void appendToken(List<String> tokens, String value) {
        if (!StringUtils.hasText(value)) {
            return;
        }
        String[] parts = value.split("_");
        for (String part : parts) {
            String normalized = asciiToSnake(part);
            if (StringUtils.hasText(normalized)) {
                tokens.add(normalized);
            }
        }
    }

    private static String sanitizeIdentifier(String value, int index) {
        String normalized = asciiToSnake(value);
        if (!StringUtils.hasText(normalized)) {
            normalized = "field_" + (index + 1);
        }
        if (Character.isDigit(normalized.charAt(0))) {
            normalized = "col_" + normalized;
        }
        if (RESERVED_KEYWORDS.contains(normalized)) {
            normalized = normalized + "_col";
        }
        normalized = truncate(normalized, MAX_IDENTIFIER_LENGTH);
        if (!StringUtils.hasText(normalized)) {
            normalized = "field_" + (index + 1);
        }
        return normalized;
    }

    private static String ensureUnique(String base, int index, Set<String> used) {
        String normalizedBase = StringUtils.hasText(base) ? base : "field_" + (index + 1);
        String candidate = normalizedBase;
        int seq = 2;
        while (used.contains(candidate)) {
            String suffix = "_" + seq++;
            candidate = truncate(normalizedBase, MAX_IDENTIFIER_LENGTH - suffix.length()) + suffix;
        }
        return candidate;
    }

    private static String asciiToSnake(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String text = stripOuterQuotes(raw);
        text = CAMEL_CASE_BOUNDARY.matcher(text).replaceAll("$1_$2");
        text = text.toLowerCase(Locale.ROOT);
        text = NON_ALNUM.matcher(text).replaceAll("_");
        text = MULTI_UNDERSCORE.matcher(text).replaceAll("_");
        text = text.replaceAll("^_+|_+$", "");
        return text;
    }

    private static String stripOuterQuotes(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String text = raw.trim();
        if ((text.startsWith("\"") && text.endsWith("\"")) || (text.startsWith("'") && text.endsWith("'"))) {
            return text.substring(1, text.length() - 1).trim();
        }
        return text;
    }

    private static boolean containsChinese(String text) {
        return StringUtils.hasText(text) && CHINESE_PATTERN.matcher(text).find();
    }

    private static boolean isChineseChar(char ch) {
        return ch >= '\u4E00' && ch <= '\u9FFF';
    }

    private static boolean isAsciiAlphaNum(char ch) {
        return (ch >= 'a' && ch <= 'z')
            || (ch >= 'A' && ch <= 'Z')
            || (ch >= '0' && ch <= '9');
    }

    private static String compactKey(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        String lowered = stripOuterQuotes(text).toLowerCase(Locale.ROOT);
        return COMPACT_KEY_STRIP.matcher(lowered).replaceAll("");
    }

    private static String truncate(String text, int maxLength) {
        if (!StringUtils.hasText(text) || text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, Math.max(1, maxLength));
    }

    private static Map<String, String> buildExactTranslations() {
        Map<String, String> map = new LinkedHashMap<>();
        putExact(map, "序号", "seq_no");
        putExact(map, "专利名称（中文）", "patent_title_cn");
        putExact(map, "专利名称(中文)", "patent_title_cn");
        putExact(map, "专利类型", "patent_type");
        putExact(map, "专利号", "patent_no");
        putExact(map, "申请日", "application_date");
        putExact(map, "授权日", "grant_date");
        putExact(map, "首次公开日", "first_publication_date");
        putExact(map, "专利权人", "assignee_name");
        putExact(map, "发明人", "inventor_names");
        putExact(map, "部门", "dept_name");
        putExact(map, "代理公司", "agent_org_name");
        putExact(map, "状态", "state");
        return Collections.unmodifiableMap(map);
    }

    private static void putExact(Map<String, String> map, String raw, String translated) {
        map.put(compactKey(raw), translated);
    }

    private static Map<String, String> buildTermTranslations() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("编号", "no");
        map.put("序号", "seq_no");
        map.put("名称", "name");
        map.put("中文", "cn");
        map.put("英文", "en");
        map.put("专利", "patent");
        map.put("类型", "type");
        map.put("申请", "application");
        map.put("授权", "grant");
        map.put("日期", "date");
        map.put("公开", "publication");
        map.put("首次", "first");
        map.put("权人", "assignee");
        map.put("发明人", "inventor_names");
        map.put("部门", "dept_name");
        map.put("代码", "code");
        map.put("代理", "agent");
        map.put("公司", "org_name");
        map.put("状态", "state");
        map.put("金额", "amount");
        map.put("数量", "qty");
        map.put("时间", "time");
        map.put("日期", "date");
        map.put("地址", "address");
        map.put("电话", "phone");
        // S10DC-173: common project / equipment / organisation spreadsheet terms
        map.put("项目", "project");
        map.put("设备", "device");
        map.put("节点", "node");
        map.put("计划", "plan");
        map.put("实际", "actual");
        map.put("完成", "finish");
        map.put("开始", "start");
        map.put("结束", "end");
        map.put("截止", "deadline");
        map.put("责任", "resp");
        map.put("单位", "unit");
        map.put("父", "parent");
        map.put("子", "child");
        map.put("上级", "parent");
        map.put("下级", "child");
        map.put("负责人", "owner");
        map.put("联系人", "contact");
        map.put("姓名", "person_name");
        map.put("人员", "staff");
        map.put("用户", "user");
        map.put("客户", "customer");
        map.put("供应商", "supplier");
        map.put("合同", "contract");
        map.put("订单", "order");
        map.put("产品", "product");
        map.put("物料", "material");
        map.put("型号", "model");
        map.put("规格", "spec");
        map.put("单价", "unit_price");
        map.put("价格", "price");
        map.put("合计", "total");
        map.put("总计", "total");
        map.put("备注", "remark");
        map.put("说明", "note");
        map.put("描述", "desc");
        map.put("标题", "title");
        map.put("内容", "content");
        map.put("级别", "level");
        map.put("等级", "grade");
        map.put("优先级", "priority");
        map.put("进度", "progress");
        map.put("阶段", "stage");
        map.put("任务", "task");
        map.put("工单", "work_order");
        map.put("机构", "org");
        map.put("组织", "org");
        map.put("地区", "region");
        map.put("区域", "area");
        map.put("城市", "city");
        map.put("省份", "province");
        map.put("来源", "source");
        map.put("目标", "target");
        map.put("创建", "create");
        map.put("更新", "update");
        map.put("修改", "modify");
        map.put("年份", "year");
        map.put("月份", "month");
        map.put("版本", "version");
        map.put("文件", "file");
        map.put("附件", "attachment");
        map.put("邮箱", "email");
        map.put("手机", "mobile");
        map.put("身份证", "id_card");
        map.put("性别", "gender");
        map.put("年龄", "age");
        map.put("编码", "code");
        map.put("标识", "flag");
        map.put("是否", "is");
        map.put("有效", "valid");
        map.put("预算", "budget");
        map.put("费用", "cost");
        map.put("成本", "cost");
        map.put("收入", "income");
        map.put("支出", "expense");
        map.put("比例", "ratio");
        map.put("次数", "count");
        map.put("天数", "days");
        map.put("时长", "duration");
        map.put("周期", "cycle");
        map.put("位置", "location");
        map.put("结果", "result");
        map.put("原因", "reason");
        map.put("方式", "method");
        map.put("类别", "category");
        map.put("分类", "category");
        return Collections.unmodifiableMap(map);
    }

    private static List<String> buildTermKeys() {
        List<String> keys = new ArrayList<>(TERM_TRANSLATIONS.keySet());
        keys.sort((a, b) -> Integer.compare(b.length(), a.length()));
        return List.copyOf(keys);
    }

    private static Map<String, String> buildCharPinyin() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("名", "ming");
        map.put("称", "cheng");
        map.put("号", "hao");
        map.put("类", "lei");
        map.put("型", "xing");
        map.put("专", "zhuan");
        map.put("利", "li");
        map.put("申", "shen");
        map.put("请", "qing");
        map.put("授", "shou");
        map.put("权", "quan");
        map.put("公", "gong");
        map.put("开", "kai");
        map.put("日", "ri");
        map.put("部", "bu");
        map.put("门", "men");
        map.put("代", "dai");
        map.put("理", "li");
        map.put("司", "si");
        map.put("状", "zhuang");
        map.put("态", "tai");
        map.put("数", "shu");
        map.put("据", "ju");
        map.put("年", "year");
        map.put("月", "month");
        map.put("天", "day");
        map.put("值", "zhi");
        return Collections.unmodifiableMap(map);
    }
}


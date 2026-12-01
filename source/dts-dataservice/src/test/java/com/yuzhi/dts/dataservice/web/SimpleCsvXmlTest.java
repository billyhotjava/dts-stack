package com.yuzhi.dts.dataservice.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Sprint113 S8/T01: RFC4180 CSV & hardened XML serializers. */
class SimpleCsvXmlTest {

    @Test
    void csvProducesBomAndEscapesRfc4180CharactersAndChinese() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", "部门,甲");
        row.put("quote", "含\"引号\"");
        row.put("multiline", "第一行\r\n第二行");
        row.put("nullable", null);
        Map<String, Object> payload = Map.of("headers", List.of("name", "quote", "multiline", "nullable"), "rows", List.of(row));

        byte[] bytes = SimpleCsv.toUtf8Bytes(payload);
        assertThat(bytes).startsWith((byte) 0xEF, (byte) 0xBB, (byte) 0xBF);
        String text = new String(bytes, StandardCharsets.UTF_8);
        assertThat(text).isEqualTo("\uFEFFname,quote,multiline,nullable\r\n\"部门,甲\",\"含\"\"引号\"\"\",\"第一行\r\n第二行\",\r\n");
    }

    @Test
    void csvSupportsBatchAndListPayloads() {
        Map<String, Object> batch = Map.of(
            "count",
            2,
            "results",
            List.of(
                Map.of("index", 0, "data", Map.of("headers", List.of("id", "val"), "rows", List.of(Map.of("id", 1, "val", "甲")))),
                Map.of("index", 1, "data", Map.of("headers", List.of("id", "val"), "rows", List.of(Map.of("id", 2, "val", "乙"))))
            )
        );
        assertThat(SimpleCsv.of(batch)).isEqualTo("\uFEFF_batchIndex,id,val\r\n0,1,甲\r\n1,2,乙\r\n");

        Map<String, Object> dictRow = new LinkedHashMap<>();
        dictRow.put("code", "gender");
        dictRow.put("name", "性别");
        assertThat(SimpleCsv.of(Map.of("items", List.of(dictRow)))).isEqualTo("\uFEFFcode,name\r\ngender,性别\r\n");
    }

    @Test
    void xmlSanitizesTagNamesAndEscapesSpecialCharacters() {
        assertThat(SimpleXml.sanitizeTagName("123-col")).isEqualTo("_123-col");
        assertThat(SimpleXml.sanitizeTagName("xmlField")).isEqualTo("_xmlField");
        assertThat(SimpleXml.sanitizeTagName("a b/c")).isEqualTo("a_b_c");
        assertThat(SimpleXml.escape("a&b<c>d\"e'f\u0000")).isEqualTo("a&amp;b&lt;c&gt;d&quot;e&apos;f");

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", "dict_1");
        item.put("label", "<甲 & '乙'>");
        item.put("1invalid", "v");
        String xml = SimpleXml.of(Map.of("items", List.of(item), "total", 1));
        assertThat(xml)
            .contains("<items><item>")
            .contains("<label>&lt;甲 &amp; &apos;乙&apos;&gt;</label>")
            .contains("<_1invalid>v</_1invalid>")
            .contains("<total>1</total>");
    }
}

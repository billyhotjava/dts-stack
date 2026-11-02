package com.yuzhi.dts.platform.service.modeling;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipInputStream;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

/** Uses the existing POI engine; bounds the OOXML container before allocating the workbook. */
public final class ModelWorkbookIO {
    public static final int MAX_UPLOAD_BYTES = 5 * 1024 * 1024;
    public static final int MAX_CELLS = 100_000;

    private ModelWorkbookIO() {}

    public static Workbook read(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_UPLOAD_BYTES)
            throw invalid("文件须为1字节至5MB的xlsx");
        preflight(bytes);
        try {
            Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(bytes));
            try {
                if (workbook.getNumberOfSheets() < 1 || workbook.getNumberOfSheets() > 20)
                    throw invalid("最多允许20个工作表");
                int count = 0;
                for (var sheet : workbook) {
                    if (sheet.getLastRowNum() > 10_000) throw invalid("单个工作表最多10000行");
                    for (var row : sheet) {
                        if (row.getLastCellNum() > 2000) throw invalid("单行最多2000列");
                        for (var cell : row) {
                            if (++count > MAX_CELLS) throw invalid("工作簿最多100000个单元格");
                            if (cell.getCellType() == CellType.FORMULA)
                                throw invalid("模型文件不接受公式，请转换为普通值");
                            if (cell.getCellType() == CellType.STRING
                                    && cell.getStringCellValue().length() > 4096)
                                throw invalid("单元格文本最多4096字符");
                        }
                    }
                }
                return workbook;
            } catch (RuntimeException failure) {
                workbook.close();
                throw failure;
            }
        } catch (IOException failure) {
            throw invalid("无法读取xlsx工作簿");
        }
    }

    private static void preflight(byte[] bytes) {
        int entries = 0, total = 0;
        Set<String> names = new HashSet<>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            java.util.zip.ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > 500) throw invalid("xlsx归档项过多");
                String name = entry.getName(), lower = name.toLowerCase(Locale.ROOT);
                if (name.startsWith("/")
                        || name.contains("\\")
                        || java.util.Arrays.asList(name.split("/")).contains("..")
                        || !names.add(name)) throw invalid("xlsx归档路径无效或重复");
                if (lower.contains("vbaproject")
                        || lower.contains("externallinks")
                        || lower.contains("embeddings/")
                        || lower.contains("activex/")) throw invalid("模型文件不接受宏、嵌入对象或外部链接");
                int size = 0, n;
                ByteArrayOutputStream relationships =
                        lower.endsWith(".rels") ? new ByteArrayOutputStream() : null;
                while ((n = zip.read(buffer)) != -1) {
                    size += n;
                    total += n;
                    if (size > 8 * 1024 * 1024 || total > 32 * 1024 * 1024)
                        throw invalid("xlsx解压后大小超出限制");
                    if (relationships != null) relationships.write(buffer, 0, n);
                }
                if (relationships != null) checkRelationships(relationships.toByteArray());
            }
            if (!names.contains("[Content_Types].xml") || !names.contains("xl/workbook.xml"))
                throw invalid("仅接受标准xlsx工作簿");
        } catch (IOException failure) {
            throw invalid("xlsx归档损坏或无法解压");
        }
    }

    private static void checkRelationships(byte[] xml) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var nodes =
                    factory.newDocumentBuilder()
                            .parse(new ByteArrayInputStream(xml))
                            .getElementsByTagNameNS("*", "Relationship");
            for (int i = 0; i < nodes.getLength(); i++) {
                var element = (org.w3c.dom.Element) nodes.item(i);
                String target = element.getAttribute("Target");
                if ("External".equalsIgnoreCase(element.getAttribute("TargetMode"))
                        || target.matches("(?is)^[a-z][a-z0-9+.-]*:.*")
                        || target.startsWith("//")) throw invalid("模型文件不接受外部链接");
            }
        } catch (ModelSpecException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid("xlsx关系文件不安全或已损坏");
        }
    }

    public static String text(Cell cell) {
        if (cell == null) return "";
        if (cell.getCellType() == CellType.FORMULA) throw invalid("不接受公式");
        return new DataFormatter(Locale.ROOT).formatCellValue(cell).trim();
    }

    public static byte[] write(Workbook workbook) {
        try (var out = new ByteArrayOutputStream()) {
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("MODEL_METADATA_ENCODING_FAILED", failure);
        }
    }

    public static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static ModelSpecException invalid(String message) {
        return new ModelSpecException(
                "MODEL_METADATA_INVALID", message, ModelSpecException.Kind.BAD_REQUEST);
    }
}

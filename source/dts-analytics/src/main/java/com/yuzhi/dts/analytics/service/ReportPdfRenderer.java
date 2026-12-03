package com.yuzhi.dts.analytics.service;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * PDF report renderer backed by Apache PDFBox.
 *
 * <p>Supports rendering governed self-built analysis result tables and Report Factory Markdown
 * documents with title headers, classification/seal metadata banners, wrapped multi-page tables,
 * alternating row shading, and Chinese-compatible TrueType font embedding.
 */
@Service
public class ReportPdfRenderer {

    public static final String PDF_CONTENT_TYPE = "application/pdf";
    static final String BUNDLED_CJK_FONT_RESOURCE = "/fonts/DroidSansFallbackFull.ttf";

    private static final Logger LOG = LoggerFactory.getLogger(ReportPdfRenderer.class);
    private static final DateTimeFormatter TIMESTAMP_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private static final float PAGE_MARGIN = 36f;
    private static final float FOOTER_SPACE = 24f;
    private static final float CELL_PADDING_X = 5f;
    private static final float CELL_PADDING_Y = 4f;
    private static final float TITLE_FONT_SIZE = 16f;
    private static final float BANNER_FONT_SIZE = 8.5f;
    private static final float H2_FONT_SIZE = 12.5f;
    private static final float H3_FONT_SIZE = 11f;
    private static final float BODY_FONT_SIZE = 9.5f;
    private static final float TABLE_HEADER_FONT_SIZE = 8.5f;
    private static final float TABLE_CELL_FONT_SIZE = 8f;
    private static final float FOOTER_FONT_SIZE = 8f;
    private static final int MAX_CELL_WRAP_LINES = 6;

    private static final Color COLOR_TITLE = new Color(17, 24, 39);
    private static final Color COLOR_HEADING = new Color(31, 41, 55);
    private static final Color COLOR_BODY = new Color(38, 38, 38);
    private static final Color COLOR_MUTED = new Color(100, 116, 139);
    private static final Color COLOR_BORDER = new Color(217, 217, 217);
    private static final Color COLOR_BANNER_BG = new Color(241, 245, 249);
    private static final Color COLOR_BANNER_BORDER = new Color(203, 213, 225);
    private static final Color COLOR_HEADER_BG = new Color(238, 242, 247);
    private static final Color COLOR_ZEBRA_BG = new Color(249, 250, 251);

    private static final Pattern ORDERED_LIST_PATTERN = Pattern.compile("^\\d+\\.\\s+.*$");
    private static final Pattern TABLE_SEPARATOR_PATTERN = Pattern.compile("^\\|?[\\s:\\-]+(\\|[\\s:\\-]+)+\\|?$");
    private static final Pattern HORIZONTAL_RULE_PATTERN = Pattern.compile("^([-*_])\\1{2,}$");
    private static final Pattern UNESCAPED_PIPE_SPLIT = Pattern.compile("(?<!\\\\)\\|");

    private static final List<String> CLASSPATH_FONT_CANDIDATES = List.of(
            "/fonts/NotoSansSC-Regular.ttf",
            BUNDLED_CJK_FONT_RESOURCE,
            "/fonts/wqy-microhei.ttc"
    );

    private static final List<String> SYSTEM_CJK_FONT_CANDIDATES = List.of(
            "/usr/share/fonts/truetype/noto/NotoSansSC-Regular.ttf",
            "/usr/share/fonts/truetype/droid/DroidSansFallbackFull.ttf",
            "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
            "/usr/share/fonts/wqy-microhei/wqy-microhei.ttc",
            "/usr/share/fonts/wqy-zenhei/wqy-zenhei.ttc",
            "/usr/share/fonts/truetype/arphic/uming.ttc",
            "/usr/share/fonts/truetype/arphic/ukai.ttc",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/google-noto-cjk/NotoSansCJK-Regular.ttc",
            "/System/Library/Fonts/STHeiti Light.ttc",
            "/System/Library/Fonts/Supplemental/Songti.ttc"
    );

    static {
        System.setProperty("java.awt.headless", "true");
    }

    private final String configuredFontPath;

    public ReportPdfRenderer() {
        this(null);
    }

    @Autowired
    public ReportPdfRenderer(@Value("${dts.analytics.report.pdf-font-path:}") String configuredFontPath) {
        this.configuredFontPath = trimToNull(configuredFontPath);
    }

    /**
     * Metadata banner rendered beneath the report title (classification, seal snapshot, actor, time).
     */
    public record ExportMetadata(
            String classification,
            String snapshotId,
            String exportedBy,
            Instant exportedAt) {

        public static ExportMetadata empty() {
            return new ExportMetadata(null, null, null, Instant.now());
        }
    }

    /**
     * Render a structured data table into a PDF document.
     */
    public byte[] renderTable(String title, List<String> columns, List<List<Object>> rows) {
        return renderTable(title, columns, rows, ExportMetadata.empty());
    }

    /**
     * Render a structured data table with export metadata/seal banner into a PDF document.
     */
    public byte[] renderTable(
            String title,
            List<String> columns,
            List<List<Object>> rows,
            ExportMetadata metadata) {
        String cleanTitle = trimToNull(title);
        if (cleanTitle == null) {
            cleanTitle = "Query Results";
        }
        List<String> safeColumns = new ArrayList<>();
        if (columns != null) {
            for (String col : columns) {
                safeColumns.add(sanitizeText(col == null ? "" : col));
            }
        }
        List<List<String>> safeRows = new ArrayList<>();
        if (rows != null) {
            for (List<Object> row : rows) {
                List<String> formattedRow = new ArrayList<>();
                if (row != null) {
                    for (Object cellValue : row) {
                        formattedRow.add(formatCellValue(cellValue));
                    }
                }
                safeRows.add(formattedRow);
            }
        }
        int colCount = safeColumns.size();
        for (List<String> row : safeRows) {
            if (row.size() > colCount) {
                colCount = row.size();
            }
        }

        PDRectangle pageSize = colCount >= 6
                ? new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth())
                : PDRectangle.A4;
        String bannerText = buildBannerText(metadata, safeRows.size());

        try (PDDocument document = new PDDocument();
                FontBundle fonts = loadFontBundle(document);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (!fonts.cjkCapable() && containsNonWinAnsi(cleanTitle, bannerText, safeColumns, safeRows)) {
                renderTableViaImageFallback(document, pageSize, cleanTitle, bannerText, safeColumns, safeRows, colCount);
            } else {
                PdfPageWriter writer = new PdfPageWriter(document, pageSize, fonts.regular(), metadata);
                try {
                    writer.drawTitle(cleanTitle);
                    writer.drawBanner(bannerText);
                    if (colCount == 0) {
                        writer.drawParagraph("（暂无数据）", BODY_FONT_SIZE, COLOR_MUTED, 0f);
                    } else {
                        writer.drawTable(safeColumns, safeRows, colCount);
                    }
                } finally {
                    writer.closeCurrent();
                }
                writer.writeFooters();
            }
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to render table PDF document", e);
        }
    }

    /**
     * Render Markdown text (headings, bullets, numbered lists, pipe tables, paragraphs) into a PDF document.
     */
    public byte[] renderMarkdown(String title, String markdown) {
        return renderMarkdown(title, markdown, ExportMetadata.empty());
    }

    /**
     * Render Markdown text with optional metadata/seal banner into a PDF document.
     */
    public byte[] renderMarkdown(String title, String markdown, ExportMetadata metadata) {
        String cleanTitle = trimToNull(title);
        String cleanMarkdown = markdown == null ? "" : markdown;
        String bannerText = buildBannerText(metadata, null);

        try (PDDocument document = new PDDocument();
                FontBundle fonts = loadFontBundle(document);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (!fonts.cjkCapable() && (hasNonWinAnsi(cleanTitle) || hasNonWinAnsi(bannerText) || hasNonWinAnsi(cleanMarkdown))) {
                renderMarkdownViaImageFallback(document, PDRectangle.A4, cleanTitle, bannerText, cleanMarkdown);
            } else {
                PdfPageWriter writer = new PdfPageWriter(document, PDRectangle.A4, fonts.regular(), metadata);
                try {
                    if (cleanTitle != null && !startsWithMatchingH1(cleanMarkdown, cleanTitle)) {
                        writer.drawTitle(cleanTitle);
                    }
                    if (!bannerText.isBlank()) {
                        writer.drawBanner(bannerText);
                    }

                    if (!cleanMarkdown.isBlank()) {
                        String[] lines = cleanMarkdown.split("\\r?\\n");
                        List<List<String>> tableBuffer = new ArrayList<>();

                        for (String rawLine : lines) {
                            String line = rawLine == null ? "" : rawLine.trim();

                            if (isPipeTableLine(line)) {
                                if (!isTableSeparatorRow(line)) {
                                    List<String> cells = parsePipeRow(line);
                                    if (!cells.isEmpty()) {
                                        tableBuffer.add(cells);
                                    }
                                }
                                continue;
                            }

                            flushMarkdownTable(writer, tableBuffer);

                            if (line.isBlank() || HORIZONTAL_RULE_PATTERN.matcher(line).matches()) {
                                continue;
                            }

                            if (line.startsWith("#### ")) {
                                writer.drawHeading(stripInlineMarkers(line.substring(5).trim()), 4);
                            } else if (line.startsWith("### ")) {
                                writer.drawHeading(stripInlineMarkers(line.substring(4).trim()), 3);
                            } else if (line.startsWith("## ")) {
                                writer.drawHeading(stripInlineMarkers(line.substring(3).trim()), 2);
                            } else if (line.startsWith("# ")) {
                                writer.drawHeading(stripInlineMarkers(line.substring(2).trim()), 1);
                            } else if (line.startsWith("- ") || line.startsWith("* ")) {
                                writer.drawParagraph("• " + stripInlineMarkers(line.substring(2).trim()), BODY_FONT_SIZE, COLOR_BODY, 12f);
                            } else if (ORDERED_LIST_PATTERN.matcher(line).matches()) {
                                writer.drawParagraph(stripInlineMarkers(line), BODY_FONT_SIZE, COLOR_BODY, 12f);
                            } else {
                                writer.drawParagraph(stripInlineMarkers(line), BODY_FONT_SIZE, COLOR_BODY, 0f);
                            }
                        }

                        flushMarkdownTable(writer, tableBuffer);
                    } else if (cleanTitle == null) {
                        writer.drawParagraph(" ", BODY_FONT_SIZE, COLOR_BODY, 0f);
                    }
                } finally {
                    writer.closeCurrent();
                }
                writer.writeFooters();
            }
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to render Markdown PDF document", e);
        }
    }

    private void flushMarkdownTable(PdfPageWriter writer, List<List<String>> tableBuffer) throws IOException {
        if (tableBuffer.isEmpty()) {
            return;
        }
        List<String> headers = new ArrayList<>();
        for (String h : tableBuffer.get(0)) {
            headers.add(stripInlineMarkers(h));
        }
        List<List<String>> bodyRows = new ArrayList<>();
        for (int i = 1; i < tableBuffer.size(); i++) {
            List<String> row = new ArrayList<>();
            for (String cell : tableBuffer.get(i)) {
                row.add(stripInlineMarkers(cell));
            }
            bodyRows.add(row);
        }
        int colCount = headers.size();
        for (List<String> row : bodyRows) {
            if (row.size() > colCount) {
                colCount = row.size();
            }
        }
        if (colCount > 0) {
            writer.drawTable(headers, bodyRows, colCount);
        }
        tableBuffer.clear();
    }

    private FontBundle loadFontBundle(PDDocument document) {
        List<TrueTypeCollection> openCollections = new ArrayList<>();

        if (configuredFontPath != null) {
            PDFont loaded = tryLoadFontFromPath(document, Path.of(configuredFontPath), openCollections);
            if (loaded != null) {
                return new FontBundle(loaded, canEncode(loaded, "中文"), openCollections);
            }
        }

        for (String resourcePath : CLASSPATH_FONT_CANDIDATES) {
            PDFont loaded = tryLoadFontFromClasspath(document, resourcePath, openCollections);
            if (loaded != null && canEncode(loaded, "中文")) {
                return new FontBundle(loaded, true, openCollections);
            }
        }

        for (String candidate : SYSTEM_CJK_FONT_CANDIDATES) {
            PDFont loaded = tryLoadFontFromPath(document, Path.of(candidate), openCollections);
            if (loaded != null && canEncode(loaded, "中文")) {
                return new FontBundle(loaded, true, openCollections);
            }
        }

        closeQuietly(openCollections);
        openCollections.clear();
        return new FontBundle(PDType1Font.HELVETICA, false, openCollections);
    }

    private PDFont tryLoadFontFromClasspath(
            PDDocument document,
            String resourcePath,
            List<TrueTypeCollection> openCollections) {
        try (InputStream stream = ReportPdfRenderer.class.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                return null;
            }
            if (resourcePath.endsWith(".ttc")) {
                TrueTypeCollection ttc = new TrueTypeCollection(stream);
                PDFont font = loadFirstFontFromCollection(document, ttc);
                if (font != null) {
                    openCollections.add(ttc);
                    return font;
                }
                ttc.close();
                return null;
            }
            return PDType0Font.load(document, stream, true);
        } catch (Exception ex) {
            LOG.debug("Skipping classpath PDF font {}: {}", resourcePath, ex.getMessage());
            return null;
        }
    }

    private PDFont tryLoadFontFromPath(
            PDDocument document,
            Path path,
            List<TrueTypeCollection> openCollections) {
        if (path == null || !Files.isRegularFile(path)) {
            return null;
        }
        String lower = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        try {
            if (lower.endsWith(".ttc")) {
                try (InputStream is = Files.newInputStream(path)) {
                    TrueTypeCollection ttc = new TrueTypeCollection(is);
                    PDFont font = loadFirstFontFromCollection(document, ttc);
                    if (font != null) {
                        openCollections.add(ttc);
                        return font;
                    }
                    ttc.close();
                    return null;
                }
            }
            try (InputStream is = Files.newInputStream(path)) {
                return PDType0Font.load(document, is, true);
            }
        } catch (Exception ex) {
            LOG.debug("Skipping system PDF font {}: {}", path, ex.getMessage());
            return null;
        }
    }

    private PDFont loadFirstFontFromCollection(PDDocument document, TrueTypeCollection ttc) throws IOException {
        AtomicReference<TrueTypeFont> chosen = new AtomicReference<>();
        ttc.processAllFonts(ttf -> {
            if (chosen.get() == null) {
                chosen.set(ttf);
            }
        });
        TrueTypeFont ttf = chosen.get();
        if (ttf == null) {
            return null;
        }
        return PDType0Font.load(document, ttf, true);
    }

    private boolean canEncode(PDFont font, String sample) {
        if (font == null || sample == null) {
            return false;
        }
        try {
            font.encode(sample);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private String buildBannerText(ExportMetadata metadata, Integer rowCount) {
        List<String> parts = new ArrayList<>();
        if (metadata != null && trimToNull(metadata.classification()) != null) {
            parts.add("密级: " + metadata.classification().trim());
        }
        if (metadata != null && trimToNull(metadata.snapshotId()) != null) {
            parts.add("封存快照: " + metadata.snapshotId().trim());
        }
        if (metadata != null && trimToNull(metadata.exportedBy()) != null) {
            parts.add("导出人: " + metadata.exportedBy().trim());
        }
        Instant ts = (metadata != null && metadata.exportedAt() != null) ? metadata.exportedAt() : Instant.now();
        parts.add("导出时间: " + TIMESTAMP_FORMATTER.format(ts));
        if (rowCount != null) {
            parts.add("记录数: " + rowCount);
        }
        return String.join("  |  ", parts);
    }

    private void renderTableViaImageFallback(
            PDDocument document,
            PDRectangle pageSize,
            String title,
            String bannerText,
            List<String> headers,
            List<List<String>> rows,
            int colCount) throws IOException {
        int scale = 2;
        int pageW = Math.round(pageSize.getWidth());
        int pageH = Math.round(pageSize.getHeight());
        int margin = Math.round(PAGE_MARGIN);
        int contentW = pageW - margin * 2;
        int rowH = 22;
        int headerY = margin + 62;
        int rowsPerPage = Math.max(1, (pageH - headerY - margin - 40) / rowH);
        int totalPages = Math.max(1, (int) Math.ceil((double) Math.max(1, rows.size()) / rowsPerPage));

        for (int p = 0; p < totalPages; p++) {
            BufferedImage image = new BufferedImage(pageW * scale, pageH * scale, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.scale(scale, scale);
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, pageW, pageH);

                g.setColor(COLOR_TITLE);
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
                g.drawString(title, margin, margin + 16);

                g.setColor(COLOR_BANNER_BG);
                g.fillRect(margin, margin + 24, contentW, 22);
                g.setColor(COLOR_BANNER_BORDER);
                g.drawRect(margin, margin + 24, contentW, 22);
                g.setColor(COLOR_MUTED);
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 9));
                g.drawString(bannerText, margin + 6, margin + 39);

                if (colCount <= 0) {
                    g.setColor(COLOR_MUTED);
                    g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
                    g.drawString("（暂无数据）", margin, headerY + 18);
                } else {
                    int colW = Math.max(24, contentW / colCount);
                    int y = headerY;
                    if (!headers.isEmpty()) {
                        g.setColor(COLOR_HEADER_BG);
                        g.fillRect(margin, y, contentW, rowH);
                        g.setColor(COLOR_BORDER);
                        g.drawRect(margin, y, contentW, rowH);
                        g.setColor(COLOR_HEADING);
                        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 9));
                        for (int c = 0; c < colCount; c++) {
                            String val = c < headers.size() ? headers.get(c) : "";
                            drawGraphicsCell(g, val, margin + c * colW + 4, y + 15, colW - 8);
                        }
                        y += rowH;
                    }
                    int start = p * rowsPerPage;
                    int end = Math.min(rows.size(), start + rowsPerPage);
                    g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 9));
                    for (int r = start; r < end; r++) {
                        if ((r - start) % 2 == 1) {
                            g.setColor(COLOR_ZEBRA_BG);
                            g.fillRect(margin, y, contentW, rowH);
                        }
                        g.setColor(COLOR_BORDER);
                        g.drawRect(margin, y, contentW, rowH);
                        g.setColor(COLOR_BODY);
                        List<String> row = rows.get(r);
                        for (int c = 0; c < colCount; c++) {
                            String val = (row != null && c < row.size()) ? row.get(c) : "";
                            drawGraphicsCell(g, val, margin + c * colW + 4, y + 15, colW - 8);
                        }
                        y += rowH;
                    }
                }

                g.setColor(COLOR_MUTED);
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 9));
                g.drawString("第 " + (p + 1) + " / " + totalPages + " 页", pageW - margin - 60, pageH - 16);
            } finally {
                g.dispose();
            }

            PDPage page = new PDPage(pageSize);
            document.addPage(page);
            PDImageXObject pdImage = LosslessFactory.createFromImage(document, image);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.drawImage(pdImage, 0, 0, pageSize.getWidth(), pageSize.getHeight());
            }
        }
    }

    private void renderMarkdownViaImageFallback(
            PDDocument document,
            PDRectangle pageSize,
            String title,
            String bannerText,
            String markdown) throws IOException {
        List<String> lines = new ArrayList<>();
        if (title != null) {
            lines.add(title);
        }
        if (bannerText != null && !bannerText.isBlank()) {
            lines.add(bannerText);
        }
        if (markdown != null && !markdown.isBlank()) {
            for (String raw : markdown.split("\\r?\\n")) {
                lines.add(stripInlineMarkers(raw == null ? "" : raw));
            }
        }
        if (lines.isEmpty()) {
            lines.add(" ");
        }

        int scale = 2;
        int pageW = Math.round(pageSize.getWidth());
        int pageH = Math.round(pageSize.getHeight());
        int margin = Math.round(PAGE_MARGIN);
        int lineH = 18;
        int linesPerPage = Math.max(1, (pageH - margin * 2 - 20) / lineH);
        int totalPages = Math.max(1, (int) Math.ceil((double) lines.size() / linesPerPage));

        for (int p = 0; p < totalPages; p++) {
            BufferedImage image = new BufferedImage(pageW * scale, pageH * scale, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.scale(scale, scale);
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, pageW, pageH);
                g.setColor(COLOR_BODY);
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));

                int start = p * linesPerPage;
                int end = Math.min(lines.size(), start + linesPerPage);
                int y = margin + 16;
                for (int i = start; i < end; i++) {
                    drawGraphicsCell(g, lines.get(i), margin, y, pageW - margin * 2);
                    y += lineH;
                }
                g.setColor(COLOR_MUTED);
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 9));
                g.drawString("第 " + (p + 1) + " / " + totalPages + " 页", pageW - margin - 60, pageH - 16);
            } finally {
                g.dispose();
            }
            PDPage page = new PDPage(pageSize);
            document.addPage(page);
            PDImageXObject pdImage = LosslessFactory.createFromImage(document, image);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.drawImage(pdImage, 0, 0, pageSize.getWidth(), pageSize.getHeight());
            }
        }
    }

    private void drawGraphicsCell(Graphics2D g, String text, int x, int y, int maxWidth) {
        if (text == null || text.isBlank() || maxWidth <= 6) {
            return;
        }
        FontMetrics fm = g.getFontMetrics();
        if (fm.stringWidth(text) <= maxWidth) {
            g.drawString(text, x, y);
            return;
        }
        StringBuilder sb = new StringBuilder();
        int limit = Math.max(4, maxWidth - fm.stringWidth("..."));
        for (int i = 0; i < text.length(); i++) {
            String next = sb.toString() + text.charAt(i);
            if (fm.stringWidth(next) > limit) {
                break;
            }
            sb.append(text.charAt(i));
        }
        g.drawString(sb + "...", x, y);
    }

    private boolean containsNonWinAnsi(
            String title,
            String banner,
            List<String> columns,
            List<List<String>> rows) {
        if (hasNonWinAnsi(title) || hasNonWinAnsi(banner)) {
            return true;
        }
        for (String col : columns) {
            if (hasNonWinAnsi(col)) {
                return true;
            }
        }
        for (List<String> row : rows) {
            for (String cell : row) {
                if (hasNonWinAnsi(cell)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean hasNonWinAnsi(String text) {
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 0xFF) {
                return true;
            }
        }
        return false;
    }

    private boolean startsWithMatchingH1(String markdown, String title) {
        if (markdown == null || markdown.isBlank() || title == null) {
            return false;
        }
        for (String rawLine : markdown.split("\\r?\\n")) {
            String line = rawLine == null ? "" : rawLine.trim();
            if (line.isBlank()) {
                continue;
            }
            if (line.startsWith("# ")) {
                String headingText = stripInlineMarkers(line.substring(2).trim());
                return headingText.equals(title.trim());
            }
            return false;
        }
        return false;
    }

    private boolean isPipeTableLine(String trimmedLine) {
        return trimmedLine != null && trimmedLine.length() >= 3 && trimmedLine.startsWith("|") && trimmedLine.indexOf('|', 1) > 0;
    }

    private boolean isTableSeparatorRow(String trimmedLine) {
        return trimmedLine != null && TABLE_SEPARATOR_PATTERN.matcher(trimmedLine).matches();
    }

    private List<String> parsePipeRow(String trimmedLine) {
        String inner = trimmedLine;
        if (inner.startsWith("|")) {
            inner = inner.substring(1);
        }
        if (inner.endsWith("|") && !inner.endsWith("\\|")) {
            inner = inner.substring(0, inner.length() - 1);
        }
        String[] parts = UNESCAPED_PIPE_SPLIT.split(inner, -1);
        List<String> cells = new ArrayList<>(parts.length);
        for (String part : parts) {
            cells.add(part.replace("\\|", "|").trim());
        }
        return cells;
    }

    private String stripInlineMarkers(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("**", "").replace("`", "");
    }

    private String formatCellValue(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof BigDecimal decimal) {
            return sanitizeText(decimal.toPlainString());
        }
        return sanitizeText(value.toString());
    }

    private String sanitizeText(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\r') {
                continue;
            }
            if (ch == '\t') {
                sb.append("  ");
                continue;
            }
            if (ch == '\n' || ch >= 0x20) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static void closeQuietly(List<TrueTypeCollection> collections) {
        for (TrueTypeCollection ttc : collections) {
            try {
                ttc.close();
            } catch (IOException ignored) {
                // ignore cleanup errors
            }
        }
    }

    private record FontBundle(PDFont regular, boolean cjkCapable, List<TrueTypeCollection> collections) implements AutoCloseable {
        @Override
        public void close() {
            closeQuietly(collections);
        }
    }

    private static final class PdfPageWriter {

        private final PDDocument document;
        private final PDRectangle pageSize;
        private final PDFont font;
        private final PDFont fallbackFont;
        private final ExportMetadata metadata;
        private final float contentWidth;
        private final float bottomLimit;

        private PDPageContentStream stream;
        private float cursorY;

        PdfPageWriter(PDDocument document, PDRectangle pageSize, PDFont font, ExportMetadata metadata) throws IOException {
            this.document = document;
            this.pageSize = pageSize;
            this.font = font;
            this.fallbackFont = PDType1Font.HELVETICA;
            this.metadata = metadata;
            this.contentWidth = pageSize.getWidth() - PAGE_MARGIN * 2;
            this.bottomLimit = PAGE_MARGIN + FOOTER_SPACE;
            startNewPage();
        }

        void startNewPage() throws IOException {
            closeCurrent();
            PDPage page = new PDPage(pageSize);
            document.addPage(page);
            stream = new PDPageContentStream(document, page);
            cursorY = pageSize.getHeight() - PAGE_MARGIN;
        }

        void closeCurrent() throws IOException {
            if (stream != null) {
                stream.close();
                stream = null;
            }
        }

        void ensureSpace(float requiredHeight) throws IOException {
            if (cursorY - requiredHeight < bottomLimit) {
                startNewPage();
            }
        }

        void drawTitle(String title) throws IOException {
            List<String> lines = wrapText(title, TITLE_FONT_SIZE, contentWidth);
            float lineHeight = TITLE_FONT_SIZE * 1.35f;
            ensureSpace(lines.size() * lineHeight + 8f);
            for (String line : lines) {
                drawTextLine(line, PAGE_MARGIN, cursorY - TITLE_FONT_SIZE, TITLE_FONT_SIZE, COLOR_TITLE);
                cursorY -= lineHeight;
            }
            cursorY -= 4f;
        }

        void drawBanner(String bannerText) throws IOException {
            if (bannerText == null || bannerText.isBlank()) {
                return;
            }
            List<String> lines = wrapText(bannerText, BANNER_FONT_SIZE, contentWidth - 16f);
            float lineHeight = BANNER_FONT_SIZE * 1.4f;
            float boxHeight = lines.size() * lineHeight + 10f;
            ensureSpace(boxHeight + 10f);

            float boxBottom = cursorY - boxHeight;
            stream.setNonStrokingColor(COLOR_BANNER_BG);
            stream.addRect(PAGE_MARGIN, boxBottom, contentWidth, boxHeight);
            stream.fill();

            stream.setStrokingColor(COLOR_BANNER_BORDER);
            stream.setLineWidth(0.6f);
            stream.addRect(PAGE_MARGIN, boxBottom, contentWidth, boxHeight);
            stream.stroke();

            float textY = cursorY - 5f - BANNER_FONT_SIZE;
            for (String line : lines) {
                drawTextLine(line, PAGE_MARGIN + 8f, textY, BANNER_FONT_SIZE, COLOR_MUTED);
                textY -= lineHeight;
            }
            cursorY = boxBottom - 10f;
        }

        void drawHeading(String text, int level) throws IOException {
            float fontSize = switch (level) {
                case 1 -> TITLE_FONT_SIZE;
                case 2 -> H2_FONT_SIZE;
                case 3 -> H3_FONT_SIZE;
                default -> BODY_FONT_SIZE + 0.5f;
            };
            float spacingBefore = level == 1 ? 8f : 6f;
            float spacingAfter = level == 1 ? 5f : 3f;
            List<String> lines = wrapText(text, fontSize, contentWidth);
            float lineHeight = fontSize * 1.35f;
            ensureSpace(spacingBefore + lines.size() * lineHeight + spacingAfter);
            cursorY -= spacingBefore;
            for (String line : lines) {
                drawTextLine(line, PAGE_MARGIN, cursorY - fontSize, fontSize, level == 1 ? COLOR_TITLE : COLOR_HEADING);
                cursorY -= lineHeight;
            }
            cursorY -= spacingAfter;
        }

        void drawParagraph(String text, float fontSize, Color color, float indent) throws IOException {
            List<String> lines = wrapText(text, fontSize, Math.max(40f, contentWidth - indent));
            float lineHeight = fontSize * 1.45f;
            for (String line : lines) {
                ensureSpace(lineHeight + 2f);
                drawTextLine(line, PAGE_MARGIN + indent, cursorY - fontSize, fontSize, color);
                cursorY -= lineHeight;
            }
            cursorY -= 3f;
        }

        void drawTable(List<String> headers, List<List<String>> rows, int colCount) throws IOException {
            if (colCount <= 0) {
                return;
            }
            float[] colWidths = computeColumnWidths(headers, rows, colCount);
            boolean hasHeader = headers != null && !headers.isEmpty();

            if (hasHeader) {
                drawTableRow(headers, colCount, colWidths, TABLE_HEADER_FONT_SIZE, COLOR_HEADER_BG, COLOR_HEADING);
            }
            if (rows != null) {
                for (int r = 0; r < rows.size(); r++) {
                    List<String> row = rows.get(r);
                    float estimatedHeight = measureRowHeight(row, colCount, colWidths, TABLE_CELL_FONT_SIZE);
                    if (cursorY - estimatedHeight < bottomLimit) {
                        startNewPage();
                        if (hasHeader) {
                            drawTableRow(headers, colCount, colWidths, TABLE_HEADER_FONT_SIZE, COLOR_HEADER_BG, COLOR_HEADING);
                        }
                    }
                    Color bg = (r % 2 == 1) ? COLOR_ZEBRA_BG : null;
                    drawTableRow(row, colCount, colWidths, TABLE_CELL_FONT_SIZE, bg, COLOR_BODY);
                }
            }
            cursorY -= 8f;
        }

        private void drawTableRow(
                List<String> cells,
                int colCount,
                float[] colWidths,
                float fontSize,
                Color bgColor,
                Color textColor) throws IOException {
            List<List<String>> wrappedCells = new ArrayList<>(colCount);
            int maxLines = 1;
            for (int c = 0; c < colCount; c++) {
                String val = (cells != null && c < cells.size() && cells.get(c) != null) ? cells.get(c) : "";
                float avail = Math.max(12f, colWidths[c] - CELL_PADDING_X * 2);
                List<String> lines = wrapText(val, fontSize, avail);
                if (lines.size() > MAX_CELL_WRAP_LINES) {
                    lines = new ArrayList<>(lines.subList(0, MAX_CELL_WRAP_LINES));
                    String last = lines.get(MAX_CELL_WRAP_LINES - 1);
                    lines.set(MAX_CELL_WRAP_LINES - 1, last.length() > 3 ? last.substring(0, last.length() - 3) + "..." : "...");
                }
                wrappedCells.add(lines);
                if (lines.size() > maxLines) {
                    maxLines = lines.size();
                }
            }

            float lineHeight = fontSize * 1.35f;
            float rowHeight = maxLines * lineHeight + CELL_PADDING_Y * 2;
            ensureSpace(rowHeight);

            float rowBottom = cursorY - rowHeight;
            if (bgColor != null) {
                stream.setNonStrokingColor(bgColor);
                stream.addRect(PAGE_MARGIN, rowBottom, contentWidth, rowHeight);
                stream.fill();
            }

            stream.setStrokingColor(COLOR_BORDER);
            stream.setLineWidth(0.5f);
            float cellX = PAGE_MARGIN;
            for (int c = 0; c < colCount; c++) {
                float cw = colWidths[c];
                stream.addRect(cellX, rowBottom, cw, rowHeight);
                stream.stroke();

                List<String> lines = wrappedCells.get(c);
                float textY = cursorY - CELL_PADDING_Y - fontSize;
                for (String line : lines) {
                    drawTextLine(line, cellX + CELL_PADDING_X, textY, fontSize, textColor);
                    textY -= lineHeight;
                }
                cellX += cw;
            }
            cursorY = rowBottom;
        }

        private float measureRowHeight(List<String> cells, int colCount, float[] colWidths, float fontSize) {
            int maxLines = 1;
            for (int c = 0; c < colCount; c++) {
                String val = (cells != null && c < cells.size() && cells.get(c) != null) ? cells.get(c) : "";
                float avail = Math.max(12f, colWidths[c] - CELL_PADDING_X * 2);
                int lineCount = Math.min(MAX_CELL_WRAP_LINES, Math.max(1, wrapText(val, fontSize, avail).size()));
                if (lineCount > maxLines) {
                    maxLines = lineCount;
                }
            }
            return maxLines * (fontSize * 1.35f) + CELL_PADDING_Y * 2;
        }

        private float[] computeColumnWidths(List<String> headers, List<List<String>> rows, int colCount) {
            float[] weights = new float[colCount];
            for (int c = 0; c < colCount; c++) {
                int maxLen = 4;
                if (headers != null && c < headers.size() && headers.get(c) != null) {
                    maxLen = Math.max(maxLen, Math.min(28, headers.get(c).length()));
                }
                if (rows != null) {
                    int sampleLimit = Math.min(rows.size(), 50);
                    for (int r = 0; r < sampleLimit; r++) {
                        List<String> row = rows.get(r);
                        if (row != null && c < row.size() && row.get(c) != null) {
                            maxLen = Math.max(maxLen, Math.min(36, row.get(c).length()));
                        }
                    }
                }
                weights[c] = maxLen;
            }
            float sum = 0f;
            for (float w : weights) {
                sum += w;
            }
            float[] widths = new float[colCount];
            float minWidth = Math.min(48f, contentWidth / colCount);
            float assigned = 0f;
            for (int c = 0; c < colCount; c++) {
                widths[c] = Math.max(minWidth, contentWidth * (weights[c] / Math.max(1f, sum)));
                assigned += widths[c];
            }
            if (assigned > 0f && Math.abs(assigned - contentWidth) > 0.5f) {
                float ratio = contentWidth / assigned;
                for (int c = 0; c < colCount; c++) {
                    widths[c] *= ratio;
                }
            }
            return widths;
        }

        void writeFooters() throws IOException {
            int totalPages = document.getNumberOfPages();
            String sealLabel = (metadata != null && metadata.classification() != null && !metadata.classification().isBlank())
                    ? "DTS 受治理报表导出 · 密级: " + metadata.classification().trim()
                    : "DTS 受治理报表导出";
            for (int i = 0; i < totalPages; i++) {
                PDPage page = document.getPage(i);
                PDRectangle box = page.getMediaBox();
                try (PDPageContentStream footer = new PDPageContentStream(
                        document,
                        page,
                        PDPageContentStream.AppendMode.APPEND,
                        true,
                        true)) {
                    footer.setStrokingColor(COLOR_BORDER);
                    footer.setLineWidth(0.5f);
                    footer.moveTo(PAGE_MARGIN, PAGE_MARGIN + 12f);
                    footer.lineTo(box.getWidth() - PAGE_MARGIN, PAGE_MARGIN + 12f);
                    footer.stroke();

                    String leftText = encodeSafe(sealLabel);
                    drawTextRuns(footer, leftText, PAGE_MARGIN, PAGE_MARGIN, FOOTER_FONT_SIZE, COLOR_MUTED);

                    String pageText = encodeSafe("第 " + (i + 1) + " / " + totalPages + " 页");
                    float pageTextWidth = safeStringWidth(pageText, FOOTER_FONT_SIZE);
                    drawTextRuns(footer, pageText, box.getWidth() - PAGE_MARGIN - pageTextWidth, PAGE_MARGIN, FOOTER_FONT_SIZE, COLOR_MUTED);
                }
            }
        }

        private void drawTextLine(String text, float x, float y, float fontSize, Color color) throws IOException {
            String safe = encodeSafe(text);
            if (safe.isEmpty()) {
                return;
            }
            drawTextRuns(stream, safe, x, y, fontSize, color);
        }

        private void drawTextRuns(
                PDPageContentStream targetStream,
                String text,
                float x,
                float y,
                float fontSize,
                Color color) throws IOException {
            if (text == null || text.isEmpty()) {
                return;
            }
            targetStream.setNonStrokingColor(color);
            targetStream.beginText();
            targetStream.newLineAtOffset(x, y);
            PDFont currentFont = null;
            StringBuilder run = new StringBuilder();
            int i = 0;
            while (i < text.length()) {
                int cp = text.codePointAt(i);
                int charCount = Character.charCount(cp);
                String piece = new String(Character.toChars(cp));
                PDFont chosen = pickFontFor(piece);
                if (chosen != null) {
                    if (currentFont != null && chosen != currentFont && !run.isEmpty()) {
                        targetStream.setFont(currentFont, fontSize);
                        targetStream.showText(run.toString());
                        run.setLength(0);
                    }
                    currentFont = chosen;
                    run.append(piece);
                }
                i += charCount;
            }
            if (currentFont != null && !run.isEmpty()) {
                targetStream.setFont(currentFont, fontSize);
                targetStream.showText(run.toString());
            }
            targetStream.endText();
        }

        private List<String> wrapText(String rawText, float fontSize, float maxWidth) {
            List<String> result = new ArrayList<>();
            if (rawText == null || rawText.isEmpty()) {
                result.add("");
                return result;
            }
            String safeMax = encodeSafe(rawText);
            String[] paragraphs = safeMax.split("\\n", -1);
            for (String paragraph : paragraphs) {
                if (paragraph.isEmpty()) {
                    result.add("");
                    continue;
                }
                StringBuilder line = new StringBuilder();
                for (int i = 0; i < paragraph.length(); i++) {
                    char ch = paragraph.charAt(i);
                    String candidate = line.toString() + ch;
                    if (!line.isEmpty() && safeStringWidth(candidate, fontSize) > maxWidth) {
                        result.add(line.toString());
                        line.setLength(0);
                    }
                    line.append(ch);
                }
                if (!line.isEmpty()) {
                    result.add(line.toString());
                }
            }
            return result.isEmpty() ? List.of("") : result;
        }

        private float safeStringWidth(String text, float fontSize) {
            if (text == null || text.isEmpty()) {
                return 0f;
            }
            float total = 0f;
            PDFont currentFont = null;
            StringBuilder run = new StringBuilder();
            int i = 0;
            while (i < text.length()) {
                int cp = text.codePointAt(i);
                int charCount = Character.charCount(cp);
                String piece = new String(Character.toChars(cp));
                PDFont chosen = pickFontFor(piece);
                if (chosen != null) {
                    if (currentFont != null && chosen != currentFont && !run.isEmpty()) {
                        total += measureRunWidth(currentFont, run.toString(), fontSize);
                        run.setLength(0);
                    }
                    currentFont = chosen;
                    run.append(piece);
                }
                i += charCount;
            }
            if (currentFont != null && !run.isEmpty()) {
                total += measureRunWidth(currentFont, run.toString(), fontSize);
            }
            return total;
        }

        private float measureRunWidth(PDFont runFont, String runText, float fontSize) {
            try {
                return runFont.getStringWidth(runText) / 1000f * fontSize;
            } catch (Exception ex) {
                return runText.length() * fontSize * 0.6f;
            }
        }

        private String encodeSafe(String text) {
            if (text == null || text.isEmpty()) {
                return "";
            }
            StringBuilder out = new StringBuilder(text.length());
            int i = 0;
            while (i < text.length()) {
                int cp = text.codePointAt(i);
                int charCount = Character.charCount(cp);
                if (cp == '\n') {
                    out.append('\n');
                } else if (cp >= 0x20 && cp != 0x7F) {
                    String piece = new String(Character.toChars(cp));
                    if (pickFontFor(piece) != null) {
                        out.append(piece);
                    } else if (pickFontFor("?") != null) {
                        out.append('?');
                    }
                }
                i += charCount;
            }
            return out.toString();
        }

        private PDFont pickFontFor(String piece) {
            if (isEncodableWith(font, piece)) {
                return font;
            }
            if (fallbackFont != null && fallbackFont != font && isEncodableWith(fallbackFont, piece)) {
                return fallbackFont;
            }
            return null;
        }

        private boolean isEncodableWith(PDFont candidate, String piece) {
            try {
                candidate.encode(piece);
                return true;
            } catch (Exception ex) {
                return false;
            }
        }
    }
}

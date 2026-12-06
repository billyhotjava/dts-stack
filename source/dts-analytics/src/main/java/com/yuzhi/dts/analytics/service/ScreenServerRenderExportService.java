package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.BasicStroke;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.font.TextMeasurer;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.AttributedString;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ScreenServerRenderExportService {

    private static final DateTimeFormatter DATETIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final Pattern DATA_IMAGE_URI_PATTERN =
            Pattern.compile("^data:image/(png|jpeg|jpg|gif|webp|bmp);base64,([A-Za-z0-9+/=\\s]+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAFE_IMAGE_FILENAME_PATTERN =
            Pattern.compile("^[A-Za-z0-9._-]+\\.(png|jpg|jpeg|gif|webp|bmp)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAFE_GEOJSON_FILENAME_PATTERN =
            Pattern.compile("^(china|world|[0-9]{6})\\.json$", Pattern.CASE_INSENSITIVE);
    private static final int MAX_DECODED_IMAGE_BYTES = 20 * 1024 * 1024;
    private static final Set<String> ALLOWLISTED_IMAGE_PREFIXES = Set.of(
            "/api/infra/screen-images/",
            "/infra/screen-images/",
            "screen-images/"
    );
    private static final List<Path> DEFAULT_GEOJSON_DIRS = List.of(
            Path.of("/opt/dts/assets/geojson"),
            Path.of("assets/geojson"),
            Path.of("public/assets/geojson"),
            Path.of("source/dts-platform-webapp/public/assets/geojson")
    );
    private static final Map<String, String> CHINESE_REGION_TO_FILENAME = Map.ofEntries(
            Map.entry("中国", "china.json"),
            Map.entry("全国", "china.json"),
            Map.entry("中华人民共和国", "china.json"),
            Map.entry("世界", "world.json"),
            Map.entry("全球", "world.json"),
            Map.entry("北京", "110000.json"),
            Map.entry("北京市", "110000.json"),
            Map.entry("天津", "120000.json"),
            Map.entry("天津市", "120000.json"),
            Map.entry("河北", "130000.json"),
            Map.entry("河北省", "130000.json"),
            Map.entry("山西", "140000.json"),
            Map.entry("山西省", "140000.json"),
            Map.entry("内蒙古", "150000.json"),
            Map.entry("内蒙古自治区", "150000.json"),
            Map.entry("辽宁", "210000.json"),
            Map.entry("辽宁省", "210000.json"),
            Map.entry("吉林", "220000.json"),
            Map.entry("吉林省", "220000.json"),
            Map.entry("黑龙江", "230000.json"),
            Map.entry("黑龙江省", "230000.json"),
            Map.entry("上海", "310000.json"),
            Map.entry("上海市", "310000.json"),
            Map.entry("江苏", "320000.json"),
            Map.entry("江苏省", "320000.json"),
            Map.entry("浙江", "330000.json"),
            Map.entry("浙江省", "330000.json"),
            Map.entry("安徽", "340000.json"),
            Map.entry("安徽省", "340000.json"),
            Map.entry("福建", "350000.json"),
            Map.entry("福建省", "350000.json"),
            Map.entry("江西", "360000.json"),
            Map.entry("江西省", "360000.json"),
            Map.entry("山东", "370000.json"),
            Map.entry("山东省", "370000.json"),
            Map.entry("河南", "410000.json"),
            Map.entry("河南省", "410000.json"),
            Map.entry("湖北", "420000.json"),
            Map.entry("湖北省", "420000.json"),
            Map.entry("湖南", "430000.json"),
            Map.entry("湖南省", "430000.json"),
            Map.entry("广东", "440000.json"),
            Map.entry("广东省", "440000.json"),
            Map.entry("广西", "450000.json"),
            Map.entry("广西壮族自治区", "450000.json"),
            Map.entry("海南", "460000.json"),
            Map.entry("海南省", "460000.json"),
            Map.entry("重庆", "500000.json"),
            Map.entry("重庆市", "500000.json"),
            Map.entry("四川", "510000.json"),
            Map.entry("四川省", "510000.json"),
            Map.entry("贵州", "520000.json"),
            Map.entry("贵州省", "520000.json"),
            Map.entry("云南", "530000.json"),
            Map.entry("云南省", "530000.json"),
            Map.entry("西藏", "540000.json"),
            Map.entry("西藏自治区", "540000.json"),
            Map.entry("陕西", "610000.json"),
            Map.entry("陕西省", "610000.json"),
            Map.entry("甘肃", "620000.json"),
            Map.entry("甘肃省", "620000.json"),
            Map.entry("青海", "630000.json"),
            Map.entry("青海省", "630000.json"),
            Map.entry("宁夏", "640000.json"),
            Map.entry("宁夏回族自治区", "640000.json"),
            Map.entry("新疆", "650000.json"),
            Map.entry("新疆维吾尔自治区", "650000.json"),
            Map.entry("台湾", "710000.json"),
            Map.entry("台湾省", "710000.json"),
            Map.entry("香港", "810000.json"),
            Map.entry("香港特别行政区", "810000.json"),
            Map.entry("澳门", "820000.json"),
            Map.entry("澳门特别行政区", "820000.json")
    );

    static {
        System.setProperty("java.awt.headless", "true");
    }

    private static final Font BUNDLED_EXPORT_FONT = loadBundledExportFont();

    private final ObjectMapper objectMapper;
    private final Path screenImagesDir;
    private final Path configuredGeoJsonDir;
    private final String platformBaseUrl;
    private final HttpClient httpClient;

    public ScreenServerRenderExportService() {
        this(Path.of("/opt/dts/upload/screen-images"), null, null);
    }

    public ScreenServerRenderExportService(Path screenImagesDir, Path configuredGeoJsonDir) {
        this(screenImagesDir, configuredGeoJsonDir, null);
    }

    public ScreenServerRenderExportService(Path screenImagesDir, Path configuredGeoJsonDir, String platformBaseUrl) {
        this.objectMapper = new ObjectMapper();
        this.screenImagesDir = screenImagesDir == null ? Path.of("/opt/dts/upload/screen-images") : screenImagesDir;
        this.configuredGeoJsonDir = configuredGeoJsonDir;
        this.platformBaseUrl = normalizePlatformBaseUrl(platformBaseUrl);
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(2))
                .build();
    }

    @Autowired
    public ScreenServerRenderExportService(
            @Value("${dts.screen-images.storage-dir:/opt/dts/upload/screen-images}") String screenImagesDir,
            @Value("${dts.analytics.screen-export.geojson-dir:}") String configuredGeoJsonDir,
            @Value("${dts.analytics.outbound.platform.base-url:${dts.analytics.platform.base-url:${DTS_PLATFORM_BASE_URL:http://dts-platform:8081}}}") String platformBaseUrl) {
        this(
                screenImagesDir == null || screenImagesDir.isBlank()
                        ? Path.of("/opt/dts/upload/screen-images")
                        : Path.of(screenImagesDir.trim()),
                configuredGeoJsonDir == null || configuredGeoJsonDir.isBlank()
                        ? null
                        : Path.of(configuredGeoJsonDir.trim()),
                platformBaseUrl);
    }

    public byte[] renderPng(
            JsonNode screenSpec, boolean watermarkEnabled, String watermarkText, double pixelRatio,
            String classificationSeal) throws IOException {
        RenderContext context = resolveContext(screenSpec);
        BufferedImage image = renderToImage(context, watermarkEnabled, watermarkText, pixelRatio, classificationSeal);
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }

    public byte[] renderPdf(
            JsonNode screenSpec, boolean watermarkEnabled, String watermarkText, double pixelRatio,
            String classificationSeal) throws IOException {
        RenderContext context = resolveContext(screenSpec);
        BufferedImage image = renderToImage(context, watermarkEnabled, watermarkText, pixelRatio, classificationSeal);
        return wrapImageAsPdf(image, context.width, context.height);
    }

    /**
     * Render a frontend canvas snapshot (PNG/JPEG data URL) with server-side security watermark
     * and classification seal baked into the PNG output.
     */
    public byte[] renderFromSnapshotPng(
            String snapshotDataUrl,
            int fallbackWidth,
            int fallbackHeight,
            boolean watermarkEnabled,
            String watermarkText,
            String classificationSeal) throws IOException {
        BufferedImage composited = composeSnapshotImage(
                snapshotDataUrl,
                fallbackWidth,
                fallbackHeight,
                watermarkEnabled,
                watermarkText,
                classificationSeal);
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(composited, "png", output);
            return output.toByteArray();
        }
    }

    /**
     * Render a frontend canvas snapshot (PNG/JPEG data URL) with server-side security watermark
     * and classification seal cleanly embedded into a PDF page.
     */
    public byte[] renderFromSnapshotPdf(
            String snapshotDataUrl,
            int fallbackWidth,
            int fallbackHeight,
            boolean watermarkEnabled,
            String watermarkText,
            String classificationSeal) throws IOException {
        BufferedImage composited = composeSnapshotImage(
                snapshotDataUrl,
                fallbackWidth,
                fallbackHeight,
                watermarkEnabled,
                watermarkText,
                classificationSeal);
        int pageWidth = clamp(composited.getWidth(), 320, 7680);
        int pageHeight = clamp(composited.getHeight(), 200, 4320);
        return wrapImageAsPdf(composited, pageWidth, pageHeight);
    }

    private byte[] wrapImageAsPdf(BufferedImage image, float pageWidth, float pageHeight) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(new PDRectangle(pageWidth, pageHeight));
            document.addPage(page);
            PDImageXObject pageImage = LosslessFactory.createFromImage(document, image);
            try (var stream = new org.apache.pdfbox.pdmodel.PDPageContentStream(document, page)) {
                stream.drawImage(pageImage, 0, 0, pageWidth, pageHeight);
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private BufferedImage composeSnapshotImage(
            String snapshotDataUrl,
            int fallbackWidth,
            int fallbackHeight,
            boolean watermarkEnabled,
            String watermarkText,
            String classificationSeal) {
        BufferedImage decoded = decodeDataUriImage(snapshotDataUrl);
        if (decoded == null) {
            throw new IllegalArgumentException("Invalid or unreadable snapshotDataUrl");
        }
        int width = decoded.getWidth() > 0 ? decoded.getWidth() : clamp(fallbackWidth, 640, 7680);
        int height = decoded.getHeight() > 0 ? decoded.getHeight() : clamp(fallbackHeight, 360, 4320);
        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = canvas.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(decoded, 0, 0, width, height, null);

            boolean darkCanvas = estimateDarkImage(decoded);
            RenderContext pseudoContext = new RenderContext(
                    width,
                    height,
                    "",
                    darkCanvas ? new Color(13, 27, 42) : Color.WHITE,
                    null,
                    darkCanvas,
                    null);
            if (watermarkEnabled && watermarkText != null && !watermarkText.isBlank()) {
                paintWatermark(pseudoContext, graphics, watermarkText.trim());
            }
            String seal = trimToNull(classificationSeal);
            if (seal != null) {
                paintClassificationSealBadge(graphics, width, height, seal);
            }
        } finally {
            graphics.dispose();
        }
        return canvas;
    }

    private void paintClassificationSealBadge(Graphics2D graphics, int width, int height, String sealText) {
        int fontSize = clamp(Math.round(Math.min(width, height) * 0.014f), 11, 18);
        AttributedString label = exportText(sealText, new Font(Font.SANS_SERIF, Font.BOLD, fontSize));
        TextLayout layout = new TextLayout(label.getIterator(), graphics.getFontRenderContext());
        int padX = 12;
        int padY = 6;
        int badgeW = Math.min(width - 24, (int) Math.ceil(layout.getAdvance()) + padX * 2);
        int badgeH = (int) Math.ceil(layout.getAscent() + layout.getDescent() + layout.getLeading()) + padY * 2;
        int bx = Math.max(12, width - badgeW - 16);
        int by = Math.max(12, height - badgeH - 16);

        graphics.setComposite(AlphaComposite.SrcOver.derive(0.84f));
        graphics.setColor(new Color(15, 23, 42));
        graphics.fill(new RoundRectangle2D.Double(bx, by, badgeW, badgeH, 8, 8));
        graphics.setComposite(AlphaComposite.SrcOver);
        graphics.setColor(new Color(56, 189, 248, 210));
        graphics.setStroke(new BasicStroke(1.2f));
        graphics.draw(new RoundRectangle2D.Double(bx, by, badgeW, badgeH, 8, 8));
        graphics.setColor(new Color(241, 245, 249));
        Graphics2D textGraphics = (Graphics2D) graphics.create();
        try {
            textGraphics.translate(bx + padX, by + padY + layout.getAscent());
            if (layout.getAdvance() > badgeW - padX * 2) {
                textGraphics.scale(Math.max(1, badgeW - padX * 2) / layout.getAdvance(), 1);
            }
            layout.draw(textGraphics, 0, 0);
        } finally {
            textGraphics.dispose();
        }
    }

    private static Font loadBundledExportFont() {
        try (InputStream font = ScreenServerRenderExportService.class.getResourceAsStream(ReportPdfRenderer.BUNDLED_CJK_FONT_RESOURCE)) {
            if (font == null) {
                throw new IllegalStateException("Bundled screen export font is missing");
            }
            return Font.createFont(Font.TRUETYPE_FONT, font);
        } catch (IOException | FontFormatException ex) {
            throw new IllegalStateException("Bundled screen export font could not be loaded", ex);
        }
    }

    private static AttributedString exportText(String text, Font baseFont) {
        Font cjkFont = BUNDLED_EXPORT_FONT.deriveFont(baseFont.getStyle(), baseFont.getSize2D());
        AttributedString label = new AttributedString(text);
        label.addAttribute(TextAttribute.FONT, baseFont);
        for (int index = 0; index < text.length();) {
            int codePoint = text.codePointAt(index);
            int end = index + Character.charCount(codePoint);
            if (codePoint > 0x7f && cjkFont.canDisplay(codePoint)) {
                label.addAttribute(TextAttribute.FONT, cjkFont, index, end);
            }
            index = end;
        }
        return label;
    }

    private boolean estimateDarkImage(BufferedImage img) {
        if (img == null || img.getWidth() <= 0 || img.getHeight() <= 0) {
            return true;
        }
        int stepX = Math.max(1, img.getWidth() / 12);
        int stepY = Math.max(1, img.getHeight() / 12);
        long sum = 0;
        long count = 0;
        for (int y = 0; y < img.getHeight(); y += stepY) {
            for (int x = 0; x < img.getWidth(); x += stepX) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xff;
                int g = (rgb >> 8) & 0xff;
                int b = rgb & 0xff;
                sum += (r + g + b) / 3;
                count++;
            }
        }
        return count == 0 || (sum / count) < 140;
    }

    private BufferedImage renderToImage(
            RenderContext context, boolean watermarkEnabled, String watermarkText, double pixelRatioRaw,
            String classificationSeal) {
        double pixelRatio = normalizePixelRatio(pixelRatioRaw);
        int renderWidth = clamp((int) Math.round(context.width * pixelRatio), 640, 16384);
        int renderHeight = clamp((int) Math.round(context.height * pixelRatio), 360, 16384);
        BufferedImage image = new BufferedImage(renderWidth, renderHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.scale(pixelRatio, pixelRatio);
            graphics.setColor(context.backgroundColor);
            graphics.fillRect(0, 0, context.width, context.height);
            if (context.backgroundImage != null) {
                drawFittedImage(graphics, context.backgroundImage, 0, 0, context.width, context.height, "cover", false);
            }

            paintHeader(context, graphics);
            paintComponents(context, graphics);
            if (watermarkEnabled && watermarkText != null && !watermarkText.isBlank()) {
                paintWatermark(context, graphics, watermarkText.trim());
            }
            String seal = trimToNull(classificationSeal);
            if (seal != null) {
                paintClassificationSealBadge(graphics, context.width, context.height, seal);
            }
        } finally {
            graphics.dispose();
        }
        return image;
    }

    private double normalizePixelRatio(double raw) {
        if (Double.isNaN(raw) || Double.isInfinite(raw)) {
            return 1.0d;
        }
        if (raw < 1.0d) {
            return 1.0d;
        }
        return Math.min(raw, 3.0d);
    }

    private void paintHeader(RenderContext context, Graphics2D graphics) {
        graphics.setComposite(AlphaComposite.SrcOver.derive(0.9f));
        graphics.setColor(context.darkTheme ? new Color(15, 23, 42, 210) : new Color(255, 255, 255, 210));
        graphics.fill(new RoundRectangle2D.Double(24, 20, Math.max(320, context.width - 48), 64, 16, 16));
        graphics.setComposite(AlphaComposite.SrcOver);
        graphics.setColor(context.darkTheme ? new Color(226, 232, 240) : new Color(31, 41, 55));
        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 28));
        drawTruncatedText(graphics, context.name, 44, 62, context.width - 120);
    }

    private void paintComponents(RenderContext context, Graphics2D graphics) {
        List<JsonNode> components = new ArrayList<>();
        if (context.components != null && context.components.isArray()) {
            for (JsonNode component : context.components) {
                if (component != null && component.isObject()) {
                    components.add(component);
                }
            }
        }
        components.sort(Comparator.comparingInt(item -> item.path("zIndex").asInt(0)));

        for (JsonNode component : components) {
            if (component == null || !component.isObject()) {
                continue;
            }
            if (component.path("visible").isBoolean() && !component.path("visible").asBoolean(true)) {
                continue;
            }
            int x = clamp(component.path("x").asInt(0), 0, context.width);
            int y = clamp(component.path("y").asInt(0), 0, context.height);
            int width = clamp(component.path("width").asInt(200), 120, context.width);
            int height = clamp(component.path("height").asInt(120), 60, context.height);
            if (x >= context.width || y >= context.height) {
                continue;
            }
            int drawWidth = Math.min(width, context.width - x - 1);
            int drawHeight = Math.min(height, context.height - y - 1);
            if (drawWidth <= 8 || drawHeight <= 8) {
                continue;
            }

            String type = component.path("type").asText("component");
            JsonNode config = component.path("config");
            Color fill = resolveComponentColor(type, context.darkTheme);
            Color border = context.darkTheme ? new Color(148, 163, 184, 180) : new Color(100, 116, 139, 180);
            Color titleColor = context.darkTheme ? new Color(226, 232, 240) : new Color(31, 41, 55);

            graphics.setComposite(AlphaComposite.SrcOver.derive(0.95f));
            graphics.setColor(fill);
            graphics.fill(new RoundRectangle2D.Double(x, y, drawWidth, drawHeight, 12, 12));
            graphics.setComposite(AlphaComposite.SrcOver);
            graphics.setColor(border);
            graphics.draw(new RoundRectangle2D.Double(x, y, drawWidth, drawHeight, 12, 12));

            graphics.setColor(titleColor);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
            String componentName = resolveComponentTitle(component, config, type);
            drawTruncatedText(graphics, componentName, x + 12, y + 22, drawWidth - 24);
            paintComponentBody(
                    context,
                    graphics,
                    type,
                    config,
                    x + 10,
                    y + 30,
                    Math.max(40, drawWidth - 20),
                    Math.max(24, drawHeight - 40));
        }
    }

    private String resolveComponentTitle(JsonNode component, JsonNode config, String type) {
        String fromConfig = trimToNull(config.path("title").asText(null));
        if (fromConfig != null) {
            return fromConfig;
        }
        String fallback = trimToNull(component.path("name").asText(null));
        if (fallback != null) {
            return fallback;
        }
        return type == null ? "component" : type;
    }

    private void paintComponentBody(
            RenderContext context,
            Graphics2D graphics,
            String type,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        if (width <= 24 || height <= 18) {
            return;
        }
        String key = type == null ? "" : type.toLowerCase(Locale.ROOT);
        if ("line-chart".equals(key) || "bar-chart".equals(key) || "scatter-chart".equals(key)) {
            paintCartesianChart(context, graphics, key, config, x, y, width, height);
            return;
        }
        if ("radar-chart".equals(key)) {
            paintRadarChart(context, graphics, config, x, y, width, height);
            return;
        }
        if ("gauge-chart".equals(key)) {
            paintGaugeChart(context, graphics, config, x, y, width, height);
            return;
        }
        if ("pie-chart".equals(key) || "funnel-chart".equals(key)) {
            paintPieChart(context, graphics, config, x, y, width, height);
            return;
        }
        if ("number-card".equals(key)) {
            paintNumberCard(context, graphics, config, x, y, width, height);
            return;
        }
        if ("table".equals(key) || "scroll-board".equals(key)) {
            paintTable(context, graphics, config, x, y, width, height);
            return;
        }
        if ("scroll-ranking".equals(key)) {
            paintRankingBoard(context, graphics, config, x, y, width, height);
            return;
        }
        if ("progress-bar".equals(key) || "percent-pond".equals(key) || "water-level".equals(key)) {
            paintProgressLike(context, graphics, key, config, x, y, width, height);
            return;
        }
        if ("digital-flop".equals(key)) {
            paintDigitalFlop(context, graphics, config, x, y, width, height);
            return;
        }
        if ("filter-input".equals(key) || "filter-select".equals(key) || "filter-date-range".equals(key)) {
            paintFilterControl(context, graphics, key, config, x, y, width, height);
            return;
        }
        if ("image".equals(key)) {
            paintImageComponent(context, graphics, config, x, y, width, height);
            return;
        }
        if ("video".equals(key)) {
            paintVideoComponent(context, graphics, config, x, y, width, height);
            return;
        }
        if ("iframe".equals(key)) {
            paintMediaPlaceholder(context, graphics, key, config, x, y, width, height);
            return;
        }
        if ("border-box".equals(key) || "decoration".equals(key) || "container".equals(key) || "shape".equals(key)) {
            paintStructuralComponent(context, graphics, key, config, x, y, width, height);
            return;
        }
        if ("flyline-chart".equals(key)) {
            paintFlyline(context, graphics, config, x, y, width, height);
            return;
        }
        if ("title".equals(key) || "markdown-text".equals(key) || "marquee".equals(key) || "datetime".equals(key)
                || "countdown".equals(key) || "carousel".equals(key) || "tab-switcher".equals(key)) {
            paintTextualComponent(context, graphics, key, config, x, y, width, height);
            return;
        }
        if ("map-chart".equals(key)) {
            paintMapChart(context, graphics, config, x, y, width, height);
            return;
        }
        paintComponentTypeHint(context, graphics, type, x, y, width, height);
    }

    private void paintCartesianChart(
            RenderContext context,
            Graphics2D graphics,
            String type,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        int left = x + 34;
        int top = y + 8;
        int right = x + width - 10;
        int bottom = y + height - 24;
        if (right - left < 40 || bottom - top < 30) {
            paintComponentTypeHint(context, graphics, type, x, y, width, height);
            return;
        }

        List<SeriesData> seriesList = resolveSeriesData(config);
        if (seriesList.isEmpty()) {
            paintComponentTypeHint(context, graphics, type, x, y, width, height);
            return;
        }
        int maxPoints = seriesList.stream().mapToInt(item -> item.values().size()).max().orElse(0);
        if (maxPoints <= 0) {
            paintComponentTypeHint(context, graphics, type, x, y, width, height);
            return;
        }

        List<String> categories = toStringList(config.path("xAxisData"), maxPoints);
        if (categories.isEmpty()) {
            categories = new ArrayList<>();
            for (int i = 0; i < maxPoints; i++) {
                categories.add(String.valueOf(i + 1));
            }
        }

        double maxValue = 0d;
        for (SeriesData series : seriesList) {
            for (Double value : series.values()) {
                maxValue = Math.max(maxValue, value == null ? 0d : value);
            }
        }
        if (maxValue <= 0d) {
            maxValue = 1d;
        }

        Color axisColor = context.darkTheme ? new Color(148, 163, 184, 220) : new Color(100, 116, 139, 220);
        Color labelColor = context.darkTheme ? new Color(191, 219, 254, 235) : new Color(71, 85, 105, 235);
        graphics.setColor(axisColor);
        graphics.setStroke(new BasicStroke(1.2f));
        graphics.drawLine(left, top, left, bottom);
        graphics.drawLine(left, bottom, right, bottom);

        int pointCount = Math.min(categories.size(), maxPoints);
        if (pointCount <= 0) {
            return;
        }
        int plotWidth = Math.max(1, right - left - 6);
        int plotHeight = Math.max(1, bottom - top - 4);
        double step = pointCount <= 1 ? plotWidth : (double) plotWidth / (pointCount - 1);

        if ("bar-chart".equals(type)) {
            int seriesCount = Math.max(1, seriesList.size());
            double groupWidth = pointCount <= 0 ? 0d : (double) plotWidth / pointCount;
            double barWidth = Math.max(3d, Math.min(22d, groupWidth / (seriesCount + 0.8d)));
            for (int i = 0; i < pointCount; i++) {
                double groupStart = left + i * groupWidth + Math.max(1d, (groupWidth - barWidth * seriesCount) / 2d);
                for (int s = 0; s < seriesList.size(); s++) {
                    List<Double> values = seriesList.get(s).values();
                    double value = i < values.size() ? Math.max(0d, values.get(i)) : 0d;
                    int barHeight = (int) Math.round((value / maxValue) * plotHeight);
                    int barX = (int) Math.round(groupStart + s * barWidth);
                    int barY = bottom - barHeight;
                    graphics.setColor(resolveSeriesColor(s, context.darkTheme));
                    graphics.fill(new RoundRectangle2D.Double(barX, barY, barWidth - 1d, barHeight, 4, 4));
                }
            }
        } else if ("scatter-chart".equals(type)) {
            for (int s = 0; s < seriesList.size(); s++) {
                graphics.setColor(resolveSeriesColor(s, context.darkTheme));
                List<Double> values = seriesList.get(s).values();
                for (int i = 0; i < Math.min(pointCount, values.size()); i++) {
                    double value = Math.max(0d, values.get(i));
                    int cx = (int) Math.round(left + i * step);
                    int cy = bottom - (int) Math.round((value / maxValue) * plotHeight);
                    graphics.fill(new Ellipse2D.Double(cx - 3, cy - 3, 6, 6));
                }
            }
        } else {
            for (int s = 0; s < seriesList.size(); s++) {
                graphics.setColor(resolveSeriesColor(s, context.darkTheme));
                graphics.setStroke(new BasicStroke(2.0f));
                List<Double> values = seriesList.get(s).values();
                Path2D path = new Path2D.Double();
                boolean started = false;
                for (int i = 0; i < Math.min(pointCount, values.size()); i++) {
                    double value = Math.max(0d, values.get(i));
                    double px = left + i * step;
                    double py = bottom - (value / maxValue) * plotHeight;
                    if (!started) {
                        path.moveTo(px, py);
                        started = true;
                    } else {
                        path.lineTo(px, py);
                    }
                    graphics.fill(new Ellipse2D.Double(px - 2.5d, py - 2.5d, 5d, 5d));
                }
                if (started) {
                    graphics.draw(path);
                }
            }
        }

        graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        graphics.setColor(labelColor);
        int labelStride = Math.max(1, pointCount / 6);
        for (int i = 0; i < pointCount; i += labelStride) {
            String label = categories.get(i);
            int px = (int) Math.round(left + i * step);
            drawTruncatedText(graphics, label, px - 16, bottom + 14, 34);
        }
        if ((pointCount - 1) % labelStride != 0) {
            int last = pointCount - 1;
            String label = categories.get(last);
            int px = (int) Math.round(left + last * step);
            drawTruncatedText(graphics, label, px - 18, bottom + 14, 36);
        }
    }

    private void paintPieChart(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        List<NamedValue> entries = toNamedValues(config.path("data"), 8);
        if (entries.isEmpty()) {
            paintComponentTypeHint(context, graphics, "pie-chart", x, y, width, height);
            return;
        }
        double total = entries.stream().mapToDouble(NamedValue::value).sum();
        if (total <= 0d) {
            total = 1d;
        }

        int diameter = Math.min(Math.max(30, height - 16), Math.max(30, width / 2));
        int pieX = x + 6;
        int pieY = y + Math.max(2, (height - diameter) / 2);
        double start = 90d;
        for (int i = 0; i < entries.size(); i++) {
            NamedValue item = entries.get(i);
            double extent = -360d * (item.value() / total);
            graphics.setColor(resolveSeriesColor(i, context.darkTheme));
            graphics.fill(new Arc2D.Double(pieX, pieY, diameter, diameter, start, extent, Arc2D.PIE));
            start += extent;
        }

        int donut = Math.max(20, (int) Math.round(diameter * 0.46d));
        int donutOffset = (diameter - donut) / 2;
        graphics.setColor(context.darkTheme ? new Color(17, 24, 39, 230) : new Color(255, 255, 255, 220));
        graphics.fill(new Ellipse2D.Double(pieX + donutOffset, pieY + donutOffset, donut, donut));

        int legendX = pieX + diameter + 12;
        int legendY = y + 12;
        graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        graphics.setColor(context.darkTheme ? new Color(226, 232, 240) : new Color(51, 65, 85));
        for (int i = 0; i < entries.size(); i++) {
            NamedValue item = entries.get(i);
            int rowY = legendY + i * 18;
            if (rowY > y + height - 6) {
                break;
            }
            graphics.setColor(resolveSeriesColor(i, context.darkTheme));
            graphics.fill(new RoundRectangle2D.Double(legendX, rowY - 8, 8, 8, 2, 2));
            graphics.setColor(context.darkTheme ? new Color(226, 232, 240) : new Color(51, 65, 85));
            String text = item.name() + " " + Math.round(item.value());
            drawTruncatedText(graphics, text, legendX + 12, rowY, Math.max(16, x + width - legendX - 12));
        }
    }

    private void paintNumberCard(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        String title = trimToNull(config.path("title").asText(null));
        String prefix = config.path("prefix").asText("");
        String suffix = config.path("suffix").asText("");
        int precision = clamp(config.path("precision").asInt(0), 0, 4);
        String valueText;
        if (config.path("value").isNumber()) {
            valueText = formatNumber(config.path("value").asDouble(0d), precision);
        } else {
            valueText = config.path("value").asText("--");
        }

        Color textColor = context.darkTheme ? new Color(248, 250, 252) : new Color(30, 41, 59);
        graphics.setColor(textColor);
        graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        if (title != null) {
            drawCenteredText(graphics, title, x, y + 18, width);
        }
        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(16, Math.min(32, height / 3))));
        drawCenteredText(graphics, prefix + valueText + suffix, x, y + Math.max(30, height / 2), width);
    }

    private void paintTable(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        List<String> headers = toStringList(config.path("header"), 12);
        List<List<String>> rows = toTableRows(config.path("data"), 40, 12);
        if (headers.isEmpty()) {
            int maxColumns = rows.stream().mapToInt(List::size).max().orElse(3);
            for (int i = 0; i < Math.max(1, maxColumns); i++) {
                headers.add("列" + (i + 1));
            }
        }
        int columnCount = Math.max(1, headers.size());
        int headerHeight = 22;
        int rowHeight = 20;
        int maxRows = Math.max(1, (height - headerHeight - 6) / rowHeight);
        int displayRows = Math.min(maxRows, rows.size());
        int colWidth = Math.max(24, width / columnCount);

        Color headerBg = context.darkTheme ? new Color(30, 41, 59, 220) : new Color(203, 213, 225, 220);
        Color gridColor = context.darkTheme ? new Color(148, 163, 184, 120) : new Color(100, 116, 139, 100);
        Color textColor = context.darkTheme ? new Color(226, 232, 240) : new Color(51, 65, 85);
        Color evenBg = context.darkTheme ? new Color(15, 23, 42, 150) : new Color(255, 255, 255, 150);
        Color oddBg = context.darkTheme ? new Color(30, 41, 59, 130) : new Color(241, 245, 249, 160);

        graphics.setColor(headerBg);
        graphics.fill(new RoundRectangle2D.Double(x, y, width, headerHeight, 6, 6));
        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 11));
        graphics.setColor(textColor);
        for (int c = 0; c < columnCount; c++) {
            int cellX = x + c * colWidth;
            drawTruncatedText(graphics, headers.get(c), cellX + 6, y + 15, colWidth - 10);
        }

        graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        for (int r = 0; r < displayRows; r++) {
            int rowY = y + headerHeight + r * rowHeight;
            graphics.setColor(r % 2 == 0 ? evenBg : oddBg);
            graphics.fill(new RoundRectangle2D.Double(x, rowY, width, rowHeight, 0, 0));
            List<String> row = rows.get(r);
            graphics.setColor(textColor);
            for (int c = 0; c < columnCount; c++) {
                int cellX = x + c * colWidth;
                String value = c < row.size() ? row.get(c) : "";
                drawTruncatedText(graphics, value, cellX + 6, rowY + 14, colWidth - 10);
            }
        }

        graphics.setColor(gridColor);
        for (int c = 1; c < columnCount; c++) {
            int lineX = x + c * colWidth;
            graphics.drawLine(lineX, y, lineX, y + headerHeight + displayRows * rowHeight);
        }
        for (int r = 0; r <= displayRows; r++) {
            int lineY = y + headerHeight + r * rowHeight;
            graphics.drawLine(x, lineY, x + width, lineY);
        }
    }

    private void paintTextualComponent(
            RenderContext context,
            Graphics2D graphics,
            String type,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        Color textColor = context.darkTheme ? new Color(241, 245, 249) : new Color(30, 41, 59);
        graphics.setColor(textColor);
        graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        if ("title".equals(type)) {
            String text = trimToNull(config.path("text").asText(null));
            drawCenteredText(graphics, text == null ? "标题" : text, x, y + Math.max(20, height / 2), width);
            return;
        }
        if ("datetime".equals(type)) {
            drawCenteredText(graphics, DATETIME_FORMATTER.format(Instant.now()), x, y + Math.max(18, height / 2), width);
            return;
        }
        if ("countdown".equals(type)) {
            String target = trimToNull(config.path("targetTime").asText(null));
            String text = "倒计时 --";
            if (target != null) {
                try {
                    Duration d = Duration.between(Instant.now(), Instant.parse(target));
                    long seconds = Math.max(0L, d.getSeconds());
                    long days = seconds / 86_400;
                    long hours = (seconds % 86_400) / 3600;
                    long minutes = (seconds % 3600) / 60;
                    text = String.format(Locale.ROOT, "倒计时 %d天 %02d:%02d", days, hours, minutes);
                } catch (Exception ignore) {
                    text = "倒计时 --";
                }
            }
            drawCenteredText(graphics, text, x, y + Math.max(18, height / 2), width);
            return;
        }
        if ("tab-switcher".equals(type)) {
            List<String> options = toOptionLabels(config.path("options"), 8);
            if (options.isEmpty()) {
                options = List.of("总览", "产线", "设备");
            }
            int count = Math.max(1, options.size());
            int gap = 6;
            int tabWidth = Math.max(28, (width - gap * (count - 1)) / count);
            int tabHeight = Math.min(24, Math.max(18, height - 6));
            for (int i = 0; i < options.size(); i++) {
                int tx = x + i * (tabWidth + gap);
                int ty = y + 3;
                graphics.setColor(i == 0
                        ? (context.darkTheme ? new Color(56, 189, 248, 220) : new Color(14, 165, 233, 220))
                        : (context.darkTheme ? new Color(51, 65, 85, 190) : new Color(226, 232, 240, 220)));
                graphics.fill(new RoundRectangle2D.Double(tx, ty, tabWidth, tabHeight, 10, 10));
                graphics.setColor(i == 0 ? new Color(15, 23, 42) : textColor);
                graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
                drawCenteredText(graphics, options.get(i), tx, ty + 15, tabWidth);
            }
            return;
        }

        String text;
        if ("markdown-text".equals(type)) {
            text = trimToNull(config.path("markdown").asText(null));
        } else if ("marquee".equals(type)) {
            text = trimToNull(config.path("text").asText(null));
        } else if ("carousel".equals(type)) {
            List<String> items = toStringList(config.path("items"), 10);
            text = items.isEmpty() ? null : items.get(0);
        } else {
            text = null;
        }
        if (text == null) {
            text = type;
        }
        paintMultilineText(graphics, text, x + 4, y + 14, width - 8, Math.max(1, (height - 6) / 16));
    }

    private void paintMapChart(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        JsonNode geoJson = resolveMapGeoJson(config);
        List<GeoFeature> features = extractGeoFeatures(geoJson);
        if (!features.isEmpty() && paintChoroplethGeoMap(context, graphics, config, features, x, y, width, height)) {
            return;
        }
        paintMapSummary(context, graphics, config, x, y, width, height);
    }

    private JsonNode resolveMapGeoJson(JsonNode config) {
        if (config == null || !config.isObject()) {
            return null;
        }
        JsonNode inline = parseInlineGeoJson(config.path("customGeoJson"));
        if (inline != null) {
            return inline;
        }
        inline = parseInlineGeoJson(config.path("geoJson"));
        if (inline != null) {
            return inline;
        }
        String scope = trimToNull(config.path("mapScope").asText(null));
        if (scope == null) {
            scope = trimToNull(config.path("mapName").asText(null));
        }
        if (scope == null) {
            scope = "china";
        }
        String fileName = resolveSafeGeoJsonFileName(scope);
        if (fileName == null) {
            return null;
        }
        return loadBundledGeoJson(fileName);
    }

    private JsonNode parseInlineGeoJson(JsonNode candidate) {
        if (candidate == null || candidate.isMissingNode() || candidate.isNull()) {
            return null;
        }
        if (candidate.isObject() && candidate.path("features").isArray()) {
            return candidate;
        }
        if (candidate.isTextual()) {
            String raw = trimToNull(candidate.asText(null));
            if (raw != null && raw.startsWith("{")) {
                try {
                    JsonNode parsed = objectMapper.readTree(raw);
                    if (parsed != null && parsed.isObject() && parsed.path("features").isArray()) {
                        return parsed;
                    }
                } catch (Exception ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private String resolveSafeGeoJsonFileName(String scope) {
        if (scope == null || scope.isBlank()) {
            return null;
        }
        String rawTrimmed = scope.trim();
        String normalized = rawTrimmed.toLowerCase(Locale.ROOT);
        String withoutJson = normalized.endsWith(".json")
                ? rawTrimmed.substring(0, rawTrimmed.length() - 5).trim()
                : rawTrimmed;
        String withoutJsonLower = withoutJson.toLowerCase(Locale.ROOT);
        String fileName;
        if ("china".equals(withoutJsonLower) || "100000".equals(withoutJsonLower) || "中国".equals(withoutJsonLower)) {
            fileName = "china.json";
        } else if ("world".equals(withoutJsonLower) || "世界".equals(withoutJsonLower)) {
            fileName = "world.json";
        } else if (withoutJsonLower.matches("^[0-9]{6}$")) {
            fileName = withoutJsonLower + ".json";
        } else {
            String mapped = CHINESE_REGION_TO_FILENAME.get(withoutJsonLower);
            if (mapped == null) {
                String stripped = stripChineseRegionSuffix(withoutJson).toLowerCase(Locale.ROOT);
                mapped = CHINESE_REGION_TO_FILENAME.get(stripped);
            }
            if (mapped != null) {
                fileName = mapped;
            } else if (SAFE_GEOJSON_FILENAME_PATTERN.matcher(normalized).matches()) {
                fileName = normalized;
            } else {
                return null;
            }
        }
        return SAFE_GEOJSON_FILENAME_PATTERN.matcher(fileName).matches() ? fileName : null;
    }

    private JsonNode loadBundledGeoJson(String fileName) {
        for (String resourcePrefix : List.of("/assets/geojson/", "/geojson/")) {
            try (InputStream is = ScreenServerRenderExportService.class.getResourceAsStream(resourcePrefix + fileName)) {
                if (is != null) {
                    JsonNode parsed = objectMapper.readTree(is);
                    if (parsed != null && parsed.isObject() && parsed.path("features").isArray()) {
                        return parsed;
                    }
                }
            } catch (Exception ignored) {
                // continue searching
            }
        }
        List<Path> dirs = new ArrayList<>();
        if (configuredGeoJsonDir != null) {
            dirs.add(configuredGeoJsonDir);
        }
        dirs.addAll(DEFAULT_GEOJSON_DIRS);
        for (Path dir : dirs) {
            try {
                Path normalizedDir = dir.toAbsolutePath().normalize();
                Path candidate = normalizedDir.resolve(fileName).normalize();
                if (!candidate.startsWith(normalizedDir) || !Files.isRegularFile(candidate)) {
                    continue;
                }
                try (InputStream is = Files.newInputStream(candidate)) {
                    JsonNode parsed = objectMapper.readTree(is);
                    if (parsed != null && parsed.isObject() && parsed.path("features").isArray()) {
                        return parsed;
                    }
                }
            } catch (Exception ignored) {
                // try next directory
            }
        }
        return null;
    }

    private List<GeoFeature> extractGeoFeatures(JsonNode geoJson) {
        List<GeoFeature> features = new ArrayList<>();
        if (geoJson == null || !geoJson.path("features").isArray()) {
            return features;
        }
        for (JsonNode feature : geoJson.path("features")) {
            if (feature == null || !feature.isObject()) {
                continue;
            }
            JsonNode props = feature.path("properties");
            String name = trimToNull(props.path("name").asText(null));
            String code = trimToNull(props.path("adcode").asText(null));
            if (code == null) {
                code = trimToNull(props.path("code").asText(null));
            }
            JsonNode geometry = feature.path("geometry");
            String geomType = trimToNull(geometry.path("type").asText(null));
            JsonNode coords = geometry.path("coordinates");
            if (geomType == null || !coords.isArray()) {
                continue;
            }
            List<List<double[]>> rings = new ArrayList<>();
            if ("Polygon".equalsIgnoreCase(geomType)) {
                collectPolygonRings(coords, rings);
            } else if ("MultiPolygon".equalsIgnoreCase(geomType)) {
                for (JsonNode polygon : coords) {
                    collectPolygonRings(polygon, rings);
                }
            }
            if (!rings.isEmpty()) {
                features.add(new GeoFeature(name == null ? "" : name, code == null ? "" : code, rings));
            }
        }
        return features;
    }

    private void collectPolygonRings(JsonNode polygonCoords, List<List<double[]>> target) {
        if (polygonCoords == null || !polygonCoords.isArray()) {
            return;
        }
        for (JsonNode ringNode : polygonCoords) {
            if (ringNode == null || !ringNode.isArray() || ringNode.size() < 3) {
                continue;
            }
            List<double[]> ring = new ArrayList<>(ringNode.size());
            for (JsonNode pt : ringNode) {
                if (pt != null && pt.isArray() && pt.size() >= 2 && pt.get(0).isNumber() && pt.get(1).isNumber()) {
                    double lon = pt.get(0).asDouble();
                    double lat = pt.get(1).asDouble();
                    if (Double.isFinite(lon) && Double.isFinite(lat)) {
                        ring.add(new double[] { lon, lat });
                    }
                }
            }
            if (ring.size() >= 3) {
                target.add(ring);
            }
        }
    }

    private boolean paintChoroplethGeoMap(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            List<GeoFeature> features,
            int x,
            int y,
            int width,
            int height) {
        double minLon = Double.POSITIVE_INFINITY;
        double maxLon = Double.NEGATIVE_INFINITY;
        double minLat = Double.POSITIVE_INFINITY;
        double maxLat = Double.NEGATIVE_INFINITY;

        for (GeoFeature feature : features) {
            for (List<double[]> ring : feature.rings()) {
                for (double[] pt : ring) {
                    if (pt[0] < minLon) minLon = pt[0];
                    if (pt[0] > maxLon) maxLon = pt[0];
                    if (pt[1] < minLat) minLat = pt[1];
                    if (pt[1] > maxLat) maxLat = pt[1];
                }
            }
        }
        double lonSpan = maxLon - minLon;
        double latSpan = maxLat - minLat;
        if (!Double.isFinite(lonSpan) || !Double.isFinite(latSpan) || lonSpan <= 1e-6 || latSpan <= 1e-6) {
            return false;
        }

        Map<String, Double> regionValues = buildRegionValueLookup(config);
        double minVal = Double.POSITIVE_INFINITY;
        double maxVal = Double.NEGATIVE_INFINITY;
        for (double val : regionValues.values()) {
            if (val < minVal) minVal = val;
            if (val > maxVal) maxVal = val;
        }
        if (!Double.isFinite(minVal) || !Double.isFinite(maxVal)) {
            minVal = 0d;
            maxVal = 1d;
        }

        int legendHeight = height >= 110 ? 18 : 0;
        int pad = 8;
        double availW = Math.max(20d, width - pad * 2d);
        double availH = Math.max(20d, height - pad * 2d - legendHeight);
        double scale = Math.min(availW / lonSpan, availH / latSpan);
        double mapW = lonSpan * scale;
        double mapH = latSpan * scale;
        double offsetX = x + pad + (availW - mapW) / 2d;
        double offsetY = y + pad + (availH - mapH) / 2d;

        Color neutralFill = context.darkTheme ? new Color(30, 41, 59, 210) : new Color(226, 232, 240, 230);
        Color borderColor = context.darkTheme ? new Color(100, 116, 139, 200) : new Color(148, 163, 184, 220);

        Shape previousClip = graphics.getClip();
        graphics.setClip(x + 2, y + 2, Math.max(1, width - 4), Math.max(1, height - 4));
        try {
            graphics.setStroke(new BasicStroke(0.9f));
            for (GeoFeature feature : features) {
                Double value = lookupFeatureValue(feature, regionValues);
                Color fillColor = value == null
                        ? neutralFill
                        : interpolateChoroplethColor(value, minVal, maxVal, context.darkTheme);
                for (List<double[]> ring : feature.rings()) {
                    Path2D path = new Path2D.Double();
                    for (int i = 0; i < ring.size(); i++) {
                        double[] pt = ring.get(i);
                        double px = offsetX + (pt[0] - minLon) * scale;
                        double py = offsetY + (maxLat - pt[1]) * scale;
                        if (i == 0) {
                            path.moveTo(px, py);
                        } else {
                            path.lineTo(px, py);
                        }
                    }
                    path.closePath();
                    graphics.setColor(fillColor);
                    graphics.fill(path);
                    graphics.setColor(borderColor);
                    graphics.draw(path);
                }
            }

            if (legendHeight > 0 && !regionValues.isEmpty()) {
                int barW = Math.min(96, Math.max(40, width / 4));
                int barH = 8;
                int lx = x + 8;
                int ly = y + height - legendHeight + 4;
                int segments = 12;
                double segW = (double) barW / segments;
                for (int s = 0; s < segments; s++) {
                    double ratio = (double) s / Math.max(1, segments - 1);
                    double sampleVal = minVal + ratio * Math.max(1e-6, maxVal - minVal);
                    graphics.setColor(interpolateChoroplethColor(sampleVal, minVal, maxVal, context.darkTheme));
                    graphics.fill(new RoundRectangle2D.Double(lx + s * segW, ly, Math.ceil(segW), barH, 1, 1));
                }
                graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 9));
                graphics.setColor(context.darkTheme ? new Color(203, 213, 225) : new Color(71, 85, 105));
                String legendLabel = String.format(Locale.ROOT, "%.0f - %.0f", minVal, maxVal);
                drawTruncatedText(graphics, legendLabel, lx + barW + 6, ly + 8, Math.max(24, width - barW - 20));
            }
        } finally {
            graphics.setClip(previousClip);
        }
        return true;
    }

    private Map<String, Double> buildRegionValueLookup(JsonNode config) {
        Map<String, Double> out = new HashMap<>();
        if (config == null || !config.isObject()) {
            return out;
        }
        JsonNode source = config.path("regions");
        if (!source.isArray() || source.isEmpty()) {
            source = config.path("data");
        }
        if (!source.isArray()) {
            return out;
        }
        for (JsonNode row : source) {
            if (row == null || !row.isObject()) {
                continue;
            }
            if (!row.path("value").isNumber()) {
                continue;
            }
            double value = row.path("value").asDouble();
            String name = trimToNull(row.path("name").asText(null));
            if (name != null) {
                out.put(name.toLowerCase(Locale.ROOT), value);
                String stripped = stripChineseRegionSuffix(name);
                if (!stripped.isEmpty()) {
                    out.put(stripped.toLowerCase(Locale.ROOT), value);
                }
            }
            String code = trimToNull(row.path("code").asText(null));
            if (code == null) {
                code = trimToNull(row.path("adcode").asText(null));
            }
            if (code != null) {
                out.put(code.toLowerCase(Locale.ROOT), value);
            }
        }
        return out;
    }

    private Double lookupFeatureValue(GeoFeature feature, Map<String, Double> lookup) {
        if (lookup.isEmpty()) {
            return null;
        }
        if (!feature.code().isEmpty()) {
            Double byCode = lookup.get(feature.code().toLowerCase(Locale.ROOT));
            if (byCode != null) {
                return byCode;
            }
        }
        if (!feature.name().isEmpty()) {
            Double exact = lookup.get(feature.name().toLowerCase(Locale.ROOT));
            if (exact != null) {
                return exact;
            }
            String stripped = stripChineseRegionSuffix(feature.name());
            if (!stripped.isEmpty()) {
                return lookup.get(stripped.toLowerCase(Locale.ROOT));
            }
        }
        return null;
    }

    private String stripChineseRegionSuffix(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.trim();
        for (String suffix : List.of("维吾尔自治区", "壮族自治区", "回族自治区", "特别行政区", "自治区", "省", "市")) {
            if (text.length() > suffix.length() && text.endsWith(suffix)) {
                return text.substring(0, text.length() - suffix.length());
            }
        }
        return text;
    }

    private Color interpolateChoroplethColor(double value, double minVal, double maxVal, boolean darkTheme) {
        double ratio = maxVal <= minVal ? 0.65d : Math.max(0d, Math.min(1d, (value - minVal) / (maxVal - minVal)));
        Color low = darkTheme ? new Color(14, 116, 144, 200) : new Color(186, 230, 253, 235);
        Color high = darkTheme ? new Color(56, 189, 248, 240) : new Color(2, 132, 199, 245);
        int r = (int) Math.round(low.getRed() + (high.getRed() - low.getRed()) * ratio);
        int g = (int) Math.round(low.getGreen() + (high.getGreen() - low.getGreen()) * ratio);
        int b = (int) Math.round(low.getBlue() + (high.getBlue() - low.getBlue()) * ratio);
        int a = (int) Math.round(low.getAlpha() + (high.getAlpha() - low.getAlpha()) * ratio);
        return new Color(clamp(r, 0, 255), clamp(g, 0, 255), clamp(b, 0, 255), clamp(a, 0, 255));
    }

    private void paintMapSummary(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        List<NamedValue> entries = toNamedValues(config.path("regions"), 6);
        if (entries.isEmpty()) {
        paintComponentTypeHint(context, graphics, "map-chart", x, y, width, height);
            return;
        }
        entries.sort(Comparator.comparingDouble(NamedValue::value).reversed());
        double maxValue = Math.max(1d, entries.stream().mapToDouble(NamedValue::value).max().orElse(1d));
        int barMaxWidth = Math.max(24, width - 88);
        int rowHeight = Math.max(16, Math.min(24, height / Math.max(1, entries.size())));
        graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        for (int i = 0; i < entries.size(); i++) {
            NamedValue row = entries.get(i);
            int rowY = y + 8 + i * rowHeight;
            double ratio = Math.max(0d, Math.min(1d, row.value() / maxValue));
            int barWidth = (int) Math.round(barMaxWidth * ratio);
            graphics.setColor(resolveSeriesColor(i, context.darkTheme));
            graphics.fill(new RoundRectangle2D.Double(x + 64, rowY - 8, barWidth, 12, 6, 6));
            graphics.setColor(context.darkTheme ? new Color(226, 232, 240) : new Color(51, 65, 85));
            drawTruncatedText(graphics, row.name(), x + 4, rowY + 2, 56);
            drawTruncatedText(graphics, String.valueOf(Math.round(row.value())), x + width - 24, rowY + 2, 20);
        }
    }

    private void paintRadarChart(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        List<NamedValue> values = toNamedValues(config.path("data"), 8);
        if (values.size() < 3) {
            paintComponentTypeHint(context, graphics, "radar-chart", x, y, width, height);
            return;
        }
        int cx = x + width / 2;
        int cy = y + height / 2;
        int radius = Math.max(24, Math.min(width, height) / 2 - 16);
        if (radius < 20) {
            paintComponentTypeHint(context, graphics, "radar-chart", x, y, width, height);
            return;
        }

        double max = Math.max(1d, values.stream().mapToDouble(NamedValue::value).max().orElse(1d));
        Color gridColor = context.darkTheme ? new Color(148, 163, 184, 140) : new Color(100, 116, 139, 120);
        for (int layer = 1; layer <= 4; layer++) {
            double scale = layer / 4d;
            Path2D grid = new Path2D.Double();
            for (int i = 0; i < values.size(); i++) {
                double angle = -Math.PI / 2 + (Math.PI * 2 * i / values.size());
                double px = cx + Math.cos(angle) * radius * scale;
                double py = cy + Math.sin(angle) * radius * scale;
                if (i == 0) {
                    grid.moveTo(px, py);
                } else {
                    grid.lineTo(px, py);
                }
            }
            grid.closePath();
            graphics.setColor(gridColor);
            graphics.draw(grid);
        }
        Path2D area = new Path2D.Double();
        for (int i = 0; i < values.size(); i++) {
            NamedValue item = values.get(i);
            double ratio = Math.max(0d, Math.min(1d, item.value() / max));
            double angle = -Math.PI / 2 + (Math.PI * 2 * i / values.size());
            double px = cx + Math.cos(angle) * radius * ratio;
            double py = cy + Math.sin(angle) * radius * ratio;
            if (i == 0) {
                area.moveTo(px, py);
            } else {
                area.lineTo(px, py);
            }
            graphics.setColor(resolveSeriesColor(i, context.darkTheme));
            graphics.fill(new Ellipse2D.Double(px - 2, py - 2, 4, 4));
        }
        area.closePath();
        Color fill = resolveSeriesColor(0, context.darkTheme);
        graphics.setColor(new Color(fill.getRed(), fill.getGreen(), fill.getBlue(), 90));
        graphics.fill(area);
        graphics.setColor(fill);
        graphics.setStroke(new BasicStroke(1.8f));
        graphics.draw(area);
    }

    private void paintGaugeChart(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        double value = resolvePrimaryValue(config, 62d);
        double clampedValue = Math.max(0d, Math.min(100d, value));
        int diameter = Math.max(48, Math.min(width - 12, height * 2 - 20));
        int gx = x + (width - diameter) / 2;
        int gy = y + Math.max(4, height - diameter - 6);
        int stroke = Math.max(6, Math.min(14, diameter / 10));

        graphics.setStroke(new BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        graphics.setColor(context.darkTheme ? new Color(51, 65, 85, 220) : new Color(203, 213, 225, 220));
        graphics.draw(new Arc2D.Double(gx, gy, diameter, diameter, 180, 180, Arc2D.OPEN));
        Color active = clampedValue >= 75d
                ? resolveSeriesColor(1, context.darkTheme)
                : (clampedValue >= 40d ? resolveSeriesColor(2, context.darkTheme) : resolveSeriesColor(5, context.darkTheme));
        graphics.setColor(active);
        graphics.draw(new Arc2D.Double(gx, gy, diameter, diameter, 180, 180d * (clampedValue / 100d), Arc2D.OPEN));

        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(14, Math.min(26, diameter / 5))));
        graphics.setColor(context.darkTheme ? new Color(241, 245, 249) : new Color(30, 41, 59));
        drawCenteredText(graphics, String.format(Locale.ROOT, "%.0f%%", clampedValue), x, y + height / 2 + 8, width);
    }

    private void paintProgressLike(
            RenderContext context,
            Graphics2D graphics,
            String type,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        double value = resolvePrimaryValue(config, 58d);
        double ratio = Math.max(0d, Math.min(1d, value / 100d));
        if ("water-level".equals(type)) {
            int diameter = Math.max(40, Math.min(width, height) - 8);
            int cx = x + width / 2;
            int cy = y + height / 2;
            int r = diameter / 2;
            graphics.setColor(context.darkTheme ? new Color(30, 41, 59, 220) : new Color(226, 232, 240, 220));
            graphics.fill(new Ellipse2D.Double(cx - r, cy - r, diameter, diameter));
            graphics.setColor(resolveSeriesColor(0, context.darkTheme));
            int fillHeight = (int) Math.round(diameter * ratio);
            graphics.fill(new Ellipse2D.Double(cx - r + 2, cy + r - fillHeight, diameter - 4, fillHeight));
            graphics.setColor(context.darkTheme ? new Color(241, 245, 249) : new Color(30, 41, 59));
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(13, diameter / 6)));
            drawCenteredText(graphics, String.format(Locale.ROOT, "%.0f%%", ratio * 100d), cx - r, cy + 6, diameter);
            return;
        }

        int barY = y + Math.max(6, height / 2 - 10);
        int barHeight = Math.max(14, Math.min(22, height - 16));
        int barWidth = Math.max(36, width - 16);
        graphics.setColor(context.darkTheme ? new Color(51, 65, 85, 220) : new Color(226, 232, 240, 220));
        graphics.fill(new RoundRectangle2D.Double(x + 8, barY, barWidth, barHeight, barHeight, barHeight));
        graphics.setColor(resolveSeriesColor(0, context.darkTheme));
        graphics.fill(new RoundRectangle2D.Double(x + 8, barY, Math.max(4, (int) Math.round(barWidth * ratio)), barHeight, barHeight, barHeight));
        graphics.setColor(context.darkTheme ? new Color(241, 245, 249) : new Color(30, 41, 59));
        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        drawCenteredText(graphics, String.format(Locale.ROOT, "%.0f%%", ratio * 100d), x, barY + barHeight - 4, width);
    }

    private void paintDigitalFlop(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        String valueText;
        if (config.path("value").isNumber()) {
            valueText = formatNumber(config.path("value").asDouble(0d), clamp(config.path("precision").asInt(0), 0, 2));
        } else {
            valueText = trimToNull(config.path("value").asText(null));
            if (valueText == null) {
                valueText = "12,560";
            }
        }
        graphics.setColor(context.darkTheme ? new Color(15, 23, 42, 225) : new Color(241, 245, 249, 230));
        graphics.fill(new RoundRectangle2D.Double(x + 4, y + 4, width - 8, height - 8, 10, 10));
        graphics.setColor(context.darkTheme ? new Color(34, 197, 94) : new Color(5, 150, 105));
        graphics.setFont(new Font(Font.MONOSPACED, Font.BOLD, Math.max(16, Math.min(34, height - 14))));
        drawCenteredText(graphics, valueText, x, y + Math.max(28, height / 2 + 8), width);
    }

    private void paintRankingBoard(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        List<NamedValue> items = toNamedValues(config.path("data"), 8);
        if (items.isEmpty()) {
            items = List.of(
                    new NamedValue("产线A", 98),
                    new NamedValue("产线B", 92),
                    new NamedValue("产线C", 86),
                    new NamedValue("产线D", 81));
        }
        double max = Math.max(1d, items.stream().mapToDouble(NamedValue::value).max().orElse(1d));
        int rowHeight = Math.max(16, Math.min(24, height / Math.max(1, items.size())));
        int startY = y + 8;
        for (int i = 0; i < items.size(); i++) {
            NamedValue row = items.get(i);
            int rowY = startY + i * rowHeight;
            double ratio = Math.max(0d, Math.min(1d, row.value() / max));
            int barWidth = (int) Math.round((width - 96) * ratio);
            graphics.setColor(resolveSeriesColor(i, context.darkTheme));
            graphics.fill(new RoundRectangle2D.Double(x + 62, rowY - 8, barWidth, 10, 6, 6));
            graphics.setColor(context.darkTheme ? new Color(241, 245, 249) : new Color(30, 41, 59));
            graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
            drawTruncatedText(graphics, String.valueOf(i + 1), x + 4, rowY + 2, 16);
            drawTruncatedText(graphics, row.name(), x + 18, rowY + 2, 40);
            drawTruncatedText(graphics, String.format(Locale.ROOT, "%.0f", row.value()), x + width - 28, rowY + 2, 24);
        }
    }

    private void paintFilterControl(
            RenderContext context,
            Graphics2D graphics,
            String type,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        String label = trimToNull(config.path("label").asText(null));
        if (label == null) {
            label = switch (type) {
                case "filter-select" -> "选择器";
                case "filter-date-range" -> "日期区间";
                default -> "输入筛选";
            };
        }
        graphics.setColor(context.darkTheme ? new Color(15, 23, 42, 230) : new Color(255, 255, 255, 235));
        graphics.fill(new RoundRectangle2D.Double(x + 4, y + 8, width - 8, Math.max(24, height - 16), 8, 8));
        graphics.setColor(context.darkTheme ? new Color(148, 163, 184, 220) : new Color(100, 116, 139, 220));
        graphics.draw(new RoundRectangle2D.Double(x + 4, y + 8, width - 8, Math.max(24, height - 16), 8, 8));
        graphics.setColor(context.darkTheme ? new Color(226, 232, 240) : new Color(30, 41, 59));
        graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        drawTruncatedText(graphics, label, x + 12, y + Math.max(26, height / 2 + 6), width - 36);
        if (!"filter-input".equals(type)) {
            graphics.drawLine(x + width - 20, y + height / 2 - 2, x + width - 14, y + height / 2 - 2);
            graphics.drawLine(x + width - 20, y + height / 2 - 2, x + width - 17, y + height / 2 + 2);
            graphics.drawLine(x + width - 14, y + height / 2 - 2, x + width - 17, y + height / 2 + 2);
        }
    }

    private void paintImageComponent(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        String source = resolveImageSource(config);
        BufferedImage loaded = loadSafeImage(source);
        if (loaded == null) {
            paintMediaPlaceholder(context, graphics, "image", config, x, y, width, height);
            return;
        }
        String fit = trimToNull(config.path("fit").asText(null));
        if (fit == null) {
            fit = trimToNull(config.path("objectFit").asText(null));
        }
        drawFittedImage(graphics, loaded, x + 2, y + 2, Math.max(8, width - 4), Math.max(8, height - 4), fit == null ? "contain" : fit);
    }

    private void paintVideoComponent(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        String poster = trimToNull(config.path("poster").asText(null));
        if (poster == null) {
            poster = trimToNull(config.path("posterUrl").asText(null));
        }
        BufferedImage posterImage = loadSafeImage(poster);
        if (posterImage == null) {
            paintMediaPlaceholder(context, graphics, "video", config, x, y, width, height);
            return;
        }
        int drawX = x + 2;
        int drawY = y + 2;
        int drawW = Math.max(8, width - 4);
        int drawH = Math.max(8, height - 4);
        drawFittedImage(graphics, posterImage, drawX, drawY, drawW, drawH, "cover");

        int badgeSize = clamp(Math.min(drawW, drawH) / 4, 24, 54);
        int cx = drawX + drawW / 2;
        int cy = drawY + drawH / 2;
        graphics.setComposite(AlphaComposite.SrcOver.derive(0.68f));
        graphics.setColor(new Color(15, 23, 42));
        graphics.fill(new Ellipse2D.Double(cx - badgeSize / 2.0, cy - badgeSize / 2.0, badgeSize, badgeSize));
        graphics.setComposite(AlphaComposite.SrcOver);
        graphics.setColor(new Color(248, 250, 252, 235));
        graphics.setStroke(new BasicStroke(1.6f));
        graphics.draw(new Ellipse2D.Double(cx - badgeSize / 2.0, cy - badgeSize / 2.0, badgeSize, badgeSize));

        double triR = badgeSize * 0.24;
        Path2D playTriangle = new Path2D.Double();
        playTriangle.moveTo(cx - triR * 0.65, cy - triR);
        playTriangle.lineTo(cx - triR * 0.65, cy + triR);
        playTriangle.lineTo(cx + triR * 1.15, cy);
        playTriangle.closePath();
        graphics.fill(playTriangle);
    }

    private String resolveImageSource(JsonNode config) {
        if (config == null || !config.isObject()) {
            return null;
        }
        String src = trimToNull(config.path("src").asText(null));
        if (src != null) {
            return src;
        }
        String url = trimToNull(config.path("url").asText(null));
        if (url != null) {
            return url;
        }
        return trimToNull(config.path("imageUrl").asText(null));
    }

    private BufferedImage loadSafeImage(String source) {
        String clean = trimToNull(source);
        if (clean == null) {
            return null;
        }
        if (clean.regionMatches(true, 0, "data:image/", 0, 11)) {
            return decodeDataUriImage(clean);
        }
        String safeFileName = extractAllowlistedLocalImageName(clean);
        if (safeFileName == null) {
            return null;
        }
        try {
            Path normalizedRoot = screenImagesDir.toAbsolutePath().normalize();
            Path target = normalizedRoot.resolve(safeFileName).normalize();
            if (target.startsWith(normalizedRoot)
                    && Files.isRegularFile(target)
                    && Files.size(target) <= MAX_DECODED_IMAGE_BYTES) {
                try (InputStream is = Files.newInputStream(target)) {
                    BufferedImage localImage = ImageIO.read(is);
                    if (localImage != null) {
                        return localImage;
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall through to allowlisted internal platform HTTP fetch when configured.
        }
        return fetchRemoteAllowlistedImage(safeFileName);
    }

    private BufferedImage fetchRemoteAllowlistedImage(String safeFileName) {
        if (platformBaseUrl == null || safeFileName == null || !SAFE_IMAGE_FILENAME_PATTERN.matcher(safeFileName).matches()) {
            return null;
        }
        try {
            URI targetUri = URI.create(platformBaseUrl + "/api/infra/screen-images/" + safeFileName);
            HttpRequest request = HttpRequest.newBuilder(targetUri)
                    .GET()
                    .timeout(Duration.ofSeconds(5))
                    .build();
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                try (InputStream body = response.body()) {
                    // Drain/close response stream on non-200 status.
                }
                return null;
            }
            try (InputStream body = response.body(); ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
                byte[] chunk = new byte[8192];
                int read;
                long total = 0;
                while ((read = body.read(chunk)) != -1) {
                    total += read;
                    if (total > MAX_DECODED_IMAGE_BYTES) {
                        return null;
                    }
                    buffer.write(chunk, 0, read);
                }
                byte[] bytes = buffer.toByteArray();
                if (bytes.length == 0) {
                    return null;
                }
                return ImageIO.read(new ByteArrayInputStream(bytes));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private String normalizePlatformBaseUrl(String rawUrl) {
        String clean = trimToNull(rawUrl);
        if (clean == null) {
            return null;
        }
        try {
            URI uri = URI.create(clean);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.isBlank()) {
                return null;
            }
            String lowerScheme = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
                return null;
            }
            if (uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                return null;
            }
            String normalized = uri.toString();
            while (normalized.endsWith("/")) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
            return normalized;
        } catch (Exception ignored) {
            return null;
        }
    }

    private BufferedImage decodeDataUriImage(String dataUri) {
        String clean = trimToNull(dataUri);
        if (clean == null) {
            return null;
        }
        Matcher matcher = DATA_IMAGE_URI_PATTERN.matcher(clean);
        if (!matcher.matches()) {
            return null;
        }
        String base64Payload = matcher.group(2).replaceAll("\\s+", "");
        if (base64Payload.isEmpty() || (base64Payload.length() * 3L / 4L) > MAX_DECODED_IMAGE_BYTES) {
            return null;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(base64Payload);
            if (decoded.length == 0 || decoded.length > MAX_DECODED_IMAGE_BYTES) {
                return null;
            }
            return ImageIO.read(new ByteArrayInputStream(decoded));
        } catch (Exception ignored) {
            return null;
        }
    }

    private String extractAllowlistedLocalImageName(String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String clean = rawUrl.trim();
        if (clean.isEmpty() || clean.contains("?") || clean.contains("#") || clean.contains(";")) {
            return null;
        }
        for (String prefix : ALLOWLISTED_IMAGE_PREFIXES) {
            if (clean.regionMatches(true, 0, prefix, 0, prefix.length())) {
                String remainder = clean.substring(prefix.length());
                if (remainder.contains("/") || remainder.contains("\\") || remainder.contains("..") || remainder.contains("%")) {
                    return null;
                }
                return SAFE_IMAGE_FILENAME_PATTERN.matcher(remainder).matches() ? remainder : null;
            }
        }
        return null;
    }

    private void drawFittedImage(
            Graphics2D graphics,
            BufferedImage source,
            int x,
            int y,
            int width,
            int height,
            String fit) {
        drawFittedImage(graphics, source, x, y, width, height, fit, true);
    }

    private void drawFittedImage(
            Graphics2D graphics,
            BufferedImage source,
            int x,
            int y,
            int width,
            int height,
            String fit,
            boolean roundedClip) {
        int imgW = source.getWidth();
        int imgH = source.getHeight();
        if (imgW <= 0 || imgH <= 0 || width <= 0 || height <= 0) {
            return;
        }
        Shape previousClip = graphics.getClip();
        Object previousInterpolation = graphics.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
        graphics.setClip(roundedClip
                ? new RoundRectangle2D.Double(x, y, width, height, 8, 8)
                : new java.awt.Rectangle(x, y, width, height));
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        try {
            String mode = fit == null ? "contain" : fit.trim().toLowerCase(Locale.ROOT);
            int destX = x;
            int destY = y;
            int destW = width;
            int destH = height;
            if ("cover".equals(mode)) {
                double scale = Math.max((double) width / imgW, (double) height / imgH);
                destW = Math.max(1, (int) Math.round(imgW * scale));
                destH = Math.max(1, (int) Math.round(imgH * scale));
                destX = x + (width - destW) / 2;
                destY = y + (height - destH) / 2;
            } else if (!"fill".equals(mode)) {
                double scale = Math.min((double) width / imgW, (double) height / imgH);
                destW = Math.max(1, (int) Math.round(imgW * scale));
                destH = Math.max(1, (int) Math.round(imgH * scale));
                destX = x + (width - destW) / 2;
                destY = y + (height - destH) / 2;
            }
            graphics.drawImage(source, destX, destY, destW, destH, null);
        } finally {
            graphics.setClip(previousClip);
            if (previousInterpolation != null) {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, previousInterpolation);
            }
        }
    }

    private void paintMediaPlaceholder(
            RenderContext context,
            Graphics2D graphics,
            String type,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        graphics.setColor(context.darkTheme ? new Color(2, 6, 23, 220) : new Color(226, 232, 240, 230));
        graphics.fill(new RoundRectangle2D.Double(x + 2, y + 2, width - 4, height - 4, 8, 8));
        graphics.setColor(context.darkTheme ? new Color(148, 163, 184, 220) : new Color(71, 85, 105, 220));
        graphics.draw(new RoundRectangle2D.Double(x + 2, y + 2, width - 4, height - 4, 8, 8));
        String source = trimToNull(config.path("src").asText(null));
        if (source == null) {
            source = trimToNull(config.path("url").asText(null));
        }
        graphics.setColor(context.darkTheme ? new Color(191, 219, 254) : new Color(30, 64, 175));
        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        drawCenteredText(graphics, type.toUpperCase(Locale.ROOT), x, y + Math.max(20, height / 2 - 6), width);
        graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        drawTruncatedText(graphics, source == null ? "no-source" : source, x + 8, y + Math.max(36, height / 2 + 10), width - 16);
    }

    private void paintStructuralComponent(
            RenderContext context,
            Graphics2D graphics,
            String type,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        Color edge = context.darkTheme ? new Color(56, 189, 248, 180) : new Color(14, 116, 144, 180);
        if ("shape".equals(type)) {
            String shapeType = trimToNull(config.path("shapeType").asText(null));
            if ("ellipse".equalsIgnoreCase(shapeType)) {
                graphics.setColor(new Color(edge.getRed(), edge.getGreen(), edge.getBlue(), 80));
                graphics.fill(new Ellipse2D.Double(x + 6, y + 6, width - 12, height - 12));
                graphics.setColor(edge);
                graphics.draw(new Ellipse2D.Double(x + 6, y + 6, width - 12, height - 12));
            } else {
                graphics.setColor(new Color(edge.getRed(), edge.getGreen(), edge.getBlue(), 80));
                graphics.fill(new RoundRectangle2D.Double(x + 6, y + 6, width - 12, height - 12, 10, 10));
                graphics.setColor(edge);
                graphics.draw(new RoundRectangle2D.Double(x + 6, y + 6, width - 12, height - 12, 10, 10));
            }
            return;
        }
        if ("decoration".equals(type)) {
            graphics.setColor(edge);
            int midY = y + height / 2;
            graphics.setStroke(new BasicStroke(2f));
            graphics.drawLine(x + 8, midY, x + width - 8, midY);
            for (int i = 0; i < 5; i++) {
                int px = x + 10 + i * Math.max(16, (width - 20) / 5);
                graphics.fill(new Ellipse2D.Double(px, midY - 3, 6, 6));
            }
            return;
        }
        graphics.setColor(new Color(edge.getRed(), edge.getGreen(), edge.getBlue(), 55));
        graphics.fill(new RoundRectangle2D.Double(x + 4, y + 4, width - 8, height - 8, 12, 12));
        graphics.setColor(edge);
        graphics.draw(new RoundRectangle2D.Double(x + 4, y + 4, width - 8, height - 8, 12, 12));
        graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        graphics.setColor(context.darkTheme ? new Color(191, 219, 254) : new Color(30, 41, 59));
        drawCenteredText(graphics, type, x, y + height / 2 + 4, width);
    }

    private void paintFlyline(
            RenderContext context,
            Graphics2D graphics,
            JsonNode config,
            int x,
            int y,
            int width,
            int height) {
        graphics.setColor(context.darkTheme ? new Color(15, 23, 42, 220) : new Color(241, 245, 249, 230));
        graphics.fill(new RoundRectangle2D.Double(x + 3, y + 3, width - 6, height - 6, 8, 8));
        graphics.setColor(context.darkTheme ? new Color(56, 189, 248, 220) : new Color(14, 116, 144, 220));
        int count = 5;
        for (int i = 0; i < count; i++) {
            int sx = x + 16 + i * Math.max(20, (width - 32) / count);
            int ex = x + width - 16 - i * 8;
            int sy = y + height - 14;
            int ey = y + 14 + i * 8;
            Path2D path = new Path2D.Double();
            path.moveTo(sx, sy);
            path.quadTo((sx + ex) / 2d, y + height / 2d - 18 - i * 2, ex, ey);
            graphics.draw(path);
            graphics.fill(new Ellipse2D.Double(ex - 2, ey - 2, 4, 4));
        }
        graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        graphics.setColor(context.darkTheme ? new Color(191, 219, 254) : new Color(30, 41, 59));
        drawTruncatedText(graphics, trimToNull(config.path("map").asText(null)) == null ? "飞线网络" : config.path("map").asText(""), x + 8, y + 16, width - 16);
    }

    private void paintComponentTypeHint(
            RenderContext context,
            Graphics2D graphics,
            String type,
            int x,
            int y,
            int width,
            int height) {
        graphics.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        graphics.setColor(context.darkTheme ? new Color(191, 219, 254) : new Color(71, 85, 105));
        drawTruncatedText(graphics, type == null ? "component" : type, x + 2, y + Math.min(height, 16), width - 4);
    }

    private List<SeriesData> resolveSeriesData(JsonNode config) {
        List<SeriesData> out = new ArrayList<>();
        JsonNode seriesNode = config.path("series");
        if (seriesNode.isArray()) {
            for (int i = 0; i < seriesNode.size(); i++) {
                JsonNode row = seriesNode.get(i);
                if (row == null || !row.isObject()) {
                    continue;
                }
                List<Double> values = toNumberList(row.path("data"), 64);
                if (values.isEmpty()) {
                    continue;
                }
                String name = trimToNull(row.path("name").asText(null));
                out.add(new SeriesData(name == null ? ("系列" + (i + 1)) : name, values));
            }
        }
        if (!out.isEmpty()) {
            return out;
        }
        List<Double> single = toNumberList(config.path("data"), 64);
        if (!single.isEmpty()) {
            out.add(new SeriesData("系列1", single));
        }
        return out;
    }

    private List<String> toStringList(JsonNode node, int limit) {
        List<String> out = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode item : node) {
            if (item == null || item.isNull()) {
                continue;
            }
            String value = trimToNull(item.asText(null));
            if (value == null) {
                continue;
            }
            out.add(value);
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    private List<Double> toNumberList(JsonNode node, int limit) {
        List<Double> out = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode item : node) {
            if (item == null || item.isNull()) {
                continue;
            }
            double value;
            if (item.isNumber()) {
                value = item.asDouble(0d);
            } else {
                String text = trimToNull(item.asText(null));
                if (text == null) {
                    continue;
                }
                try {
                    value = Double.parseDouble(text);
                } catch (NumberFormatException ex) {
                    continue;
                }
            }
            out.add(value);
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    private List<NamedValue> toNamedValues(JsonNode node, int limit) {
        List<NamedValue> out = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (int i = 0; i < node.size(); i++) {
            JsonNode row = node.get(i);
            if (row == null || !row.isObject()) {
                continue;
            }
            String name = trimToNull(row.path("name").asText(null));
            if (name == null) {
                name = "项" + (i + 1);
            }
            double value = row.path("value").asDouble(0d);
            out.add(new NamedValue(name, value));
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    private List<List<String>> toTableRows(JsonNode node, int maxRows, int maxCols) {
        List<List<String>> out = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode row : node) {
            if (row == null || !row.isArray()) {
                continue;
            }
            List<String> cells = new ArrayList<>();
            for (JsonNode cell : row) {
                String value = cell == null || cell.isNull() ? "" : cell.asText("");
                cells.add(value);
                if (cells.size() >= maxCols) {
                    break;
                }
            }
            out.add(cells);
            if (out.size() >= maxRows) {
                break;
            }
        }
        return out;
    }

    private List<String> toOptionLabels(JsonNode node, int limit) {
        List<String> out = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode row : node) {
            if (row == null || !row.isObject()) {
                continue;
            }
            String label = trimToNull(row.path("label").asText(null));
            if (label == null) {
                label = trimToNull(row.path("value").asText(null));
            }
            if (label == null) {
                continue;
            }
            out.add(label);
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    private double resolvePrimaryValue(JsonNode config, double fallback) {
        if (config != null && config.path("value").isNumber()) {
            return config.path("value").asDouble(fallback);
        }
        if (config != null && config.path("percent").isNumber()) {
            return config.path("percent").asDouble(fallback);
        }
        List<Double> values = toNumberList(config == null ? null : config.path("data"), 1);
        if (!values.isEmpty()) {
            return values.get(0);
        }
        return fallback;
    }

    private Color resolveSeriesColor(int index, boolean darkTheme) {
        Color[] palette = darkTheme
                ? new Color[] {
                    new Color(56, 189, 248),
                    new Color(34, 197, 94),
                    new Color(251, 191, 36),
                    new Color(244, 114, 182),
                    new Color(129, 140, 248),
                    new Color(248, 113, 113),
                }
                : new Color[] {
                    new Color(14, 116, 144),
                    new Color(22, 163, 74),
                    new Color(217, 119, 6),
                    new Color(190, 24, 93),
                    new Color(67, 56, 202),
                    new Color(220, 38, 38),
                };
        return palette[Math.floorMod(index, palette.length)];
    }

    private String formatNumber(double value, int precision) {
        return switch (precision) {
            case 0 -> String.format(Locale.ROOT, "%,.0f", value);
            case 1 -> String.format(Locale.ROOT, "%,.1f", value);
            case 2 -> String.format(Locale.ROOT, "%,.2f", value);
            case 3 -> String.format(Locale.ROOT, "%,.3f", value);
            default -> String.format(Locale.ROOT, "%,.4f", value);
        };
    }

    private void drawCenteredText(Graphics2D graphics, String text, int x, int baselineY, int width) {
        if (text == null || text.isBlank()) {
            return;
        }
        AttributedString label = exportText(text, graphics.getFont());
        TextLayout layout = new TextLayout(label.getIterator(), graphics.getFontRenderContext());
        int textWidth = Math.min((int) Math.ceil(layout.getAdvance()), width);
        int startX = x + Math.max(0, (width - textWidth) / 2);
        fitText(graphics, text, label, layout, Math.max(12, width - 2)).draw(graphics, startX, baselineY);
    }

    private void paintMultilineText(
            Graphics2D graphics,
            String text,
            int x,
            int y,
            int width,
            int maxLines) {
        if (text == null || text.isBlank() || maxLines <= 0) {
            return;
        }
        String[] lines = text.replace("\r", "").split("\n");
        int row = 0;
        for (String line : lines) {
            if (row >= maxLines) {
                break;
            }
            String normalized = line.strip();
            if (normalized.startsWith("-")) {
                normalized = "• " + normalized.substring(1).strip();
            }
            if (normalized.startsWith("#")) {
                normalized = normalized.replaceFirst("^#+\\s*", "");
            }
            drawTruncatedText(graphics, normalized, x, y + row * 16, width);
            row++;
        }
    }

    private void paintWatermark(RenderContext context, Graphics2D graphics, String watermarkText) {
        graphics.setComposite(AlphaComposite.SrcOver.derive(context.darkTheme ? 0.14f : 0.1f));
        graphics.setColor(context.darkTheme ? new Color(248, 250, 252) : new Color(17, 24, 39));
        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 20));
        TextLayout layout = new TextLayout(exportText(watermarkText, graphics.getFont()).getIterator(), graphics.getFontRenderContext());
        for (int row = 0; row < 6; row++) {
            for (int col = 0; col < 5; col++) {
                int x = 60 + col * Math.max(220, context.width / 5);
                int y = 140 + row * Math.max(140, context.height / 6);
                graphics.rotate(Math.toRadians(-16), x, y);
                layout.draw(graphics, x, y);
                graphics.rotate(Math.toRadians(16), x, y);
            }
        }
        graphics.setComposite(AlphaComposite.SrcOver);
    }

    private RenderContext resolveContext(JsonNode screenSpec) {
        JsonNode source = screenSpec != null && screenSpec.isObject() ? screenSpec : null;
        int width = clamp(source == null ? 1920 : source.path("width").asInt(1920), 640, 7680);
        int height = clamp(source == null ? 1080 : source.path("height").asInt(1080), 360, 4320);
        String name = source == null ? "DTS 大屏导出" : source.path("name").asText("DTS 大屏导出");
        String theme = source == null ? null : source.path("theme").asText(null);
        String background = source == null ? "#0d1b2a" : source.path("backgroundColor").asText("#0d1b2a");
        Color backgroundColor = parseColor(background, new Color(13, 27, 42));
        String backgroundImageSource = source == null ? null : trimToNull(source.path("backgroundImage").asText(null));
        BufferedImage backgroundImage = loadSafeImage(backgroundImageSource);
        boolean darkTheme = isDarkTheme(theme, backgroundColor);
        JsonNode components = source == null ? null : source.path("components");
        return new RenderContext(width, height, name, backgroundColor, backgroundImage, darkTheme, components);
    }

    private boolean isDarkTheme(String theme, Color background) {
        if (theme != null) {
            String text = theme.trim().toLowerCase(Locale.ROOT);
            if ("glacier".equals(text)) {
                return false;
            }
            if (!text.isEmpty()) {
                return true;
            }
        }
        int brightness = (background.getRed() + background.getGreen() + background.getBlue()) / 3;
        return brightness < 150;
    }

    private Color resolveComponentColor(String type, boolean darkTheme) {
        String key = type == null ? "" : type.toLowerCase(Locale.ROOT);
        if (key.contains("number")) {
            return darkTheme ? new Color(30, 58, 138, 220) : new Color(219, 234, 254, 230);
        }
        if (key.contains("table")) {
            return darkTheme ? new Color(30, 41, 59, 220) : new Color(241, 245, 249, 240);
        }
        if (key.contains("chart") || key.contains("map")) {
            return darkTheme ? new Color(15, 118, 110, 205) : new Color(204, 251, 241, 235);
        }
        if (key.contains("filter")) {
            return darkTheme ? new Color(76, 29, 149, 205) : new Color(237, 233, 254, 235);
        }
        return darkTheme ? new Color(51, 65, 85, 210) : new Color(226, 232, 240, 240);
    }

    private Color parseColor(String text, Color fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        String value = text.trim();
        if (value.startsWith("#")) {
            try {
                if (value.length() == 7) {
                    return new Color(Integer.parseInt(value.substring(1), 16));
                }
                if (value.length() == 9) {
                    int rgb = Integer.parseInt(value.substring(1), 16);
                    int alpha = rgb & 0xff;
                    return new Color((rgb >> 24) & 0xff, (rgb >> 16) & 0xff, (rgb >> 8) & 0xff, alpha);
                }
            } catch (NumberFormatException ignore) {
                return fallback;
            }
        }
        return fallback;
    }

    private void drawTruncatedText(Graphics2D graphics, String text, int x, int y, int maxWidth) {
        if (text == null || text.isBlank()) {
            return;
        }
        AttributedString label = exportText(text, graphics.getFont());
        TextLayout layout = new TextLayout(label.getIterator(), graphics.getFontRenderContext());
        fitText(graphics, text, label, layout, maxWidth).draw(graphics, x, y);
    }

    private TextLayout fitText(Graphics2D graphics, String text, AttributedString label, TextLayout layout, int maxWidth) {
        if (layout.getAdvance() <= maxWidth) {
            return layout;
        }
        var fontContext = graphics.getFontRenderContext();
        String ellipsis = "...";
        float targetWidth = Math.max(12, maxWidth - new TextLayout(ellipsis, graphics.getFont(), fontContext).getAdvance());
        int end = new TextMeasurer(label.getIterator(), fontContext).getLineBreakIndex(0, targetWidth);
        String truncated = text.substring(0, end) + ellipsis;
        return new TextLayout(exportText(truncated, graphics.getFont()).getIterator(), fontContext);
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }

    private record SeriesData(String name, List<Double> values) {
    }

    private record NamedValue(String name, double value) {
    }

    private record GeoFeature(String name, String code, List<List<double[]>> rings) {
    }

    private record RenderContext(
            int width,
            int height,
            String name,
            Color backgroundColor,
            BufferedImage backgroundImage,
            boolean darkTheme,
            JsonNode components) {
    }
}

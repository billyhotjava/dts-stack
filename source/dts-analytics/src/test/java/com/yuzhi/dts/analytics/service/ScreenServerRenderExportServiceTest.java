package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScreenServerRenderExportServiceTest {

    static {
        System.setProperty("java.awt.headless", "true");
    }

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void renderPng_respectsPixelRatioAndProducesNonTransparentImage() throws Exception {
        ScreenServerRenderExportService service = new ScreenServerRenderExportService();
        JsonNode spec = objectMapper.readTree("""
                {
                  "name": "导出渲染测试",
                  "width": 1280,
                  "height": 720,
                  "theme": "legacy-dark",
                  "backgroundColor": "#0d1b2a",
                  "components": [
                    {
                      "id": "c1",
                      "type": "line-chart",
                      "name": "趋势图",
                      "x": 40,
                      "y": 90,
                      "width": 560,
                      "height": 260,
                      "zIndex": 1,
                      "visible": true,
                      "config": {
                        "title": "产量趋势",
                        "xAxisData": ["一", "二", "三", "四", "五", "六"],
                        "series": [{ "name": "产量", "data": [12, 18, 15, 22, 19, 24] }]
                      }
                    },
                    {
                      "id": "c2",
                      "type": "table",
                      "name": "明细表",
                      "x": 640,
                      "y": 90,
                      "width": 580,
                      "height": 260,
                      "zIndex": 2,
                      "visible": true,
                      "config": {
                        "header": ["设备", "状态", "产量"],
                        "data": [["A-01", "在线", "120"], ["A-02", "告警", "98"], ["A-03", "在线", "133"]]
                      }
                    },
                    {
                      "id": "c3",
                      "type": "number-card",
                      "name": "总产量",
                      "x": 40,
                      "y": 390,
                      "width": 300,
                      "height": 180,
                      "zIndex": 3,
                      "visible": true,
                      "config": {
                        "title": "总产量",
                        "prefix": "",
                        "suffix": " 件",
                        "value": 12345
                      }
                    }
                  ]
                }
                """);

        byte[] png = service.renderPng(spec, true, "DTS", 2.0d, null);
        assertThat(png).isNotEmpty();

        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        assertThat(image).isNotNull();
        assertThat(image.getWidth()).isEqualTo(2560);
        assertThat(image.getHeight()).isEqualTo(1440);

        int alpha = (image.getRGB(image.getWidth() / 2, image.getHeight() / 2) >>> 24) & 0xff;
        assertThat(alpha).isGreaterThan(0);
    }

    @Test
    void renderPdf_outputsPdfBinary() throws Exception {
        ScreenServerRenderExportService service = new ScreenServerRenderExportService();
        JsonNode spec = objectMapper.readTree("""
                {
                  "name": "PDF测试",
                  "width": 800,
                  "height": 450,
                  "backgroundColor": "#f6f7f9",
                  "theme": "glacier",
                  "components": [
                    {
                      "id": "t1",
                      "type": "title",
                      "name": "标题",
                      "x": 40,
                      "y": 80,
                      "width": 320,
                      "height": 80,
                      "zIndex": 1,
                      "visible": true,
                      "config": { "text": "商务主题导出" }
                    }
                  ]
                }
                """);

        byte[] pdf = service.renderPdf(spec, false, "", 1.5d, "DATA_INTERNAL | snapshot-001");
        assertThat(pdf).isNotEmpty();
        assertThat(new String(pdf, 0, Math.min(4, pdf.length))).isEqualTo("%PDF");
        try (PDDocument document = PDDocument.load(pdf)) {
            BufferedImage page = new PDFRenderer(document).renderImage(0);
            assertThat(new Color(page.getRGB(778, 424)).getRed()).isLessThan(100);
        }
    }

    @Test
    void renderPng_supportsAdvancedComponentTypes() throws Exception {
        ScreenServerRenderExportService service = new ScreenServerRenderExportService();
        JsonNode spec = objectMapper.readTree("""
                {
                  "name": "高级组件导出",
                  "width": 1366,
                  "height": 768,
                  "theme": "legacy-dark",
                  "backgroundColor": "#0d1b2a",
                  "components": [
                    {
                      "id": "g1",
                      "type": "gauge-chart",
                      "name": "综合得分",
                      "x": 40,
                      "y": 100,
                      "width": 300,
                      "height": 220,
                      "zIndex": 1,
                      "visible": true,
                      "config": { "value": 78 }
                    },
                    {
                      "id": "r1",
                      "type": "radar-chart",
                      "name": "能力雷达",
                      "x": 380,
                      "y": 100,
                      "width": 320,
                      "height": 220,
                      "zIndex": 2,
                      "visible": true,
                      "config": {
                        "data": [
                          { "name": "质量", "value": 88 },
                          { "name": "效率", "value": 76 },
                          { "name": "成本", "value": 69 },
                          { "name": "交付", "value": 81 },
                          { "name": "稳定", "value": 73 }
                        ]
                      }
                    },
                    {
                      "id": "p1",
                      "type": "progress-bar",
                      "name": "任务进度",
                      "x": 740,
                      "y": 100,
                      "width": 280,
                      "height": 120,
                      "zIndex": 3,
                      "visible": true,
                      "config": { "value": 64 }
                    },
                    {
                      "id": "d1",
                      "type": "digital-flop",
                      "name": "实时指标",
                      "x": 40,
                      "y": 360,
                      "width": 300,
                      "height": 150,
                      "zIndex": 4,
                      "visible": true,
                      "config": { "value": 45678 }
                    },
                    {
                      "id": "f1",
                      "type": "filter-date-range",
                      "name": "日期筛选",
                      "x": 380,
                      "y": 360,
                      "width": 320,
                      "height": 72,
                      "zIndex": 5,
                      "visible": true,
                      "config": { "label": "日期区间" }
                    },
                    {
                      "id": "m1",
                      "type": "image",
                      "name": "背景图",
                      "x": 740,
                      "y": 260,
                      "width": 300,
                      "height": 220,
                      "zIndex": 6,
                      "visible": true,
                      "config": { "src": "https://example.com/a.png" }
                    },
                    {
                      "id": "s1",
                      "type": "shape",
                      "name": "矩形装饰",
                      "x": 1080,
                      "y": 100,
                      "width": 220,
                      "height": 220,
                      "zIndex": 7,
                      "visible": true,
                      "config": { "shapeType": "rect" }
                    }
                  ]
                }
                """);

        byte[] png = service.renderPng(spec, false, "", 1.0d, null);
        assertThat(png).isNotEmpty();
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        assertThat(image).isNotNull();
        assertThat(image.getWidth()).isEqualTo(1366);
        assertThat(image.getHeight()).isEqualTo(768);
    }

    @Test
    void renderPng_drawsRealImageVideoPosterAndChoroplethGeoJson(@TempDir Path tempDir) throws Exception {
        byte[] redPng = solidColorPng(32, 32, new Color(220, 38, 38));
        String redDataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(redPng);

        byte[] greenPng = solidColorPng(32, 32, new Color(22, 163, 74));
        Files.write(tempDir.resolve("logo-green.png"), greenPng);

        byte[] bluePng = solidColorPng(64, 64, new Color(37, 99, 235));
        String blueDataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(bluePng);

        ScreenServerRenderExportService service = new ScreenServerRenderExportService(tempDir, null);
        String specJson = """
                {
                  "name": "真实素材与地图导出",
                  "width": 1200,
                  "height": 700,
                  "theme": "legacy-dark",
                  "backgroundColor": "#0d1b2a",
                  "components": [
                    {
                      "id": "img-data",
                      "type": "image",
                      "name": "内联图",
                      "x": 40,
                      "y": 100,
                      "width": 220,
                      "height": 180,
                      "zIndex": 1,
                      "visible": true,
                      "config": { "src": "%s", "fit": "fill" }
                    },
                    {
                      "id": "img-local",
                      "type": "image",
                      "name": "本地素材",
                      "x": 280,
                      "y": 100,
                      "width": 220,
                      "height": 180,
                      "zIndex": 2,
                      "visible": true,
                      "config": { "src": "/api/infra/screen-images/logo-green.png", "fit": "fill" }
                    },
                    {
                      "id": "vid-poster",
                      "type": "video",
                      "name": "视频封面",
                      "x": 520,
                      "y": 100,
                      "width": 240,
                      "height": 180,
                      "zIndex": 3,
                      "visible": true,
                      "config": { "src": "https://example.com/v.mp4", "poster": "%s" }
                    },
                    {
                      "id": "map-geo",
                      "type": "map-chart",
                      "name": "区域分布",
                      "x": 40,
                      "y": 310,
                      "width": 500,
                      "height": 340,
                      "zIndex": 4,
                      "visible": true,
                      "config": {
                        "regions": [
                          { "name": "北区", "value": 95 },
                          { "name": "南区", "value": 20 }
                        ],
                        "customGeoJson": {
                          "type": "FeatureCollection",
                          "features": [
                            {
                              "type": "Feature",
                              "properties": { "name": "北区", "adcode": "100001" },
                              "geometry": {
                                "type": "Polygon",
                                "coordinates": [[[100.0, 30.0], [110.0, 30.0], [110.0, 40.0], [100.0, 40.0], [100.0, 30.0]]]
                              }
                            },
                            {
                              "type": "Feature",
                              "properties": { "name": "南区", "adcode": "100002" },
                              "geometry": {
                                "type": "Polygon",
                                "coordinates": [[[110.0, 30.0], [120.0, 30.0], [120.0, 40.0], [110.0, 40.0], [110.0, 30.0]]]
                              }
                            }
                          ]
                        }
                      }
                    }
                  ]
                }
                """.formatted(redDataUri, blueDataUri);

        byte[] png = service.renderPng(objectMapper.readTree(specJson), false, "", 1.0d, null);
        BufferedImage rendered = ImageIO.read(new ByteArrayInputStream(png));
        assertThat(rendered).isNotNull();

        // Data URI image drew red pixels inside (40..260, 130..270)
        Color redSample = new Color(rendered.getRGB(150, 200), true);
        assertThat(redSample.getRed()).isGreaterThan(180);
        assertThat(redSample.getGreen()).isLessThan(80);

        // Local allowlisted image drew green pixels inside (280..500, 130..270)
        Color greenSample = new Color(rendered.getRGB(390, 200), true);
        assertThat(greenSample.getGreen()).isGreaterThan(130);
        assertThat(greenSample.getRed()).isLessThan(80);

        // Video poster drew blue pixels inside (520..760, 130..270) away from center play badge
        Color blueSample = new Color(rendered.getRGB(555, 160), true);
        assertThat(blueSample.getBlue()).isGreaterThan(180);
    }

    @Test
    void renderFromSnapshotPdf_appliesWatermarkAndClassificationSeal() throws Exception {
        byte[] canvasPng = solidColorPng(640, 360, new Color(15, 23, 42));
        String snapshotDataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(canvasPng);

        ScreenServerRenderExportService service = new ScreenServerRenderExportService();
        byte[] pdf = service.renderFromSnapshotPdf(
                snapshotDataUrl,
                640,
                360,
                true,
                "DTS-CONFIDENTIAL",
                "密级: DATA_INTERNAL | 快照: snap-001");

        assertThat(pdf).isNotEmpty();
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        try (PDDocument doc = PDDocument.load(pdf)) {
            assertThat(doc.getNumberOfPages()).isEqualTo(1);
        }
    }

    @Test
    void renderFromSnapshotPng_distinguishesChineseSealGlyphs() throws Exception {
        String snapshot = "data:image/png;base64," + Base64.getEncoder().encodeToString(solidColorPng(640, 360, Color.BLACK));
        ScreenServerRenderExportService service = new ScreenServerRenderExportService();
        byte[] seal = service.renderFromSnapshotPng(snapshot, 640, 360, false, "",
                "密级: INTERNAL | 快照: a9424138");
        byte[] swapped = service.renderFromSnapshotPng(snapshot, 640, 360, false, "",
                "快照: INTERNAL | 密级: a9424138");
        BufferedImage first = ImageIO.read(new ByteArrayInputStream(seal));
        BufferedImage second = ImageIO.read(new ByteArrayInputStream(swapped));

        // The labels have equal width but different Chinese glyphs. Placeholder boxes would yield identical pixels.
        int[] firstBadge = first.getRGB(350, 314, 280, 34, null, 0, 280);
        int[] secondBadge = second.getRGB(350, 314, 280, 34, null, 0, 280);
        assertThat(Arrays.equals(firstBadge, secondBadge)).isFalse();
    }

    @Test
    void renderPng_distinguishesChineseScreenTitlesAndTableText() throws Exception {
        String spec = """
                {"name":"%s BI", "width":800, "height":450, "components":[
                  {"type":"table", "name":"%s", "x":40, "y":96, "width":400, "height":132,
                   "config":{"header":["%s"],"data":[["%s A01"]]}}
                ]}
                """;
        ScreenServerRenderExportService service = new ScreenServerRenderExportService();
        var firstSpec = objectMapper.readTree(spec.formatted("经营总览", "采购明细", "物料名称", "设备组件"));
        var secondSpec = objectMapper.readTree(spec.formatted("治理监控", "生产报表", "异常指标", "检修工具"));
        String seal = "密级: INTERNAL | 快照: a9424138";
        BufferedImage first = ImageIO.read(new ByteArrayInputStream(service.renderPng(firstSpec, false, "", 1, seal)));
        BufferedImage second = ImageIO.read(new ByteArrayInputStream(service.renderPng(secondSpec, false, "", 1, seal)));

        // Equal-length labels must produce different glyphs even when the OS supplies no Chinese fonts.
        assertDifferentPixels(first, second, 44, 34, 250, 30);
        assertDifferentPixels(first, second, 52, 103, 150, 16);
        assertDifferentPixels(first, second, 56, 129, 150, 15);
        assertDifferentPixels(first, second, 56, 150, 150, 15);
    }

    private void assertDifferentPixels(BufferedImage first, BufferedImage second, int x, int y, int width, int height) {
        int[] firstPixels = first.getRGB(x, y, width, height, null, 0, width);
        int[] secondPixels = second.getRGB(x, y, width, height, null, 0, width);
        assertThat(Arrays.equals(firstPixels, secondPixels)).as("screen text at (%s, %s)", x, y).isFalse();
    }

    private byte[] solidColorPng(int width, int height, Color color) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setColor(color);
            g.fillRect(0, 0, width, height);
        } finally {
            g.dispose();
        }
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        }
    }
}

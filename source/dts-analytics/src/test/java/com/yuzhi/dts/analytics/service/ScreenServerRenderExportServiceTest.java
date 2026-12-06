package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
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

    @Test
    void renderPng_resolvesAll34ChineseProvincesAndGlobalMapsFromConfiguredGeoJsonDir(@TempDir Path geoDir) throws Exception {
        Map<String, List<String>> regionAliases = Map.ofEntries(
                Map.entry("china.json", List.of("china", "100000", "中国", "全国", "中华人民共和国")),
                Map.entry("world.json", List.of("world", "世界", "全球")),
                Map.entry("110000.json", List.of("北京市", "北京", "北京市.json", "110000")),
                Map.entry("120000.json", List.of("天津市", "天津")),
                Map.entry("130000.json", List.of("河北省", "河北")),
                Map.entry("140000.json", List.of("山西省", "山西")),
                Map.entry("150000.json", List.of("内蒙古自治区", "内蒙古")),
                Map.entry("210000.json", List.of("辽宁省", "辽宁")),
                Map.entry("220000.json", List.of("吉林省", "吉林")),
                Map.entry("230000.json", List.of("黑龙江省", "黑龙江")),
                Map.entry("310000.json", List.of("上海市", "上海")),
                Map.entry("320000.json", List.of("江苏省", "江苏")),
                Map.entry("330000.json", List.of("浙江省", "浙江")),
                Map.entry("340000.json", List.of("安徽省", "安徽")),
                Map.entry("350000.json", List.of("福建省", "福建")),
                Map.entry("360000.json", List.of("江西省", "江西")),
                Map.entry("370000.json", List.of("山东省", "山东")),
                Map.entry("410000.json", List.of("河南省", "河南")),
                Map.entry("420000.json", List.of("湖北省", "湖北")),
                Map.entry("430000.json", List.of("湖南省", "湖南")),
                Map.entry("440000.json", List.of("广东省", "广东", "广东.json")),
                Map.entry("450000.json", List.of("广西壮族自治区", "广西")),
                Map.entry("460000.json", List.of("海南省", "海南")),
                Map.entry("500000.json", List.of("重庆市", "重庆")),
                Map.entry("510000.json", List.of("四川省", "四川")),
                Map.entry("520000.json", List.of("贵州省", "贵州")),
                Map.entry("530000.json", List.of("云南省", "云南")),
                Map.entry("540000.json", List.of("西藏自治区", "西藏")),
                Map.entry("610000.json", List.of("陕西省", "陕西")),
                Map.entry("620000.json", List.of("甘肃省", "甘肃")),
                Map.entry("630000.json", List.of("青海省", "青海")),
                Map.entry("640000.json", List.of("宁夏回族自治区", "宁夏")),
                Map.entry("650000.json", List.of("新疆维吾尔自治区", "新疆")),
                Map.entry("710000.json", List.of("台湾省", "台湾")),
                Map.entry("810000.json", List.of("香港特别行政区", "香港")),
                Map.entry("820000.json", List.of("澳门特别行政区", "澳门"))
        );

        String sampleGeoJson = """
                {
                  "type": "FeatureCollection",
                  "features": [
                    {
                      "type": "Feature",
                      "properties": { "name": "测试区", "adcode": "999999" },
                      "geometry": {
                        "type": "Polygon",
                        "coordinates": [[[100.0, 20.0], [115.0, 20.0], [115.0, 35.0], [100.0, 35.0], [100.0, 20.0]]]
                      }
                    }
                  ]
                }
                """;
        for (String fileName : regionAliases.keySet()) {
            Files.writeString(geoDir.resolve(fileName), sampleGeoJson, StandardCharsets.UTF_8);
        }

        ScreenServerRenderExportService service = new ScreenServerRenderExportService(geoDir, geoDir);
        JsonNode fallbackSpec = objectMapper.readTree("""
                {"name":"地图验证","width":800,"height":480,"components":[
                  {"id":"m1","type":"map-chart","name":"区域地图","x":40,"y":96,"width":520,"height":320,
                   "config":{"mapScope":"未知区域","regions":[{"name":"测试区","value":88}]}}
                ]}
                """);
        BufferedImage fallbackImg = ImageIO.read(new ByteArrayInputStream(service.renderPng(fallbackSpec, false, "", 1.0d, null)));
        int[] fallbackPixels = fallbackImg.getRGB(60, 140, 460, 240, null, 0, 460);

        for (Map.Entry<String, List<String>> entry : regionAliases.entrySet()) {
            for (String alias : entry.getValue()) {
                JsonNode spec = objectMapper.readTree("""
                        {"name":"地图验证","width":800,"height":480,"components":[
                          {"id":"m1","type":"map-chart","name":"区域地图","x":40,"y":96,"width":520,"height":320,
                           "config":{"mapScope":"%s","regions":[{"name":"测试区","value":88}]}}
                        ]}
                        """.formatted(alias));
                BufferedImage rendered = ImageIO.read(new ByteArrayInputStream(service.renderPng(spec, false, "", 1.0d, null)));
                int[] mapPixels = rendered.getRGB(60, 140, 460, 240, null, 0, 460);
                assertThat(Arrays.equals(mapPixels, fallbackPixels))
                        .as("mapScope '%s' (%s) should render GeoJSON polygon rather than fallback summary", alias, entry.getKey())
                        .isFalse();
            }
        }
    }

    @Test
    void renderPng_fetchesAllowlistedImagesAndBackgroundOverInternalHttpAndBlocksSsrf(@TempDir Path emptyImagesDir) throws Exception {
        byte[] bgOrangePng = solidColorPng(64, 64, new Color(234, 88, 12));
        byte[] cardEmeraldPng = solidColorPng(32, 32, new Color(16, 185, 129));
        byte[] posterPurplePng = solidColorPng(32, 32, new Color(139, 92, 246));

        AtomicInteger redirectTargetHits = new AtomicInteger();
        AtomicInteger totalHttpHits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/api/infra/screen-images/", exchange -> {
                totalHttpHits.incrementAndGet();
                String path = exchange.getRequestURI().getPath();
                byte[] body = null;
                if (path.endsWith("/bg-orange.png")) {
                    body = bgOrangePng;
                } else if (path.endsWith("/card-emerald.png")) {
                    body = cardEmeraldPng;
                } else if (path.endsWith("/poster-purple.png")) {
                    body = posterPurplePng;
                } else if (path.endsWith("/redir.png")) {
                    exchange.getResponseHeaders().set("Location", "/redirect-target.png");
                    exchange.sendResponseHeaders(302, -1);
                    exchange.close();
                    return;
                }
                if (body == null) {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "image/png");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            });
            server.createContext("/redirect-target.png", exchange -> {
                redirectTargetHits.incrementAndGet();
                exchange.sendResponseHeaders(200, cardEmeraldPng.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(cardEmeraldPng);
                }
            });
            server.start();

            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            ScreenServerRenderExportService service = new ScreenServerRenderExportService(emptyImagesDir, null, baseUrl);

            JsonNode spec = objectMapper.readTree("""
                    {
                      "name": "内网回源与背景图测试",
                      "width": 900,
                      "height": 540,
                      "backgroundColor": "#0d1b2a",
                      "backgroundImage": "/api/infra/screen-images/bg-orange.png",
                      "components": [
                        {
                          "id": "img1",
                          "type": "image",
                          "name": "远程白名单图",
                          "x": 40,
                          "y": 110,
                          "width": 200,
                          "height": 160,
                          "config": { "src": "/infra/screen-images/card-emerald.png", "fit": "fill" }
                        },
                        {
                          "id": "vid1",
                          "type": "video",
                          "name": "远程封面",
                          "x": 280,
                          "y": 110,
                          "width": 220,
                          "height": 160,
                          "config": { "poster": "screen-images/poster-purple.png" }
                        }
                      ]
                    }
                    """);
            BufferedImage rendered = ImageIO.read(new ByteArrayInputStream(service.renderPng(spec, false, "", 1.0d, null)));

            // Canvas background outside header/components should show orange backgroundImage
            Color bgSample = new Color(rendered.getRGB(820, 450), true);
            assertThat(bgSample.getRed()).isGreaterThan(200);
            assertThat(bgSample.getGreen()).isBetween(60, 120);

            // Image component should draw emerald image fetched over internal HTTP
            Color cardSample = new Color(rendered.getRGB(140, 190), true);
            assertThat(cardSample.getGreen()).isGreaterThan(150);
            assertThat(cardSample.getBlue()).isBetween(90, 160);

            // Video component should draw purple poster fetched over internal HTTP (away from center play badge and title bar)
            Color posterSample = new Color(rendered.getRGB(315, 165), true);
            assertThat(posterSample.getBlue()).isGreaterThan(200);
            assertThat(posterSample.getRed()).isBetween(100, 175);

            int hitsBeforeSsrf = totalHttpHits.get();
            JsonNode ssrfSpec = objectMapper.readTree("""
                    {
                      "name": "SSRF拦截测试",
                      "width": 800,
                      "height": 450,
                      "components": [
                        {"id":"s1","type":"image","x":20,"y":96,"width":120,"height":100,"config":{"src":"/api/infra/screen-images/../../../etc/passwd.png"}},
                        {"id":"s2","type":"image","x":150,"y":96,"width":120,"height":100,"config":{"src":"http://169.254.169.254/latest/meta-data/a.png"}},
                        {"id":"s3","type":"image","x":280,"y":96,"width":120,"height":100,"config":{"src":"/api/infra/screen-images/sub/a.png"}},
                        {"id":"s4","type":"image","x":410,"y":96,"width":120,"height":100,"config":{"src":"/api/infra/screen-images/a.png%2e%2e"}},
                        {"id":"s5","type":"image","x":540,"y":96,"width":120,"height":100,"config":{"src":"/api/infra/screen-images/a.png?token=1"}},
                        {"id":"s6","type":"image","x":20,"y":210,"width":120,"height":100,"config":{"src":"/api/infra/screen-images/a.png#frag"}},
                        {"id":"s7","type":"image","x":150,"y":210,"width":120,"height":100,"config":{"src":"/api/infra/screen-images/a.png;jsessionid=1"}},
                        {"id":"s8","type":"image","x":280,"y":210,"width":120,"height":100,"config":{"src":"/api/infra/screen-images/vector.svg"}}
                      ]
                    }
                    """);
            byte[] ssrfPng = service.renderPng(ssrfSpec, false, "", 1.0d, null);
            assertThat(ssrfPng).isNotEmpty();
            // None of the invalid/SSRF paths should even trigger an HTTP request
            assertThat(totalHttpHits.get()).isEqualTo(hitsBeforeSsrf);

            // 302 redirect must NOT be followed
            JsonNode redirectSpec = objectMapper.readTree("""
                    {
                      "name": "Redirect拦截",
                      "width": 640,
                      "height": 360,
                      "components": [
                        {"id":"r1","type":"image","x":40,"y":100,"width":160,"height":120,"config":{"src":"/api/infra/screen-images/redir.png"}}
                      ]
                    }
                    """);
            byte[] redirPng = service.renderPng(redirectSpec, false, "", 1.0d, null);
            assertThat(redirPng).isNotEmpty();
            assertThat(redirectTargetHits.get()).isZero();
        } finally {
            server.stop(0);
        }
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

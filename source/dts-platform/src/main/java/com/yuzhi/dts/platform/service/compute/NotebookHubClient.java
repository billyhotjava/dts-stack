package com.yuzhi.dts.platform.service.compute;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookHubTestResult;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * HTTP client for JupyterHub REST API and single-user Contents API.
 */
@Component
public class NotebookHubClient {

    private static final Logger log = LoggerFactory.getLogger(NotebookHubClient.class);
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public NotebookHubClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    public record HubServerStatus(boolean exists, boolean ready, String pending, String url, String lastActivity) {}

    public NotebookHubTestResult testConnection(String hubInternalUrl, String apiToken) {
        long start = System.currentTimeMillis();
        if (!StringUtils.hasText(hubInternalUrl)) {
            return new NotebookHubTestResult(false, "请配置 JupyterHub 内部地址", 0L, null);
        }
        try {
            String base = trimTrailingSlash(hubInternalUrl);
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(base + "/hub/api/info"))
                .timeout(Duration.ofSeconds(6))
                .GET();
            if (StringUtils.hasText(apiToken)) {
                req.header("Authorization", "token " + apiToken.trim());
            }
            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long elapsed = System.currentTimeMillis() - start;
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                JsonNode body = objectMapper.readTree(resp.body());
                String version = body.path("version").asText("unknown");
                return new NotebookHubTestResult(true, "JupyterHub 连通正常", elapsed, version);
            }
            return new NotebookHubTestResult(false, "JupyterHub 返回 HTTP " + resp.statusCode(), elapsed, null);
        } catch (Exception ex) {
            long elapsed = System.currentTimeMillis() - start;
            return new NotebookHubTestResult(false, "无法连接 JupyterHub: " + ex.getMessage(), elapsed, null);
        }
    }

    public boolean startNamedServer(
        String hubInternalUrl,
        String apiToken,
        String username,
        String serverName,
        UUID sessionId,
        String nodeCode,
        String profileCode
    ) {
        requireHubConfig(hubInternalUrl, apiToken);
        String base = trimTrailingSlash(hubInternalUrl);
        String encodedUser = encodeSegment(username);
        String encodedServer = encodeSegment(serverName);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sessionId", sessionId.toString());
        payload.put("username", username);
        payload.put("nodeCode", nodeCode);
        payload.put("profileCode", profileCode);
        try {
            ensureUserExists(base, apiToken, username);
            String json = objectMapper.writeValueAsString(payload);
            HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/hub/api/users/" + encodedUser + "/servers/" + encodedServer))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "token " + apiToken.trim())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 201 || resp.statusCode() == 202 || resp.statusCode() == 200) {
                return resp.statusCode() != 202;
            }
            throw new IllegalStateException("JupyterHub 启动会话失败 (HTTP " + resp.statusCode() + "): " + truncate(resp.body()));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("调用 JupyterHub 被中断", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("调用 JupyterHub 启动会话异常: " + ex.getMessage(), ex);
        }
    }

    public boolean stopNamedServer(String hubInternalUrl, String apiToken, String username, String serverName) {
        requireHubConfig(hubInternalUrl, apiToken);
        String base = trimTrailingSlash(hubInternalUrl);
        String encodedUser = encodeSegment(username);
        String encodedServer = encodeSegment(serverName);
        try {
            HttpRequest req = HttpRequest.newBuilder(
                    URI.create(base + "/hub/api/users/" + encodedUser + "/servers/" + encodedServer)
                )
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "token " + apiToken.trim())
                .header("Content-Type", "application/json")
                .method("DELETE", HttpRequest.BodyPublishers.ofString("{\"remove\":true}"))
                .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 204 || resp.statusCode() == 202 || resp.statusCode() == 200 || resp.statusCode() == 404) {
                return resp.statusCode() == 204 || resp.statusCode() == 200;
            }
            throw new IllegalStateException("JupyterHub 停止会话失败 (HTTP " + resp.statusCode() + "): " + truncate(resp.body()));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("调用 JupyterHub 被中断", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("调用 JupyterHub 停止会话异常: " + ex.getMessage(), ex);
        }
    }

    public Optional<HubServerStatus> getNamedServerStatus(String hubInternalUrl, String apiToken, String username, String serverName) {
        if (!StringUtils.hasText(hubInternalUrl) || !StringUtils.hasText(apiToken)) {
            return Optional.empty();
        }
        String base = trimTrailingSlash(hubInternalUrl);
        String encodedUser = encodeSegment(username);
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/hub/api/users/" + encodedUser))
                .timeout(Duration.ofSeconds(8))
                .header("Authorization", "token " + apiToken.trim())
                .GET()
                .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 404) {
                return Optional.of(new HubServerStatus(false, false, null, null, null));
            }
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return Optional.empty();
            }
            JsonNode root = objectMapper.readTree(resp.body());
            if (!root.path("servers").isObject()) {
                return Optional.empty();
            }
            JsonNode server = root.path("servers").path(serverName);
            if (server.isMissingNode() || server.isNull()) {
                return Optional.of(new HubServerStatus(false, false, null, null, null));
            }
            return Optional.of(
                new HubServerStatus(
                    true,
                    server.path("ready").asBoolean(false),
                    server.path("pending").isNull() ? null : server.path("pending").asText(null),
                    server.path("url").asText(null),
                    server.path("last_activity").asText(null)
                )
            );
        } catch (Exception ex) {
            log.debug("Failed to query Hub server status for {}/{}: {}", username, serverName, ex.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Reads a saved .ipynb file from the running user server via Jupyter Contents API.
     */
    public String readNotebookContent(
        String hubInternalUrl,
        String apiToken,
        String username,
        String serverName,
        String notebookPath
    ) {
        requireHubConfig(hubInternalUrl, apiToken);
        String base = trimTrailingSlash(hubInternalUrl);
        String cleanPath = sanitizeNotebookPath(notebookPath);
        String encodedUser = encodeSegment(username);
        String encodedServer = encodeSegment(serverName);
        String encodedPath = encodeSegment(cleanPath).replace("%2F", "/");
        URI uri = URI.create(base + "/user/" + encodedUser + "/" + encodedServer + "/api/contents/" + encodedPath + "?content=1");
        try {
            HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "token " + apiToken.trim())
                .GET()
                .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 404) {
                throw new IllegalArgumentException("未在当前工作区找到文件: " + cleanPath);
            }
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IllegalStateException("读取工作区 Notebook 失败 (HTTP " + resp.statusCode() + ")");
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode content = root.path("content");
            if (content.isMissingNode() || content.isNull()) {
                throw new IllegalArgumentException("Notebook 文件内容为空: " + cleanPath);
            }
            return content.isTextual() ? content.asText() : objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(content);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("读取工作区 Notebook 异常: " + ex.getMessage(), ex);
        }
    }

    private void ensureUserExists(String base, String apiToken, String username) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/hub/api/users/" + encodeSegment(username)))
            .timeout(Duration.ofSeconds(8))
            .header("Authorization", "token " + apiToken.trim())
            .POST(HttpRequest.BodyPublishers.noBody())
            .build();
        int status = httpClient.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status != 201 && status != 409 && status != 200) {
            throw new IllegalStateException("JupyterHub 创建用户失败 (HTTP " + status + ")");
        }
    }

    static String sanitizeNotebookPath(String rawPath) {
        if (!StringUtils.hasText(rawPath)) {
            throw new IllegalArgumentException("请提供要归档的 .ipynb 文件路径");
        }
        String normalized = rawPath.trim().replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.contains("..") || !normalized.toLowerCase(java.util.Locale.ROOT).endsWith(".ipynb")) {
            throw new IllegalArgumentException("仅允许归档工作区内的 .ipynb 文件");
        }
        return normalized;
    }

    private void requireHubConfig(String hubInternalUrl, String apiToken) {
        if (!StringUtils.hasText(hubInternalUrl) || !StringUtils.hasText(apiToken)) {
            throw new IllegalStateException("未配置 JupyterHub 内部地址或 API Token，请先在管理端计算节点管理 → 接入设置中完成配置");
        }
    }

    private String trimTrailingSlash(String url) {
        String trimmed = url.trim();
        String base = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        return URI.create(base).getPath().isEmpty() ? base + "/jupyter" : base;
    }

    private String encodeSegment(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String truncate(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        return raw.length() > 240 ? raw.substring(0, 240) : raw;
    }
}

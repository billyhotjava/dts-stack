package com.yuzhi.dts.admin.service.keycloak;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakRoleDTO;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakGroupDTO;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResponseErrorHandler;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.util.StringUtils;

@Service
@Primary
public class KeycloakAdminRestClient implements KeycloakAdminClient {

    private static final Logger LOG = LoggerFactory.getLogger(KeycloakAdminRestClient.class);
    private static final TypeReference<List<Map<String, Object>>> LIST_OF_MAP = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    public static final String BASELINE_PASSWORD_POLICY =
        "length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername";
    public static final boolean BASELINE_BRUTE_FORCE_PROTECTED = true;
    public static final boolean BASELINE_PERMANENT_LOCKOUT = false;
    public static final int BASELINE_FAILURE_FACTOR = 5;
    public static final int BASELINE_WAIT_INCREMENT_SECONDS = 900;
    public static final int BASELINE_MAX_FAILURE_WAIT_SECONDS = 1800;
    public static final int BASELINE_MAX_DELTA_TIME_SECONDS = 43200;

    public static final int BASELINE_MIN_PASSWORD_LENGTH = 10;
    public static final int BASELINE_MIN_UPPER_CASE = 1;
    public static final int BASELINE_MIN_LOWER_CASE = 1;
    public static final int BASELINE_MIN_DIGITS = 1;
    public static final int BASELINE_MIN_SPECIAL_CHARS = 1;
    public static final int BASELINE_MIN_PASSWORD_HISTORY = 5;

    private static final Pattern PASSWORD_POLICY_SPLITTER = Pattern.compile("\\s+and\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern PASSWORD_POLICY_TOKEN_PATTERN = Pattern.compile(
        "^([A-Za-z][A-Za-z0-9_-]*)(?:\\(([^()]*)\\))?$"
    );
    private static final Pattern NON_NEGATIVE_INT_PATTERN = Pattern.compile("^\\d+$");

    private static final int MIN_FAILURE_FACTOR = 1;
    private static final int MAX_FAILURE_FACTOR = 20;
    private static final int MIN_LOCKOUT_SECONDS = 60;
    private static final int MAX_LOCKOUT_SECONDS = 86400;
    private static final int MAX_PASSWORD_POLICY_LENGTH = 1024;

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final URI usersEndpoint;
    private final URI rolesEndpoint;
    private final URI groupsEndpoint;
    private final URI clientsEndpoint;

    public KeycloakAdminRestClient(
        @Value("${spring.security.oauth2.client.provider.oidc.issuer-uri}") String issuerUri,
        RestTemplateBuilder restTemplateBuilder,
        ObjectMapper objectMapper
    ) {
        this.objectMapper = objectMapper;
        this.restTemplate = restTemplateBuilder
            .setConnectTimeout(Duration.ofSeconds(5))
            .setReadTimeout(Duration.ofSeconds(10))
            .errorHandler(new NoOpErrorHandler())
            .build();
        this.usersEndpoint = resolveUsersEndpoint(issuerUri);
        this.rolesEndpoint = resolveRolesEndpoint(issuerUri);
        this.groupsEndpoint = resolveGroupsEndpoint(issuerUri);
        this.clientsEndpoint = resolveClientsEndpoint(issuerUri);
        LOG.info("Keycloak admin endpoints: users={}, roles={}, groups={}", usersEndpoint, rolesEndpoint, groupsEndpoint);
    }

    @Override
    public List<KeycloakUserDTO> listUsers(int first, int max, String accessToken) {
        URI uri = UriComponentsBuilder
            .fromUri(usersEndpoint)
            .queryParam("first", first)
            .queryParam("max", max)
            .build(true)
            .toUri();
        try {
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return List.of();
            }
            List<Map<String, Object>> body = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            return body.stream().map(this::toUserDto).toList();
        } catch (Exception ex) {
            LOG.warn("Failed to list Keycloak users: {}", ex.getMessage());
            return List.of();
        }
    }

    @Override
    public Optional<KeycloakUserDTO> findByUsername(String username, String accessToken) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        URI uri = UriComponentsBuilder
            .fromUri(usersEndpoint)
            .queryParam("username", username)
            .queryParam("exact", true)
            .build()
            .encode()
            .toUri();
        try {
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return Optional.empty();
            }
            List<Map<String, Object>> body = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            return body.stream().findFirst().map(this::toUserDto);
        } catch (Exception ex) {
            LOG.warn("Failed to search Keycloak user {}: {}", username, ex.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<KeycloakUserDTO> findByUsernameStrict(String username, String accessToken) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        URI uri = UriComponentsBuilder
            .fromUri(usersEndpoint)
            .queryParam("username", username)
            .queryParam("exact", true)
            .build()
            .encode()
            .toUri();
        try {
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw toRuntime("查询 Keycloak 用户失败", response);
            }
            if (response.getBody() == null) {
                return Optional.empty();
            }
            List<Map<String, Object>> body = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            return body.stream().findFirst().map(this::toUserDto);
        } catch (RuntimeException ex) {
            if (ex instanceof IllegalStateException && ex.getMessage() != null && ex.getMessage().startsWith("查询 Keycloak 用户失败")) {
                throw ex;
            }
            throw new IllegalStateException("查询 Keycloak 用户失败: " + ex.getMessage(), ex);
        } catch (Exception ex) {
            throw new IllegalStateException("查询 Keycloak 用户失败: " + ex.getMessage(), ex);
        }
    }

    @Override
    public List<KeycloakUserDTO> searchUsers(String keyword, String accessToken) {
        String query = keyword == null ? "" : keyword.trim();
        if (query.isEmpty()) {
            return List.of();
        }
        URI uri = UriComponentsBuilder
            .fromUri(usersEndpoint)
            .queryParam("search", query)
            .queryParam("max", 200)
            .build()
            .encode()
            .toUri();
        try {
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return List.of();
            }
            List<Map<String, Object>> body = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            return body.stream().map(this::toUserDto).toList();
        } catch (Exception ex) {
            LOG.warn("Failed to fuzzy-search Keycloak users by '{}': {}", keyword, ex.getMessage());
            return List.of();
        }
    }

    @Override
    public KeycloakUserDTO createUser(KeycloakUserDTO payload, String accessToken) {
        Map<String, Object> representation = toRepresentation(payload);
        ResponseEntity<String> response = exchange(usersEndpoint, HttpMethod.POST, accessToken, representation);
        if (response.getStatusCode().is2xxSuccessful()) {
            Optional<KeycloakUserDTO> created = locateCreatedUser(response, payload, accessToken);
            return created.orElseGet(() -> copyDto(payload));
        }
        throw toRuntime("创建 Keycloak 用户失败", response);
    }

    @Override
    public KeycloakUserDTO updateUser(String userId, KeycloakUserDTO payload, String accessToken) {
        URI uri = userUri(userId);
        Map<String, Object> representation = toRepresentation(payload);
        ResponseEntity<String> response = exchange(uri, HttpMethod.PUT, accessToken, representation);
        if (response.getStatusCode().is2xxSuccessful() || response.getStatusCode().is2xxSuccessful()) {
            return findById(userId, accessToken).orElseGet(() -> copyDto(payload));
        }
        throw toRuntime("更新 Keycloak 用户失败", response);
    }

    @Override
    public void replaceUserAttributes(KeycloakUserDTO current, Map<String, List<String>> attributes, String accessToken) {
        // Keycloak 26 with the declarative user profile clears root fields such as email when they are missing.
        Map<String, Object> representation = new LinkedHashMap<>();
        if (current.getUsername() != null) representation.put("username", current.getUsername());
        if (current.getEmail() != null) representation.put("email", current.getEmail());
        if (current.getFirstName() != null) representation.put("firstName", current.getFirstName());
        if (current.getLastName() != null) representation.put("lastName", current.getLastName());
        if (current.getEmailVerified() != null) representation.put("emailVerified", current.getEmailVerified());
        representation.put("attributes", attributes);
        ResponseEntity<String> response = exchange(userUri(current.getId()), HttpMethod.PUT, accessToken, representation);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw requestStatusFailure("更新 Keycloak 用户属性失败", response);
        }
    }

    @Override
    public void deleteUser(String userId, String accessToken) {
        URI uri = userUri(userId);
        ResponseEntity<String> response = exchange(uri, HttpMethod.DELETE, accessToken, null);
        if (!response.getStatusCode().is2xxSuccessful() && response.getStatusCode().value() != 204 && response.getStatusCode().value() != 202) {
            throw toRuntime("删除 Keycloak 用户失败", response);
        }
    }

    @Override
    public List<KeycloakGroupDTO> listGroups(String accessToken) {
        try {
            // Need full representations so that 'path' and 'attributes' (e.g., dts_org_id) are present
            URI uri = UriComponentsBuilder.fromUri(groupsEndpoint).queryParam("briefRepresentation", false).build(true).toUri();
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null || response.getBody().isBlank()) {
                return List.of();
            }
            List<Map<String, Object>> body = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            return body.stream().map(this::toGroupDto).toList();
        } catch (Exception ex) {
            LOG.warn("Failed to list Keycloak groups: {}", ex.getMessage());
            return List.of();
        }
    }

    @Override
    public Optional<KeycloakGroupDTO> findGroup(String groupId, String accessToken) {
        if (groupId == null || groupId.isBlank()) {
            return Optional.empty();
        }
        URI uri = groupUri(groupId);
        try {
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null || response.getBody().isBlank()) {
                return Optional.empty();
            }
            Map<String, Object> body = objectMapper.readValue(response.getBody(), MAP_TYPE);
            return Optional.of(toGroupDto(body));
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            LOG.warn("Failed to fetch Keycloak group {}: {}", groupId, ex.getResponseBodyAsString());
            return Optional.empty();
        } catch (Exception ex) {
            LOG.warn("Failed to fetch Keycloak group {}: {}", groupId, ex.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public KeycloakGroupDTO createGroup(KeycloakGroupDTO payload, String parentGroupId, String accessToken) {
        URI target = parentGroupId == null || parentGroupId.isBlank() ? groupsEndpoint : groupUri(parentGroupId, "children");
        Map<String, Object> representation = toGroupRepresentation(payload);
        ResponseEntity<String> response = exchange(target, HttpMethod.POST, accessToken, representation);
        if (!response.getStatusCode().is2xxSuccessful()) {
            Optional<KeycloakGroupDTO> fallback = findGroupByAttributes(payload, accessToken)
                .or(() -> findGroupByName(payload.getName(), accessToken));
            return fallback
                .map(existing -> {
                    LOG.warn(
                        "Keycloak returned {} while creating group {}, resolved existing group {} instead",
                        response.getStatusCode(),
                        payload.getName(),
                        existing.getId()
                    );
                    return existing;
                })
                .orElseGet(() -> {
                    LOG.error(
                        "Keycloak failed to create group {}: status={} body={}",
                        payload.getName(),
                        response.getStatusCode(),
                        truncate(response.getBody())
                    );
                    KeycloakGroupDTO phantom = copyGroup(payload);
                    phantom.setId(null);
                    return phantom;
                });
        }
        return findGroupByLocation(response, accessToken)
            .or(() -> findGroupByAttributes(payload, accessToken))
            .or(() -> findGroupByName(payload.getName(), accessToken))
            .orElseGet(() -> copyGroup(payload));
    }

    @Override
    public KeycloakGroupDTO updateGroup(String groupId, KeycloakGroupDTO payload, String accessToken) {
        URI uri = groupUri(groupId);
        Map<String, Object> representation = toGroupRepresentation(payload);
        ResponseEntity<String> response = exchange(uri, HttpMethod.PUT, accessToken, representation);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw toRuntime("更新 Keycloak 组失败", response);
        }
        return findGroup(groupId, accessToken).orElseGet(() -> copyGroup(payload));
    }

    @Override
    public void moveGroup(String groupId, String groupName, String parentGroupId, String accessToken) {
        if (groupId == null || groupId.isBlank()) {
            throw new IllegalArgumentException("groupId 不能为空");
        }
        URI target = parentGroupId == null || parentGroupId.isBlank() ? groupsEndpoint : groupUri(parentGroupId, "children");
        Map<String, Object> representation = new LinkedHashMap<>();
        representation.put("id", groupId);
        representation.put("name", groupName == null ? groupId : groupName);
        ResponseEntity<String> response = exchange(target, HttpMethod.POST, accessToken, representation);
        int status = response.getStatusCode().value();
        if (status != 201 && status != 204) {
            throw toRuntime("移动 Keycloak 组失败", response);
        }
    }

    @Override
    public void deleteGroup(String groupId, String accessToken) {
        URI uri = groupUri(groupId);
        ResponseEntity<String> response = exchange(uri, HttpMethod.DELETE, accessToken, null);
        if (!response.getStatusCode().is2xxSuccessful() && response.getStatusCode().value() != 204) {
            throw toRuntime("删除 Keycloak 组失败", response);
        }
    }

    @Override
    public void resetPassword(String userId, String newPassword, boolean temporary, String accessToken) {
        URI uri = userUri(userId, "reset-password");
        Map<String, Object> payload = Map.of(
            "type",
            "password",
            "value",
            newPassword,
            "temporary",
            temporary
        );
        ResponseEntity<String> response = exchange(uri, HttpMethod.PUT, accessToken, payload);
        if (!response.getStatusCode().is2xxSuccessful() && response.getStatusCode().value() != 204) {
            throw toRuntime("重置密码失败", response);
        }
    }

    @Override
    public Optional<KeycloakAdminClient.CurrentUser> currentUser(String stableId, String accessToken) {
        try {
            var response = exchange(userUri(stableId), HttpMethod.GET, accessToken, null);
            if (response.getBody() == null || !response.getStatusCode().is2xxSuccessful()) throw new IllegalStateException("Incomplete user response");
            KeycloakUserDTO user = toUserDto(objectMapper.readValue(response.getBody(), MAP_TYPE));
            if (!stableId.equals(user.getId()) || user.getEnabled() == null) throw new IllegalStateException("Incomplete stable identity");
            var roleResponse = exchange(userUri(stableId, "role-mappings", "realm", "composite"), HttpMethod.GET, accessToken, null);
            if (roleResponse.getBody() == null || !roleResponse.getStatusCode().is2xxSuccessful()) throw new IllegalStateException("Incomplete role response");
            List<Map<String,Object>> roleObjects = objectMapper.readValue(roleResponse.getBody(), LIST_OF_MAP);
            List<String> roles = roleObjects.stream().map(role -> stringValue(role.get("name"))).toList();
            if (roles.stream().anyMatch(role -> role == null || role.isBlank())) throw new IllegalStateException("Incomplete role identity");
            return Optional.of(new KeycloakAdminClient.CurrentUser(user, roles));
        } catch (org.springframework.web.client.HttpClientErrorException.NotFound missing) {
            return Optional.empty();
        } catch (Exception unavailable) {
            throw new IllegalStateException("Authoritative directory unavailable", unavailable);
        }
    }

    @Override
    public List<KeycloakUserDTO> currentRoleMembers(String role, String accessToken) {
        URI uri = UriComponentsBuilder.fromUri(rolesEndpoint).pathSegment(role, "users")
            .queryParam("first", 0).queryParam("max", 1001).queryParam("briefRepresentation", false).build().encode().toUri();
        try {
            var response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (response.getBody() == null || !response.getStatusCode().is2xxSuccessful()) throw new IllegalStateException("Incomplete membership");
            List<Map<String,Object>> body = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            if (body.size() > 1000) throw new IllegalStateException("Directory selection exceeds bounded capacity");
            return body.stream().map(this::toUserDto).toList();
        } catch (Exception unavailable) { throw new IllegalStateException("Authoritative membership unavailable", unavailable); }
    }

    @Override
    public Optional<KeycloakUserDTO> findById(String userId, String accessToken) {
        return fetchById(userId, accessToken);
    }

    @Override
    public Optional<KeycloakUserDTO> findByIdStrict(String userId, String accessToken) {
        if (!StringUtils.hasText(userId)) {
            throw new IllegalArgumentException("Keycloak 用户标识不能为空");
        }
        ResponseEntity<String> response = exchange(userUri(userId), HttpMethod.GET, accessToken, null);
        if (response.getStatusCode().value() == 404) {
            return Optional.empty();
        }
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw requestStatusFailure("查询 Keycloak 用户失败", response);
        }
        if (!StringUtils.hasText(response.getBody())) {
            throw new IllegalStateException("Keycloak 用户响应为空");
        }
        try {
            KeycloakUserDTO user = toUserDto(objectMapper.readValue(response.getBody(), MAP_TYPE));
            if (!userId.equals(user.getId()) || !StringUtils.hasText(user.getUsername())) {
                throw new IllegalStateException("Keycloak 用户响应的账号标识不完整或不匹配");
            }
            return Optional.of(user);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Keycloak 用户响应格式错误", ex);
        }
    }

    private Optional<KeycloakUserDTO> fetchById(String userId, String accessToken) {
        URI uri = userUri(userId);
        try {
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return Optional.empty();
            }
            Map<String, Object> body = objectMapper.readValue(response.getBody(), MAP_TYPE);
            return Optional.of(toUserDto(body));
        } catch (Exception ex) {
            LOG.warn("Failed to fetch Keycloak user {}: {}", userId, ex.getMessage());
            return Optional.empty();
        }
    }

    private Optional<KeycloakUserDTO> locateCreatedUser(ResponseEntity<String> response, KeycloakUserDTO payload, String accessToken) {
        List<String> locations = response.getHeaders().get(HttpHeaders.LOCATION);
        if (locations != null) {
            for (String loc : locations) {
                Optional<KeycloakUserDTO> dto = findByLocation(loc, accessToken);
                if (dto.isPresent()) {
                    return dto;
                }
            }
        }
        return findByUsername(payload.getUsername(), accessToken);
    }

    private Optional<KeycloakGroupDTO> findGroupByLocation(ResponseEntity<String> response, String accessToken) {
        List<String> locations = response.getHeaders().get(HttpHeaders.LOCATION);
        if (locations != null) {
            for (String location : locations) {
                Optional<KeycloakGroupDTO> dto = findGroupByLocation(location, accessToken);
                if (dto.isPresent()) {
                    return dto;
                }
            }
        }
        return Optional.empty();
    }

    private Optional<KeycloakGroupDTO> findGroupByLocation(String location, String accessToken) {
        try {
            URI uri = new URI(location);
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return Optional.empty();
            }
            Map<String, Object> body = objectMapper.readValue(response.getBody(), MAP_TYPE);
            return Optional.of(toGroupDto(body));
        } catch (URISyntaxException | RestClientException | java.io.IOException ex) {
            LOG.warn("Failed to resolve created Keycloak group from location {}: {}", location, ex.getMessage());
            return Optional.empty();
        }
    }

    private Optional<KeycloakGroupDTO> findGroupByName(String name, String accessToken) {
        if (!StringUtils.hasText(name)) {
            return Optional.empty();
        }
        for (KeycloakGroupDTO root : listGroups(accessToken)) {
            Optional<KeycloakGroupDTO> match = findGroupByName(root, name);
            if (match.isPresent()) {
                return match;
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<KeycloakGroupDTO> findGroupByPath(String path, String accessToken) {
        if (!StringUtils.hasText(path)) {
            return Optional.empty();
        }
        for (KeycloakGroupDTO root : listGroups(accessToken)) {
            Optional<KeycloakGroupDTO> match = findGroupByPath(root, path);
            if (match.isPresent()) return match;
        }
        return Optional.empty();
    }

    private Optional<KeycloakGroupDTO> findGroupByPath(KeycloakGroupDTO node, String path) {
        if (node == null) return Optional.empty();
        if (path.equalsIgnoreCase(node.getPath())) {
            return Optional.of(copyGroup(node));
        }
        if (node.getSubGroups() != null) {
            for (KeycloakGroupDTO child : node.getSubGroups()) {
                Optional<KeycloakGroupDTO> match = findGroupByPath(child, path);
                if (match.isPresent()) return match;
            }
        }
        return Optional.empty();
    }

    @Override
    public List<KeycloakGroupDTO> listUserGroups(String userId, String accessToken) {
        if (!StringUtils.hasText(userId)) return List.of();
        try {
            return listUserGroupsStrict(userId, accessToken);
        } catch (RuntimeException ex) {
            LOG.warn("Failed to list groups for user {}: {}", userId, ex.getMessage());
            return List.of();
        }
    }

    @Override
    public List<KeycloakGroupDTO> listUserGroupsStrict(String userId, String accessToken) {
        URI uri = UriComponentsBuilder.fromUri(userUri(userId, "groups")).queryParam("briefRepresentation", false).build(true).toUri();
        ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw requestStatusFailure("查询 Keycloak 用户组失败", response);
        }
        if (!StringUtils.hasText(response.getBody())) {
            throw new IllegalStateException("Keycloak 用户组响应为空");
        }
        try {
            List<Map<String, Object>> groups = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            return groups.stream().map(this::toGroupDto).toList();
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Keycloak 用户组响应格式错误", ex);
        }
    }

    @Override
    public List<KeycloakUserDTO> listGroupMembers(String groupId, int first, int max, String accessToken) {
        if (!StringUtils.hasText(groupId)) return List.of();
        int safeFirst = Math.max(0, first);
        int safeMax = max <= 0 ? 10 : Math.min(max, 200);
        URI uri = UriComponentsBuilder
            .fromUri(groupUri(groupId, "members"))
            .queryParam("first", safeFirst)
            .queryParam("max", safeMax)
            .queryParam("briefRepresentation", true)
            .build()
            .encode()
            .toUri();
        try {
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            int status = response.getStatusCode().value();
            if (status == 404) {
                return List.of();
            }
            if (status >= 400) {
                throw toRuntime("查询 Keycloak 组成员失败", response);
            }
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null || response.getBody().isBlank()) {
                return List.of();
            }
            List<Map<String, Object>> body = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            List<KeycloakUserDTO> out = new ArrayList<>();
            for (Map<String, Object> it : body) {
                try {
                    out.add(toUserDto(it));
                } catch (Exception ignore) {}
            }
            return out;
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            LOG.warn("Failed to list members for group {}: {}", groupId, ex.getMessage());
            return List.of();
        }
    }

    @Override
    public void addUserToGroup(String userId, String groupId, String accessToken) {
        if (!StringUtils.hasText(userId) || !StringUtils.hasText(groupId)) return;
        URI uri = userUri(userId, "groups", groupId);
        ResponseEntity<String> response = exchange(uri, HttpMethod.PUT, accessToken, null);
        if (!response.getStatusCode().is2xxSuccessful() && response.getStatusCode().value() != 204) {
            throw toRuntime("加入 Keycloak 组失败", response);
        }
    }

    @Override
    public void removeUserFromGroup(String userId, String groupId, String accessToken) {
        if (!StringUtils.hasText(userId) || !StringUtils.hasText(groupId)) return;
        URI uri = userUri(userId, "groups", groupId);
        ResponseEntity<String> response = exchange(uri, HttpMethod.DELETE, accessToken, null);
        if (!response.getStatusCode().is2xxSuccessful() && response.getStatusCode().value() != 204) {
            throw toRuntime("移除 Keycloak 组失败", response);
        }
    }

    private Optional<KeycloakGroupDTO> findGroupByName(KeycloakGroupDTO node, String name) {
        if (node == null) {
            return Optional.empty();
        }
        if (name.equalsIgnoreCase(node.getName())) {
            return Optional.of(copyGroup(node));
        }
        if (node.getSubGroups() != null) {
            for (KeycloakGroupDTO child : node.getSubGroups()) {
                Optional<KeycloakGroupDTO> match = findGroupByName(child, name);
                if (match.isPresent()) {
                    return match;
                }
            }
        }
        return Optional.empty();
    }

    private Optional<KeycloakGroupDTO> findGroupByAttributes(KeycloakGroupDTO payload, String accessToken) {
        if (payload == null || payload.getAttributes() == null || payload.getAttributes().isEmpty()) {
            return Optional.empty();
        }
        List<String> orgIds = payload.getAttributes().get("dts_org_id");
        if (orgIds == null || orgIds.isEmpty()) {
            return Optional.empty();
        }
        String expected = null;
        for (String candidate : orgIds) {
            if (StringUtils.hasText(candidate)) {
                expected = candidate;
                break;
            }
        }
        if (!StringUtils.hasText(expected)) {
            return Optional.empty();
        }
        for (KeycloakGroupDTO root : listGroups(accessToken)) {
            Optional<KeycloakGroupDTO> match = findGroupByAttribute(root, "dts_org_id", expected);
            if (match.isPresent()) {
                return match;
            }
        }
        return Optional.empty();
    }

    private Optional<KeycloakGroupDTO> findGroupByAttribute(KeycloakGroupDTO node, String key, String expected) {
        if (node == null) {
            return Optional.empty();
        }
        if (attributeMatches(node, key, expected)) {
            return Optional.of(copyGroup(node));
        }
        if (node.getSubGroups() != null) {
            for (KeycloakGroupDTO child : node.getSubGroups()) {
                Optional<KeycloakGroupDTO> match = findGroupByAttribute(child, key, expected);
                if (match.isPresent()) {
                    return match;
                }
            }
        }
        return Optional.empty();
    }

    private boolean attributeMatches(KeycloakGroupDTO node, String key, String expected) {
        if (!StringUtils.hasText(key) || !StringUtils.hasText(expected) || node.getAttributes() == null) {
            return false;
        }
        List<String> values = node.getAttributes().get(key);
        if (values == null || values.isEmpty()) {
            return false;
        }
        for (String value : values) {
            if (value != null && Objects.equals(expected, value)) {
                return true;
            }
        }
        return false;
    }

    private KeycloakGroupDTO copyGroup(KeycloakGroupDTO source) {
        KeycloakGroupDTO target = new KeycloakGroupDTO();
        target.setId(source.getId());
        target.setName(source.getName());
        target.setPath(source.getPath());
        target.setDescription(source.getDescription());
        Map<String, List<String>> attrs = new LinkedHashMap<>();
        if (source.getAttributes() != null) {
            source.getAttributes().forEach((key, value) -> attrs.put(key, value == null ? List.of() : new ArrayList<>(value)));
        }
        target.setAttributes(attrs);
        if (source.getRealmRoles() != null) {
            target.setRealmRoles(new ArrayList<>(source.getRealmRoles()));
        }
        Map<String, List<String>> clientRoles = new LinkedHashMap<>();
        if (source.getClientRoles() != null) {
            source.getClientRoles().forEach((key, value) -> clientRoles.put(key, value == null ? List.of() : new ArrayList<>(value)));
        }
        target.setClientRoles(clientRoles);
        List<KeycloakGroupDTO> children = new ArrayList<>();
        if (source.getSubGroups() != null) {
            for (KeycloakGroupDTO child : source.getSubGroups()) {
                children.add(copyGroup(child));
            }
        }
        target.setSubGroups(children);
        return target;
    }

    private Optional<KeycloakUserDTO> findByLocation(String location, String accessToken) {
        try {
            URI uri = new URI(location);
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return Optional.empty();
            }
            Map<String, Object> body = objectMapper.readValue(response.getBody(), MAP_TYPE);
            return Optional.of(toUserDto(body));
        } catch (URISyntaxException | RestClientException | java.io.IOException ex) {
            LOG.warn("Failed to resolve created Keycloak user from location {}: {}", location, ex.getMessage());
            return Optional.empty();
        }
    }

    private URI userUri(String... segments) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUri(usersEndpoint);
        if (segments != null) {
            for (String segment : segments) {
                if (segment != null && !segment.isBlank()) {
                    builder.pathSegment(segment);
                }
            }
        }
        return builder.build(true).toUri();
    }

    private URI groupUri(String... segments) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUri(groupsEndpoint);
        if (segments != null) {
            for (String segment : segments) {
                if (segment != null && !segment.isBlank()) {
                    builder.pathSegment(segment);
                }
            }
        }
        return builder.build(true).toUri();
    }

    private ResponseEntity<String> exchange(URI uri, HttpMethod method, String accessToken, Object payload) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (accessToken != null && !accessToken.isBlank()) {
            headers.setBearerAuth(accessToken);
        }
        if (payload != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        HttpEntity<?> entity = payload == null ? new HttpEntity<>(headers) : new HttpEntity<>(payload, headers);
        try {
            if (LOG.isDebugEnabled()) {
                String bodyPreview;
                try {
                    bodyPreview = payload == null ? "<none>" : objectMapper.writeValueAsString(payload);
                } catch (Exception e) {
                    bodyPreview = String.valueOf(payload);
                }
                LOG.debug("KC ADMIN REQ method={}, uri={}, payload={}", method, uri, truncate(bodyPreview));
            }
            ResponseEntity<String> resp = restTemplate.exchange(uri, method, entity, String.class);
            int code = resp.getStatusCode().value();
            if (code >= 400) {
                String respBody = resp.getBody();
                LOG.warn("KC ADMIN RESP status={} uri={} body={}", code, uri, truncate(respBody));
            } else if (LOG.isDebugEnabled()) {
                LOG.debug("KC ADMIN RESP status={} uri={}", code, uri);
            }
            return resp;
        } catch (HttpStatusCodeException ex) {
            String respBody = ex.getResponseBodyAsString();
            LOG.warn("KC ADMIN EX status={} uri={} body={} error={}", ex.getStatusCode().value(), uri, truncate(respBody), ex.getMessage());
            return ResponseEntity.status(ex.getStatusCode()).headers(ex.getResponseHeaders()).body(respBody);
        }
    }

    private String truncate(String text) {
        if (text == null) return "<null>";
        String t = text.replaceAll("\n", " ");
        return t.length() > 500 ? t.substring(0, 500) + "..." : t;
    }

    private Map<String, Object> toGroupRepresentation(KeycloakGroupDTO dto) {
        Map<String, Object> rep = new LinkedHashMap<>();
        if (dto.getName() != null) {
            rep.put("name", dto.getName());
        }
        rep.put("description", dto.getDescription() == null ? "" : dto.getDescription());
        if (dto.getAttributes() != null && !dto.getAttributes().isEmpty()) {
            Map<String, List<String>> attributes = new LinkedHashMap<>();
            dto.getAttributes().forEach((key, value) -> {
                if (key != null) {
                    attributes.put(key, value == null ? List.of() : new ArrayList<>(value));
                }
            });
            if (!attributes.isEmpty()) {
                rep.put("attributes", attributes);
            }
        }
        return rep;
    }

    private Map<String, Object> toRepresentation(KeycloakUserDTO dto) {
        Map<String, Object> rep = new LinkedHashMap<>();
        if (dto.getUsername() != null) rep.put("username", dto.getUsername());
        if (dto.getEmail() != null) rep.put("email", dto.getEmail());
        // Do NOT write fullName into firstName — Keycloak User Profile uses attributes.fullName
        // as the canonical display name; firstName/lastName are not configured in the realm.
        if (dto.getEnabled() != null) rep.put("enabled", dto.getEnabled());
        if (dto.getEmailVerified() != null) rep.put("emailVerified", dto.getEmailVerified());
        Map<String, List<String>> attributes = new LinkedHashMap<>();
        if (dto.getAttributes() != null && !dto.getAttributes().isEmpty()) {
            dto
                .getAttributes()
                .forEach((key, value) -> {
                    if (key != null) {
                        attributes.put(key, value == null ? List.of() : new ArrayList<>(value));
                    }
                });
        }
        normalizeFullNameAttribute(attributes);
        if (dto.getFullName() != null && !dto.getFullName().isBlank()) {
            attributes.put("fullName", List.of(dto.getFullName()));
        }
        if (!attributes.isEmpty()) rep.put("attributes", attributes);
        // Important: Do NOT include role/group assignments in the user representation payload.
        // Keycloak expects realm/client role mappings and group memberships to be managed via dedicated endpoints
        // (role-mappings and group membership APIs). Including these fields here can cause 4xx/5xx errors during
        // create/update in some Keycloak versions and configurations.

        return rep;
    }

    @SuppressWarnings("unchecked")
    private KeycloakGroupDTO toGroupDto(Map<String, Object> map) {
        KeycloakGroupDTO dto = new KeycloakGroupDTO();
        dto.setId(stringValue(map.get("id")));
        dto.setName(stringValue(map.get("name")));
        dto.setPath(stringValue(map.get("path")));
        dto.setDescription(stringValue(map.get("description")));
        Map<String, List<String>> attributes = stringListMap(map.get("attributes"));

        dto.setAttributes(attributes);
        dto.setRealmRoles(stringList(map.get("realmRoles")));
        dto.setClientRoles(stringListMap(map.get("clientRoles")));
        Object subGroups = map.get("subGroups");
        if (subGroups instanceof Collection<?> collection) {
            List<KeycloakGroupDTO> children = new ArrayList<>();
            for (Object child : collection) {
                if (child instanceof Map<?, ?> childMap) {
                    children.add(toGroupDto((Map<String, Object>) childMap));
                }
            }
            dto.setSubGroups(children);
        }
        return dto;
    }

    private KeycloakUserDTO toUserDto(Map<String, Object> map) {
        KeycloakUserDTO dto = new KeycloakUserDTO();
        dto.setId(stringValue(map.get("id")));
        dto.setUsername(stringValue(map.get("username")));
        dto.setEmail(stringValue(map.get("email")));
        dto.setFirstName(stringValue(map.get("firstName")));
        dto.setLastName(stringValue(map.get("lastName")));
        dto.setEnabled(booleanValue(map.get("enabled")));
        dto.setEmailVerified(booleanValue(map.get("emailVerified")));
        dto.setCreatedTimestamp(longValue(map.get("createdTimestamp")));
        dto.setAttributes(stringListMap(map.get("attributes")));
        dto.setGroups(stringList(map.get("groups")));
        dto.setRealmRoles(stringList(map.get("realmRoles")));
        dto.setClientRoles(stringListMap(map.get("clientRoles")));
        // Resolve fullName from attributes.fullName (canonical source) with fallback to firstName
        String attrFullName = firstAttributeValue(dto.getAttributes(), "fullName");
        if (attrFullName != null && !attrFullName.isBlank()) {
            dto.setFullName(attrFullName.trim());
        } else if (dto.getFirstName() != null && !dto.getFirstName().isBlank()) {
            // Legacy compatibility: firstName may contain fullName from older writes
            dto.setFullName(dto.getFirstName().trim());
        }
        return dto;
    }

    private static String firstAttributeValue(Map<String, List<String>> attributes, String key) {
        if (attributes == null || key == null) return null;
        List<String> values = attributes.get(key);
        if (values == null || values.isEmpty()) return null;
        return values.get(0);
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Boolean booleanValue(Object value) {
        if (value instanceof Boolean b) return b;
        if (value instanceof String s) return Boolean.parseBoolean(s);
        return null;
    }

    private static Long longValue(Object value) {
        if (value instanceof Number n) return n.longValue();
        if (value instanceof String s) {
            try {
                return Long.parseLong(s);
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, List<String>> stringListMap(Object value) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = entry.getKey() == null ? null : entry.getKey().toString();
                if (key == null) continue;
                result.put(key, stringList(entry.getValue()));
            }
        }
        normalizeFullNameAttribute(result);
        return result;
    }

    @SuppressWarnings("unchecked")
    private List<String> stringList(Object value) {
        List<String> list = new ArrayList<>();
        if (value instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item != null) list.add(item.toString());
            }
        } else if (value != null) {
            list.add(value.toString());
        }
        return list;
    }

    private void normalizeFullNameAttribute(Map<String, List<String>> attributes) {
        if (attributes == null) {
            return;
        }
        List<String> legacy = attributes.remove("fullname");
        if (legacy != null && !legacy.isEmpty()) {
            List<String> existing = attributes.get("fullName");
            List<String> normalized = existing == null ? new ArrayList<>() : new ArrayList<>(existing);
            for (String value : legacy) {
                if (value == null) continue;
                String trimmed = value.trim();
                if (trimmed.isEmpty()) continue;
                if (normalized.stream().noneMatch(trimmed::equals)) {
                    normalized.add(trimmed);
                }
            }
            if (!normalized.isEmpty()) {
                attributes.put("fullName", normalized);
            }
        }
    }

    private String firstAttribute(Map<String, List<String>> attributes, String key) {
        if (attributes == null || key == null) return null;
        List<String> values = attributes.get(key);
        if (values == null || values.isEmpty()) return null;
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    @Override
    public List<KeycloakRoleDTO> listRealmRoles(String accessToken) {
        try {
            ResponseEntity<String> response = exchange(rolesEndpoint, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null || response.getBody().isBlank()) {
                return List.of();
            }
            List<Map<String, Object>> body = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            return body.stream().map(this::toRoleDto).toList();
        } catch (Exception ex) {
            LOG.warn("Failed to list Keycloak roles: {}", ex.getMessage());
            return List.of();
        }
    }

    @Override
    public Optional<KeycloakRoleDTO> findRealmRole(String roleName, String accessToken) {
        if (roleName == null || roleName.isBlank()) {
            return Optional.empty();
        }
        // roleName may contain non-ASCII (e.g., Chinese). Build unencoded and encode at the end.
        URI uri = UriComponentsBuilder.fromUri(rolesEndpoint).pathSegment(roleName).build().encode().toUri();
        try {
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null || response.getBody().isBlank()) {
                return Optional.empty();
            }
            Map<String, Object> body = objectMapper.readValue(response.getBody(), MAP_TYPE);
            return Optional.of(toRoleDto(body));
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            LOG.warn("Failed to fetch Keycloak role {}: {}", roleName, ex.getResponseBodyAsString());
            return Optional.empty();
        } catch (Exception ex) {
            LOG.warn("Failed to fetch Keycloak role {}: {}", roleName, ex.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public KeycloakRoleDTO upsertRealmRole(KeycloakRoleDTO role, String accessToken) {
        if (role == null || role.getName() == null || role.getName().isBlank()) {
            throw new IllegalArgumentException("角色名称不能为空");
        }
        Map<String, Object> representation = toRoleRepresentation(role);
        Optional<KeycloakRoleDTO> existing = findRealmRole(role.getName(), accessToken);
        ResponseEntity<String> response;
        if (existing.isPresent()) {
            URI uri = UriComponentsBuilder.fromUri(rolesEndpoint).pathSegment(role.getName()).build().encode().toUri();
            response = exchange(uri, HttpMethod.PUT, accessToken, representation);
        } else {
            response = exchange(rolesEndpoint, HttpMethod.POST, accessToken, representation);
        }
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw toRuntime("同步 Keycloak 角色失败", response);
        }
        return findRealmRole(role.getName(), accessToken).orElse(role);
    }

    @Override
    public void addRealmRolesToUser(String userId, List<String> roleNames, String accessToken) {
        if (userId == null || userId.isBlank() || roleNames == null || roleNames.isEmpty()) {
            return;
        }
        // Ensure roles exist prior to assignment to avoid Keycloak 404/409
        for (String name : roleNames) {
            if (name == null || name.isBlank()) continue;
            try {
                if (findRealmRole(name, accessToken).isEmpty()) {
                    KeycloakRoleDTO dto = new KeycloakRoleDTO();
                    dto.setName(name);
                    try {
                        upsertRealmRole(dto, accessToken);
                    } catch (RuntimeException ex) {
                        LOG.warn("Upsert realm role '{}' before assignment failed: {}", name, ex.getMessage());
                    }
                }
            } catch (Exception ex) {
                LOG.warn("Role existence check failed for '{}': {}", name, ex.getMessage());
            }
        }
        URI uri = userUri(userId, "role-mappings", "realm");
        List<Map<String, Object>> payload = toRealmRoleRepresentations(roleNames, accessToken);
        if (payload.isEmpty()) return;
        LOG.info("KC ADMIN add roles to user: userId={}, roles={}", userId, roleNames);
        ResponseEntity<String> response = exchange(uri, HttpMethod.POST, accessToken, payload);
        int status = response.getStatusCode().value();
        if (status != 200 && status != 201 && status != 204) {
            throw toRuntime("分配用户 Realm 角色失败", response);
        }
    }

    @Override
    public void removeRealmRolesFromUser(String userId, List<String> roleNames, String accessToken) {
        if (userId == null || userId.isBlank() || roleNames == null || roleNames.isEmpty()) {
            return;
        }
        URI uri = userUri(userId, "role-mappings", "realm");
        // Only include roles that actually exist to avoid 404 on removal
        List<String> existingNames = new ArrayList<>();
        for (String name : roleNames) {
            if (name == null || name.isBlank()) continue;
            try {
                if (findRealmRole(name, accessToken).isPresent()) {
                    existingNames.add(name);
                }
            } catch (Exception ex) {
                LOG.warn("Role existence check failed for '{}' during removal: {}", name, ex.getMessage());
            }
        }
        List<Map<String, Object>> payload = toRealmRoleRepresentations(existingNames, accessToken);
        if (payload.isEmpty()) return;
        LOG.info("KC ADMIN remove roles from user: userId={}, roles={}", userId, roleNames);
        ResponseEntity<String> response = exchange(uri, HttpMethod.DELETE, accessToken, payload);
        int status = response.getStatusCode().value();
        if (status != 200 && status != 204) {
            throw toRuntime("移除用户 Realm 角色失败", response);
        }
    }

    @Override
    public List<String> listUserRealmRoles(String userId, String accessToken) {
        if (userId == null || userId.isBlank()) {
            return List.of();
        }
        URI uri = userUri(userId, "role-mappings", "realm");
        try {
            LOG.debug("KC ADMIN list user realm roles: userId={}", userId);
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null || response.getBody().isBlank()) {
                return List.of();
            }
            List<Map<String, Object>> body = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            List<String> names = new ArrayList<>();
            for (Map<String, Object> m : body) {
                String name = stringValue(m.get("name"));
                if (name != null && !name.isBlank()) names.add(name);
            }
            return names;
        } catch (Exception ex) {
            LOG.warn("Failed to list realm roles for user {}: {}", userId, ex.getMessage());
            return List.of();
        }
    }

    @Override
    public List<KeycloakUserDTO> listUsersByRealmRole(String roleName, String accessToken) {
        if (roleName == null || roleName.isBlank()) {
            return List.of();
        }
        URI uri = UriComponentsBuilder
            .fromUri(rolesEndpoint)
            .pathSegment(roleName, "users")
            .queryParam("briefRepresentation", true)
            .build()
            .encode()
            .toUri();
        try {
            LOG.debug("KC ADMIN list users by realm role: {}", roleName);
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null || response.getBody().isBlank()) {
                return List.of();
            }
            List<Map<String, Object>> body = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            List<KeycloakUserDTO> out = new ArrayList<>();
            for (Map<String, Object> it : body) {
                try {
                    out.add(toUserDto(it));
                } catch (Exception ignore) {}
            }
            return out;
        } catch (Exception ex) {
            LOG.warn("Failed to list users by realm role {}: {}", roleName, ex.getMessage());
            return List.of();
        }
    }

    @Override
    public void deleteRealmRole(String roleName, String accessToken) {
        if (!org.springframework.util.StringUtils.hasText(roleName)) {
            return;
        }
        URI uri = UriComponentsBuilder.fromUri(rolesEndpoint).pathSegment(roleName).build().encode().toUri();
        LOG.info("KC ADMIN delete realm role: {}", roleName);
        ResponseEntity<String> response = exchange(uri, HttpMethod.DELETE, accessToken, null);
        int status = response.getStatusCode().value();
        if (status != 200 && status != 204) {
            throw toRuntime("删除 Keycloak 角色失败", response);
        }
    }

    private List<Map<String, Object>> toRealmRoleRepresentations(List<String> roleNames, String accessToken) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (String name : roleNames) {
            if (name == null || name.isBlank()) continue;
            Optional<KeycloakRoleDTO> role = findRealmRole(name, accessToken);
            Map<String, Object> rep = new LinkedHashMap<>();
            rep.put("name", name);
            role.map(KeycloakRoleDTO::getId).filter(id -> id != null && !id.isBlank()).ifPresent(id -> rep.put("id", id));
            if (role.isEmpty()) {
                LOG.warn("Realm role not found in Keycloak by name='{}' when building role-mappings payload; proceeding with name only", name);
            }
            list.add(rep);
        }
        return list;
    }

    private Map<String, Object> toRoleRepresentation(KeycloakRoleDTO dto) {
        Map<String, Object> rep = new LinkedHashMap<>();
        if (dto.getName() != null) {
            rep.put("name", dto.getName());
        }
        if (dto.getDescription() != null) {
            rep.put("description", dto.getDescription());
        }
        if (dto.getComposite() != null) {
            rep.put("composite", dto.getComposite());
        }
        if (dto.getClientRole() != null) {
            rep.put("clientRole", dto.getClientRole());
        }
        if (dto.getAttributes() != null && !dto.getAttributes().isEmpty()) {
            Map<String, List<String>> attributes = new LinkedHashMap<>();
            dto.getAttributes().forEach((key, value) -> {
                if (key != null && value != null) {
                    attributes.put(key, List.of(value));
                }
            });
            if (!attributes.isEmpty()) {
                rep.put("attributes", attributes);
            }
        }
        return rep;
    }

    private KeycloakRoleDTO toRoleDto(Map<String, Object> map) {
        KeycloakRoleDTO dto = new KeycloakRoleDTO();
        dto.setId(stringValue(map.get("id")));
        dto.setName(stringValue(map.get("name")));
        dto.setDescription(stringValue(map.get("description")));
        dto.setComposite(booleanValue(map.get("composite")));
        dto.setClientRole(booleanValue(map.get("clientRole")));
        dto.setContainerId(stringValue(map.get("containerId")));
        dto.setAttributes(flattenRoleAttributes(map.get("attributes")));
        return dto;
    }

    private Map<String, String> flattenRoleAttributes(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, String> attributes = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = entry.getKey() == null ? null : entry.getKey().toString();
            if (key == null) {
                continue;
            }
            List<String> list = stringList(entry.getValue());
            if (!list.isEmpty()) {
                attributes.put(key, list.get(0));
            }
        }
        return attributes;
    }

    private KeycloakUserDTO copyDto(KeycloakUserDTO source) {
        KeycloakUserDTO dto = new KeycloakUserDTO();
        dto.setId(source.getId());
        dto.setUsername(source.getUsername());
        dto.setEmail(source.getEmail());
        dto.setFirstName(source.getFirstName());
        dto.setLastName(source.getLastName());
        dto.setEnabled(source.getEnabled());
        dto.setEmailVerified(source.getEmailVerified());
        dto.setAttributes(source.getAttributes());
        dto.setGroups(source.getGroups());
        dto.setRealmRoles(source.getRealmRoles());
        dto.setClientRoles(source.getClientRoles());
        dto.setCreatedTimestamp(source.getCreatedTimestamp());
        return dto;
    }

    private RuntimeException toRuntime(String message, ResponseEntity<String> response) {
        String body = response.getBody();
        if (body != null && !body.isBlank()) {
            return new IllegalStateException(message + ": " + body);
        }
        return new IllegalStateException(message + ": HTTP " + response.getStatusCode().value());
    }

    private RestClientResponseException requestStatusFailure(String message, ResponseEntity<String> response) {
        var status = response.getStatusCode();
        return new RestClientResponseException(message + ": HTTP " + status.value(), status, "", null, null, null);
    }

    private static URI resolveRolesEndpoint(String issuerUri) {
        URI issuer = URI.create(issuerUri);
        String path = issuer.getPath();
        if (path == null || !path.toLowerCase(Locale.ROOT).startsWith("/realms/")) {
            throw new IllegalArgumentException("Unsupported issuer URI for Keycloak: " + issuerUri);
        }
        String realm = path.substring("/realms/".length());
        if (realm.isEmpty()) {
            throw new IllegalArgumentException("Keycloak realm cannot be resolved from issuer URI " + issuerUri);
        }
        String base = issuer.getScheme() + "://" + issuer.getAuthority() + "/admin/realms/" + realm + "/roles";
        return URI.create(base);
    }

    private static URI resolveGroupsEndpoint(String issuerUri) {
        URI issuer = URI.create(issuerUri);
        String path = issuer.getPath();
        if (path == null || !path.toLowerCase(Locale.ROOT).startsWith("/realms/")) {
            throw new IllegalArgumentException("Unsupported issuer URI for Keycloak: " + issuerUri);
        }
        String realm = path.substring("/realms/".length());
        if (realm.isEmpty()) {
            throw new IllegalArgumentException("Keycloak realm cannot be resolved from issuer URI " + issuerUri);
        }
        String base = issuer.getScheme() + "://" + issuer.getAuthority() + "/admin/realms/" + realm + "/groups";
        return URI.create(base);
    }

    private static URI resolveClientsEndpoint(String issuerUri) {
        URI issuer = URI.create(issuerUri);
        String path = issuer.getPath();
        if (path == null || !path.toLowerCase(java.util.Locale.ROOT).startsWith("/realms/")) {
            throw new IllegalArgumentException("Unsupported issuer URI for Keycloak: " + issuerUri);
        }
        String realm = path.substring("/realms/".length());
        if (realm.isEmpty()) {
            throw new IllegalArgumentException("Keycloak realm cannot be resolved from issuer URI " + issuerUri);
        }
        String base = issuer.getScheme() + "://" + issuer.getAuthority() + "/admin/realms/" + realm + "/clients";
        return URI.create(base);
    }

    // ---- Client roles helpers ----

    @Override
    public java.util.Optional<String> resolveClientUuid(String clientId, String accessToken) {
        if (clientId == null || clientId.isBlank()) return java.util.Optional.empty();
        URI uri = org.springframework.web.util.UriComponentsBuilder
            .fromUri(clientsEndpoint)
            .queryParam("clientId", clientId)
            .build()
            .toUri();
        try {
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return java.util.Optional.empty();
            }
            java.util.List<java.util.Map<String, Object>> list = objectMapper.readValue(response.getBody(), LIST_OF_MAP);
            for (var m : list) {
                String id = stringValue(m.get("id"));
                if (id != null && !id.isBlank()) return java.util.Optional.of(id);
            }
            return java.util.Optional.empty();
        } catch (Exception ex) {
            return java.util.Optional.empty();
        }
    }

    private URI clientRolesEndpoint(String clientUuid) {
        return org.springframework.web.util.UriComponentsBuilder.fromUri(clientsEndpoint).pathSegment(clientUuid, "roles").build().toUri();
    }

    @Override
    public java.util.Optional<KeycloakRoleDTO> findClientRole(String clientId, String roleName, String accessToken) {
        if (clientId == null || roleName == null) return java.util.Optional.empty();
        java.util.Optional<String> uuid = resolveClientUuid(clientId, accessToken);
        String clientUuid = uuid.orElse(null);
        if (clientUuid == null) return java.util.Optional.empty();
        URI uri = org.springframework.web.util.UriComponentsBuilder
            .fromUri(clientRolesEndpoint(clientUuid))
            .pathSegment(roleName)
            .build()
            .encode()
            .toUri();
        try {
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null || response.getBody().isBlank()) {
                return java.util.Optional.empty();
            }
            java.util.Map<String, Object> body = objectMapper.readValue(response.getBody(), MAP_TYPE);
            return java.util.Optional.of(toRoleDto(body));
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode().value() == 404) return java.util.Optional.empty();
            return java.util.Optional.empty();
        } catch (Exception ex) {
            return java.util.Optional.empty();
        }
    }

    @Override
    public KeycloakRoleDTO upsertClientRole(String clientId, KeycloakRoleDTO role, String accessToken) {
        if (clientId == null || role == null || role.getName() == null || role.getName().isBlank()) {
            throw new IllegalArgumentException("clientId/roleName 不能为空");
        }
        java.util.Optional<String> uuid = resolveClientUuid(clientId, accessToken);
        String clientUuid = uuid.orElseThrow(() -> new IllegalStateException("找不到 Keycloak 客户端: " + clientId));
        java.util.Optional<KeycloakRoleDTO> existing = findClientRole(clientId, role.getName(), accessToken);
        ResponseEntity<String> response;
        if (existing.isPresent()) {
            // PUT roles-by-id/{id}
            String rid = existing.map(KeycloakRoleDTO::getId).orElseThrow(() -> new IllegalStateException("缺少角色ID: " + role.getName()));
            URI uri = org.springframework.web.util.UriComponentsBuilder
                .fromUri(clientRolesEndpoint(clientUuid))
                .path("-by-id/")
                .path(rid)
                .build()
                .toUri();
            response = exchange(uri, HttpMethod.PUT, accessToken, toRoleRepresentation(role));
        } else {
            URI uri = clientRolesEndpoint(clientUuid);
            response = exchange(uri, HttpMethod.POST, accessToken, toRoleRepresentation(role));
        }
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw toRuntime("同步 Keycloak Client 角色失败", response);
        }
        return findClientRole(clientId, role.getName(), accessToken).orElse(role);
    }

    @Override
    public void addClientRolesToUser(String userId, String clientId, java.util.List<String> roleNames, String accessToken) {
        if (userId == null || clientId == null || roleNames == null || roleNames.isEmpty()) return;
        java.util.Optional<String> uuid = resolveClientUuid(clientId, accessToken);
        String clientUuid = uuid.orElseThrow(() -> new IllegalStateException("找不到 Keycloak 客户端: " + clientId));
        java.util.List<java.util.Map<String, Object>> payload = new java.util.ArrayList<>();
        for (String name : roleNames) {
            if (name == null || name.isBlank()) continue;
            java.util.Optional<KeycloakRoleDTO> existing = findClientRole(clientId, name, accessToken);
            if (existing.isEmpty()) {
                KeycloakRoleDTO dto = new KeycloakRoleDTO();
                dto.setName(name);
                try { upsertClientRole(clientId, dto, accessToken); } catch (RuntimeException ignore) {}
                existing = findClientRole(clientId, name, accessToken);
            }
            java.util.Map<String, Object> rep = new java.util.LinkedHashMap<>();
            rep.put("name", name);
            existing.map(KeycloakRoleDTO::getId).filter(id -> id != null && !id.isBlank()).ifPresent(id -> rep.put("id", id));
            payload.add(rep);
        }
        if (payload.isEmpty()) return;
        URI uri = userUri(userId, "role-mappings", "clients", clientUuid);
        ResponseEntity<String> response = exchange(uri, HttpMethod.POST, accessToken, payload);
        int status = response.getStatusCode().value();
        if (status != 200 && status != 201 && status != 204) {
            throw toRuntime("分配用户 Client 角色失败", response);
        }
    }

    @Override
    public void removeClientRolesFromUser(String userId, String clientId, java.util.List<String> roleNames, String accessToken) {
        if (userId == null || clientId == null || roleNames == null || roleNames.isEmpty()) return;
        java.util.Optional<String> uuid = resolveClientUuid(clientId, accessToken);
        String clientUuid = uuid.orElseThrow(() -> new IllegalStateException("找不到 Keycloak 客户端: " + clientId));
        java.util.List<java.util.Map<String, Object>> payload = new java.util.ArrayList<>();
        for (String name : roleNames) {
            if (name == null || name.isBlank()) continue;
            java.util.Map<String, Object> rep = new java.util.LinkedHashMap<>();
            rep.put("name", name);
            findClientRole(clientId, name, accessToken).map(KeycloakRoleDTO::getId).filter(id -> id != null && !id.isBlank()).ifPresent(id -> rep.put("id", id));
            payload.add(rep);
        }
        if (payload.isEmpty()) return;
        URI uri = userUri(userId, "role-mappings", "clients", clientUuid);
        ResponseEntity<String> response = exchange(uri, HttpMethod.DELETE, accessToken, payload);
        int status = response.getStatusCode().value();
        if (status != 200 && status != 204) {
            throw toRuntime("移除用户 Client 角色失败", response);
        }
    }

    public static Map<String, Object> baselineSecurityPolicy() {
        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("passwordPolicy", BASELINE_PASSWORD_POLICY);
        baseline.put("bruteForceProtected", BASELINE_BRUTE_FORCE_PROTECTED);
        baseline.put("permanentLockout", BASELINE_PERMANENT_LOCKOUT);
        baseline.put("failureFactor", BASELINE_FAILURE_FACTOR);
        baseline.put("waitIncrementSeconds", BASELINE_WAIT_INCREMENT_SECONDS);
        baseline.put("maxFailureWaitSeconds", BASELINE_MAX_FAILURE_WAIT_SECONDS);
        baseline.put("maxDeltaTimeSeconds", BASELINE_MAX_DELTA_TIME_SECONDS);
        return baseline;
    }

    private record ParsedPasswordPolicy(
        Map<String, Integer> numericPolicies,
        Map<String, Boolean> invalidNumericPolicies,
        boolean hasNotUsername
    ) {}

    public static List<String> evaluateRealmSecurityPolicyNonCompliantReasons(Map<String, Object> policy) {
        if (policy == null || policy.isEmpty()) {
            return List.of("未读取到 Keycloak Realm 安全策略");
        }
        List<String> reasons = new ArrayList<>();
        if (Boolean.FALSE.equals(policy.get("readbackVerified"))) {
            reasons.add("未能从 Keycloak 读回核实 Realm 安全策略");
        }

        Object rawPasswordPolicy = policy.get("passwordPolicy");
        if (!(rawPasswordPolicy instanceof String passwordPolicy) || !StringUtils.hasText(passwordPolicy)) {
            reasons.add("口令策略 passwordPolicy 未配置");
        } else {
            ParsedPasswordPolicy parsed = parsePasswordPolicy(passwordPolicy);
            validateNumericPasswordPolicy(parsed, "length", "口令最小长度", BASELINE_MIN_PASSWORD_LENGTH, reasons);
            validateNumericPasswordPolicy(parsed, "upperCase", "口令大写字母数", BASELINE_MIN_UPPER_CASE, reasons);
            validateNumericPasswordPolicy(parsed, "lowerCase", "口令小写字母数", BASELINE_MIN_LOWER_CASE, reasons);
            validateNumericPasswordPolicy(parsed, "digits", "口令数字位数", BASELINE_MIN_DIGITS, reasons);
            validateNumericPasswordPolicy(parsed, "specialChars", "口令特殊字符数", BASELINE_MIN_SPECIAL_CHARS, reasons);
            validateNumericPasswordPolicy(parsed, "passwordHistory", "口令历史限制", BASELINE_MIN_PASSWORD_HISTORY, reasons);
            if (!parsed.hasNotUsername()) {
                reasons.add("口令策略缺少 notUsername（禁止与用户名相同）");
            }
        }

        Object rawBruteForce = policy.get("bruteForceProtected");
        if (!Boolean.TRUE.equals(rawBruteForce)) {
            reasons.add(
                "防爆破保护 bruteForceProtected 需为 true（当前：" +
                (rawBruteForce == null ? "未配置" : rawBruteForce) +
                "）"
            );
        }

        Object rawPermanentLockout = policy.get("permanentLockout");
        if (rawPermanentLockout == null) {
            reasons.add("锁定模式 permanentLockout 未配置（需为 false 临时锁定）");
        } else if (!Boolean.FALSE.equals(rawPermanentLockout)) {
            reasons.add("锁定模式 permanentLockout 需为 false（当前：" + rawPermanentLockout + "）");
        }

        Integer failureFactor = tryParseInt(policy.get("failureFactor"));
        if (failureFactor == null) {
            reasons.add(
                "连续失败阈值 failureFactor 未配置（需在 " +
                MIN_FAILURE_FACTOR +
                ".." +
                BASELINE_FAILURE_FACTOR +
                " 之间）"
            );
        } else if (failureFactor < MIN_FAILURE_FACTOR || failureFactor > BASELINE_FAILURE_FACTOR) {
            reasons.add(
                "连续失败阈值 failureFactor 需在 " +
                MIN_FAILURE_FACTOR +
                ".." +
                BASELINE_FAILURE_FACTOR +
                " 之间（当前：" +
                failureFactor +
                "）"
            );
        }

        Integer waitIncrementSeconds = tryParseInt(policy.get("waitIncrementSeconds"));
        if (waitIncrementSeconds == null) {
            reasons.add("递增锁定等待 waitIncrementSeconds 未配置（需 >= " + BASELINE_WAIT_INCREMENT_SECONDS + " 秒）");
        } else if (waitIncrementSeconds < BASELINE_WAIT_INCREMENT_SECONDS) {
            reasons.add(
                "递增锁定等待 waitIncrementSeconds 需 >= " +
                BASELINE_WAIT_INCREMENT_SECONDS +
                " 秒（当前：" +
                waitIncrementSeconds +
                " 秒）"
            );
        }

        Integer maxFailureWaitSeconds = tryParseInt(policy.get("maxFailureWaitSeconds"));
        if (maxFailureWaitSeconds == null) {
            reasons.add("最大锁定等待 maxFailureWaitSeconds 未配置（需 >= " + BASELINE_MAX_FAILURE_WAIT_SECONDS + " 秒）");
        } else if (maxFailureWaitSeconds < BASELINE_MAX_FAILURE_WAIT_SECONDS) {
            reasons.add(
                "最大锁定等待 maxFailureWaitSeconds 需 >= " +
                BASELINE_MAX_FAILURE_WAIT_SECONDS +
                " 秒（当前：" +
                maxFailureWaitSeconds +
                " 秒）"
            );
        }

        Integer maxDeltaTimeSeconds = tryParseInt(policy.get("maxDeltaTimeSeconds"));
        if (maxDeltaTimeSeconds == null) {
            reasons.add("失败计数窗口 maxDeltaTimeSeconds 未配置（需 >= " + BASELINE_MAX_DELTA_TIME_SECONDS + " 秒）");
        } else if (maxDeltaTimeSeconds < BASELINE_MAX_DELTA_TIME_SECONDS) {
            reasons.add(
                "失败计数窗口 maxDeltaTimeSeconds 需 >= " +
                BASELINE_MAX_DELTA_TIME_SECONDS +
                " 秒（当前：" +
                maxDeltaTimeSeconds +
                " 秒）"
            );
        }

        return List.copyOf(reasons);
    }

    public static boolean isRealmSecurityPolicyCompliant(Map<String, Object> policy) {
        return evaluateRealmSecurityPolicyNonCompliantReasons(policy).isEmpty();
    }

    private static ParsedPasswordPolicy parsePasswordPolicy(String passwordPolicy) {
        Map<String, Integer> numericPolicies = new LinkedHashMap<>();
        Map<String, Boolean> invalidNumericPolicies = new LinkedHashMap<>();
        boolean hasNotUsername = false;
        boolean invalidNotUsername = false;
        String trimmed = passwordPolicy.trim();
        if (trimmed.isEmpty()) {
            return new ParsedPasswordPolicy(numericPolicies, invalidNumericPolicies, false);
        }
        String[] clauses = PASSWORD_POLICY_SPLITTER.split(trimmed, -1);
        for (String rawClause : clauses) {
            String clause = rawClause == null ? "" : rawClause.trim();
            if (clause.isEmpty()) {
                continue;
            }
            Matcher matcher = PASSWORD_POLICY_TOKEN_PATTERN.matcher(clause);
            if (!matcher.matches()) {
                continue;
            }
            String name = matcher.group(1);
            String rawArg = matcher.group(2);
            if ("notUsername".equalsIgnoreCase(name)) {
                if (rawArg == null) {
                    hasNotUsername = true;
                } else {
                    String argTrimmed = rawArg.trim();
                    if (
                        argTrimmed.isEmpty() ||
                        "undefined".equalsIgnoreCase(argTrimmed) ||
                        "true".equalsIgnoreCase(argTrimmed)
                    ) {
                        hasNotUsername = true;
                    } else {
                        invalidNotUsername = true;
                    }
                }
                continue;
            }
            if (isTrackedNumericPasswordPolicy(name)) {
                Integer parsed = parseNonNegativePolicyInt(rawArg);
                if (parsed == null) {
                    invalidNumericPolicies.put(name, Boolean.TRUE);
                } else {
                    Integer existing = numericPolicies.get(name);
                    numericPolicies.put(name, existing == null ? parsed : Math.min(existing, parsed));
                }
            }
        }
        return new ParsedPasswordPolicy(numericPolicies, invalidNumericPolicies, hasNotUsername && !invalidNotUsername);
    }

    private static boolean isTrackedNumericPasswordPolicy(String name) {
        return (
            "length".equals(name) ||
            "upperCase".equals(name) ||
            "lowerCase".equals(name) ||
            "digits".equals(name) ||
            "specialChars".equals(name) ||
            "passwordHistory".equals(name)
        );
    }

    private static Integer parseNonNegativePolicyInt(String rawArg) {
        if (rawArg == null) {
            return null;
        }
        String trimmed = rawArg.trim();
        if (!NON_NEGATIVE_INT_PATTERN.matcher(trimmed).matches()) {
            return null;
        }
        try {
            return Integer.parseInt(trimmed);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static void validateNumericPasswordPolicy(
        ParsedPasswordPolicy parsed,
        String policyKey,
        String label,
        int minRequired,
        List<String> reasons
    ) {
        if (Boolean.TRUE.equals(parsed.invalidNumericPolicies().get(policyKey))) {
            reasons.add(label + " " + policyKey + " 配置无效（需为 >= " + minRequired + " 的整数）");
            return;
        }
        Integer actual = parsed.numericPolicies().get(policyKey);
        if (actual == null) {
            reasons.add(label + " " + policyKey + " 需 >= " + minRequired + "（当前：未配置）");
            return;
        }
        if (actual < minRequired) {
            reasons.add(label + " " + policyKey + " 需 >= " + minRequired + "（当前：" + actual + "）");
        }
    }

    public static Map<String, Object> unverifiedSecurityPolicySummary(String reason) {
        String effectiveReason = StringUtils.hasText(reason) ? reason : "未能从 Keycloak 读取到真实 Realm 策略";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("readbackVerified", false);
        out.put("compliant", false);
        out.put("nonCompliantReasons", List.of(effectiveReason));
        out.put("baselinePolicy", baselineSecurityPolicy());
        return out;
    }

    public static Map<String, Object> sanitizeSecurityPolicyPatch(Map<String, Object> policyPatch) {
        if (policyPatch == null || policyPatch.isEmpty()) {
            throw new IllegalArgumentException("安全策略更新参数不能为空");
        }
        Map<String, Object> sanitized = new LinkedHashMap<>();
        if (policyPatch.containsKey("passwordPolicy") && policyPatch.get("passwordPolicy") != null) {
            Object raw = policyPatch.get("passwordPolicy");
            if (!(raw instanceof String text)) {
                throw new IllegalArgumentException("passwordPolicy 必须为字符串");
            }
            String trimmed = text.trim();
            if (trimmed.length() > MAX_PASSWORD_POLICY_LENGTH) {
                throw new IllegalArgumentException("passwordPolicy 长度不能超过 " + MAX_PASSWORD_POLICY_LENGTH + " 个字符");
            }
            if (trimmed.indexOf('\r') >= 0 || trimmed.indexOf('\n') >= 0) {
                throw new IllegalArgumentException("passwordPolicy 不能包含换行符");
            }
            sanitized.put("passwordPolicy", trimmed);
        }
        if (policyPatch.containsKey("bruteForceProtected") && policyPatch.get("bruteForceProtected") != null) {
            sanitized.put("bruteForceProtected", parseBooleanPolicyValue("bruteForceProtected", policyPatch.get("bruteForceProtected")));
        }
        if (policyPatch.containsKey("permanentLockout") && policyPatch.get("permanentLockout") != null) {
            sanitized.put("permanentLockout", parseBooleanPolicyValue("permanentLockout", policyPatch.get("permanentLockout")));
        }
        if (policyPatch.containsKey("failureFactor") && policyPatch.get("failureFactor") != null) {
            sanitized.put(
                "failureFactor",
                parseIntPolicyValue("failureFactor", policyPatch.get("failureFactor"), MIN_FAILURE_FACTOR, MAX_FAILURE_FACTOR)
            );
        }
        if (policyPatch.containsKey("waitIncrementSeconds") && policyPatch.get("waitIncrementSeconds") != null) {
            sanitized.put(
                "waitIncrementSeconds",
                parseIntPolicyValue(
                    "waitIncrementSeconds",
                    policyPatch.get("waitIncrementSeconds"),
                    MIN_LOCKOUT_SECONDS,
                    MAX_LOCKOUT_SECONDS
                )
            );
        }
        if (policyPatch.containsKey("maxFailureWaitSeconds") && policyPatch.get("maxFailureWaitSeconds") != null) {
            sanitized.put(
                "maxFailureWaitSeconds",
                parseIntPolicyValue(
                    "maxFailureWaitSeconds",
                    policyPatch.get("maxFailureWaitSeconds"),
                    MIN_LOCKOUT_SECONDS,
                    MAX_LOCKOUT_SECONDS
                )
            );
        }
        if (policyPatch.containsKey("maxDeltaTimeSeconds") && policyPatch.get("maxDeltaTimeSeconds") != null) {
            sanitized.put(
                "maxDeltaTimeSeconds",
                parseIntPolicyValue(
                    "maxDeltaTimeSeconds",
                    policyPatch.get("maxDeltaTimeSeconds"),
                    MIN_LOCKOUT_SECONDS,
                    MAX_LOCKOUT_SECONDS
                )
            );
        }
        if (sanitized.isEmpty()) {
            throw new IllegalArgumentException("未提供任何有效的安全策略字段");
        }
        return sanitized;
    }

    private static Boolean parseBooleanPolicyValue(String field, Object raw) {
        if (raw instanceof Boolean boolVal) {
            return boolVal;
        }
        if (raw instanceof String text) {
            String trimmed = text.trim();
            if ("true".equalsIgnoreCase(trimmed)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(trimmed)) {
                return Boolean.FALSE;
            }
        }
        throw new IllegalArgumentException(field + " 必须为布尔值");
    }

    private static Integer parseIntPolicyValue(String field, Object raw, int min, int max) {
        long parsed;
        if (raw instanceof Byte || raw instanceof Short || raw instanceof Integer || raw instanceof Long) {
            parsed = ((Number) raw).longValue();
        } else if (raw instanceof java.math.BigInteger bi) {
            if (bi.compareTo(java.math.BigInteger.valueOf(min)) < 0 || bi.compareTo(java.math.BigInteger.valueOf(max)) > 0) {
                throw new IllegalArgumentException(field + " 必须为 " + min + " 到 " + max + " 之间的整数");
            }
            parsed = bi.longValue();
        } else if (raw instanceof java.math.BigDecimal bd) {
            try {
                parsed = bd.longValueExact();
            } catch (ArithmeticException ex) {
                throw new IllegalArgumentException(field + " 必须为 " + min + " 到 " + max + " 之间的整数");
            }
        } else if (raw instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.isEmpty()) {
                throw new IllegalArgumentException(field + " 必须为 " + min + " 到 " + max + " 之间的整数");
            }
            try {
                parsed = Long.parseLong(trimmed);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException(field + " 必须为 " + min + " 到 " + max + " 之间的整数");
            }
        } else {
            throw new IllegalArgumentException(field + " 必须为 " + min + " 到 " + max + " 之间的整数");
        }
        if (parsed < min || parsed > max) {
            throw new IllegalArgumentException(field + " 必须为 " + min + " 到 " + max + " 之间的整数");
        }
        return (int) parsed;
    }

    private static Integer tryParseInt(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Byte || raw instanceof Short || raw instanceof Integer || raw instanceof Long) {
            long val = ((Number) raw).longValue();
            if (val < Integer.MIN_VALUE || val > Integer.MAX_VALUE) {
                return null;
            }
            return (int) val;
        }
        if (raw instanceof String text && StringUtils.hasText(text)) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Map<String, Object> extractSecurityPolicySummary(Map<String, Object> body) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("realm", body.get("realm"));
        out.put("passwordPolicy", body.get("passwordPolicy"));
        out.put("bruteForceProtected", body.get("bruteForceProtected") instanceof Boolean b ? b : null);
        out.put("permanentLockout", body.get("permanentLockout") instanceof Boolean b ? b : null);
        out.put("failureFactor", body.get("failureFactor"));
        out.put("waitIncrementSeconds", body.get("waitIncrementSeconds"));
        out.put("maxFailureWaitSeconds", body.get("maxFailureWaitSeconds"));
        out.put("maxDeltaTimeSeconds", body.get("maxDeltaTimeSeconds"));
        out.put("readbackVerified", true);
        List<String> nonCompliantReasons = evaluateRealmSecurityPolicyNonCompliantReasons(out);
        out.put("compliant", nonCompliantReasons.isEmpty());
        out.put("nonCompliantReasons", nonCompliantReasons);
        out.put("baselinePolicy", baselineSecurityPolicy());
        return out;
    }

    @Override
    public Map<String, Object> getRealmSecurityPolicy(String accessToken) {
        URI realmUri = resolveRealmBaseEndpoint();
        try {
            ResponseEntity<String> response = exchange(realmUri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || !StringUtils.hasText(response.getBody())) {
                LOG.warn("Failed to read Keycloak realm security policy: status={}", response.getStatusCode().value());
                return unverifiedSecurityPolicySummary("未能从 Keycloak 读取到真实 Realm 策略");
            }
            Map<String, Object> body = objectMapper.readValue(response.getBody(), MAP_TYPE);
            if (body == null || body.isEmpty() || !(body.get("realm") instanceof String realmName) || !StringUtils.hasText(realmName)) {
                LOG.warn("Keycloak realm security policy readback returned empty or invalid payload");
                return unverifiedSecurityPolicySummary("从 Keycloak 读回的 Realm 策略为空或格式异常");
            }
            return extractSecurityPolicySummary(body);
        } catch (Exception ex) {
            LOG.warn("Failed to read Keycloak realm security policy: {}", ex.getMessage());
            return unverifiedSecurityPolicySummary("未能从 Keycloak 读取到真实 Realm 策略");
        }
    }

    /**
     * Read-modify-write update of whitelisted security policy fields on the current Keycloak realm.
     * Existing realm JSON fields are preserved verbatim before issuing PUT /admin/realms/{realm}.
     */
    public Map<String, Object> updateRealmSecurityPolicy(Map<String, Object> policyPatch, String accessToken) {
        Map<String, Object> sanitized = sanitizeSecurityPolicyPatch(policyPatch);
        URI realmUri = resolveRealmBaseEndpoint();
        ResponseEntity<String> getResponse = exchange(realmUri, HttpMethod.GET, accessToken, null);
        if (!getResponse.getStatusCode().is2xxSuccessful() || !StringUtils.hasText(getResponse.getBody())) {
            throw toRuntime("读取 Keycloak Realm 配置失败", getResponse);
        }
        Map<String, Object> realmRepresentation;
        try {
            realmRepresentation = new LinkedHashMap<>(objectMapper.readValue(getResponse.getBody(), MAP_TYPE));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("解析 Keycloak Realm 配置失败: " + ex.getMessage(), ex);
        }
        realmRepresentation.putAll(sanitized);
        ResponseEntity<String> putResponse = exchange(realmUri, HttpMethod.PUT, accessToken, realmRepresentation);
        int status = putResponse.getStatusCode().value();
        if (status != 200 && status != 204) {
            throw toRuntime("更新 Keycloak Realm 安全策略失败", putResponse);
        }
        Map<String, Object> refreshed = getRealmSecurityPolicy(accessToken);
        if (refreshed == null || !Boolean.TRUE.equals(refreshed.get("readbackVerified"))) {
            throw new IllegalStateException("策略已提交但从 Keycloak 读回验证失败");
        }
        return refreshed;
    }

    @Override
    public Map<String, Object> getUserLockStatus(String userId, String accessToken) {
        if (!StringUtils.hasText(userId)) {
            return Map.of("disabled", false, "numFailures", 0);
        }
        URI uri = URI.create(resolveRealmBaseEndpoint() + "/attack-detection/brute-force/users/" + userId.trim());
        try {
            ResponseEntity<String> response = exchange(uri, HttpMethod.GET, accessToken, null);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return Map.of("disabled", false, "numFailures", 0);
            }
            return objectMapper.readValue(response.getBody(), MAP_TYPE);
        } catch (Exception ex) {
            LOG.warn("Failed to read Keycloak brute-force status for {}: {}", userId, ex.getMessage());
            return Map.of("disabled", false, "numFailures", 0);
        }
    }

    @Override
    public void unlockUser(String userId, String accessToken) {
        if (!StringUtils.hasText(userId)) {
            return;
        }
        URI uri = URI.create(resolveRealmBaseEndpoint() + "/attack-detection/brute-force/users/" + userId.trim());
        ResponseEntity<String> response = exchange(uri, HttpMethod.DELETE, accessToken, null);
        int status = response.getStatusCode().value();
        if (status != 200 && status != 204) {
            throw toRuntime("解锁 Keycloak 账号失败", response);
        }
    }

    private URI resolveRealmBaseEndpoint() {
        String s = usersEndpoint.toString();
        if (s.endsWith("/users")) {
            return URI.create(s.substring(0, s.length() - "/users".length()));
        }
        return usersEndpoint;
    }

    private static URI resolveUsersEndpoint(String issuerUri) {
        URI issuer = URI.create(issuerUri);
        String path = issuer.getPath();
        if (path == null || !path.toLowerCase(Locale.ROOT).startsWith("/realms/")) {
            throw new IllegalArgumentException("Unsupported issuer URI for Keycloak: " + issuerUri);
        }
        String realm = path.substring("/realms/".length());
        if (realm.isEmpty()) {
            throw new IllegalArgumentException("Keycloak realm cannot be resolved from issuer URI " + issuerUri);
        }
        String base = issuer.getScheme() + "://" + issuer.getAuthority() + "/admin/realms/" + realm + "/users";
        return URI.create(base);
    }

    private static class NoOpErrorHandler implements ResponseErrorHandler {

        @Override
        public boolean hasError(ClientHttpResponse response) {
            return false;
        }

        @Override
        public void handleError(ClientHttpResponse response) {}
    }
}

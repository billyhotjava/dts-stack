package com.yuzhi.dts.admin.service.keycloak;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/**
 * 用现场同版本 Keycloak 和 DTS realm 验证部门属性写入：Keycloak 26 会把 PUT 中缺少的 email 当作删除。
 */
@Testcontainers
class KeycloakAdminRestClientKeycloakIT {

    private static final String ADMIN = "it-admin";
    private static final String ADMIN_PASSWORD = UUID.randomUUID().toString();

    @Container
    static final GenericContainer<?> KEYCLOAK = new GenericContainer<>("quay.io/keycloak/keycloak:26.3.4")
        .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", ADMIN)
        .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", ADMIN_PASSWORD)
        .withCopyFileToContainer(
            MountableFile.forHostPath(Path.of("../../services/dts-keycloak/realm-dts.json").toAbsolutePath()),
            "/opt/keycloak/data/import/realm-dts.json"
        )
        .withCommand("start-dev", "--import-realm")
        .withExposedPorts(8080)
        .waitingFor(Wait.forHttp("/realms/S10").forStatusCode(200));

    private static final RestTemplate HTTP = new RestTemplate();
    private static String baseUrl;
    private static String token;

    @BeforeAll
    static void login() {
        baseUrl = "http://" + KEYCLOAK.getHost() + ":" + KEYCLOAK.getMappedPort(8080);
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "password");
        form.add("client_id", "admin-cli");
        form.add("username", ADMIN);
        form.add("password", ADMIN_PASSWORD);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        Map<?, ?> response = HTTP.postForObject(baseUrl + "/realms/master/protocol/openid-connect/token", new HttpEntity<>(form, headers), Map.class);
        token = String.valueOf(response.get("access_token"));
    }

    @Test
    void rewritingTheDepartmentKeepsEmailStatusAndOtherAttributes() {
        KeycloakAdminRestClient client = new KeycloakAdminRestClient(baseUrl + "/realms/S10", new RestTemplateBuilder(), new ObjectMapper());
        KeycloakUserDTO created = new KeycloakUserDTO();
        created.setUsername("dept-repair-it");
        created.setEmail("dept-repair-it@example.test");
        created.setEmailVerified(true);
        created.setEnabled(false);
        created.setAttributes(new LinkedHashMap<>(Map.of(
            "fullName", List.of("部门修复测试"),
            "phone", List.of("13800000000"),
            "person_security_level", List.of("GENERAL"),
            "dept_code", List.of("456")
        )));
        String id = client.createUser(created, token).getId();
        KeycloakUserDTO current = client.findByIdStrict(id, token).orElseThrow();
        Map<String, List<String>> attributes = new LinkedHashMap<>(current.getAttributes());
        attributes.put("dept_code", List.of("D02"));

        client.replaceUserAttributes(current, attributes, token);

        KeycloakUserDTO after = client.findByIdStrict(id, token).orElseThrow();
        assertThat(after.getEmail()).isEqualTo("dept-repair-it@example.test");
        assertThat(after.getEnabled()).isFalse();
        assertThat(after.getAttributes())
            .containsEntry("dept_code", List.of("D02"))
            .containsEntry("phone", List.of("13800000000"))
            .containsEntry("fullName", List.of("部门修复测试"));
    }

    @Test
    void profileUpdateKeepsEmailWhenSentBackAndClearsItOnlyWhenEmpty() {
        KeycloakAdminRestClient client = new KeycloakAdminRestClient(baseUrl + "/realms/S10", new RestTemplateBuilder(), new ObjectMapper());
        KeycloakUserDTO created = new KeycloakUserDTO();
        created.setUsername("profile-update-it");
        created.setEmail("profile-update-it@example.test");
        created.setEnabled(true);
        created.setAttributes(new LinkedHashMap<>(Map.of(
            "fullName", List.of("资料修改测试"),
            "person_security_level", List.of("GENERAL")
        )));
        String id = client.createUser(created, token).getId();
        KeycloakUserDTO update = new KeycloakUserDTO();
        update.setUsername("profile-update-it");
        update.setFullName("资料修改测试二");
        update.setAttributes(new LinkedHashMap<>(Map.of("person_security_level", List.of("GENERAL"))));

        update.setEmail("profile-update-it@example.test");
        client.updateUser(id, update, token);
        assertThat(client.findByIdStrict(id, token).orElseThrow().getEmail()).isEqualTo("profile-update-it@example.test");

        update.setEmail("");
        client.updateUser(id, update, token);
        assertThat(client.findByIdStrict(id, token).orElseThrow().getEmail()).isNull();
    }

    @Test
    void accountWithoutEmailCanBeRepairedAndUpdated() {
        KeycloakAdminRestClient client = new KeycloakAdminRestClient(baseUrl + "/realms/S10", new RestTemplateBuilder(), new ObjectMapper());
        KeycloakUserDTO created = new KeycloakUserDTO();
        created.setUsername("no-email-it");
        created.setEnabled(true);
        created.setAttributes(new LinkedHashMap<>(Map.of(
            "fullName", List.of("无邮箱账号"),
            "person_security_level", List.of("GENERAL"),
            "dept_code", List.of("456")
        )));
        String id = client.createUser(created, token).getId();
        KeycloakUserDTO current = client.findByIdStrict(id, token).orElseThrow();
        assertThat(current.getEmail()).isNull();
        Map<String, List<String>> attributes = new LinkedHashMap<>(current.getAttributes());
        attributes.put("dept_code", List.of("D02"));

        client.replaceUserAttributes(current, attributes, token);

        KeycloakUserDTO repaired = client.findByIdStrict(id, token).orElseThrow();
        assertThat(repaired.getEmail()).isNull();
        assertThat(repaired.getAttributes()).containsEntry("dept_code", List.of("D02"));

        KeycloakUserDTO update = new KeycloakUserDTO();
        update.setUsername("no-email-it");
        update.setFullName("无邮箱账号二");
        update.setAttributes(new LinkedHashMap<>(Map.of("person_security_level", List.of("GENERAL"), "dept_code", List.of("D02"))));
        client.updateUser(id, update, token);

        KeycloakUserDTO updated = client.findByIdStrict(id, token).orElseThrow();
        assertThat(updated.getEmail()).isNull();
        assertThat(updated.getAttributes()).containsEntry("fullName", List.of("无邮箱账号二"));
    }
}

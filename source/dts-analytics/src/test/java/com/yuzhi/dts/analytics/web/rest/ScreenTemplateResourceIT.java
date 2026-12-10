package com.yuzhi.dts.analytics.web.rest;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ScreenTemplateResourceIT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AnalyticsUserRepository userRepository;

    @Autowired
    private AnalyticsSessionService sessionService;

    @Test
    void screenTemplateShouldSupportCreateAndListingUpdate() throws Exception {
        Cookie sessionCookie = authenticate();

        MvcResult createdResult = mockMvc.perform(post("/api/screen-templates")
                        .cookie(sessionCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Retail Wallboard",
                                  "description": "for retail ops",
                                  "category": "custom",
                                  "thumbnail": "🧩",
                                  "tags": ["retail", "ops"],
                                  "visibilityScope": "team",
                                  "listed": false,
                                  "config": {
                                    "schemaVersion": 2,
                                    "width": 1920,
                                    "height": 1080,
                                    "backgroundColor": "#0f172a",
                                    "components": [],
                                    "globalVariables": []
                                  }
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Retail Wallboard"))
                .andExpect(jsonPath("$.listed").value(false))
                .andReturn();

        JsonNode created = objectMapper.readTree(createdResult.getResponse().getContentAsString());
        String templateId = created.path("id").asText();

        mockMvc.perform(put("/api/screen-templates/{id}/listing", templateId)
                        .cookie(sessionCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"listed": true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(templateId))
                .andExpect(jsonPath("$.listed").value(true));

        mockMvc.perform(get("/api/screen-templates").cookie(sessionCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(templateId))
                .andExpect(jsonPath("$[0].pageCount").value(1))
                .andExpect(jsonPath("$[0].carouselEnabled").value(false))
                .andExpect(jsonPath("$[0].canManage").value(true));
    }

    @Test
    void personalBlockUsesTemplateVersionsAndCanBeArchived() throws Exception {
        Cookie owner = authenticate();
        AnalyticsUser otherUser = new AnalyticsUser();
        otherUser.setEmail("other-block@example.com");
        otherUser.setFirstName("Other");
        otherUser.setLastName("User");
        otherUser.setPasswordHash("test-hash");
        otherUser.setSuperuser(false);
        otherUser.setActive(true);
        otherUser = userRepository.save(otherUser);
        Cookie other = new Cookie("metabase.SESSION", sessionService.createSession(otherUser.getId()).toString());

        MvcResult created = mockMvc.perform(post("/api/screen-templates").cookie(owner)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"name":"设备借还","category":"designer-block","visibilityScope":"personal","listed":false,
                     "width":320,"height":210,
                     "components":[{"id":"title","type":"title","config":{"text":"初始标题"}}]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.templateVersion").value(1))
            .andReturn();
        String id = objectMapper.readTree(created.getResponse().getContentAsString()).path("id").asText();

        mockMvc.perform(get("/api/screen-templates/{id}", id).cookie(other))
            .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/screen-templates/{id}", id).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"components":[{"id":"title","type":"title","config":{"text":"新版标题"}}]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.templateVersion").value(2));
        mockMvc.perform(get("/api/screen-templates/{id}/versions", id).cookie(owner))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].versionNo").value(2))
            .andExpect(jsonPath("$[0].snapshot.componentsJson").isString());
        mockMvc.perform(post("/api/screen-templates/{id}/restore/1", id).cookie(owner))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.templateVersion").value(3))
            .andExpect(jsonPath("$.components[0].config.text").value("初始标题"));
        mockMvc.perform(delete("/api/screen-templates/{id}", id).cookie(owner))
            .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/screen-templates/{id}", id).cookie(owner))
            .andExpect(status().isNotFound());
    }

    @Test
    void departmentBlockReadersSeeOnlyExplicitReleases() throws Exception {
        Cookie owner = regularSession("block-owner");
        Cookie member = regularSession("block-member");
        Cookie visitor = regularSession("block-visitor");
        MvcResult created = mockMvc.perform(post("/api/screen-templates").cookie(owner)
                        .header("X-DTS-Dept-Code", "ops").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"巡检概览","category":"designer-block","visibilityScope":"team","listed":true,
                             "globalVariables":[{"key":"region","type":"string","defaultValue":"PRIVATE_REGION"}],
                             "components":[
                               {"id":"title","type":"title","config":{"text":"首次交付","fontSize":24}},
                               {"id":"rows","type":"table","config":{"header":["区域"],"data":[["PRIVATE_ROW"]],"columns":[{"source":"区域"}]},
                                "dataSource":{"type":"api","apiConfig":{"url":"https://private-host.invalid/internal","headers":{"Authorization":"PRIVATE_VALUE"}}}}
                             ]}
                            """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.listed").value(false)).andReturn();
        String id = objectMapper.readTree(created.getResponse().getContentAsString()).path("id").asText();

        mockMvc.perform(get("/api/screen-templates/{id}", id).cookie(member).header("X-DTS-Dept-Code", "ops"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/screen-templates/{id}/listing", id).cookie(owner)
                        .header("X-DTS-Dept-Code", "ops").contentType(MediaType.APPLICATION_JSON).content("""
                            {"listed":true}
                            """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.publishedVersion").value(2));
        mockMvc.perform(get("/api/screen-templates/{id}", id).cookie(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.components[0].config.text").value("首次交付"))
                .andExpect(jsonPath("$.components[1].config.data[0][0]").value("PRIVATE_ROW"));
        mockMvc.perform(put("/api/screen-templates/{id}", id).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                            {"name":"待评审标题","components":[{"id":"title","type":"title","config":{"text":"待评审草稿","fontSize":32}}]}
                            """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.templateVersion").value(3))
                .andExpect(jsonPath("$.publishedVersion").value(2));

        mockMvc.perform(get("/api/screen-templates/{id}", id).cookie(member).header("X-DTS-Dept-Code", "ops"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("巡检概览"))
                .andExpect(jsonPath("$.components[0].config.text").doesNotExist())
                .andExpect(jsonPath("$.components[0].config.fontSize").value(24))
                .andExpect(jsonPath("$.components[1].config.header[0]").value("区域"))
                .andExpect(jsonPath("$.components[1].config.columns[0].source").value("区域"))
                .andExpect(jsonPath("$.components[1].dataSource").doesNotExist())
                .andExpect(jsonPath("$.components[1].config.data").doesNotExist())
                .andExpect(jsonPath("$.globalVariables[0].defaultValue").doesNotExist())
                .andExpect(jsonPath("$.templateVersion").value(2)).andExpect(jsonPath("$.canManage").value(false));
        mockMvc.perform(get("/api/screen-templates/{id}/versions", id).cookie(member).header("X-DTS-Dept-Code", "ops"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].versionNo").value(2));
        mockMvc.perform(get("/api/screen-templates/{id}/versions/2", id).cookie(member).header("X-DTS-Dept-Code", "ops"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.versionNo").value(2))
                .andExpect(content().string(not(containsString("private-host.invalid"))))
                .andExpect(content().string(not(containsString("PRIVATE_"))));
        mockMvc.perform(get("/api/screen-templates/{id}/versions/3", id).cookie(member).header("X-DTS-Dept-Code", "ops"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/screen-templates").cookie(member).header("X-DTS-Dept-Code", "ops")
                        .param("category", "designer-block").param("q", "待评审标题"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(get("/api/screen-templates/{id}", id).cookie(visitor).header("X-DTS-Dept-Code", "finance"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/screen-templates/{id}/listing", id).cookie(member).header("X-DTS-Dept-Code", "ops")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                            {"listed": false}
                            """))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/screen-templates/{id}/listing", id).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                            {"listed":false}
                            """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.listed").value(false));
        mockMvc.perform(get("/api/screen-templates/{id}", id).cookie(member).header("X-DTS-Dept-Code", "ops"))
                .andExpect(status().isForbidden());
    }

    private Cookie regularSession(String name) {
        AnalyticsUser user = new AnalyticsUser();
        user.setEmail(name + "@example.com");
        user.setFirstName(name);
        user.setLastName("Analyst");
        user.setPasswordHash("test-hash");
        user.setSuperuser(false);
        user.setActive(true);
        user = userRepository.save(user);
        return new Cookie("metabase.SESSION", sessionService.createSession(user.getId()).toString());
    }

    private Cookie authenticate() {
        AnalyticsUser admin = userRepository.findByEmailIgnoreCase("admin@example.com").orElseGet(() -> {
            AnalyticsUser row = new AnalyticsUser();
            row.setEmail("admin@example.com");
            row.setFirstName("Admin");
            row.setLastName("User");
            row.setPasswordHash("test-hash");
            row.setSuperuser(true);
            row.setActive(true);
            return userRepository.save(row);
        });
        String sessionId = sessionService.createSession(admin.getId()).toString();
        return new Cookie("metabase.SESSION", sessionId);
    }
}

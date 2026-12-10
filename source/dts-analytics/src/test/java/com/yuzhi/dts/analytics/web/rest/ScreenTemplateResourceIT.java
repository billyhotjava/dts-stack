package com.yuzhi.dts.analytics.web.rest;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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

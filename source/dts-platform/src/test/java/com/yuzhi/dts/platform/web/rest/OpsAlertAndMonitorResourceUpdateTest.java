package com.yuzhi.dts.platform.web.rest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.platform.domain.ops.OpsAlertRule;
import com.yuzhi.dts.platform.repository.ops.OpsAlertEventRepository;
import com.yuzhi.dts.platform.repository.ops.OpsAlertRuleRepository;
import com.yuzhi.dts.platform.service.ops.OpsAlertRuleService;
import com.yuzhi.dts.platform.service.ops.OpsSystemMonitorService;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OpsAlertAndMonitorResourceUpdateTest {

    private final UUID ruleId = UUID.randomUUID();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        OpsAlertRule rule = new OpsAlertRule();
        rule.setId(ruleId);
        rule.setName("API 一分钟告警");
        rule.setMetricType("API_ERROR_RATE");
        rule.setOperator("GTE");
        rule.setThresholdValue(5.0);
        rule.setWindowMinutes(1);
        rule.setSeverity("INFO");
        rule.setEnabled(false);

        OpsAlertRuleRepository rules = mock(OpsAlertRuleRepository.class);
        when(rules.findById(ruleId)).thenReturn(Optional.of(rule));
        when(rules.save(any(OpsAlertRule.class))).thenAnswer(call -> call.getArgument(0));
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OpsSystemMonitorService monitor = new OpsSystemMonitorService(mock(DataSource.class), jdbc);
        OpsAlertRuleService service = new OpsAlertRuleService(
            rules, mock(OpsAlertEventRepository.class), jdbc, monitor
        );
        mvc = MockMvcBuilders.standaloneSetup(new OpsAlertAndMonitorResource(service, monitor)).build();
    }

    @Test
    void enablingRulePreservesConfiguredThresholdAndWindow() throws Exception {
        mvc.perform(put("/api/ops/alert-rules/{id}", ruleId).contentType(MediaType.APPLICATION_JSON).content("""
                {"enabled":true}
                """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.enabled").value(true))
            .andExpect(jsonPath("$.data.windowMinutes").value(1))
            .andExpect(jsonPath("$.data.operator").value("GTE"))
            .andExpect(jsonPath("$.data.thresholdValue").value(5.0))
            .andExpect(jsonPath("$.data.severity").value("INFO"));
    }

    @Test
    void changingThresholdKeepsDisabledRuleAndOtherSettings() throws Exception {
        mvc.perform(put("/api/ops/alert-rules/{id}", ruleId).contentType(MediaType.APPLICATION_JSON).content("""
                {"thresholdValue":25.0}
                """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.thresholdValue").value(25.0))
            .andExpect(jsonPath("$.data.enabled").value(false))
            .andExpect(jsonPath("$.data.windowMinutes").value(1))
            .andExpect(jsonPath("$.data.operator").value("GTE"))
            .andExpect(jsonPath("$.data.severity").value("INFO"));
    }
}

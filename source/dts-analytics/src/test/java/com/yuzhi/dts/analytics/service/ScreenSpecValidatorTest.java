package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.web.rest.errors.ScreenSpecValidationException;
import org.junit.jupiter.api.Test;

class ScreenSpecValidatorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void validateForWrite_visibilityRuleInvalidMode_rejected() throws Exception {
        ScreenSpecValidator validator = new ScreenSpecValidator();
        var payload = objectMapper.readTree("""
                {
                  "schemaVersion": 2,
                  "width": 1920,
                  "height": 1080,
                  "components": [
                    {
                      "id": "c1",
                      "type": "line-chart",
                      "x": 0,
                      "y": 0,
                      "width": 300,
                      "height": 200,
                      "config": {
                        "visibilityRuleEnabled": true,
                        "visibilityVariableKey": "tabKey",
                        "visibilityMatchMode": "regexp"
                      }
                    }
                  ]
                }
                """);

        assertThatThrownBy(() -> validator.validateForWrite(payload))
                .isInstanceOf(ScreenSpecValidationException.class)
                .hasMessageContaining("visibilityMatchMode");
    }

    @Test
    void validateForWrite_visibilityRuleContainsMode_accepted() throws Exception {
        ScreenSpecValidator validator = new ScreenSpecValidator();
        var payload = objectMapper.readTree("""
                {
                  "schemaVersion": 2,
                  "width": 1920,
                  "height": 1080,
                  "components": [
                    {
                      "id": "c1",
                      "type": "line-chart",
                      "x": 0,
                      "y": 0,
                      "width": 300,
                      "height": 200,
                      "config": {
                        "visibilityRuleEnabled": true,
                        "visibilityVariableKey": "tabKey",
                        "visibilityMatchMode": "contains",
                        "visibilityMatchValues": ["prod"]
                      }
                    }
                  ]
                }
                """);

        ScreenSpecValidator.ValidationResult result = validator.validateForWrite(payload);
        assertThat(result.errors()).isEmpty();
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void validateForWrite_tabSwitcherAndCarousel_accepted() throws Exception {
        ScreenSpecValidator validator = new ScreenSpecValidator();
        var payload = objectMapper.readTree("""
                {
                  "schemaVersion": 2,
                  "width": 1920,
                  "height": 1080,
                  "components": [
                    {
                      "id": "c-tab",
                      "type": "tab-switcher",
                      "x": 0,
                      "y": 0,
                      "width": 420,
                      "height": 80,
                      "config": {
                        "variableKey": "tabKey",
                        "options": [{"label":"总览","value":"overview"}]
                      }
                    },
                    {
                      "id": "c-carousel",
                      "type": "carousel",
                      "x": 30,
                      "y": 120,
                      "width": 560,
                      "height": 240
                    }
                  ]
                }
                """);

        ScreenSpecValidator.ValidationResult result = validator.validateForWrite(payload);
        assertThat(result.errors()).isEmpty();
    }

    @Test
    void validateForWrite_iconComponent_accepted() throws Exception {
        ScreenSpecValidator validator = new ScreenSpecValidator();
        var payload = objectMapper.readTree("""
                {
                  "schemaVersion": 2,
                  "width": 1920,
                  "height": 1080,
                  "components": [
                    {
                      "id": "c-icon",
                      "type": "icon",
                      "x": 40,
                      "y": 40,
                      "width": 64,
                      "height": 64,
                      "config": {"iconName": "server", "color": "#ffffff", "strokeWidth": 1.5}
                    }
                  ]
                }
                """);

        ScreenSpecValidator.ValidationResult result = validator.validateForWrite(payload);
        assertThat(result.errors()).isEmpty();
    }

    @Test
    void validateForWrite_interactionInvalidTransform_rejected() throws Exception {
        ScreenSpecValidator validator = new ScreenSpecValidator();
        var payload = objectMapper.readTree("""
                {
                  "schemaVersion": 2,
                  "width": 1920,
                  "height": 1080,
                  "components": [
                    {
                      "id": "c1",
                      "type": "line-chart",
                      "x": 0,
                      "y": 0,
                      "width": 300,
                      "height": 200,
                      "interaction": {
                        "enabled": true,
                        "event": "click",
                        "mappings": [
                          {
                            "variableKey": "projectCode",
                            "sourcePath": "seriesName",
                            "transform": "trim"
                          }
                        ]
                      }
                    }
                  ]
                }
                """);

        assertThatThrownBy(() -> validator.validateForWrite(payload))
                .isInstanceOf(ScreenSpecValidationException.class)
                .hasMessageContaining("transform");
    }

    @Test
    void validateForWrite_interactionMappingsWithTransformAndFallback_accepted() throws Exception {
        ScreenSpecValidator validator = new ScreenSpecValidator();
        var payload = objectMapper.readTree("""
                {
                  "schemaVersion": 2,
                  "width": 1920,
                  "height": 1080,
                  "components": [
                    {
                      "id": "c1",
                      "type": "line-chart",
                      "x": 0,
                      "y": 0,
                      "width": 300,
                      "height": 200,
                      "interaction": {
                        "enabled": true,
                        "event": "click",
                        "mappings": [
                          {
                            "variableKey": "projectCode",
                            "sourcePath": "seriesName",
                            "transform": "uppercase",
                            "fallbackValue": "UNKNOWN"
                          },
                          {
                            "variableKey": "ownerName",
                            "sourcePath": "value",
                            "fallbackValue": "N/A"
                          }
                        ]
                      }
                    }
                  ]
                }
                """);

        ScreenSpecValidator.ValidationResult result = validator.validateForWrite(payload);
        assertThat(result.errors()).isEmpty();
    }

    @Test
    void validateForWrite_ganttChart_accepted() throws Exception {
        ScreenSpecValidator validator = new ScreenSpecValidator();
        var payload = objectMapper.readTree("""
                {
                  "schemaVersion": 2,
                  "width": 1920,
                  "height": 1080,
                  "components": [
                    {
                      "id": "c-gantt",
                      "type": "gantt-chart",
                      "x": 0,
                      "y": 0,
                      "width": 640,
                      "height": 320,
                      "config": {
                        "title": "项目执行监控"
                      }
                    }
                  ]
                }
                """);

        ScreenSpecValidator.ValidationResult result = validator.validateForWrite(payload);
        assertThat(result.errors()).isEmpty();
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void validateForWrite_incompleteDrillTarget_rejected() throws Exception {
        ScreenSpecValidator validator = new ScreenSpecValidator();
        var payload = objectMapper.readTree("""
                {
                  "schemaVersion": 2,
                  "width": 1920,
                  "height": 1080,
                  "components": [
                    {
                      "id": "c1",
                      "type": "bar-chart",
                      "x": 0,
                      "y": 0,
                      "width": 300,
                      "height": 200,
                      "drillDown": {
                        "enabled": true,
                        "levels": [
                          {
                            "label": "明细",
                            "dataSource": {
                              "type": "sql",
                              "sourceType": "sql",
                              "sqlConfig": {"databaseId": 0, "query": ""}
                            },
                            "mappings": [
                              {"sourcePath": "data.key", "variableKey": "selectedKey"}
                            ]
                          }
                        ]
                      }
                    }
                  ]
                }
                """);

        assertThatThrownBy(() -> validator.validateForWrite(payload))
                .isInstanceOf(ScreenSpecValidationException.class)
                .hasMessageContaining("drillDown.levels[0].dataSource");
    }

    @Test
    void validateForWrite_drillActionWithoutChain_rejected() throws Exception {
        ScreenSpecValidator validator = new ScreenSpecValidator();
        var payload = objectMapper.readTree("""
                {
                  "schemaVersion": 2,
                  "width": 1920,
                  "height": 1080,
                  "components": [
                    {
                      "id": "c1",
                      "type": "bar-chart",
                      "x": 0,
                      "y": 0,
                      "width": 300,
                      "height": 200,
                      "actions": [{"type": "drill-down"}, {"type": "drill-up"}]
                    }
                  ]
                }
                """);

        assertThatThrownBy(() -> validator.validateForWrite(payload))
                .isInstanceOf(ScreenSpecValidationException.class)
                .hasMessageContaining("requires an enabled drillDown chain");
    }

    @Test
    void validateForWrite_extendedChartTypesSyncedWithFrontend_accepted() throws Exception {
        ScreenSpecValidator validator = new ScreenSpecValidator();
        var payload = objectMapper.readTree("""
                {
                  "schemaVersion": 2,
                  "width": 1920,
                  "height": 1080,
                  "components": [
                    {"id": "c-graph", "type": "graph-chart", "x": 0, "y": 0, "width": 400, "height": 300},
                    {"id": "c-sankey", "type": "sankey-chart", "x": 0, "y": 0, "width": 400, "height": 300},
                    {"id": "c-tree", "type": "tree-chart", "x": 0, "y": 0, "width": 400, "height": 300},
                    {"id": "c-heatmap", "type": "heatmap-chart", "x": 0, "y": 0, "width": 400, "height": 300},
                    {"id": "c-polar", "type": "polar-bar-chart", "x": 0, "y": 0, "width": 400, "height": 300},
                    {"id": "c-matrix", "type": "matrix-chart", "x": 0, "y": 0, "width": 500, "height": 320},
                    {"id": "c-bullet", "type": "bullet-chart", "x": 0, "y": 0, "width": 500, "height": 280},
                    {"id": "c-range", "type": "range-bar-chart", "x": 0, "y": 0, "width": 560, "height": 300},
                    {"id": "c-chord", "type": "chord-chart", "x": 0, "y": 0, "width": 420, "height": 360}
                  ]
                }
                """);

        ScreenSpecValidator.ValidationResult result = validator.validateForWrite(payload);
        assertThat(result.errors()).isEmpty();
    }
}

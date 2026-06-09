package com.yuzhi.dts.platform.domain.governance;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.IntegrationTest;
import com.yuzhi.dts.platform.repository.governance.GovIndicatorDefinitionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class GovIndicatorDefinitionJsonbMappingTest {

    @Autowired
    private GovIndicatorDefinitionRepository repository;

    @Test
    void persistsIndicatorJsonbFieldsAsPostgresJson() {
        GovIndicatorDefinition indicator = new GovIndicatorDefinition();
        indicator.setCode("jsonb_mapping_probe_" + System.nanoTime());
        indicator.setName("jsonb mapping probe");
        indicator.setDomain("S10-FIN");
        indicator.setStatus("DRAFT");
        indicator.setVersion("draft");
        indicator.setDynamicFilterConfig("{}");
        indicator.setDependencyIndicators("[]");
        indicator.setDimensionFields("[]");
        indicator.setJoinConfig("{}");

        GovIndicatorDefinition saved = repository.saveAndFlush(indicator);

        assertThat(saved.getId()).isNotNull();
    }
}

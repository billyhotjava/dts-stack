package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import com.yuzhi.dts.platform.service.modeling.imports.converter.AdvancedDbtDraftStaticValidator;

class OdsStructureProtocolTest {
    @Test void flagsAreLiteralAndRestrictedToRegisteredStructureMaterialization() {
        assertThat(validate("materialized='dts_schema_only', dts_columns=[{'name':'id','data_type':'bigint','nullable':False}], dts_primary_keys=['id'], dts_ods_landing=True, dts_reuse_existing=True").nodes()).isNotEmpty();
        assertThatThrownBy(()->validate("materialized='table', dts_ods_landing=True")).hasMessageContaining("ODS flags require");
        assertThatThrownBy(()->validate("materialized='dts_schema_only', dts_ods_landing=env_var('ANY')")).hasMessageContaining("literal boolean");
        assertThatThrownBy(()->validate("materialized='dts_schema_only', dts_reuse_existing=1")).isInstanceOf(RuntimeException.class);
    }
    @Test void downstreamReadinessRequiresOwnedMatchingStructureAndExplicitDataEvidence() {
        for(var action:OdsSchemaDiff.Action.values()) for(String data:List.of("WAITING_INGESTION","EXISTING_UNVERIFIED","READY_EMPTY","READY_CONFIRMED","READY_INGESTED")) {
            var p=preparation(action,data,true,List.of());
            assertThat(OdsDataReadiness.ready(p)).isEqualTo(action==OdsSchemaDiff.Action.REUSE && data.startsWith("READY_"));
        }
        assertThat(OdsDataReadiness.ready(preparation(OdsSchemaDiff.Action.REUSE,"READY_CONFIRMED",false,List.of()))).isFalse();
        assertThat(OdsDataReadiness.ready(preparation(OdsSchemaDiff.Action.REUSE,"READY_CONFIRMED",true,List.of("BLOCKED")))).isFalse();
    }
    private AdvancedDbtDraftStaticValidator.ValidatedProject validate(String config) {
        return new AdvancedDbtDraftStaticValidator().validate(Map.of("dbt_project.yml","name: dts\nversion: 1.0\nmodel-paths: [models]\n",
            "models/probe.sql","{{ config("+config+") }}\nselect 1 as id where false"));
    }
    private OdsPreparationService.Preparation preparation(OdsSchemaDiff.Action action,String state,boolean managed,List<String> blockers) {
        return new OdsPreparationService.Preparation(UUID.randomUUID(),"表",UUID.randomUUID(),"pg","db","public","ods_probe",10L,"a".repeat(64),"a".repeat(64),
            "b".repeat(64),managed,UUID.randomUUID(),state,action,List.of(),List.of(),List.of(),blockers,Instant.EPOCH);
    }
}

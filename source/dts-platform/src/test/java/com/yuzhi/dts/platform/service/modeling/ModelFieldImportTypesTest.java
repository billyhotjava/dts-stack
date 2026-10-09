package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class ModelFieldImportTypesTest {
    @Test void preservesSupportedTypesAndReportsLossAndUnknownMetadata() {
        assertThat(ModelFieldImportTypes.inspect("varchar(30)", true).modelType()).isEqualTo("STRING");
        assertThat(ModelFieldImportTypes.inspect("int8", false).modelType()).isEqualTo("BIGINT");
        assertThat(ModelFieldImportTypes.inspect("decimal(38,12)", true).warnings()).isNotEmpty();
        assertThat(ModelFieldImportTypes.inspect("uuid", true).modelType()).isNull();
        assertThat(ModelFieldImportTypes.inspect("int4", null).warnings()).isNotEmpty();
        assertThat(ModelFieldImportTypes.inspect("timestamp with time zone", true).modelType()).isEqualTo("TIMESTAMPTZ");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"text,STRING","bool,BOOLEAN","integer,INT","int8,BIGINT","numeric,DECIMAL","date,DATE","timestamp,TIMESTAMP","timestamptz,TIMESTAMPTZ","json,JSONB"})
    void convertsKnownMetadataTypes(String raw, String expected) {
        assertThat(ModelFieldImportTypes.inspect(raw,false).modelType()).isEqualTo(expected);
    }

}

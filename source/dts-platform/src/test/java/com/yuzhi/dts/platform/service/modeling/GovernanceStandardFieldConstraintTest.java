package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.modeling.MetadataStandard;
import com.yuzhi.dts.platform.repository.governance.MeasurementUnitRepository;
import com.yuzhi.dts.platform.repository.governance.StdCodeDirectoryRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelingGlossaryTermRepository;
import com.yuzhi.dts.platform.service.governance.GovernanceStandardEvidenceReadService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.FieldRole;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.StandardBinding;
import com.yuzhi.dts.platform.service.modeling.ModelSpecStandardEvidencePort.StandardEvidence;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.springframework.dao.DataAccessResourceFailureException;

class GovernanceStandardFieldConstraintTest {

    private static final UUID ELEMENT_ID = UUID.fromString("60000000-0000-0000-0000-000000000002");
    private final MetadataStandardRepository elements = mock(MetadataStandardRepository.class);
    private final GovernanceModelSpecStandardEvidenceAdapter adapter = new GovernanceModelSpecStandardEvidenceAdapter(
        new GovernanceStandardEvidenceReadService(
            new JpaGovernedStandardReadAdapter(
                mock(DataStandardRepository.class), elements, mock(ModelingGlossaryTermRepository.class)
            ),
            mock(StdCodeDirectoryRepository.class),
            mock(MeasurementUnitRepository.class)
        )
    );

    @ParameterizedTest
    @CsvSource({
        "DECIMAL, INTEGER", "INTEGER, BIGINT", "DATE, TIMESTAMP", "BOOLEAN, STRING"
    })
    void blocksDifferentBaseTypesEvenWhenOwnerVersionMatches(String standardType, String fieldType) {
        owner(standardType, true, 3);
        assertThat(adapter.evaluate("tenant-a", model(fieldType, false, 3))).isEqualTo(StandardEvidence.STALE);
        verify(elements).findById(ELEMENT_ID);
    }

    @ParameterizedTest
    @CsvSource({
        "DECIMAL, 'numeric(18, 2)'", "NUMBER, DECIMAL", "VARCHAR, 'varchar(64)'",
        "TEXT, STRING", "CHARACTER, VARCHAR", "INT4, INTEGER", "INT8, LONG",
        "BOOL, BOOLEAN", "DATE, date"
    })
    void acceptsEquivalentBaseTypeNames(String standardType, String fieldType) {
        owner(standardType, true, 3);
        assertThat(adapter.evaluate("tenant-a", model(fieldType, false, 3))).isEqualTo(StandardEvidence.CURRENT);
    }

    @Test
    void blocksNullableModelFieldWhenStandardRequiresAValue() {
        owner("DECIMAL", false, 3);
        assertThat(adapter.evaluate("tenant-a", model("DECIMAL", true, 3))).isEqualTo(StandardEvidence.STALE);
    }

    @Test
    void acceptsStricterModelNullability() {
        owner("DECIMAL", true, 3);
        assertThat(adapter.evaluate("tenant-a", model("DECIMAL", false, 3))).isEqualTo(StandardEvidence.CURRENT);
    }

    @ParameterizedTest
    @NullAndEmptySource
    void blocksMissingOwnerTypeInsteadOfTreatingItAsACompatibleType(String type) {
        owner(type, true, 3);
        assertThat(adapter.evaluate("tenant-a", model("DECIMAL", false, 3))).isEqualTo(StandardEvidence.STALE);
    }

    @Test
    void blocksIncompleteOwnerNullability() {
        owner("DECIMAL", null, 3);
        assertThat(adapter.evaluate("tenant-a", model("DECIMAL", false, 3))).isEqualTo(StandardEvidence.STALE);
    }

    @Test
    void preservesVersionDriftAndMissingOwnerChecks() {
        owner("DECIMAL", true, 4);
        assertThat(adapter.evaluate("tenant-a", model("DECIMAL", false, 3))).isEqualTo(StandardEvidence.STALE);
        when(elements.findById(ELEMENT_ID)).thenReturn(Optional.empty());
        assertThat(adapter.evaluate("tenant-a", model("DECIMAL", false, 3))).isEqualTo(StandardEvidence.STALE);
    }

    @Test
    void reportsUnknownForUnavailableOwnerRatherThanSuccessfulValidation() {
        when(elements.findById(ELEMENT_ID)).thenThrow(new DataAccessResourceFailureException("owner unavailable"));
        assertThat(adapter.evaluate("tenant-a", model("DECIMAL", false, 3))).isEqualTo(StandardEvidence.UNKNOWN);
    }

    private void owner(String type, Boolean nullable, int version) {
        MetadataStandard standard = new MetadataStandard();
        standard.setId(ELEMENT_ID);
        standard.setDataType(type);
        standard.setNullable(nullable);
        standard.setVersion(version);
        when(elements.findById(ELEMENT_ID)).thenReturn(Optional.of(standard));
    }

    private static ModelSpecView model(String type, boolean nullable, int version) {
        ModelSpecView model = mock(ModelSpecView.class);
        when(model.fields()).thenReturn(List.of(
            new ModelField("amount", type, nullable, "source.amount", FieldRole.MEASURE, "INTERNAL")
        ));
        when(model.standardBindings()).thenReturn(List.of(
            new StandardBinding("amount", ELEMENT_ID, version, null, null, null, null, "INTERNAL")
        ));
        return model;
    }
}

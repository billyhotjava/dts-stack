package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Independent expectations for F2/ODS-TC03..08: planning itself never changes a table. */
class OdsSchemaDiffTest {
    private static final OdsSchemaDiff.Column ID = column("id", "bigint", false, true, "GENERATED", null);
    private static OdsSchemaDiff.Column column(String name, String type, boolean nullable, boolean key, String generation, String defaultValue) {
        return new OdsSchemaDiff.Column(name, type, nullable, key, generation, defaultValue);
    }
    private static OdsSchemaDiff.Table table(List<OdsSchemaDiff.Column> columns) {
        return new OdsSchemaDiff.Table(true, "TABLE", 91L, columns, List.of());
    }
    @Test void absentTargetCreatesStructureWithoutClaimingDataReady() {
        var result = OdsSchemaDiff.plan(List.of(ID), new OdsSchemaDiff.Table(false, null, null, List.of(), List.of()), false);
        assertThat(result.action()).isEqualTo(OdsSchemaDiff.Action.CREATE);
        assertThat(result.changes()).isEmpty();
        assertThat(result.dataState()).isEqualTo("WAITING_INGESTION");
    }
    @Test void exactTargetReusesWithoutDdlAndPreservesUnverifiedDataState() {
        var result = OdsSchemaDiff.plan(List.of(ID), table(List.of(ID)), true);
        assertThat(result.action()).isEqualTo(OdsSchemaDiff.Action.REUSE);
        assertThat(result.changes()).isEmpty();
        assertThat(result.dataState()).isEqualTo("EXISTING_UNVERIFIED");
    }
    @Test void widensVarcharAndAddsOnlyNullableColumnWithoutBackfill() {
        var result = OdsSchemaDiff.plan(List.of(ID, column("name", "varchar(300)", true, false, "NONE", null),
            column("remark", "text", true, false, "NONE", null)),
            table(List.of(ID, column("name", "character varying(100)", true, false, "NONE", null))), true);
        assertThat(result.action()).isEqualTo(OdsSchemaDiff.Action.MIGRATE);
        assertThat(result.changes()).extracting(OdsSchemaDiff.Change::kind).containsExactly("WIDEN", "ADD_NULLABLE");
        assertThat(result.changes()).extracting(OdsSchemaDiff.Change::field).containsExactly("name", "remark");
    }
    @Test void reviewedTechnicalStringCanBeWiderWithoutShrinkingIt() {
        var expected = column("_dts_source_system", "varchar(200)", true, false, "NONE", null);
        var actual = column("_dts_source_system", "varchar(500)", true, false, "NONE", null);
        assertThat(OdsSchemaDiff.plan(List.of(expected), table(List.of(actual)), true).action()).isEqualTo(OdsSchemaDiff.Action.REUSE);
    }
    @Test void widerBusinessColumnIsReportedAsConstraintDifference() {
        var result = OdsSchemaDiff.plan(List.of(column("name", "varchar(200)", true, false, "NONE", null)),
            table(List.of(column("name", "varchar(500)", true, false, "NONE", null))), true);
        assertThat(result.action()).isEqualTo(OdsSchemaDiff.Action.BLOCKED);
        assertThat(result.blockers()).contains("ODS_COLUMN_TYPE_DIFFERENCE:name");
        assertThat(result.changes()).isEmpty();
    }
    @Test void unknownOwnershipCannotAlterOrSilentlyAdoptAnExistingTarget() {
        var result = OdsSchemaDiff.plan(List.of(ID), table(List.of(ID)), false);
        assertThat(result.action()).isEqualTo(OdsSchemaDiff.Action.BLOCKED);
        assertThat(result.blockers()).contains("ODS_TARGET_OWNERSHIP_REQUIRED");
    }
    @Test void destructiveAndSemanticChangesKeepTheWholeTableUnchanged() {
        var expected = List.of(column("id", "bigint", false, true, "GENERATED", null),
            column("required", "text", false, false, "NONE", null));
        var actual = List.of(column("id", "bigint", true, false, "NONE", null),
            column("legacy", "text", true, false, "NONE", null));
        var result = OdsSchemaDiff.plan(expected, table(actual), true);
        assertThat(result.action()).isEqualTo(OdsSchemaDiff.Action.BLOCKED);
        assertThat(result.changes()).isEmpty();
        assertThat(result.blockers()).contains("ODS_COLUMN_NULLABILITY_DIFFERENCE:id", "ODS_COLUMN_KEY_DIFFERENCE:id",
            "ODS_COLUMN_GENERATION_DIFFERENCE:id", "ODS_NEW_COLUMN_REQUIRES_DATA_PLAN:required", "ODS_EXTRA_COLUMN:legacy");
    }
    @Test void viewsAndUnresolvedDependenciesNeverBecomeAlterPlans() {
        var expected = List.of(column("name", "text", true, false, "NONE", null));
        assertThat(OdsSchemaDiff.plan(expected, new OdsSchemaDiff.Table(true, "VIEW", 3L, expected, List.of()), true).blockers())
            .contains("ODS_TARGET_REQUIRES_ORDINARY_TABLE");
        assertThat(OdsSchemaDiff.plan(expected, new OdsSchemaDiff.Table(true, "TABLE", 3L,
            List.of(column("name", "varchar(10)", true, false, "NONE", null)), List.of("dependent_view")), true).blockers())
            .contains("ODS_TARGET_DEPENDENCIES_REQUIRE_REVIEW");
    }
    @Test void sequenceBackedLegacyIntegerKeyRemainsGeneratedWithoutReassigningIds() {
        var old = column("id", "bigint", false, true, "SEQUENCE", null);
        assertThat(OdsSchemaDiff.plan(List.of(ID), table(List.of(old)), true).action()).isEqualTo(OdsSchemaDiff.Action.REUSE);
    }
    @Test void defaultsAreComparedAsReviewedTokensAndNeverRewrittenByCompatibilityMigration() {
        var source = column("_dts_source_system", "text", true, false, "NONE", "EXCEL_SOURCE");
        var changed = column("_dts_source_system", "text", true, false, "NONE", "OTHER");
        var result = OdsSchemaDiff.plan(List.of(source), table(List.of(changed)), true);
        assertThat(result.action()).isEqualTo(OdsSchemaDiff.Action.BLOCKED);
        assertThat(result.blockers()).contains("ODS_COLUMN_DEFAULT_DIFFERENCE:_dts_source_system");
        assertThat(result.changes()).isEmpty();
    }
}

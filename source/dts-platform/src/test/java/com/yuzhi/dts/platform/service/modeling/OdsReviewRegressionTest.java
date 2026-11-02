package com.yuzhi.dts.platform.service.modeling;
import static org.assertj.core.api.Assertions.*;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
class OdsReviewRegressionTest {
 @Test void unsupportedObservedTypesStayVisibleAndOnlyBlockTheirOwnPlan(){
  var unsupported=OdsSchemaDiff.Column.observed("amount","double precision",true,false,"NONE",null);
  assertThat(unsupported.dataType()).isEqualTo("double precision");
  var expected=List.of(new OdsSchemaDiff.Column("amount","numeric",true,false,"NONE",null));
  assertThat(OdsSchemaDiff.plan(expected,new OdsSchemaDiff.Table(true,"TABLE",1L,List.of(unsupported),List.of()),true).blockers())
   .contains("ODS_COLUMN_TYPE_UNSUPPORTED:amount");
  assertThat(OdsSchemaDiff.plan(expected,new OdsSchemaDiff.Table(false,null,null,List.of(),List.of()),false).action()).isEqualTo(OdsSchemaDiff.Action.CREATE);
 }
 @Test void actualUnsupportedIdentifierDoesNotHideOtherTablesOrChangeTheDeclaredGrammar(){
  var observed=OdsSchemaDiff.Column.observed("中文列","text",true,false,"NONE",null);
  assertThat(observed.name()).isEqualTo("中文列");
  assertThatThrownBy(()->new OdsSchemaDiff.Column("中文列","text",true,false,"NONE",null)).isInstanceOf(IllegalArgumentException.class);
 }
 @Test void retryableLockAndConnectionFailuresRetainStableCodes(){
  var lock=OdsPreparationFailure.database("ODS_SCHEMA_MIGRATION_FAILED",new SQLException("private sql","55P03"));
  assertThat(lock.retryable()).isTrue();assertThat(lock.code()).isEqualTo("ODS_TARGET_BUSY");
  assertThat(lock.getMessage()).doesNotContain("private sql");
  assertThat(OdsPreparationFailure.database("ODS_SCHEMA_INSPECTION_FAILED",new SQLException("private host","08001")).retryable()).isTrue();
 }
 @Test void stalePreviewAndLostClaimRemainDistinctFromTransientErrors(){
  var stale=OdsPreparationFailure.from(new IllegalStateException("ODS_SCHEMA_PREVIEW_STALE：重新检查"));
  assertThat(stale.code()).isEqualTo("ODS_SCHEMA_PREVIEW_STALE");assertThat(stale.retryable()).isFalse();
  var lost=new OdsPreparationFailure("ODS_DISPATCH_CLAIM_LOST",false);
  assertThat(lost.claimLost()).isTrue();assertThat(OdsPreparationFailure.from(lost)).isSameAs(lost);
 }
}

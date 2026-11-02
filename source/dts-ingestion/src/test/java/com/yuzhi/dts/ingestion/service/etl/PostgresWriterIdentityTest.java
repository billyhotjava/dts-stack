package com.yuzhi.dts.ingestion.service.etl;
import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
class PostgresWriterIdentityTest {
 @Test void unquotedNamesFoldToTheActualPostgresIdentity(){
  assertThat(PostgresWriterIdentity.parse("PUBLIC.ODS_FOO","unused")).isEqualTo(new PostgresWriterIdentity.Relation("public","ods_foo"));
 }
 @Test void quotedMixedCaseRemainsADifferentPhysicalIdentity(){
  assertThat(PostgresWriterIdentity.parse("\"Mixed\".\"ODS_Foo\"","unused")).isEqualTo(new PostgresWriterIdentity.Relation("Mixed","ODS_Foo"));
  assertThat(PostgresWriterIdentity.parse("\"Mixed\".ODS_FOO","unused")).isEqualTo(new PostgresWriterIdentity.Relation("Mixed","ods_foo"));
 }
 @Test void defaultSchemaComesFromTheActualConnectionAndUnsafeSqlIsRejected(){
  assertThat(PostgresWriterIdentity.parse("ODS_FOO","RealSchema")).isEqualTo(new PostgresWriterIdentity.Relation("RealSchema","ods_foo"));
  assertThatThrownBy(()->PostgresWriterIdentity.parse("public.ods_foo;drop",null)).hasMessageContaining("TARGET_IDENTITY_REQUIRED");
 }
}

package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Explicit disposable DB only; exercises actual DDL/rollback, object identities, row hashes and sequence continuity. */
@EnabledIfEnvironmentVariable(named="DTS_F2_PG_URL",matches=".+")
class OdsRebuildNativePostgresIT {
    private String url,user,password,schema;
    private final UUID model=UUID.randomUUID(),source=UUID.randomUUID();
    private OdsTargetSchemaInspector inspector;
    private OdsRebuildNativeExecutor executor;
    private Connection open()throws Exception{return DriverManager.getConnection(url,user,password);}
    private void sql(String text)throws Exception{try(var c=open();var s=c.createStatement()){s.execute(text);}}
    private long scalar(String text)throws Exception{try(var c=open();var s=c.createStatement();var r=s.executeQuery(text)){r.next();return r.getLong(1);}}
    @BeforeEach void setup()throws Exception{
        url=System.getenv("DTS_F2_PG_URL");user=System.getenv("DTS_F2_PG_USER");password=System.getenv("DTS_F2_PG_PASSWORD");
        try(var c=open()){assertThat(c.getCatalog()).startsWith("f2_");}
        schema="qa_f2_"+UUID.randomUUID().toString().replace("-","");
        sql("create schema "+schema);
        sql("create table "+schema+".ods_probe(id bigserial primary key,name varchar(10))");
        sql("insert into "+schema+".ods_probe(id,name) values(10,'old-row')");
        sql("select setval('"+schema+".ods_probe_id_seq',50,true)");
        var factory=mock(DbtTargetConnectionFactory.class);
        var target=new DbtTargetConnectionFactory.RuntimeTarget(source,"f2_ods_probe",schema,"postgres",url,user,password,"test-v1");
        when(factory.resolveRuntimeTarget()).thenReturn(target);when(factory.open(target)).thenAnswer(ignored->open());
        inspector=new OdsTargetSchemaInspector(factory);executor=new OdsRebuildNativeExecutor(factory,inspector);
    }
    @AfterEach void cleanup()throws Exception{if(schema!=null)sql("drop schema "+schema+" cascade");}
    private OdsPreparationService.Preparation preparation(){
        var current=inspector.inspect(List.of("ods_probe")).get("ods_probe");
        var desired=List.of(new OdsSchemaDiff.Column("id","bigint",false,true,"GENERATED",null),
            new OdsSchemaDiff.Column("name","varchar(50)",true,false,"NONE",null),
            new OdsSchemaDiff.Column("remark","text",true,false,"NONE",null));
        return new OdsPreparationService.Preparation(model,"测试贴源表",source,"pg","f2_ods_probe",schema,"ods_probe",
            current.structure().objectId(),current.fingerprint(),current.ingestionFingerprint(),"a".repeat(64),true,UUID.randomUUID(),"READY_CONFIRMED",
            OdsSchemaDiff.Action.MIGRATE,desired,current.structure().columns(),List.of(),List.of(),Instant.EPOCH);
    }
    @Test void readOnlyInspectionDoesNotReplaceOrEmptyOriginal(){
        var p=preparation();var plan=executor.inspect(p);
        assertThat(plan.snapshot().rows()).isEqualTo(1);
        assertThat(plan.snapshot().checksum()).hasSize(64);
        assertThat(inspector.inspect(List.of("ods_probe")).get("ods_probe").structure().objectId()).isEqualTo(p.objectId());
    }
    @Test void rebuildRetryCopyRetryAndVerificationPreserveIdsAndIssuedSequence()throws Exception{
        var p=preparation();var plan=executor.inspect(p);UUID job=UUID.randomUUID();
        var rebuilt=executor.rebuild(job,plan);
        assertThat(rebuilt.newObjectId()).isNotEqualTo(p.objectId());
        assertThat(scalar("select count(*) from "+schema+".ods_probe")).isZero();
        assertThat(scalar("select id from "+schema+"."+rebuilt.backup())).isEqualTo(10);
        assertThat(executor.rebuild(job,plan).newObjectId()).isEqualTo(rebuilt.newObjectId());
        var copied=executor.refill(job,plan,rebuilt);
        assertThat(copied.copied().rows()).isEqualTo(1);
        assertThat(executor.refill(job,plan,copied).copied()).isEqualTo(copied.copied());
        assertThat(executor.verify(job,plan,copied).structure().objectId()).isEqualTo(rebuilt.newObjectId());
        sql("insert into "+schema+".ods_probe(name) values('new')");
        assertThat(scalar("select id from "+schema+".ods_probe where name='new'")).isGreaterThan(50);
        assertThatThrownBy(()->executor.restore(job,plan,copied)).hasMessageContaining("ODS_REBUILD_DATA_VERIFICATION_FAILED");
    }
    @Test void restoreReturnsOriginalOidRowsLengthAndIdentityRatherThanRecreatingASecondCopy()throws Exception{
        var p=preparation();var plan=executor.inspect(p);UUID job=UUID.randomUUID();
        var rebuilt=executor.rebuild(job,plan);var copied=executor.refill(job,plan,rebuilt);
        var restored=executor.restore(job,plan,copied);
        assertThat(restored.structure().objectId()).isEqualTo(p.objectId());
        assertThat(restored.fingerprint()).isEqualTo(p.fingerprint());
        assertThat(restored.structure().columns()).extracting(OdsSchemaDiff.Column::dataType).containsExactly("bigint","varchar(10)");
        assertThat(executor.restore(job,plan,copied).structure().objectId()).isEqualTo(p.objectId());
        assertThat(scalar("select id from "+schema+".ods_probe")).isEqualTo(10);
    }
    @Test void backupChangesBlockCopyAndKeepBothTables()throws Exception{
        var plan=executor.inspect(preparation());UUID job=UUID.randomUUID();var rebuilt=executor.rebuild(job,plan);
        sql("update "+schema+"."+rebuilt.backup()+" set name='changed'");
        assertThatThrownBy(()->executor.refill(job,plan,rebuilt)).hasMessageContaining("ODS_REBUILD_DATA_VERIFICATION_FAILED");
        assertThat(scalar("select count(*) from "+schema+".ods_probe")).isZero();
        assertThat(scalar("select count(*) from "+schema+"."+rebuilt.backup())).isEqualTo(1);
    }
    @Test void dataChangeAfterReviewedSnapshotBlocksBeforeAnyRename()throws Exception{
        var p=preparation();var plan=executor.inspect(p);
        sql("insert into "+schema+".ods_probe(id,name) values(20,'late')");
        assertThatThrownBy(()->executor.rebuild(UUID.randomUUID(),plan)).hasMessageContaining("ODS_REBUILD_DATA_VERIFICATION_FAILED");
        assertThat(inspector.inspect(List.of("ods_probe")).get("ods_probe").structure().objectId()).isEqualTo(p.objectId());
        assertThat(scalar("select count(*) from "+schema+".ods_probe")).isEqualTo(2);
    }
    @Test void dependentViewBlocksInspectionAndDoesNotModifyOriginal()throws Exception{
        sql("create view "+schema+".consumer as select * from "+schema+".ods_probe");
        var p=preparation();
        assertThatThrownBy(()->executor.inspect(p)).hasMessageContaining("ODS_REBUILD_DEPENDENCIES_REQUIRE_REVIEW");
        assertThat(scalar("select count(*) from "+schema+".consumer")).isEqualTo(1);
    }
    @Test void externalDependencyAddedAfterRefillCannotBeDroppedByRestore()throws Exception{
        var plan=executor.inspect(preparation());UUID job=UUID.randomUUID();var result=executor.refill(job,plan,executor.rebuild(job,plan));
        sql("create view "+schema+".consumer as select * from "+schema+".ods_probe");
        assertThatThrownBy(()->executor.restore(job,plan,result)).isInstanceOf(IllegalStateException.class);
        assertThat(scalar("select count(*) from "+schema+".consumer")).isEqualTo(1);
        assertThat(scalar("select count(*) from "+schema+"."+result.backup())).isEqualTo(1);
    }
    @Test void zeroRowsStillRequireAnExactVerifiedRecoveryPoint()throws Exception{
        sql("delete from "+schema+".ods_probe");
        var plan=executor.inspect(preparation());UUID job=UUID.randomUUID();
        var copied=executor.refill(job,plan,executor.rebuild(job,plan));
        assertThat(copied.copied().rows()).isZero();assertThat(copied.copied().checksum()).hasSize(64);
        assertThat(executor.verify(job,plan,copied).structure().exists()).isTrue();
    }
    @Test void unsupportedActualTypeBlocksOnlyItsTableInBatchedInspection()throws Exception{
        sql("create table "+schema+".ods_other(id bigint primary key,location point)");
        var result=inspector.inspect(List.of("ods_probe","ods_other"));
        assertThat(result.get("ods_other").structure().columns().getLast().dataType()).isEqualTo("point");
        assertThat(result.get("ods_other").structure().columns().getLast().observedUnsupported()).isTrue();
        assertThat(result.get("ods_probe").structure().columns()).hasSize(2);
    }
}

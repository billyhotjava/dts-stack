package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.repository.modeling.*;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentity;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.ArchitectureDictionaryWriteGuard;
import com.yuzhi.dts.platform.service.governance.IndicatorService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecStageGateService.*;
import com.yuzhi.dts.platform.service.modeling.warehouse.*;
import java.sql.DriverManager;
import java.util.*;
import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs only on an explicitly restored, disposable metadata copy; never connects to a live environment. */
@EnabledIfEnvironmentVariable(named="DTS_T06_PG_URL",matches=".+")
class DepartmentDimensionRetirementCopyIT {
    @Test
    void retiresLegacyDefinitionsThenCreatesSavesAndPublishesANewDepartmentDimension() throws Exception {
        String url=System.getenv("DTS_T06_PG_URL"),user=System.getenv("DTS_T06_PG_USER"),password=System.getenv("DTS_T06_PG_PASSWORD");
        var ds=new DriverManagerDataSource(url,user,password);var jdbc=new JdbcTemplate(ds);
        assertThat(jdbc.queryForObject("select current_database()",String.class)).startsWith("t06_");
        try(var c=DriverManager.getConnection(url,user,password);var migration=new Liquibase(
            "config/liquibase/changelog/20261118_01_department_dimension.xml",new ClassLoaderResourceAccessor(),new JdbcConnection(c))) {
            migration.update(new Contexts());
        }
        var mapper=new ObjectMapper().findAndRegisterModules();var codec=new ModelSpecSnapshotCodec(mapper);
        var repository=new ModelSpecRepository(jdbc,mapper);var reader=new ModelSpecReader(repository,codec);
        var domains=mock(ModelSpecDomainWriteAccessPort.class);when(domains.canMaintain(any())).thenReturn(true);
        var reads=mock(ModelSpecDomainReadAccessPort.class);when(reads.canRead(any())).thenReturn(true);
        var plans=mock(ModelSpecPlanWriteAccessPort.class);
        when(plans.canReadPlan(anyString(),any())).thenReturn(true);when(plans.canReadPlan(any())).thenReturn(true);
        when(plans.canMaintain(anyString(),any(),anyString())).thenReturn(true);when(plans.canEdit(anyString(),any(),anyString())).thenReturn(true);
        var resolution=mock(CatalogDomainResolutionPort.class);
        when(resolution.resolve(any())).thenAnswer(call->new CatalogDomainResolutionPort.DomainResolution(
            call.getArgument(0),CatalogDomainResolutionPort.ResolutionStatus.AVAILABLE,"数据域","DOMAIN","owner","copy"));
        var audit=mock(AuditService.class);
        var layers=new WarehouseLayerApplicationService(new WarehouseLayerRepository(jdbc),audit,mock(ArchitectureDictionaryWriteGuard.class));
        var models=new ModelSpecApplicationService(repository,codec,resolution,domains,reads,plans,
            mock(ModelSpecSourceValidationPort.class),reader,ModelSpecFeatureFlags.enabled(),audit,layers);
        var definitionRepo=new DimensionDefinitionRepository(jdbc,mapper);
        var definitions=new DimensionDefinitionApplicationService(definitionRepo,mapper,domains,reads,audit);
        var candidate=jdbc.queryForMap("select m.tenant_id,m.plan_id,m.domain_id from modeling_model_spec m join modeling_warehouse_plan p on p.id=m.plan_id where m.model_type='DIMENSION' and m.domain_id is not null and p.lifecycle_status not in ('PUBLISHED','ARCHIVED') limit 1");
        String tenant=(String)candidate.get("tenant_id"),actor="t06-copy-author";
        UUID plan=(UUID)candidate.get("plan_id"),domain=(UUID)candidate.get("domain_id");
        String before=hash(jdbc);
        var identity=new ModelingUser(actor,actor,"副本验证","dept","部门",List.of(AuthoritiesConstants.DEPT_DATA_OWNER),true,"GENERAL");
        try(var scope=mockStatic(ModelingIdentity.class,CALLS_REAL_METHODS)) {
            scope.when(ModelingIdentity::current).thenReturn(identity);
            new TransactionTemplate(new DataSourceTransactionManager(ds)).executeWithoutResult(tx->{
                List<UUID> ids=jdbc.queryForList("select id from modeling_dimension_definition where tenant_id=? and status='CURRENT'",UUID.class,tenant);
                assertThat(ids).isNotEmpty();
                for(UUID id:ids) {
                    var old=definitions.get(tenant,id);
                    definitions.retire(tenant,actor,id,new DimensionDefinitionApplicationService.ExpectedVersion(id,old.revision(),old.checksum()));
                }
                assertThat(jdbc.queryForObject("select count(*) from modeling_dimension_definition where tenant_id=? and status='CURRENT'",Integer.class,tenant)).isZero();
                var standardEvidence=mock(ModelSpecStandardEvidencePort.class);
                when(standardEvidence.evaluate(anyString(),any())).thenReturn(ModelSpecStandardEvidencePort.StandardEvidence.CURRENT);
                var rules=new ModelSpecStageGateService(models,repository,standardEvidence);
                List<UUID> existing=jdbc.queryForList("select id from modeling_model_spec where tenant_id=? and model_type='DIMENSION'",UUID.class,tenant);
                for(UUID id:existing) {
                    var old=models.get(tenant,id);
                    assertThat(rules.evaluateDefinitionRules(tenant,old).blockers()).extracting(GateBlocker::code)
                        .noneMatch(code->code.contains("DIMENSION_DEFINITION")||code.contains("DIMENSION_ATTRIBUTE"));
                }
                ObjectNode input=mapper.createObjectNode().put("planId",plan.toString()).put("domainId",domain.toString())
                    .put("modelType","DIMENSION").put("name","部门独立维度验证").put("idempotencyKey","t06-"+UUID.randomUUID());
                var decoded=new ModelSpecCreateRequestDecoder(mapper).decode(input);assertThat(decoded.issues()).isEmpty();
                var draft=models.create(tenant,actor,decoded.command()).modelSpec();
                ObjectNode update=mapper.valueToTree(draft);update.retain(ModelSpecContract.UPDATE_FIELDS);
                update.put("description","部门自行维护的维度表");update.put("materialization","table");
                update.set("fields",mapper.valueToTree(List.of(
                    new ModelField("code","varchar",false,null,FieldRole.KEY,"INTERNAL"),
                    new ModelField("name","varchar",true,null,FieldRole.ATTRIBUTE,"INTERNAL"))));
                update.set("standardBindings",mapper.valueToTree(List.of(
                    new StandardBinding("code",UUID.randomUUID(),1,null,null,null,null,"INTERNAL"),
                    new StandardBinding("name",UUID.randomUUID(),1,null,null,null,null,"INTERNAL"))));
                update.set("grain",mapper.valueToTree(new Grain("每个部门编码一行",List.of("code"))));
                update.set("generationStrategy",mapper.valueToTree(new GenerationStrategy("SCHEMA_ONLY",null)));
                update.set("dimensionProfile",mapper.createObjectNode().set("hierarchies",mapper.createArrayNode()));
                ((ObjectNode)update.get("dimensionProfile")).putObject("scdPolicy").put("type","TYPE1");
                var command=new ModelSpecUpdateRequestDecoder(mapper).decode(update);assertThat(command.issues()).isEmpty();
                var saved=models.updateDefinition(tenant,actor,draft.id(),new ModelSpecApplicationService.ExpectedVersion(draft.id(),draft.revision(),draft.checksum()),command.command());
                assertThat(saved.dimensionDefinitionRef()).isNull();
                var decision=rules.evaluateDefinitionRules(tenant,saved);assertThat(decision.blockers()).as("new department design blockers").isEmpty();
                var references=new ModelDefinitionReferenceValidator(models,repository,mock(ModelingSourceScopeGuard.class),mapper,mock(IndicatorService.class));
                var publisher=new ModelDefinitionPublicationService(models,plans,domains,new ModelDefinitionPublicationRepository(jdbc),rules,references,audit);
                var result=publisher.publish(tenant,saved.id(),new ModelDefinitionPublicationContract.PublishCommand(
                    saved.revision(),saved.checksum(),null,"t06-publish-"+UUID.randomUUID(),"验证共享定义退役后的部门建模"));
                assertThat(result.currentFact().currentPublication().model().modelSpecId()).isEqualTo(saved.id());
                System.out.printf("T06_COPY_PROBE retired=%d existingDimensionModelsReadable=%d newModelRevision=%d designPublished=true newSharedPin=false%n",ids.size(),existing.size(),saved.revision());
                tx.setRollbackOnly();
            });
        }
        assertThat(hash(jdbc)).isEqualTo(before);
        System.out.println("T06_COPY_PROBE_ROLLBACK modelAndDefinitionMetadataUnchanged=true");
    }
    private static String hash(JdbcTemplate jdbc) {
        return jdbc.queryForObject("select md5(string_agg(payload,'' order by payload)) from (select to_jsonb(m)::text as payload from modeling_model_spec m union all select to_jsonb(r)::text from modeling_model_spec_revision r union all select to_jsonb(d)::text from modeling_dimension_definition d union all select to_jsonb(v)::text from modeling_dimension_definition_revision v) snapshots",String.class);
    }
}

package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.ModelWorkbenchCatalogRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.CatalogQuery;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ModelingUnboundDraftAccessPostgresTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withSecurityOpts(List.of("seccomp=unconfined")));
    private static final String TENANT = "draft-test";
    private final UUID planA = UUID.randomUUID(), planB = UUID.randomUUID(), domain = UUID.randomUUID();
    private JdbcTemplate jdbc;
    private ModelSpecDomainReadAccessPort domains;
    private ModelSpecAccessService access;
    private ModelingIdentityService identities;
    private ModelWorkbenchCatalogQueryService catalog;

    @BeforeEach
    void prepare() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.execute("""
            drop schema public cascade; create schema public;
            create table modeling_warehouse_plan(id uuid primary key, tenant_id text, owner_department_id text, lifecycle_status text);
            create table modeling_model_spec(id uuid primary key, tenant_id text, plan_id uuid, domain_id uuid,
                model_type text, status text, owner_id text, owner_display_name text, name text,
                layer text, revision int, contract_version int);
            create table modeling_model_access(tenant_id text, model_spec_id uuid, revoked_at timestamptz,
                permission text, grantee_type text, grantee_id text);
            create table modeling_model_spec_revision(tenant_id text, model_spec_id uuid, revision int,
                contract_version int, snapshot_json jsonb);
            create table modeling_dimension_definition(tenant_id text, id uuid primary key, name text,
                system_code text, domain_id uuid, status text, revision int);
            """);
        jdbc.update("insert into modeling_warehouse_plan values (? ,?,'dept-a','DRAFT'),(?,?,'dept-b','DRAFT')",
            planA, TENANT, planB, TENANT);
        var directory = mock(AdminDirectoryGateway.class);
        when(directory.currentModelingUser(anyString())).thenAnswer(call -> {
            String id = call.getArgument(0);
            return new ModelingUser(id,id,id,id.equals("outsider") ? "dept-b" : "dept-a","department",
                List.of(id.equals("leader") ? AuthoritiesConstants.DEPT_LEADER : AuthoritiesConstants.DEPT_DATA_OWNER),
                true,"GENERAL");
        });
        identities = new ModelingIdentityService(directory);
        domains = mock(ModelSpecDomainReadAccessPort.class);
        when(domains.visibleDomainIds()).thenReturn(Set.of(domain));
        access = new ModelSpecAccessService(jdbc,directory,domains,mock(ModelingPermissionAudit.class),TENANT);
        catalog = new ModelWorkbenchCatalogQueryService(new ModelWorkbenchCatalogRepository(jdbc),domains);
        ReflectionTestUtils.setField(catalog,"plans",new ModelSpecPlanWriteAccessAdapter(access));
    }

    @Test
    void ownUnboundDraftRemainsReadableAndEditableWhileOtherDepartmentAndNonDraftStayHidden() {
        UUID own = model(planA,null,"DIMENSION","DRAFT",null);
        UUID foreign = model(planB,null,"DIMENSION","DRAFT",null);
        UUID nonDraft = model(planA,null,"FACT","PUBLISHED",null);
        when(domains.visibleDomainIds()).thenReturn(Set.of());
        as("author", () -> {
            assertThatCode(() -> access.requirePathRead("/api/modeling/model-specs/"+own)).doesNotThrowAnyException();
            assertThatCode(() -> access.requireEdit(TENANT,own,"author")).doesNotThrowAnyException();
            assertThat(access.capabilities(TENANT,List.of(own,foreign,nonDraft))).containsOnlyKeys(own);
            assertThat(access.canEdit(TENANT,own,"author")).isTrue();
            assertThat(access.canEdit(TENANT,foreign,"author")).isFalse();
            assertThat(access.canEdit(TENANT,nonDraft,"author")).isFalse();
            return null;
        });
    }

    @Test
    void incompleteDraftCannotBeSubmittedForBuildOrPublication() {
        UUID own = model(planA,null,"SOURCE","DRAFT",null);
        as("author", () -> {
            assertThatThrownBy(() -> access.requireOperation(TENANT,List.of(own),"author"))
                .isInstanceOfSatisfying(ModelSpecException.class,
                    ex -> assertThat(ex.code()).isEqualTo("MODEL_SPEC_DOMAIN_REQUIRED"));
            return null;
        });
    }

    @Test
    void pagedCatalogIncludesOwnUnboundSourceWhenNoDomainsAreVisible() {
        UUID own = model(planA,null,"SOURCE","DRAFT",null);
        model(planB,null,"SOURCE","DRAFT",null);
        model(planA,null,"SOURCE","PUBLISHED",null);
        when(domains.visibleDomainIds()).thenReturn(Set.of());
        as("author", () -> {
            var page = catalog.query(TENANT,new CatalogQuery(0,10,null,planA,null,"SOURCE",null,null));
            assertThat(page.totalElements()).isEqualTo(1);
            assertThat(page.content()).singleElement().extracting(row -> row.id()).isEqualTo(own);
            return null;
        });
    }

    @Test
    void reusableDefinitionRemainsVisibleAlongsideOnlyTheSelectedDepartmentsModels() {
        UUID own = model(planA,domain,"DIMENSION","DRAFT",null);
        model(planB,domain,"DIMENSION","DRAFT",null);
        UUID definition = UUID.randomUUID();
        jdbc.update("insert into modeling_dimension_definition values (?,?,'Reusable patent status','dim_patent',?,'CURRENT',2)",
            TENANT,definition,domain);
        as("author", () -> {
            var page = catalog.query(TENANT,new CatalogQuery(0,10,null,planA,null,null,null,null));
            assertThat(page.content()).extracting(row -> row.id()).containsExactlyInAnyOrder(own,definition);
            assertThat(page.content().stream().filter(row -> row.id().equals(definition)).findFirst().orElseThrow().planId()).isNull();
            return null;
        });
    }

    @Test
    void hiddenBoundDomainsAndExplicitHiddenDomainFilterNeverExposeDrafts() {
        UUID hidden = model(planA,UUID.randomUUID(),"FACT","DRAFT",null);
        model(planA,null,"DIMENSION","DRAFT",null);
        as("author", () -> {
            assertThat(access.canEdit(TENANT,hidden,"author")).isFalse();
            assertThat(catalog.query(TENANT,new CatalogQuery(0,10,null,planA,UUID.randomUUID(),null,null,null)).content()).isEmpty();
            assertThatThrownBy(() -> catalog.query(TENANT,new CatalogQuery(0,10,null,planB,null,null,null,null)))
                .isInstanceOf(ModelSpecException.class);
            return null;
        });
    }

    @Test
    void unboundApplicationDraftStillRequiresOwnerLeaderOrExplicitEditor() {
        UUID application = model(planA,null,"APPLICATION","DRAFT","owner");
        as("author", () -> { assertThat(access.canEdit(TENANT,application,"author")).isFalse();return null; });
        as("owner", () -> { assertThat(access.canEdit(TENANT,application,"owner")).isTrue();return null; });
        as("leader", () -> { assertThat(access.canEdit(TENANT,application,"leader")).isTrue();return null; });
    }

    private UUID model(UUID plan, UUID modelDomain, String type, String status, String owner) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_model_spec values (?,?,?,?,?,?,?,?,?, ?,1,2)
            """,id,TENANT,plan,modelDomain,type,status,owner,owner,"model_"+id,"SOURCE".equals(type) ? "ODS" : "DWD");
        jdbc.update("insert into modeling_model_spec_revision values (?,?,1,2,'{}'::jsonb)",TENANT,id);
        return id;
    }
    private <T> T as(String actor, Supplier<T> action) {
        return identities.asCurrentUser(actor,action);
    }
}

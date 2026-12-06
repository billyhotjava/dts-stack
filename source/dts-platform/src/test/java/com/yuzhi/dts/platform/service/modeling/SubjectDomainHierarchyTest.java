package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.yuzhi.dts.platform.repository.modeling.SubjectDomainRepository;
import com.yuzhi.dts.platform.repository.modeling.SubjectDomainRepository.StoredSubjectDomain;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.ArchitectureDictionaryWriteGuard;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.CreateCommand;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.ExpectedVersion;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.FieldIssue;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.NodeType;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.Status;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.TreeNode;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.UpdateCommand;
import com.yuzhi.dts.platform.service.modeling.SubjectDomainContract.View;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.web.rest.SubjectDomainResource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith(MockitoExtension.class)
class SubjectDomainHierarchyTest {

    private static final UUID MART_A = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private static final UUID MART_B = UUID.fromString("30000000-0000-0000-0000-000000000002");
    private static final UUID ROOT_ID = UUID.fromString("40000000-0000-0000-0000-000000000001");
    private static final UUID MID_ID = UUID.fromString("40000000-0000-0000-0000-000000000002");
    private static final UUID LEAF_ID = UUID.fromString("40000000-0000-0000-0000-000000000003");
    private static final UUID OTHER_MART_NODE_ID = UUID.fromString("40000000-0000-0000-0000-000000000099");
    private static final String CHECKSUM = "c".repeat(64);
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    @Mock
    private SubjectDomainRepository repository;

    @Mock
    private AuditService auditService;

    @Mock
    private ArchitectureDictionaryWriteGuard writeGuard;

    private ObjectMapper objectMapper;
    private SubjectDomainApplicationService service;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        service = new SubjectDomainApplicationService(repository, auditService, objectMapper, writeGuard);
    }

    @Test
    void liquibaseRegistersSubjectDomainHierarchyMigrationAfterIndicatorCustomAttributes() throws Exception {
        String master = resource("config/liquibase/master.xml");
        String migration = resource("config/liquibase/changelog/20261202_18_subject_domain_hierarchy.xml");

        int idx17 = master.indexOf("20261202_17_indicator_custom_attributes.xml");
        int idx18 = master.indexOf("20261202_18_subject_domain_hierarchy.xml");
        assertThat(idx17).isPositive();
        assertThat(idx18).isGreaterThan(idx17);

        assertThat(migration)
            .contains("onFail=\"MARK_RAN\"")
            .contains("modeling_subject_domain")
            .contains("parent_id")
            .contains("node_type")
            .contains("ANALYSIS_SUBJECT")
            .contains("idx_modeling_subject_domain_parent");
    }

    @Test
    void createsThreeLevelSubjectDomainHierarchyAndDefaultsOmittedNodeType() {
        Map<UUID, StoredSubjectDomain> store = new LinkedHashMap<>();
        when(repository.activeMartExists("default", MART_A)).thenReturn(true);
        when(repository.findByIdempotencyKey(eq("default"), anyString())).thenReturn(Optional.empty());
        when(repository.find(eq("default"), any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(1))));
        when(repository.insert(eq("default"), eq("alice"), any(), any(), anyString())).thenAnswer(inv -> {
            CreateCommand cmd = inv.getArgument(2);
            View v = inv.getArgument(3);
            String reqHash = inv.getArgument(4);
            store.put(
                v.id(),
                new StoredSubjectDomain(
                    v.id(),
                    v.code(),
                    v.name(),
                    v.purpose(),
                    v.martId(),
                    v.parentId(),
                    v.nodeType(),
                    v.status(),
                    v.revision(),
                    v.checksum(),
                    cmd.idempotencyKey(),
                    reqHash,
                    v.createdAt(),
                    v.updatedAt()
                )
            );
            return 1;
        });

        View root = service
            .create(
                "default",
                "alice",
                new CreateCommand("FIN_DOMAIN", "财务主题域", "顶层财务主题域", MART_A, "idem-1", null, "SUBJECT_DOMAIN")
            )
            .subjectDomain();
        View mid = service
            .create(
                "default",
                "alice",
                new CreateCommand("FIN_ORDER_OBJ", "订单业务对象", "财务订单对象", MART_A, "idem-2", root.id(), "BUSINESS_OBJECT")
            )
            .subjectDomain();
        View leaf = service
            .create(
                "default",
                "alice",
                new CreateCommand("FIN_ORDER_KPI", "订单收入分析主题", null, MART_A, "idem-3", mid.id(), null)
            )
            .subjectDomain();

        assertThat(root.nodeType()).isEqualTo(NodeType.SUBJECT_DOMAIN);
        assertThat(root.parentId()).isNull();
        assertThat(mid.nodeType()).isEqualTo(NodeType.BUSINESS_OBJECT);
        assertThat(mid.parentId()).isEqualTo(root.id());
        assertThat(leaf.nodeType()).isEqualTo(NodeType.ANALYSIS_SUBJECT);
        assertThat(leaf.parentId()).isEqualTo(mid.id());

        when(repository.listAll("default", MART_A, null)).thenReturn(List.copyOf(store.values()));
        List<TreeNode> tree = service.tree("default", MART_A);

        assertThat(tree).hasSize(1);
        TreeNode rootNode = tree.getFirst();
        assertThat(rootNode.id()).isEqualTo(root.id());
        assertThat(rootNode.depth()).isZero();
        assertThat(rootNode.nodeType()).isEqualTo(NodeType.SUBJECT_DOMAIN);
        assertThat(rootNode.children()).hasSize(1);

        TreeNode midNode = rootNode.children().getFirst();
        assertThat(midNode.id()).isEqualTo(mid.id());
        assertThat(midNode.depth()).isEqualTo(1);
        assertThat(midNode.parentId()).isEqualTo(root.id());
        assertThat(midNode.nodeType()).isEqualTo(NodeType.BUSINESS_OBJECT);
        assertThat(midNode.children()).hasSize(1);

        TreeNode leafNode = midNode.children().getFirst();
        assertThat(leafNode.id()).isEqualTo(leaf.id());
        assertThat(leafNode.depth()).isEqualTo(2);
        assertThat(leafNode.parentId()).isEqualTo(mid.id());
        assertThat(leafNode.nodeType()).isEqualTo(NodeType.ANALYSIS_SUBJECT);
        assertThat(leafNode.children()).isEmpty();
    }

    @Test
    void rejectsUnknownNodeTypeInContractValidation() {
        List<FieldIssue> createIssues = SubjectDomainContract.validateCreate(
            new CreateCommand("FIN_DOMAIN", "财务主题", null, MART_A, "idem-invalid", null, "INVALID_LAYER")
        );
        assertThat(createIssues).extracting(FieldIssue::code).contains("SUBJECT_DOMAIN_NODE_TYPE_INVALID");

        List<FieldIssue> updateIssues = SubjectDomainContract.validateUpdate(
            new UpdateCommand("财务主题", null, MART_A, null, "BAD_TYPE")
        );
        assertThat(updateIssues).extracting(FieldIssue::code).contains("SUBJECT_DOMAIN_NODE_TYPE_INVALID");
    }

    @Test
    void rejectsMissingParentWithBadRequest() {
        UUID missingParent = UUID.randomUUID();
        when(repository.activeMartExists("default", MART_A)).thenReturn(true);
        when(repository.findByIdempotencyKey("default", "idem-missing")).thenReturn(Optional.empty());
        when(repository.find("default", missingParent)).thenReturn(Optional.empty());

        assertThatThrownBy(() ->
            service.create(
                "default",
                "alice",
                new CreateCommand("CHILD_NODE", "子节点", null, MART_A, "idem-missing", missingParent, "ANALYSIS_SUBJECT")
            )
        ).isInstanceOfSatisfying(ModelSpecException.class, failure -> {
            assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.BAD_REQUEST);
            assertThat(failure.code()).isEqualTo("SUBJECT_DOMAIN_PARENT_NOT_FOUND");
        });
        verify(repository, never()).insert(anyString(), anyString(), any(), any(), anyString());
    }

    @Test
    void rejectsCrossMartParentOnCreateAndUpdateWithBadRequest() {
        StoredSubjectDomain foreignParent = stored(OTHER_MART_NODE_ID, "OTHER_ROOT", "其他集市主题", MART_B, null, NodeType.SUBJECT_DOMAIN);
        when(repository.activeMartExists("default", MART_A)).thenReturn(true);
        when(repository.findByIdempotencyKey("default", "idem-cross")).thenReturn(Optional.empty());
        when(repository.find("default", OTHER_MART_NODE_ID)).thenReturn(Optional.of(foreignParent));

        assertThatThrownBy(() ->
            service.create(
                "default",
                "alice",
                new CreateCommand("LOCAL_CHILD", "本集市子节点", null, MART_A, "idem-cross", OTHER_MART_NODE_ID, "BUSINESS_OBJECT")
            )
        ).isInstanceOfSatisfying(ModelSpecException.class, failure -> {
            assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.BAD_REQUEST);
            assertThat(failure.code()).isEqualTo("SUBJECT_DOMAIN_PARENT_MART_MISMATCH");
        });

        StoredSubjectDomain existing = stored(ROOT_ID, "LOCAL_ROOT", "本集市根", MART_A, null, NodeType.SUBJECT_DOMAIN);
        when(repository.find("default", ROOT_ID)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() ->
            service.update(
                "default",
                "alice",
                ROOT_ID,
                new ExpectedVersion(ROOT_ID, 1, CHECKSUM),
                new UpdateCommand("本集市根", null, MART_A, OTHER_MART_NODE_ID, "SUBJECT_DOMAIN")
            )
        ).isInstanceOfSatisfying(ModelSpecException.class, failure -> {
            assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.BAD_REQUEST);
            assertThat(failure.code()).isEqualTo("SUBJECT_DOMAIN_PARENT_MART_MISMATCH");
        });
        verify(repository, never()).compareAndSet(anyString(), anyString(), any(), any());
    }

    @Test
    void rejectsSelfParentAndMultiHopAncestorCycleWithBadRequest() {
        StoredSubjectDomain root = stored(ROOT_ID, "ROOT_NODE", "根节点", MART_A, null, NodeType.SUBJECT_DOMAIN);
        StoredSubjectDomain mid = stored(MID_ID, "MID_NODE", "中间节点", MART_A, ROOT_ID, NodeType.BUSINESS_OBJECT);
        StoredSubjectDomain leaf = stored(LEAF_ID, "LEAF_NODE", "叶子节点", MART_A, MID_ID, NodeType.ANALYSIS_SUBJECT);

        when(repository.activeMartExists("default", MART_A)).thenReturn(true);
        when(repository.find("default", ROOT_ID)).thenReturn(Optional.of(root));
        when(repository.find("default", MID_ID)).thenReturn(Optional.of(mid));
        when(repository.find("default", LEAF_ID)).thenReturn(Optional.of(leaf));

        // Self-parent: ROOT -> ROOT
        assertThatThrownBy(() ->
            service.update(
                "default",
                "alice",
                ROOT_ID,
                new ExpectedVersion(ROOT_ID, 1, CHECKSUM),
                new UpdateCommand("根节点", null, MART_A, ROOT_ID, "SUBJECT_DOMAIN")
            )
        ).isInstanceOfSatisfying(ModelSpecException.class, failure -> {
            assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.BAD_REQUEST);
            assertThat(failure.code()).isEqualTo("SUBJECT_DOMAIN_SELF_PARENT");
        });

        // Multi-hop cycle: setting ROOT's parent to LEAF (where LEAF -> MID -> ROOT)
        assertThatThrownBy(() ->
            service.update(
                "default",
                "alice",
                ROOT_ID,
                new ExpectedVersion(ROOT_ID, 1, CHECKSUM),
                new UpdateCommand("根节点", null, MART_A, LEAF_ID, "SUBJECT_DOMAIN")
            )
        ).isInstanceOfSatisfying(ModelSpecException.class, failure -> {
            assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.BAD_REQUEST);
            assertThat(failure.code()).isEqualTo("SUBJECT_DOMAIN_PARENT_CYCLE");
        });
        verify(repository, never()).compareAndSet(anyString(), anyString(), any(), any());
    }

    @Test
    void retireRejectsActiveChildrenWithConflictAndAllowsRetiredChildrenOnly() {
        StoredSubjectDomain parent = stored(ROOT_ID, "ROOT_NODE", "父主题域", MART_A, null, NodeType.SUBJECT_DOMAIN, Status.CURRENT);
        when(repository.find("default", ROOT_ID)).thenReturn(Optional.of(parent));
        when(repository.hasActiveChildren("default", ROOT_ID)).thenReturn(true);

        assertThatThrownBy(() ->
            service.retire("default", "alice", ROOT_ID, new ExpectedVersion(ROOT_ID, 1, CHECKSUM))
        ).isInstanceOfSatisfying(ModelSpecException.class, failure -> {
            assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.CONFLICT);
            assertThat(failure.code()).isEqualTo("SUBJECT_DOMAIN_HAS_ACTIVE_CHILDREN");
        });
        verify(repository, never()).compareAndSet(anyString(), anyString(), any(), any());

        // When only RETIRED children exist (hasActiveChildren == false), retire succeeds
        when(repository.hasActiveChildren("default", ROOT_ID)).thenReturn(false);
        when(repository.compareAndSet(eq("default"), eq("alice"), any(), any())).thenReturn(1);
        View retired = service.retire("default", "alice", ROOT_ID, new ExpectedVersion(ROOT_ID, 1, CHECKSUM));
        assertThat(retired.status()).isEqualTo(Status.RETIRED);
    }

    @Test
    void rejectsAttachingToRetiredParentOnCreateAndUpdate() {
        StoredSubjectDomain retiredParent = stored(
            ROOT_ID,
            "RETIRED_ROOT",
            "已退役父主题",
            MART_A,
            null,
            NodeType.SUBJECT_DOMAIN,
            Status.RETIRED
        );
        when(repository.activeMartExists("default", MART_A)).thenReturn(true);
        when(repository.findByIdempotencyKey("default", "idem-retired-parent")).thenReturn(Optional.empty());
        when(repository.find("default", ROOT_ID)).thenReturn(Optional.of(retiredParent));

        assertThatThrownBy(() ->
            service.create(
                "default",
                "alice",
                new CreateCommand("CHILD_UNDER_RET", "挂接退役父节点", null, MART_A, "idem-retired-parent", ROOT_ID, "BUSINESS_OBJECT")
            )
        ).isInstanceOfSatisfying(ModelSpecException.class, failure -> {
            assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.CONFLICT);
            assertThat(failure.code()).isEqualTo("SUBJECT_DOMAIN_PARENT_RETIRED");
        });
        verify(repository, never()).insert(anyString(), anyString(), any(), any(), anyString());

        StoredSubjectDomain activeChild = stored(MID_ID, "ACTIVE_CHILD", "活跃子节点", MART_A, null, NodeType.BUSINESS_OBJECT, Status.CURRENT);
        when(repository.find("default", MID_ID)).thenReturn(Optional.of(activeChild));

        assertThatThrownBy(() ->
            service.update(
                "default",
                "alice",
                MID_ID,
                new ExpectedVersion(MID_ID, 1, CHECKSUM),
                new UpdateCommand("活跃子节点", null, MART_A, ROOT_ID, "BUSINESS_OBJECT")
            )
        ).isInstanceOfSatisfying(ModelSpecException.class, failure -> {
            assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.CONFLICT);
            assertThat(failure.code()).isEqualTo("SUBJECT_DOMAIN_PARENT_RETIRED");
        });
        verify(repository, never()).compareAndSet(anyString(), anyString(), any(), any());
    }

    @Test
    void treeReturnsMoreThan100NodesWithoutTruncation() {
        List<StoredSubjectDomain> rows = new java.util.ArrayList<>();
        StoredSubjectDomain root = stored(ROOT_ID, "ROOT_OVER_100", "根主题域", MART_A, null, NodeType.SUBJECT_DOMAIN, Status.CURRENT);
        rows.add(root);
        for (int i = 1; i <= 120; i++) {
            UUID childId = UUID.nameUUIDFromBytes(("child-" + i).getBytes(StandardCharsets.UTF_8));
            rows.add(stored(childId, "CHILD_" + i, "子主题" + i, MART_A, ROOT_ID, NodeType.ANALYSIS_SUBJECT, Status.CURRENT));
        }
        when(repository.listAll("default", null, null)).thenReturn(rows);

        List<TreeNode> tree = service.tree("default", null);

        assertThat(tree).hasSize(1);
        assertThat(tree.getFirst().children()).hasSize(120);
    }

    @Test
    void rejectsMovingParentWithChildrenToAnotherMart() {
        StoredSubjectDomain root = stored(ROOT_ID, "ROOT_NODE", "根节点", MART_A, null, NodeType.SUBJECT_DOMAIN);
        when(repository.activeMartExists("default", MART_B)).thenReturn(true);
        when(repository.find("default", ROOT_ID)).thenReturn(Optional.of(root));
        when(repository.hasChildren("default", ROOT_ID)).thenReturn(true);

        assertThatThrownBy(() ->
            service.update(
                "default",
                "alice",
                ROOT_ID,
                new ExpectedVersion(ROOT_ID, 1, CHECKSUM),
                new UpdateCommand("根节点", null, MART_B, null, "SUBJECT_DOMAIN")
            )
        ).isInstanceOfSatisfying(ModelSpecException.class, failure -> {
            assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.BAD_REQUEST);
            assertThat(failure.code()).isEqualTo("SUBJECT_DOMAIN_MART_CHANGE_WITH_CHILDREN");
        });
    }

    @Test
    void buildTreePromotesOrphanNodesAndHandlesPersistedCyclesSafely() {
        UUID missingParent = UUID.randomUUID();
        View orphan = new View(LEAF_ID, "ORPHAN", "孤立分析主题", null, MART_A, missingParent, NodeType.ANALYSIS_SUBJECT, Status.CURRENT, 1, CHECKSUM, NOW, NOW);
        View cycleA = new View(ROOT_ID, "CYCLE_A", "环A", null, MART_A, MID_ID, NodeType.SUBJECT_DOMAIN, Status.CURRENT, 1, CHECKSUM, NOW, NOW);
        View cycleB = new View(MID_ID, "CYCLE_B", "环B", null, MART_A, ROOT_ID, NodeType.BUSINESS_OBJECT, Status.CURRENT, 1, CHECKSUM, NOW, NOW);

        List<TreeNode> forest = SubjectDomainApplicationService.buildTree(List.of(orphan, cycleA, cycleB));

        assertThat(forest).hasSize(2);
        assertThat(forest.getFirst().id()).isEqualTo(LEAF_ID);
        assertThat(forest.getFirst().depth()).isZero();
        assertThat(forest.get(1).id()).isEqualTo(ROOT_ID);
        assertThat(forest.get(1).depth()).isZero();
        assertThat(forest.get(1).children()).hasSize(1);
        assertThat(forest.get(1).children().getFirst().id()).isEqualTo(MID_ID);
        assertThat(forest.get(1).children().getFirst().depth()).isEqualTo(1);
        assertThat(forest.get(1).children().getFirst().children()).isEmpty();
    }

    @Test
    void jacksonDeserializesLegacyAndHierarchicalCommandsCleanly() throws Exception {
        CreateCommand legacy = objectMapper.readValue(
            """
            {"code":"LEGACY_SUBJ","name":"旧版主题","martId":"%s","idempotencyKey":"k-1"}
            """.formatted(MART_A),
            CreateCommand.class
        );
        assertThat(legacy.parentId()).isNull();
        assertThat(legacy.nodeType()).isNull();
        assertThat(NodeType.parse(legacy.nodeType())).isEqualTo(NodeType.ANALYSIS_SUBJECT);

        CreateCommand hierarchical = objectMapper.readValue(
            """
            {"code":"NEW_OBJ","name":"业务对象","martId":"%s","idempotencyKey":"k-2","parentId":"%s","nodeType":"BUSINESS_OBJECT"}
            """.formatted(MART_A, ROOT_ID),
            CreateCommand.class
        );
        assertThat(hierarchical.parentId()).isEqualTo(ROOT_ID);
        assertThat(hierarchical.nodeType()).isEqualTo("BUSINESS_OBJECT");
    }

    @Test
    void restTreeEndpointReturnsNestedNodesAndMapsHierarchyViolationToHttp400() throws Exception {
        WarehousePlanActorProvider actorProvider = mock(WarehousePlanActorProvider.class);
        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActorProvider.WarehousePlanActor("alice", "dept"));
        SubjectDomainResource resource = new SubjectDomainResource(service, actorProvider, "default");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(resource).build();

        StoredSubjectDomain root = stored(ROOT_ID, "FIN_DOMAIN", "财务主题域", MART_A, null, NodeType.SUBJECT_DOMAIN);
        StoredSubjectDomain child = stored(MID_ID, "ORDER_OBJ", "订单对象", MART_A, ROOT_ID, NodeType.BUSINESS_OBJECT);
        when(repository.listAll("default", MART_A, null)).thenReturn(List.of(root, child));

        mvc
            .perform(MockMvcRequestBuilders.get("/api/modeling/subject-domains/tree").param("martId", MART_A.toString()))
            .andExpect(MockMvcResultMatchers.status().isOk())
            .andExpect(MockMvcResultMatchers.jsonPath("$.data[0].id").value(ROOT_ID.toString()))
            .andExpect(MockMvcResultMatchers.jsonPath("$.data[0].depth").value(0))
            .andExpect(MockMvcResultMatchers.jsonPath("$.data[0].nodeType").value("SUBJECT_DOMAIN"))
            .andExpect(MockMvcResultMatchers.jsonPath("$.data[0].children[0].id").value(MID_ID.toString()))
            .andExpect(MockMvcResultMatchers.jsonPath("$.data[0].children[0].parentId").value(ROOT_ID.toString()))
            .andExpect(MockMvcResultMatchers.jsonPath("$.data[0].children[0].depth").value(1))
            .andExpect(MockMvcResultMatchers.jsonPath("$.data[0].children[0].nodeType").value("BUSINESS_OBJECT"));

        when(repository.activeMartExists("default", MART_A)).thenReturn(true);
        when(repository.find("default", ROOT_ID)).thenReturn(Optional.of(root));
        mvc
            .perform(
                MockMvcRequestBuilders
                    .put("/api/modeling/subject-domains/" + ROOT_ID)
                    .header("If-Match", "\"subject-domain:" + ROOT_ID + ":1:" + CHECKSUM + "\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"财务主题域","martId":"%s","parentId":"%s","nodeType":"SUBJECT_DOMAIN"}
                        """.formatted(MART_A, ROOT_ID))
            )
            .andExpect(MockMvcResultMatchers.status().isBadRequest())
            .andExpect(MockMvcResultMatchers.jsonPath("$.code").value("SUBJECT_DOMAIN_SELF_PARENT"));
    }

    @Test
    void sourceFenceProvidesStructuredIngestionGuidanceForExternalDatasource() {
        UUID targetSource = UUID.fromString("a0000000-0000-0000-0000-000000000001");
        UUID externalSource = UUID.fromString("a0000000-0000-0000-0000-000000000002");
        UUID bindingId = UUID.fromString("d7ef4713-4743-4614-966d-4f780ab0921d");

        DbtConfigService dbtConfig = mock(DbtConfigService.class);
        when(dbtConfig.loadRuntimeConfig()).thenReturn(
            new DbtConfigService.DbtWorkspaceConfig(
                true,
                "/opt/dts/dbt",
                "/opt/dts/dbt-profiles",
                "dts",
                "dev",
                targetSource,
                "biadmin",
                "public",
                Map.of()
            )
        );
        ModelExecutionTargetSourceFence fence = new ModelExecutionTargetSourceFence(dbtConfig);

        ModelExecutionTargetSourceFence.SuggestedIngestionAction action = fence.buildSuggestedIngestionAction(
            externalSource,
            "erp_ods",
            "sales_orders"
        );
        assertThat(action.actionType()).isEqualTo(ModelExecutionTargetSourceFence.REMEDIATION_ACTION_INGEST);
        assertThat(action.sourceDataSourceId()).isEqualTo(externalSource);
        assertThat(action.schemaName()).isEqualTo("erp_ods");
        assertThat(action.tableName()).isEqualTo("sales_orders");
        assertThat(action.targetDataSourceId()).isEqualTo(targetSource);
        assertThat(action.recommendedRoute())
            .isEqualTo("/foundation/data-sources/access?prefillSourceId=" + externalSource + "&prefillTable=erp_ods.sales_orders");

        assertThatThrownBy(() -> fence.requireInsideTarget(bindingId, externalSource, "erp_ods", "sales_orders"))
            .isInstanceOfSatisfying(ModelSpecException.class, failure -> {
                assertThat(failure.code()).isEqualTo(ModelExecutionTargetSourceFence.OUTSIDE_TARGET);
                assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.UNPROCESSABLE);
                assertThat(failure.details()).isInstanceOf(Map.class);
                @SuppressWarnings("unchecked")
                Map<String, Object> details = (Map<String, Object>) failure.details();
                assertThat(details)
                    .containsEntry("sourceBindingId", bindingId.toString())
                    .containsEntry("dataSourceId", externalSource.toString())
                    .containsEntry("sourceDataSourceId", externalSource.toString())
                    .containsEntry("targetDataSourceId", targetSource.toString())
                    .containsEntry("schemaName", "erp_ods")
                    .containsEntry("tableName", "sales_orders")
                    .containsEntry(
                        "recommendedRoute",
                        "/foundation/data-sources/access?prefillSourceId=" + externalSource + "&prefillTable=erp_ods.sales_orders"
                    );
                assertThat(details.get("suggestedIngestionAction")).isInstanceOf(Map.class);
                @SuppressWarnings("unchecked")
                Map<String, Object> nested = (Map<String, Object>) details.get("suggestedIngestionAction");
                assertThat(nested)
                    .containsEntry("actionType", "INGEST_TO_EXECUTION_TARGET")
                    .containsEntry("sourceDataSourceId", externalSource.toString())
                    .containsEntry("targetDataSourceId", targetSource.toString())
                    .containsEntry("schemaName", "erp_ods")
                    .containsEntry("tableName", "sales_orders")
                    .containsEntry(
                        "recommendedRoute",
                        "/foundation/data-sources/access?prefillSourceId=" + externalSource + "&prefillTable=erp_ods.sales_orders"
                    );
            });

        assertThatThrownBy(() -> fence.requireInsideTarget(bindingId, externalSource, "erp_ods.sales_orders"))
            .isInstanceOfSatisfying(ModelSpecException.class, failure -> {
                @SuppressWarnings("unchecked")
                Map<String, Object> details = (Map<String, Object>) failure.details();
                assertThat(details)
                    .containsEntry("schemaName", "erp_ods")
                    .containsEntry("tableName", "sales_orders")
                    .containsEntry(
                        "recommendedRoute",
                        "/foundation/data-sources/access?prefillSourceId=" + externalSource + "&prefillTable=erp_ods.sales_orders"
                    );
            });
    }

    private static StoredSubjectDomain stored(
        UUID id,
        String code,
        String name,
        UUID martId,
        UUID parentId,
        NodeType nodeType
    ) {
        return stored(id, code, name, martId, parentId, nodeType, Status.DRAFT);
    }

    private static StoredSubjectDomain stored(
        UUID id,
        String code,
        String name,
        UUID martId,
        UUID parentId,
        NodeType nodeType,
        Status status
    ) {
        return new StoredSubjectDomain(
            id,
            code,
            name,
            null,
            martId,
            parentId,
            nodeType,
            status,
            1,
            CHECKSUM,
            "idem-" + code,
            "hash-" + code,
            NOW,
            NOW
        );
    }

    private static String resource(String path) throws Exception {
        try (var input = SubjectDomainHierarchyTest.class.getResourceAsStream("/" + path)) {
            assertThat(input).as("resource %s", path).isNotNull();
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}

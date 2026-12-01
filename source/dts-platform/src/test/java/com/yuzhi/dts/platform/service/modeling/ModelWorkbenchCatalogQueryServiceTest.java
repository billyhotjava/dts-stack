package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelWorkbenchCatalogRepository;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.CatalogPage;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.CatalogQuery;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class ModelWorkbenchCatalogQueryServiceTest {

    @Mock
    private ModelWorkbenchCatalogRepository repository;

    @Mock
    private ModelSpecDomainReadAccessPort domainReadAccess;

    @Mock
    private ModelSpecPlanWriteAccessPort plans;

    private ModelWorkbenchCatalogQueryService service;

    @BeforeEach
    void setUp() {
        service = new ModelWorkbenchCatalogQueryService(repository, domainReadAccess);
        ReflectionTestUtils.setField(service, "plans", plans);
    }

    @Test
    void normalizesFiltersAndDelegatesOneVisibleDomainWindow() {
        UUID planId = UUID.randomUUID();
        UUID domainId = UUID.randomUUID();
        when(plans.canReadPlan("default", planId)).thenReturn(true);
        when(domainReadAccess.visibleDomainIds()).thenReturn(Set.of(domainId));
        CatalogPage expected = new CatalogPage(List.of(), 0, 1, 10, 0);
        when(repository.page(eq("default"), eq(Set.of(domainId)), org.mockito.ArgumentMatchers.any())).thenReturn(expected);

        CatalogPage result = service.query(
            "default",
            new CatalogQuery(1, 10, "  Date  ", planId, domainId, "dimension", Layer.DWD, null)
        );

        assertThat(result).isSameAs(expected);
        ArgumentCaptor<CatalogQuery> query = ArgumentCaptor.forClass(CatalogQuery.class);
        verify(repository).page(eq("default"), eq(Set.of(domainId)), query.capture());
        assertThat(query.getValue()).isEqualTo(
            new CatalogQuery(1, 10, "Date", planId, domainId, "DIMENSION", Layer.DWD, null)
        );
    }

    @Test
    void filtersComputedProgressBeforeCountingAndPagingAcrossCatalogWindows() {
        UUID domain=UUID.randomUUID();
        when(domainReadAccess.visibleDomainIds()).thenReturn(Set.of(domain));
        var delivery=org.mockito.Mockito.mock(ModelDeliveryStatusQueryService.class);
        var progress=org.mockito.Mockito.mock(ModelCurrentProgressQueryService.class);
        var actors=org.mockito.Mockito.mock(com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.class);
        ReflectionTestUtils.setField(service,"delivery",delivery);
        ReflectionTestUtils.setField(service,"progress",progress);
        ReflectionTestUtils.setField(service,"actors",actors);
        var entries=new java.util.ArrayList<ModelWorkbenchCatalogContract.CatalogEntry>();
        for(int i=0;i<101;i++) entries.add(new ModelWorkbenchCatalogContract.CatalogEntry(
            ModelWorkbenchCatalogContract.EntryKind.MODEL_SPEC,UUID.randomUUID(),"model"+i,"code",null,domain,"SOURCE","ODS","PUBLISHED",1));
        when(repository.page(eq("default"),eq(Set.of(domain)),org.mockito.ArgumentMatchers.any())).thenAnswer(call->{
            CatalogQuery query=call.getArgument(2);
            assertThat(query.status()).isNull();
            assertThat(query.size()).isEqualTo(50);
            int start = query.page() * query.size();
            return new CatalogPage(entries.subList(start, Math.min(start + query.size(), entries.size())),
                entries.size(), query.page(), query.size(), 3);
        });
        when(delivery.workbenchSummaries(eq("default"),org.mockito.ArgumentMatchers.isNull(),org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.isNull())).thenAnswer(call->{
            List<UUID> ids=call.getArgument(2);
            assertThat(ids.size()).isLessThanOrEqualTo(50);
            return ids.stream().map(id->new ModelDeliveryStatusQueryService.WorkbenchSummaryView(id,1,"hash","OK",null,null,"OK",null,List.of())).toList();
        });
        when(progress.current(eq("default"),org.mockito.ArgumentMatchers.isNull(),org.mockito.ArgumentMatchers.anyList())).thenAnswer(call->{
            List<ModelCurrentProgressQueryService.Request> requests=call.getArgument(2);
            var states=new java.util.HashMap<UUID,ModelCurrentProgress>();
            for(var request:requests) states.put(request.modelSpecId(),new ModelCurrentProgress(
                entries.getFirst().id().equals(request.modelSpecId())||entries.getLast().id().equals(request.modelSpecId())
                    ? ModelCurrentProgress.State.READY : ModelCurrentProgress.State.NOT_READY,"CODE","message",null,null,List.of(),null));
            return states;
        });
        var result=service.query("default",new CatalogQuery(1,1,null,null,null,null,null,"ready"));
        assertThat(result.totalElements()).isEqualTo(2);
        assertThat(result.totalPages()).isEqualTo(2);
        assertThat(result.content()).containsExactly(entries.getLast());
        assertThat(result.matchingModelIds()).containsExactly(entries.getFirst().id(), entries.getLast().id());
        org.mockito.Mockito.verify(progress,org.mockito.Mockito.times(3)).current(eq("default"),org.mockito.ArgumentMatchers.isNull(),org.mockito.ArgumentMatchers.anyList());
    }

    @Test
    void rejectsDefinitionStatusAsAUserFacingProgressFilter() {
        assertThatThrownBy(()->service.query("default",new CatalogQuery(0,10,null,null,null,null,null,"DRAFT")))
            .isInstanceOf(ModelSpecException.class);
        org.mockito.Mockito.verifyNoInteractions(repository);
    }

    @Test
    void rejectsAnUnboundedPageBeforeQueryingTheRepository() {
        assertThatThrownBy(() -> service.query("default", new CatalogQuery(0, 101, null, null, null, null, null, null)))
            .isInstanceOf(ModelSpecException.class)
            .extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_WORKBENCH_PAGE_WINDOW_INVALID");

        verify(repository, never()).page(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void returnsAnEmptyPageWhenTheRequestedDomainIsNotVisible() {
        UUID requestedDomain = UUID.randomUUID();
        when(domainReadAccess.visibleDomainIds()).thenReturn(Set.of(UUID.randomUUID()));

        CatalogPage result = service.query(
            "default",
            new CatalogQuery(2, 10, null, null, requestedDomain, null, null, null)
        );

        assertThat(result).isEqualTo(new CatalogPage(List.of(), 0, 2, 10, 0));
        verify(repository, never()).page(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void sortsEntriesByUpdatedAtDescendingAndAscendingAndByName() {
        UUID domainId = UUID.randomUUID();
        when(domainReadAccess.visibleDomainIds()).thenReturn(Set.of(domainId));
        var older = new ModelWorkbenchCatalogContract.CatalogEntry(
            ModelWorkbenchCatalogContract.EntryKind.MODEL_SPEC,
            UUID.randomUUID(),
            "Alpha模型",
            "dwd_alpha",
            null,
            domainId,
            "FACT",
            "DWD",
            "DRAFT",
            1,
            java.time.Instant.parse("2026-11-10T08:00:00Z")
        );
        var newer = new ModelWorkbenchCatalogContract.CatalogEntry(
            ModelWorkbenchCatalogContract.EntryKind.MODEL_SPEC,
            UUID.randomUUID(),
            "Beta模型",
            "dwd_beta",
            null,
            domainId,
            "FACT",
            "DWD",
            "PUBLISHED",
            2,
            java.time.Instant.parse("2026-11-20T08:00:00Z")
        );
        var missingTimestamp = new ModelWorkbenchCatalogContract.CatalogEntry(
            ModelWorkbenchCatalogContract.EntryKind.MODEL_SPEC,
            UUID.randomUUID(),
            "Gamma模型",
            "dwd_gamma",
            null,
            domainId,
            "FACT",
            "DWD",
            "DRAFT",
            1,
            null
        );
        when(repository.page(eq("default"), eq(Set.of(domainId)), org.mockito.ArgumentMatchers.any()))
            .thenReturn(new CatalogPage(List.of(older, missingTimestamp, newer), 3, 0, 10, 1));

        CatalogPage desc = service.query(
            "default",
            new CatalogQuery(0, 10, null, null, null, null, null, null, "updatedAt,desc")
        );
        assertThat(desc.content()).containsExactly(newer, older, missingTimestamp);

        CatalogPage asc = service.query(
            "default",
            new CatalogQuery(0, 10, null, null, null, null, null, null, "lastModifiedAt,asc")
        );
        assertThat(asc.content()).containsExactly(older, newer, missingTimestamp);

        CatalogPage nameDesc = service.query(
            "default",
            new CatalogQuery(0, 10, null, null, null, null, null, null, "name,desc")
        );
        assertThat(nameDesc.content()).containsExactly(missingTimestamp, newer, older);
    }

    @Test
    void defaultsSqlOrderByToUpdatedAtDescAndRejectsUnsupportedSortValues() {
        assertThat(ModelWorkbenchCatalogQueryService.orderByClause(null)).contains("updated_at desc nulls last");
        assertThat(ModelWorkbenchCatalogQueryService.orderByClause("updatedAt,desc")).contains("updated_at desc nulls last");
        assertThat(ModelWorkbenchCatalogQueryService.orderByClause("updatedAt,asc")).contains("updated_at asc nulls last");
        assertThat(ModelWorkbenchCatalogQueryService.orderByClause("name,asc")).contains("lower(name) asc");
        assertThat(ModelWorkbenchCatalogQueryService.orderByClause("name,desc")).contains("lower(name) desc");

        assertThatThrownBy(() ->
            service.query("default", new CatalogQuery(0, 10, null, null, null, null, null, null, "drop table;"))
        )
            .isInstanceOf(ModelSpecException.class)
            .extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_WORKBENCH_SORT_INVALID");
    }
}

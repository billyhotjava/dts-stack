package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.catalog.CatalogAssetDirectoryReadAdapter.AssetRelationship;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetDirectoryReadAdapter.OwnerQueryFilter;
import com.yuzhi.dts.platform.service.catalog.dto.AssetRef;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;

class CatalogAssetDirectoryReadAdapterTest {

    @SuppressWarnings({ "rawtypes", "unchecked" })
    @Test
    void excludesDisabledScreensFromTheAssetDirectory() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());
        CatalogAssetDirectoryReadAdapter adapter = new CatalogAssetDirectoryReadAdapter(jdbcTemplate);

        adapter.load(Set.of(CatalogAssetType.SCREEN));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).query(sql.capture(), any(RowMapper.class), any(Object[].class));
        assertThat(sql.getValue()).contains("and enabled = true");
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    @Test
    void listsOnlyPublishedOrServedModelsSoNeverPublishedDraftsAreNotCatalogAssets() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());
        CatalogAssetDirectoryReadAdapter adapter = new CatalogAssetDirectoryReadAdapter(jdbcTemplate);

        adapter.load(Set.of(CatalogAssetType.SEMANTIC_MODEL));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).query(sql.capture(), any(RowMapper.class), any(Object[].class));
        assertThat(sql.getValue())
            .contains("from modeling_model_spec m")
            .contains("= 'PUBLISHED'")
            .contains("from modeling_catalog_model_serving_projection p")
            .contains("p.tenant_id = m.tenant_id and p.model_spec_id = m.id");
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    @Test
    void boundsOwnerQueriesWithOneOverflowSentinelAcrossTheRequestedFamilies() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(anyString(), any(RowMapper.class))).thenReturn(List.of());
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());
        CatalogAssetDirectoryReadAdapter adapter = new CatalogAssetDirectoryReadAdapter(jdbcTemplate);

        adapter.load(
            Set.of(
                CatalogAssetType.SEMANTIC_MODEL,
                CatalogAssetType.GOV_INDICATOR,
                CatalogAssetType.BI_DATASET,
                CatalogAssetType.SCREEN,
                CatalogAssetType.DATA_PRODUCT,
                CatalogAssetType.API_SERVICE
            )
        );

        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate, times(6)).query(anyString(), any(RowMapper.class), arguments.capture());
        assertThat(arguments.getAllValues()).allSatisfy(values -> assertThat(values).containsExactly(5_001));
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    @Test
    void pushesKeywordDomainGovernanceQualityAndLimitOffsetIntoParameterizedSql() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(42L);
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());
        CatalogAssetDirectoryReadAdapter adapter = new CatalogAssetDirectoryReadAdapter(jdbcTemplate);
        UUID domainId = UUID.fromString("30000000-0000-0000-0000-000000000001");
        OwnerQueryFilter filter = new OwnerQueryFilter(
            "rev_100%!x",
            domainId,
            false,
            "INTERNAL",
            null,
            "DWS",
            "D01",
            "GOVERNED",
            "PASSED",
            false,
            false,
            Set.of(),
            null,
            Set.of(),
            null,
            List.of()
        );

        long total = adapter.count(CatalogAssetType.GOV_INDICATOR, filter);
        adapter.loadPage(CatalogAssetType.GOV_INDICATOR, filter, 40L, 20);

        assertThat(total).isEqualTo(42L);

        ArgumentCaptor<String> countSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> countParams = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).queryForObject(countSql.capture(), eq(Long.class), countParams.capture());
        assertThat(countSql.getValue())
            .contains("select count(*) from gov_indicator_definition where")
            .contains("lower(coalesce(name, '')) like ? escape '!'")
            .contains("data_domain_id = ?")
            .contains("when 'DATA_INTERNAL' then 'INTERNAL'")
            .contains("upper(btrim(coalesce(source_layer, ''))) = ?")
            .contains("upper(btrim(coalesce(owner_dept, ''))) = ?")
            .contains("in ('PUBLISHED', 'CURRENT', 'ONLINE', 'ACTIVE')")
            .contains("in ('PASSED', 'SUCCESS')");
        assertThat(countParams.getValue())
            .contains("%rev!_100!%!!x%", domainId, "INTERNAL", "DWS", "D01");

        ArgumentCaptor<String> pageSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> pageParams = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(pageSql.capture(), any(RowMapper.class), pageParams.capture());
        assertThat(pageSql.getValue())
            .contains("order by last_modified_date desc nulls last, lower(name) asc nulls last, name asc nulls last")
            .contains("limit ? offset ?");
        Object[] args = pageParams.getValue();
        assertThat(args[args.length - 2]).isEqualTo(20);
        assertThat(args[args.length - 1]).isEqualTo(40L);
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    @Test
    void pushesVisibilityClassificationAndDepartmentScopeToSqlAndShortCircuitsUnclassifiedFamilies() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(7L);
        CatalogAssetDirectoryReadAdapter adapter = new CatalogAssetDirectoryReadAdapter(jdbcTemplate);
        OwnerQueryFilter restrictedFilter = new OwnerQueryFilter(
            null,
            null,
            false,
            null,
            null,
            null,
            null,
            null,
            null,
            true,
            true,
            Set.of("SECRET", "DATA_SECRET", "CONFIDENTIAL", "DATA_CONFIDENTIAL"),
            "D02",
            Set.of("1000", "ROOT"),
            null,
            List.of()
        );

        assertThat(adapter.count(CatalogAssetType.SEMANTIC_MODEL, restrictedFilter)).isZero();
        assertThat(adapter.loadPage(CatalogAssetType.BI_DATASET, restrictedFilter, 20)).isEmpty();
        verify(jdbcTemplate, never()).queryForObject(anyString(), eq(Long.class), any(Object[].class));
        verify(jdbcTemplate, never()).query(anyString(), any(RowMapper.class), any(Object[].class));

        long screenTotal = adapter.count(CatalogAssetType.SCREEN, restrictedFilter);
        assertThat(screenTotal).isEqualTo(7L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> params = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).queryForObject(sql.capture(), eq(Long.class), params.capture());
        assertThat(sql.getValue())
            .contains("classification is not null and btrim(classification) <> ''")
            .contains("not in (?, ?, ?, ?)")
            .contains("regexp_split_to_table(translate(coalesce(dept_codes, '')")
            .contains("as dept_split(dept_tok)");
        assertThat(params.getValue())
            .contains("CONFIDENTIAL", "DATA_CONFIDENTIAL", "DATA_SECRET", "SECRET", "02", "1000", "ROOT");
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    @Test
    void pushesResolvedTagAssetKeysIntoIndexedInClauseAndFallsBackToExistsSubqueryWhenLarge() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(2L);
        CatalogAssetDirectoryReadAdapter adapter = new CatalogAssetDirectoryReadAdapter(jdbcTemplate);
        UUID modelId1 = UUID.fromString("10000000-0000-0000-0000-000000000001");
        UUID modelId2 = UUID.fromString("10000000-0000-0000-0000-000000000002");
        UUID tagId = UUID.fromString("90000000-0000-0000-0000-000000000001");

        // Empty resolved tag keys short-circuits without hitting the database
        OwnerQueryFilter emptyTagFilter = OwnerQueryFilter.empty().withTagFilter(Set.of(), List.of(tagId));
        assertThat(adapter.count(CatalogAssetType.SEMANTIC_MODEL, emptyTagFilter)).isZero();
        verify(jdbcTemplate, never()).queryForObject(anyString(), eq(Long.class), any(Object[].class));

        // Pre-resolved UUID keys push directly into indexed m.id in (?, ?)
        OwnerQueryFilter inClauseFilter = OwnerQueryFilter.empty().withTagFilter(
            Set.of(CatalogAssetKey.semanticModel(modelId1.toString()), CatalogAssetKey.semanticModel(modelId2.toString())),
            List.of(tagId)
        );
        assertThat(adapter.count(CatalogAssetType.SEMANTIC_MODEL, inClauseFilter)).isEqualTo(2L);

        // Large tag fallback (tagAssetKeys == null, tagIds non-empty) pushes EXISTS subquery
        OwnerQueryFilter existsFallbackFilter = OwnerQueryFilter.empty().withTagFilter(null, List.of(tagId));
        assertThat(adapter.count(CatalogAssetType.API_SERVICE, existsFallbackFilter)).isEqualTo(2L);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> paramsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate, times(2)).queryForObject(sqlCaptor.capture(), eq(Long.class), paramsCaptor.capture());

        assertThat(sqlCaptor.getAllValues().get(0)).contains("m.id in (?, ?)");
        assertThat(paramsCaptor.getAllValues().get(0)).containsExactly(modelId1, modelId2);

        assertThat(sqlCaptor.getAllValues().get(1))
            .contains("exists (select 1 from catalog_asset_tag t")
            .contains("having count(distinct t.tag_id) = ?)");
        assertThat(paramsCaptor.getAllValues().get(1)).containsExactly("API_SERVICE", tagId, 1L);
    }

    @Test
    void findTaggedAssetKeysSignalsFallbackWhenMatchesExceedInClauseThreshold() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        CatalogAssetDirectoryReadAdapter adapter = new CatalogAssetDirectoryReadAdapter(jdbcTemplate);
        UUID tagId = UUID.randomUUID();
        List<String> overflowKeys = IntStream
            .rangeClosed(0, CatalogAssetDirectoryReadAdapter.MAX_TAG_KEY_IN_CLAUSE)
            .mapToObj(i -> "semantic-model:" + i)
            .toList();
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), any(Object[].class))).thenReturn(overflowKeys);

        Optional<Set<String>> result = adapter.findTaggedAssetKeys(CatalogAssetType.SEMANTIC_MODEL, List.of(tagId));

        assertThat(result).isEmpty();
    }

    @Test
    void resolvesMaterializedDatasetThroughTheServingPhysicalAssetObservation() throws Exception {
        UUID modelId = UUID.fromString("10000000-0000-0000-0000-000000000001");
        UUID datasetId = UUID.fromString("20000000-0000-0000-0000-000000000001");
        String modelKey = CatalogAssetKey.semanticModel(modelId.toString());
        String datasetKey = "source:unknown/schema:dwd/table:project_fact";
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (!sql.contains("modeling_catalog_model_serving_projection")) {
                return null;
            }
            ResultSet row = mock(ResultSet.class);
            when(row.getString("model_spec_id")).thenReturn(modelId.toString());
            when(row.getString("dataset_asset_key")).thenReturn(datasetKey);
            when(row.getString("model_name")).thenReturn("项目事实模型");
            when(row.getString("dataset_name")).thenReturn("项目事实表");
            when(row.getString("dataset_id")).thenReturn(datasetId.toString());
            RowCallbackHandler callback = invocation.getArgument(1);
            callback.processRow(row);
            callback.processRow(row);
            return null;
        })
            .when(jdbcTemplate)
            .query(anyString(), any(RowCallbackHandler.class));
        CatalogAssetDirectoryReadAdapter adapter = new CatalogAssetDirectoryReadAdapter(jdbcTemplate);

        Map<AssetRef, List<AssetRelationship>> relationships = adapter.loadRelationships(
            List.of(new AssetRef(CatalogAssetType.SEMANTIC_MODEL.name(), modelKey))
        );

        assertThat(relationships.get(new AssetRef(CatalogAssetType.SEMANTIC_MODEL.name(), modelKey)))
            .singleElement()
            .satisfies(relation -> {
                assertThat(relation.relationType()).isEqualTo("MATERIALIZES_TO");
                assertThat(relation.assetType()).isEqualTo(CatalogAssetType.DATASET.name());
                assertThat(relation.assetKey()).isEqualTo(datasetKey);
                assertThat(relation.displayName()).isEqualTo("项目事实表");
                assertThat(relation.detailRoute()).isEqualTo("/catalog/datasets/" + datasetId);
            });

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(2)).query(sqlCaptor.capture(), any(RowCallbackHandler.class));
        String materializationSql = sqlCaptor
            .getAllValues()
            .stream()
            .filter(sql -> sql.contains("modeling_catalog_model_serving_projection"))
            .findFirst()
            .orElseThrow();
        assertThat(materializationSql)
            .contains("join catalog_asset_semantic_projection")
            .contains("serving_ref ->> 'physicalAssetId'")
            .doesNotContain("upper(coalesce(p.catalog_asset_type, '')) = 'DATASET'");
    }
}

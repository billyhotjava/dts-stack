package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogConsumerClassificationService.SubjectRef;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ConsumerSqlSourceResolverTest {

    private static final UUID SOURCE = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private static final String NODE_KEY = "source:" + SOURCE + "/schema:public/table:biz_dwd_project_node_v2";

    private CatalogDatasetRepository repository;
    private ConsumerSqlSourceResolver resolver;

    @BeforeEach
    void setUp() {
        repository = mock(CatalogDatasetRepository.class);
        resolver = new ConsumerSqlSourceResolver(repository);
    }

    @Test
    void qualifiedTableNeedsNoCatalogLookup() {
        List<SubjectRef> subjects = resolver.resolve(0, SOURCE, "SELECT dept AS label FROM public.biz_dwd_project_node_v2");

        assertThat(subjects).containsExactly(new SubjectRef("ASSET", NODE_KEY));
    }

    @Test
    void unqualifiedTableResolvesToItsOnlyCatalogSchema() {
        when(repository.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(SOURCE, "biz_dwd_project_node_v2"))
            .thenReturn(List.of(dataset("public", "biz_dwd_project_node_v2"), dataset("PUBLIC", "biz_dwd_project_node_v2")));

        List<SubjectRef> subjects = resolver.resolve(
            0,
            SOURCE,
            "SELECT DISTINCT dept AS label FROM biz_dwd_project_node_v2 WHERE [[project_code = {{project}}]]"
        );

        assertThat(subjects).containsExactly(new SubjectRef("ASSET", NODE_KEY));
    }

    @Test
    void unqualifiedTableInSeveralSchemasIsRejectedAsAmbiguous() {
        when(repository.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(SOURCE, "biz_dwd_project_node_v2"))
            .thenReturn(List.of(dataset("public", "biz_dwd_project_node_v2"), dataset("staging", "biz_dwd_project_node_v2")));

        assertThatThrownBy(() -> resolver.resolve(3, SOURCE, "SELECT * FROM biz_dwd_project_node_v2"))
            .isInstanceOfSatisfying(ConsumerSqlSourceResolver.SqlSourceException.class, ex -> {
                assertThat(ex.getCode()).isEqualTo(ConsumerSqlSourceResolver.SQL_SOURCE_AMBIGUOUS);
                assertThat(ex.getSourceIndex()).isEqualTo(3);
                assertThat(ex.getTable()).isEqualTo("biz_dwd_project_node_v2");
                assertThat(ex.getMessage()).contains("public, staging");
            });
    }

    @Test
    void unqualifiedTableMissingFromCatalogIsRejected() {
        when(repository.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(SOURCE, "biz_unknown")).thenReturn(List.of());

        assertThatThrownBy(() -> resolver.resolve(1, SOURCE, "SELECT * FROM biz_unknown"))
            .isInstanceOfSatisfying(ConsumerSqlSourceResolver.SqlSourceException.class, ex -> {
                assertThat(ex.getCode()).isEqualTo(ConsumerSqlSourceResolver.SQL_SOURCE_INVALID);
                assertThat(ex.getSourceIndex()).isEqualTo(1);
                assertThat(ex.getMessage()).contains("biz_unknown");
            });
    }

    @Test
    void unparsableSqlIsRejectedWithACode() {
        assertThatThrownBy(() -> resolver.resolve(2, SOURCE, "DELETE FROM public.biz_dwd_project_node_v2"))
            .isInstanceOfSatisfying(ConsumerSqlSourceResolver.SqlSourceException.class, ex -> {
                assertThat(ex.getCode()).isEqualTo(ConsumerSqlSourceResolver.SQL_SOURCE_INVALID);
                assertThat(ex.getSourceIndex()).isEqualTo(2);
            });
    }

    @Test
    void constantQueryHasNoSources() {
        assertThat(resolver.resolve(0, SOURCE, "SELECT 1")).isEmpty();
    }

    private static CatalogDataset dataset(String schema, String table) {
        CatalogDataset dataset = new CatalogDataset();
        dataset.setSourceId(SOURCE);
        dataset.setHiveDatabase(schema);
        dataset.setHiveTable(table);
        return dataset;
    }
}

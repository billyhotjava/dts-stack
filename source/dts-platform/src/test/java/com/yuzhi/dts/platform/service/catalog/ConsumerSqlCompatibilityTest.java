package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ConsumerSqlCompatibilityTest {
    private final UUID source = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private final ConsumerSqlSourceResolver resolver = new ConsumerSqlSourceResolver(mock(CatalogDatasetRepository.class));

    @Test
    void personalBalanceSqlResolvesItsPhysicalTable() throws Exception {
        assertThat(resolver.resolve(0, source, fixture("personal"))).extracting(s -> s.subjectKey())
            .containsExactly("source:" + source + "/schema:public/table:biz_dwd_aux_balance_personal");
    }
    @Test
    void fundSqlResolvesItsPhysicalTable() throws Exception {
        assertThat(resolver.resolve(0, source, fixture("fund"))).extracting(s -> s.subjectKey())
            .containsExactly("source:" + source + "/schema:public/table:biz_ads_research_fund_status");
    }
    @Test
    void unsafeExpressionsAndNestedFunctionsRemainRejected() {
        for (String sql : new String[]{
            "SELECT nextval('x') FROM public.t",
            "SELECT make_date(2026,1,1); DELETE FROM public.t",
            "SELECT array_agg(x ORDER BY pg_sleep(1)) FROM public.t",
            "SELECT array_agg((SELECT x FROM public.secret FOR UPDATE)) FROM public.t",
            "SELECT make_date(pg_sleep(1),1,1) FROM public.t"
        }) assertThatThrownBy(() -> resolver.resolve(0, source, sql)).isInstanceOf(ConsumerSqlSourceResolver.SqlSourceException.class);
    }
    @Test
    void modelingPolicyDoesNotGainConsumerFunctions() {
        assertThatThrownBy(() -> QualitySqlScopeValidator.modelingReadTables("SELECT make_date(2026,1,1) FROM public.t"))
            .isInstanceOf(IllegalArgumentException.class);
    }
    private static String fixture(String name) throws Exception {
        try (var input = ConsumerSqlCompatibilityTest.class.getResourceAsStream("/sql/legacy-screen-" + name + ".sql")) {
            if (input == null) throw new IllegalStateException("Missing SQL fixture");
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}

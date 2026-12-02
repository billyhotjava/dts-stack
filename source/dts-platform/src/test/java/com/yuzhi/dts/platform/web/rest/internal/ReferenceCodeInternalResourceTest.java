package com.yuzhi.dts.platform.web.rest.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.governance.StdCodeDirectory;
import com.yuzhi.dts.platform.domain.governance.StdCodeValue;
import com.yuzhi.dts.platform.repository.governance.StdCodeDirectoryRepository;
import com.yuzhi.dts.platform.repository.governance.StdCodeValueRepository;
import com.yuzhi.dts.platform.service.services.DataApiQueryException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ReferenceCodeInternalResourceTest {

    private StdCodeDirectoryRepository directoryRepo;
    private StdCodeValueRepository valueRepo;
    private ReferenceCodeInternalResource resource;

    private StdCodeDirectory activeDir;
    private StdCodeDirectory disabledDir;

    @BeforeEach
    void setUp() {
        directoryRepo = mock(StdCodeDirectoryRepository.class);
        valueRepo = mock(StdCodeValueRepository.class);
        resource = new ReferenceCodeInternalResource(directoryRepo, valueRepo);

        activeDir = new StdCodeDirectory();
        activeDir.setCodeTypeId("ct-gender");
        activeDir.setCodeTypeCode("GENDER");
        activeDir.setCodeTypeName("性别");
        activeDir.setStatus(1);

        disabledDir = new StdCodeDirectory();
        disabledDir.setCodeTypeId("ct-legacy");
        disabledDir.setCodeTypeCode("LEGACY_STATUS");
        disabledDir.setCodeTypeName("废弃状态");
        disabledDir.setStatus(0);

        when(directoryRepo.findAll()).thenReturn(List.of(activeDir, disabledDir));
    }

    @Test
    void codesExcludesDisabledDirectories() {
        when(valueRepo.countByCodeTypeId("ct-gender")).thenReturn(2L);

        Map<String, Object> resp = resource.codes("oa", null);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) resp.get("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("code")).isEqualTo("GENDER");
    }

    @Test
    void itemsRejectsDisabledDirectoryWhenIncludeDisabledIsFalse() {
        assertThatThrownBy(() -> resource.items("LEGACY_STATUS", "oa", false))
            .isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(404));

        verify(valueRepo, never()).findByCodeTypeIdOrderBySortNumAscCodeValueAsc("ct-legacy");
    }

    @Test
    void itemsReturnsDisabledDirectoryItemsWhenIncludeDisabledIsTrue() {
        StdCodeValue val = new StdCodeValue();
        val.setCodeTypeId("ct-legacy");
        val.setCodeValue("0");
        val.setCodeName("停用");
        val.setSortNum(1);
        when(valueRepo.findByCodeTypeIdOrderBySortNumAscCodeValueAsc("ct-legacy")).thenReturn(List.of(val));

        Map<String, Object> resp = resource.items("LEGACY_STATUS", "oa", true);

        assertThat(resp.get("code")).isEqualTo("LEGACY_STATUS");
        assertThat(resp.get("status")).isEqualTo(0);
        assertThat(resp.get("total")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) resp.get("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("codeValue")).isEqualTo("0");
    }

    @Test
    void itemsReturnsActiveDirectoryItemsWhenIncludeDisabledIsFalse() {
        StdCodeValue val = new StdCodeValue();
        val.setCodeTypeId("ct-gender");
        val.setCodeValue("M");
        val.setCodeName("男");
        val.setSortNum(1);
        when(valueRepo.findByCodeTypeIdOrderBySortNumAscCodeValueAsc("ct-gender")).thenReturn(List.of(val));

        Map<String, Object> resp = resource.items("GENDER", "oa", false);

        assertThat(resp.get("code")).isEqualTo("GENDER");
        assertThat(resp.get("total")).isEqualTo(1);
    }
}

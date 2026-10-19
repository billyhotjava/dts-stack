package com.yuzhi.dts.platform.service.modeling.imports.kit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.catalog.*;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;

class ModelImportOfflineKitSchemaTest {
    @Test void exportsAnOfflineDbtSchemaAssociationAndOneSpecificationVersion() throws Exception {
        UUID plan = UUID.randomUUID();
        var previews = mock(ModelSpecImportPreviewRepository.class);
        var access = mock(ModelSpecPlanWriteAccessPort.class);
        var actors = mock(WarehousePlanActorProvider.class);
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("user","dept"));
        when(access.canMaintain("tenant",plan,"user")).thenReturn(true);
        when(previews.findSourceBindings("tenant",plan)).thenReturn(List.of());
        var mapper = new ObjectMapper();
        var service = new ModelImportOfflineKitService(previews,mock(CatalogDatasetRepository.class),
            mock(CatalogTableSchemaRepository.class),mock(CatalogColumnSchemaRepository.class),
            access,actors,mock(AuditService.class),mapper,"tenant");
        Map<String,String> files = new HashMap<>();
        try(var zip = new ZipInputStream(new ByteArrayInputStream(service.export(plan).content()),StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while((entry=zip.getNextEntry())!=null) files.put(entry.getName(),new String(zip.readAllBytes(),StandardCharsets.UTF_8));
        }
        assertThat(files).containsKeys("schemas/dts-dbt-schema-v1.schema.json",".vscode/settings.json");
        assertThat(mapper.readTree(files.get("kit-manifest.json")).path("schemaVersion").asInt()).isEqualTo(1);
        assertThat(files.get("dts_project.yml")).contains("schemaVersion: 1", "set: { modelType: FACT, layer: DWD }");
        assertThat(files.get(".vscode/settings.json")).contains("schemas/dts-dbt-schema-v1.schema.json","models/**/*.yml");
    }
}

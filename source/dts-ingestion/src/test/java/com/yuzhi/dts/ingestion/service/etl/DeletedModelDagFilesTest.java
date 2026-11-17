package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.ingestion.config.AddaxProperties;
import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DeletedModelDagFilesTest {
    @TempDir Path root;
    @Test void deletesCurrentAndLegacyLayerDagsAndPreservesOtherTasks() throws Exception {
        var properties=new AirflowProperties();properties.setDagsDir(root.toString());
        var settings=mock(IngestionSettingsService.class);
        when(settings.getSettings(anyString())).thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of("layerDir","ods")));
        var service=new AirflowDagService(properties,new AddaxProperties(),settings,mock(AirflowClient.class));
        Files.createDirectory(root.resolve("ods"));
        for (String file : java.util.List.of("task7.py","ods/task7.py","task8.py")) Files.writeString(root.resolve(file),"owned");
        service.deleteModelDagFile("task7");
        service.deleteModelDagFile("task7");
        assertThat(root.resolve("task7.py")).doesNotExist();
        assertThat(root.resolve("ods/task7.py")).doesNotExist();
        assertThat(root.resolve("task8.py")).hasContent("owned");
        assertThatThrownBy(()->service.deleteModelDagFile("../task8")).isInstanceOf(IllegalArgumentException.class);
        assertThat(root.resolve("task8.py")).hasContent("owned");
    }
}

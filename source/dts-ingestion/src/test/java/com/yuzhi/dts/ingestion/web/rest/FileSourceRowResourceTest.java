package com.yuzhi.dts.ingestion.web.rest;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.ingestion.service.etl.FileSourceRowService;
import java.util.List;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(FileSourceRowResource.class)
@TestPropertySource(properties = "dts.ingestion.trusted-service-tokens.dts-platform=platform-to-ingestion-test-token")
@Import(FileSourceRowResourceTest.MethodSecurity.class)
class FileSourceRowResourceTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    @Autowired MockMvc mvc;
    @MockBean FileSourceRowService service;

    private String request(int row) {
        return "{\"fileId\":\"original-file\",\"fileChecksum\":\"" + "0".repeat(64) + "\",\"rowNumber\":" + row + "}";
    }

    @Test
    @WithMockUser(authorities = {"ROLE_ADMIN", "ROLE_SERVICE_DTS_PLATFORM"})
    void returnsOriginalUploadedBusinessTextWithoutApplyingConnectionSecretRedaction() throws Exception {
        when(service.lookup(any())).thenReturn(new FileSourceRowService.SourceRow(
            "original-file", "0".repeat(64), "excel", "预算", 0, 7, "WORKSHEET_ROW", List.of(),
            List.of(new FileSourceRowService.SourceCell(0, "A7", "STRING", "password=original business text", null, null, null))));
        mvc.perform(post("/api/ingestion/files/source-rows/lookup").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(request(7)))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", containsString("no-store")))
            .andExpect(jsonPath("$.cells[0].value").value("password=original business text"))
            .andExpect(jsonPath("$.hostPath").doesNotExist())
            .andExpect(jsonPath("$.containerPath").doesNotExist())
            .andExpect(jsonPath("$.keyVersion").doesNotExist());
    }

    @Test
    @WithMockUser(authorities = "ROLE_USER")
    void rejectsNonMaintainersBeforeReadingTheFile() throws Exception {
        mvc.perform(post("/api/ingestion/files/source-rows/lookup").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(request(7)))
            .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void rejectsAnonymousRequestsBeforeReadingTheFile() throws Exception {
        mvc.perform(post("/api/ingestion/files/source-rows/lookup").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(request(7)))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    @WithMockUser(authorities = "ROLE_ADMIN")
    void directAdminCannotBypassThePlatformClassificationCheck() throws Exception {
        mvc.perform(post("/api/ingestion/files/source-rows/lookup").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(request(7)))
            .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    @WithMockUser(authorities = {"ROLE_OP_ADMIN", "ROLE_SERVICE_DTS_PLATFORM"}, username = "service:dts-platform")
    void requiresAForwardedUserRatherThanAMachinePrincipal() throws Exception {
        mvc.perform(post("/api/ingestion/files/source-rows/lookup").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(request(7)))
            .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 100002})
    @WithMockUser(authorities = {"ROLE_ADMIN", "ROLE_SERVICE_DTS_PLATFORM"})
    void rejectsOutOfBudgetRowNumbersAtTheRequestBoundary(int row) throws Exception {
        mvc.perform(post("/api/ingestion/files/source-rows/lookup").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(request(row)))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    @WithMockUser(authorities = {"ROLE_ADMIN", "ROLE_SERVICE_DTS_PLATFORM"})
    void rejectsPathAndChecksumInputsBeforeReadingTheFile() throws Exception {
        for (String body : List.of(request(7).replace("original-file", "../private"), request(7).replace("0".repeat(64), "invalid"))) {
            mvc.perform(post("/api/ingestion/files/source-rows/lookup").with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }

    @Test
    @WithMockUser(authorities = {"ROLE_ADMIN", "ROLE_SERVICE_DTS_PLATFORM"})
    void aMissingRowIsNotReportedAsAnEmptySuccessfulResult() throws Exception {
        when(service.lookup(any())).thenThrow(new NoSuchElementException("FILE_SOURCE_ROW_NOT_FOUND"));
        mvc.perform(post("/api/ingestion/files/source-rows/lookup").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(request(7)))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("FILE_SOURCE_ROW_NOT_FOUND"));
    }

    @Test
    @WithMockUser(authorities = {"ROLE_ADMIN", "ROLE_SERVICE_DTS_PLATFORM"})
    void refusesStaleChecksumWithAnExplicitConflict() throws Exception {
        when(service.lookup(any())).thenThrow(new IllegalStateException("FILE_CHECKSUM_MISMATCH: private details"));
        mvc.perform(post("/api/ingestion/files/source-rows/lookup").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(request(7)))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("FILE_SOURCE_CHECKSUM_MISMATCH"))
            .andExpect(content().string(not(containsString("private details"))));
    }

    @Test
    @WithMockUser(authorities = {"ROLE_ADMIN", "ROLE_SERVICE_DTS_PLATFORM"})
    void mapsStorageFailureToFailureWithoutExposingPathsOrCredentials() throws Exception {
        when(service.lookup(any())).thenThrow(new IllegalStateException("password=secret /host/private/upload.enc"));
        mvc.perform(post("/api/ingestion/files/source-rows/lookup").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(request(7)))
            .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("FILE_SOURCE_UNAVAILABLE"))
            .andExpect(content().string(not(containsString("secret"))))
            .andExpect(content().string(not(containsString("/host/private"))));
    }
}

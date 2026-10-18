package com.yuzhi.dts.platform.web.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.converter.SafeZipExtractor;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ModelArchiveUploadLimitFilterTest {

    private static final long DEFAULT_MAX_REQUEST_BYTES =
        ModelImportLimits.Limit.ARCHIVE_BYTES.defaultValue() + ModelArchiveUploadLimitFilter.MULTIPART_OVERHEAD_BYTES;

    private final ModelArchiveUploadLimitFilter filter = new ModelArchiveUploadLimitFilter(new ObjectMapper(), new SafeZipExtractor());

    @Test
    void rejectsOversizedRequestsBeforeTheMultipartChain() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("POST");
        when(request.getServletPath()).thenReturn(ModelArchiveUploadLimitFilter.ARCHIVE_INSPECT_PATH);
        when(request.getContentLengthLong()).thenReturn(DEFAULT_MAX_REQUEST_BYTES + 1);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).contains("MODEL_IMPORT_ARCHIVE_TOO_LARGE");
        verifyNoInteractions(chain);
    }

    @Test
    void rejectsChunkedRequestsWithoutADeclaredLength() throws Exception {
        MockHttpServletRequest request = archiveRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(411);
        assertThat(response.getContentAsString()).contains("MODEL_IMPORT_ARCHIVE_LENGTH_REQUIRED");
        verifyNoInteractions(chain);
    }

    @Test
    void passesBoundedRequestsToMultipartResolution() throws Exception {
        MockHttpServletRequest request = archiveRequest();
        request.setContent(new byte[] { 1, 2, 3 });
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    @Test
    void enforcesTheConfiguredArchiveLimitAndNamesIt() throws Exception {
        ModelArchiveUploadLimitFilter raised = new ModelArchiveUploadLimitFilter(
            new ObjectMapper(),
            new SafeZipExtractor(ModelImportLimits.fromConfigured(Map.of("archive-bytes", 128L * 1024 * 1024)))
        );
        HttpServletRequest accepted = mock(HttpServletRequest.class);
        when(accepted.getMethod()).thenReturn("POST");
        when(accepted.getServletPath()).thenReturn(ModelArchiveUploadLimitFilter.ARCHIVE_INSPECT_PATH);
        when(accepted.getContentLengthLong()).thenReturn(DEFAULT_MAX_REQUEST_BYTES + 1);
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse acceptedResponse = new MockHttpServletResponse();

        raised.doFilter(accepted, acceptedResponse, chain);

        verify(chain).doFilter(accepted, acceptedResponse);

        HttpServletRequest rejected = mock(HttpServletRequest.class);
        when(rejected.getMethod()).thenReturn("POST");
        when(rejected.getServletPath()).thenReturn(ModelArchiveUploadLimitFilter.ARCHIVE_INSPECT_PATH);
        when(rejected.getContentLengthLong()).thenReturn(129L * 1024 * 1024 + 1);
        MockHttpServletResponse rejectedResponse = new MockHttpServletResponse();

        raised.doFilter(rejected, rejectedResponse, mock(FilterChain.class));

        assertThat(rejectedResponse.getStatus()).isEqualTo(413);
        assertThat(rejectedResponse.getContentAsString()).contains("dts.modeling.import.limits.archive-bytes");
    }

    private static MockHttpServletRequest archiveRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", ModelArchiveUploadLimitFilter.ARCHIVE_INSPECT_PATH);
        request.setServletPath(ModelArchiveUploadLimitFilter.ARCHIVE_INSPECT_PATH);
        request.setContentType("multipart/form-data; boundary=test");
        return request;
    }
}

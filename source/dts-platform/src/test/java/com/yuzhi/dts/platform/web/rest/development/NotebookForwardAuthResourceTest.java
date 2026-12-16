package com.yuzhi.dts.platform.web.rest.development;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.compute.DevNotebookSessionRepository;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;

class NotebookForwardAuthResourceTest {

    @Test
    void allowsOwnerAndRejectsOtherUsers() {
        DevNotebookSessionRepository repository = mock(DevNotebookSessionRepository.class);
        when(repository.existsByUsernameAndServerNameAndStatus("alice", "dts-a", "RUNNING")).thenReturn(true);
        var auth = new NotebookForwardAuthResource(repository);
        var roles = List.of(new SimpleGrantedAuthority("ROLE_INST_DATA_OWNER"));
        var user = UsernamePasswordAuthenticationToken.authenticated(new User("alice", "", roles), null, roles);
        SecurityContextHolder.getContext().setAuthentication(user);
        try {
            var accepted = auth.authorizeNotebook(user, "/jupyter/user/alice/dts-a/api/kernels/key/channels?session_id=id");
            assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(accepted.getHeaders().getFirst("X-DTS-User")).isEqualTo("alice");
            assertThat(accepted.getHeaders().getFirst("X-DTS-Roles")).isEqualTo("ROLE_INST_DATA_OWNER");
            assertThat(auth.authorizeNotebook(user, "/jupyter/hub/login").getStatusCode()).isEqualTo(HttpStatus.OK);
            for (String path : List.of("/jupyter/user/bob/dts-b/api/contents", "/jupyter/user/alice/dts-stopping/lab",
                "/jupyter/hub/user/bob/dts-b", "/jupyter/user/alice/dts-a/%2e%2e/dts-b/lab", "/jupyter/other/path")) {
                assertThat(auth.authorizeNotebook(user, path).getStatusCode()).as(path).isEqualTo(HttpStatus.FORBIDDEN);
            }
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void rejectsViewerAndInvalidPath() {
        var auth = new NotebookForwardAuthResource(mock(DevNotebookSessionRepository.class));
        var roles = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        var user = UsernamePasswordAuthenticationToken.authenticated(new User("alice", "", roles), null, roles);
        SecurityContextHolder.getContext().setAuthentication(user);
        try {
            assertThat(auth.authorizeNotebook(user, "/jupyter/hub/login").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertThat(auth.authorizeNotebook(null, "/jupyter/hub/login").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}

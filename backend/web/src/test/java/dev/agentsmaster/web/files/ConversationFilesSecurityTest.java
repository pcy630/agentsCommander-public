package dev.agentsmaster.web.files;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import dev.agentsmaster.web.AuthenticationStore;
import dev.agentsmaster.web.SecurityConfiguration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ConversationFilesSecurityTest {
    @TempDir Path root;
    static final String ORIGIN = "https://files.example.test";
    final UUID actor = UUID.randomUUID();
    final UUID chat = UUID.randomUUID();
    MockMvc mvc;
    MockHttpSession session;

    @BeforeEach void setup() throws Exception {
        Files.writeString(root.resolve("a.txt"), "private");
        var accounts = mock(AuthenticationStore.class);
        when(accounts.enabled(actor, 0L)).thenReturn(true);
        var sessions = mock(JdbcIndexedSessionRepository.class);
        mvc = MockMvcBuilders.standaloneSetup(new ConversationFilesController(new ProjectFilesService(id -> root)))
            .defaultRequest(get("/").header("Host", "files.example.test"))
            .addFilters(new SecurityConfiguration.Boundary(sessions, accounts, ORIGIN)).build();
        session = new MockHttpSession();
        session.setAttribute(SecurityConfiguration.ACTOR, actor);
        session.setAttribute(SecurityConfiguration.CSRF, "test-csrf");
        session.setAttribute(SecurityConfiguration.EXPIRES, System.currentTimeMillis() + 60_000);
    }

    @Test void anonymousRequestsCannotBrowseOrDownloadWorkspaceBytes() throws Exception {
        mvc.perform(get(base())).andExpect(status().isUnauthorized());
        mvc.perform(post(base() + "/download").contentType("application/json").content("{\"paths\":[\"a.txt\"]}"))
            .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Content-Disposition"));
    }

    @Test void downloadRequiresMatchingCsrfAndOriginAndAnswersBytesOnlyWhenBothAreValid() throws Exception {
        mvc.perform(post(base() + "/download").session(session).header("Origin", ORIGIN)
                .contentType("application/json").content("{\"paths\":[\"a.txt\"]}"))
            .andExpect(status().isForbidden());
        mvc.perform(post(base() + "/download").session(session).header("Origin", "https://wrong.example.test")
                .header("X-CSRF-Token", "test-csrf").contentType("application/json").content("{\"paths\":[\"a.txt\"]}"))
            .andExpect(status().isForbidden());
        mvc.perform(post(base() + "/download").session(session).header("Origin", ORIGIN)
                .header("X-CSRF-Token", "test-csrf").contentType("application/json").content("{\"paths\":[\"a.txt\"]}"))
            .andExpect(status().isOk()).andExpect(content().string("private"));
    }
    String base() { return "/api/conversations/" + chat + "/files"; }
}

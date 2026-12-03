package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.ota.OtaSidecarClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The policy refresh route: the BFF asks the OTA sidecar to re-read RBQM settings; ALM sees reads only. */
@WebMvcTest(RbtController.class)
@Import(RbtControllerTest.Credentials.class)
class RbtControllerTest {

    @TestConfiguration
    static class Credentials {
        @Bean
        AlmCredentials almCredentials() {
            return new AlmCredentials("https://alm.invalid/qcbin", "key", "secret", "DOM", "PROJ");
        }
    }

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private RbtService rbt;

    @MockitoBean
    private OtaSidecarClient sidecar;

    @MockitoBean
    private AlmAccessPolicy access;

    @Test
    @DisplayName("no sidecar configured: 503, and nothing is called")
    void notConfigured() throws Exception {
        mvc.perform(post("/api/rbt/policy/refresh").param("project", "DOM/PROJ"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("ota-sidecar-not-configured"));
        verify(sidecar, never()).refreshRbtPolicy(any());
    }

    @Test
    @DisplayName("success: the sidecar's policy comes back as-is")
    void refreshed() throws Exception {
        when(sidecar.configured()).thenReturn(true);
        when(sidecar.refreshRbtPolicy(new AlmProjectRef("DOM", "PROJ")))
                .thenReturn(new OtaSidecarClient.Outcome(200, "{\"format\":\"alt-alm.rbt-policy/1\"}"));
        mvc.perform(post("/api/rbt/policy/refresh").param("project", "DOM/PROJ"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.format").value("alt-alm.rbt-policy/1"));
    }

    @Test
    @DisplayName("OTA failed: 502 carrying the sidecar's masked detail; unreachable: 503")
    void failures() throws Exception {
        when(sidecar.configured()).thenReturn(true);
        when(sidecar.refreshRbtPolicy(any()))
                .thenReturn(new OtaSidecarClient.Outcome(502, "{\"error\":\"ota-failed\",\"detail\":\"mismatch\"}"))
                .thenReturn(new OtaSidecarClient.Outcome(0, ""));
        mvc.perform(post("/api/rbt/policy/refresh"))
                .andExpect(status().isBadGateway())
                .andExpect(content().json("{\"error\":\"ota-failed\",\"detail\":\"mismatch\"}"));
        mvc.perform(post("/api/rbt/policy/refresh"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("ota-sidecar-unreachable"));
    }

    @Test
    @DisplayName("a project not enrolled: 403 before the sidecar is asked")
    void notEnrolled() throws Exception {
        when(sidecar.configured()).thenReturn(true);
        doThrow(new AlmAccessPolicy.AccessDeniedException("no")).when(access).checkRead(any());
        mvc.perform(post("/api/rbt/policy/refresh").param("project", "OTHER/P"))
                .andExpect(status().isForbidden());
        verify(sidecar, never()).refreshRbtPolicy(any());
    }
}

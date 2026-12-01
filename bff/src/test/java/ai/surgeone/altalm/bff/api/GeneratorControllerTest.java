package ai.surgeone.altalm.bff.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmReadRetry;
import ai.surgeone.altalm.bff.generator.DryRunPreview;
import ai.surgeone.altalm.bff.generator.GeneratorRefusedException;
import ai.surgeone.altalm.bff.generator.GeneratorService;
import ai.surgeone.altalm.bff.generator.Refusal;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.run.RunProgress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The generator's HTTP layer: refusal → status mapping, the seed's string round trip, and the origin
 * guard in front of every POST. The service is mocked; {@code GeneratorServiceTest} covers it.
 */
@WebMvcTest(GeneratorController.class)
class GeneratorControllerTest {

    private static final AlmProjectRef SANDBOX = new AlmProjectRef("DOM", "SANDBOX");
    /** Above 2^53: a JavaScript number cannot hold it exactly. */
    private static final long BIG_SEED = 9_007_199_254_740_993L;
    private static final String PLAN = """
            {"domain":"DOM","project":"SANDBOX","seed":"9007199254740993",
             "counts":{"testFolders":1,"testsPerFolder":2,"requirements":3},
             "density":{"coveragePerRequirement":0.5},
             "options":{"testSubtypeId":"MANUAL","dateAnchor":"2026-11-30"}}""";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private GeneratorService service;

    @MockitoBean
    private AlmAccessPolicy policy;

    private ResultActions postJson(String path, String json) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json)
                .header("Host", "localhost:8080").header("Origin", "http://localhost:8080"));
    }

    private static GeneratorRefusedException refusal(Refusal.Code code) {
        return new GeneratorRefusedException(code, "PROJECT-1 says no");
    }

    private static String start(String digest) {
        return "{\"plan\":" + PLAN + ",\"runId\":\"abc123\",\"previewedDigest\":\"" + digest + "\"}";
    }

    @Test
    @DisplayName("a preview for a project not on the allowlist is 403 access-denied, detail NOT_ALLOWLISTED")
    void previewNotAllowlisted() throws Exception {
        when(service.preview(any())).thenThrow(refusal(Refusal.Code.NOT_ALLOWLISTED));

        postJson("/api/generator/preview", PLAN)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("access-denied"))
                .andExpect(jsonPath("$.code").value("NOT_ALLOWLISTED"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.startsWith("NOT_ALLOWLISTED")));
    }

    @Test
    @DisplayName("the seed survives the round trip exactly, as a string, and the target is named in full")
    void previewSeedRoundTrip() throws Exception {
        when(policy.isSandbox(SANDBOX)).thenReturn(true);
        ArgumentCaptor<GenerationPlan> sent = ArgumentCaptor.forClass(GenerationPlan.class);
        when(service.preview(sent.capture())).thenAnswer(inv -> {
            GenerationPlan p = inv.getArgument(0);
            DryRunPreview preview = new DryRunPreview("abc123", Long.toString(p.seed()), "d".repeat(64),
                    p.options().dateAnchor(), new TreeMap<>(Map.of("tests", 2)), List.of(List.of("tests")),
                    Map.of(), List.of(), 2, List.of());
            return new GeneratorService.Previewed(SANDBOX, p, preview);
        });

        postJson("/api/generator/preview", PLAN)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plan.seed").value("9007199254740993"))
                .andExpect(jsonPath("$.plan.options.dateAnchor").value("2026-11-30"))
                .andExpect(jsonPath("$.preview.seed").value("9007199254740993"))
                .andExpect(jsonPath("$.preview.dateAnchor").value("2026-11-30"))
                .andExpect(jsonPath("$.target.domain").value("DOM"))
                .andExpect(jsonPath("$.target.project").value("SANDBOX"))
                .andExpect(jsonPath("$.target.sandbox").value(true));
        assertThat(sent.getValue().seed()).isEqualTo(BIG_SEED);
        assertThat(sent.getValue().options().dateAnchor()).isEqualTo(LocalDate.of(2026, 11, 30));
    }

    @Test
    @DisplayName("S6 counts, trace density and the container subtype reach the service; absent ones default")
    void s6FieldsOnTheWire() throws Exception {
        ArgumentCaptor<GenerationPlan> sent = ArgumentCaptor.forClass(GenerationPlan.class);
        when(service.preview(sent.capture())).thenThrow(refusal(Refusal.Code.PLAN_INVALID));
        postJson("/api/generator/preview", """
                {"domain":"DOM","project":"SANDBOX","seed":"1",
                 "counts":{"requirements":2,"requirementDepth":3,"requirementFanout":2,"releaseFolders":1,
                           "releasesPerFolder":2,"cyclesPerRelease":2,"milestonesPerRelease":1},
                 "density":{"tracesPerRequirement":0.3},
                 "options":{"containerTypeId":"1"}}""");
        GenerationPlan p = sent.getValue();
        assertThat(p.counts()).isEqualTo(new GenerationPlan.Counts(0, 0, 2, 3, 2, 1, 2, 2, 1));
        assertThat(p.density()).isEqualTo(new GenerationPlan.Density(0, 0.3));
        assertThat(p.options().containerTypeId()).isEqualTo("1");
        assertThat(p.options().testSubtypeId()).isEqualTo("MANUAL");
    }

    @Test
    @DisplayName("S7 counts, densities and the defect lookup option reach the service; absent ones default")
    void s7FieldsOnTheWire() throws Exception {
        ArgumentCaptor<GenerationPlan> sent = ArgumentCaptor.forClass(GenerationPlan.class);
        when(service.preview(sent.capture())).thenThrow(refusal(Refusal.Code.PLAN_INVALID));
        postJson("/api/generator/preview", """
                {"domain":"DOM","project":"SANDBOX","seed":"1",
                 "counts":{"testFolders":1,"testsPerFolder":2,"designStepsPerTest":3,"parametersPerTest":2,
                           "defects":4},
                 "density":{"stepParameterDensity":0.5,"defectLinkDensity":0.25},
                 "options":{"defectLookupFields":["severity"]}}""");
        GenerationPlan p = sent.getValue();
        assertThat(p.counts()).isEqualTo(new GenerationPlan.Counts(1, 2, 0, 1, 0, 0, 0, 0, 0, 3, 2, 4));
        assertThat(p.density()).isEqualTo(new GenerationPlan.Density(0, 0, 0.5, 0.25));
        assertThat(p.options().defectLookupFields()).containsExactly("severity");

        postJson("/api/generator/preview", """
                {"domain":"DOM","project":"SANDBOX","seed":"1","counts":{"defects":1}}""");
        assertThat(sent.getValue().options().defectLookupFields())
                .isEqualTo(GenerationPlan.Options.DEFAULT_DEFECT_LOOKUPS);
    }

    @Test
    @DisplayName("start answers 202 with the run id")
    void startAccepted() throws Exception {
        when(service.start(any(), eq("abc123"), eq("d"))).thenReturn("abc123");

        postJson("/api/generator/runs", start("d"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.runId").value("abc123"));
    }

    @Test
    @DisplayName("start with execution off is 403 EXECUTE_DISABLED")
    void executeDisabled() throws Exception {
        when(service.start(any(), anyString(), anyString())).thenThrow(refusal(Refusal.Code.EXECUTE_DISABLED));

        postJson("/api/generator/runs", start("d"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("access-denied"))
                .andExpect(jsonPath("$.code").value("EXECUTE_DISABLED"));
    }

    @Test
    @DisplayName("a stale digest is 400 PLAN_CHANGED")
    void staleDigest() throws Exception {
        when(service.start(any(), anyString(), anyString())).thenThrow(refusal(Refusal.Code.PLAN_CHANGED));

        postJson("/api/generator/runs", start("stale"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad-request"))
                .andExpect(jsonPath("$.code").value("PLAN_CHANGED"));
    }

    @Test
    @DisplayName("a second start is 409 run-in-progress")
    void secondStart() throws Exception {
        when(service.start(any(), anyString(), anyString())).thenThrow(refusal(Refusal.Code.RUN_IN_PROGRESS));

        postJson("/api/generator/runs", start("d"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("run-in-progress"));
    }

    @Test
    @DisplayName("metadata that cannot be read is 503 alm-unavailable")
    void metadataUnavailable() throws Exception {
        when(service.preview(any())).thenThrow(refusal(Refusal.Code.METADATA_UNAVAILABLE));
        postJson("/api/generator/preview", PLAN)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("alm-unavailable"));

        doThrow(new AlmReadRetry.ReadFailedException("x", 500, null)).when(service).preview(any());
        postJson("/api/generator/preview", PLAN)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("alm-unavailable"))
                .andExpect(jsonPath("$.almStatus").value(500));
    }

    @Test
    @DisplayName("⚠️ D1: a cross-site POST /api/generator/runs is refused before the controller")
    void crossSiteStartRefused() throws Exception {
        mvc.perform(post("/api/generator/runs").contentType(MediaType.APPLICATION_JSON).content(start("d"))
                        .header("Host", "localhost:8080").header("Origin", "https://evil.example"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("cross-site-request"));
        verify(service, never()).start(any(), any(), any());
    }

    @Test
    @DisplayName("status maps progress, halt included; an unknown run is 404")
    void runStatus() throws Exception {
        when(service.status("abc123")).thenReturn(new RunProgress("abc123", RunProgress.State.INTERRUPTED,
                3, 9, "TEST-002", Optional.empty(), Map.of("TFLD-001", "10"), null));
        mvc.perform(get("/api/generator/runs/abc123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("INTERRUPTED"))
                .andExpect(jsonPath("$.done").value(3))
                .andExpect(jsonPath("$.ids.TFLD-001").value("10"));

        when(service.status("abcdef")).thenThrow(new GeneratorService.NoSuchRunException("abcdef"));
        mvc.perform(get("/api/generator/runs/abcdef")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("cleanup: a bad mode is 400; the mode, execute flag and digest reach the service")
    void cleanupRequest() throws Exception {
        postJson("/api/generator/runs/abc123/cleanup?domain=DOM&project=SANDBOX",
                "{\"mode\":\"EVERYTHING\",\"execute\":true}")
                .andExpect(status().isBadRequest());
        verify(service, never()).cleanup(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());

        when(service.cleanup(SANDBOX, "abc123", GeneratorService.CleanupMode.SWEEP, false, null))
                .thenThrow(refusal(Refusal.Code.PROJECT_MISMATCH));
        postJson("/api/generator/runs/abc123/cleanup?domain=DOM&project=SANDBOX", "{\"mode\":\"sweep\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PROJECT_MISMATCH"));
    }

    @Test
    @DisplayName("every refusal code maps to an error the SPA's toApiError recognises, or to run-in-progress")
    void everyCodeMapped() throws Exception {
        Matcher m = Pattern.compile("case '([a-z-]+)':")
                .matcher(Files.readString(Path.of("..", "spa", "src", "api", "client.ts")));
        java.util.Set<String> known = new java.util.HashSet<>();
        while (m.find()) {
            known.add(m.group(1));
        }
        known.add("run-in-progress"); // new in S5; the SPA learns it in S8

        for (Refusal.Code code : Refusal.Code.values()) {
            doThrow(refusal(code)).when(service).preview(any());
            String body = postJson("/api/generator/preview", PLAN).andReturn().getResponse().getContentAsString();
            String error = body.replaceAll("(?s).*\"error\":\"([a-z-]+)\".*", "$1");
            assertThat(known).as(code + " -> " + body).contains(error);
        }
    }
}

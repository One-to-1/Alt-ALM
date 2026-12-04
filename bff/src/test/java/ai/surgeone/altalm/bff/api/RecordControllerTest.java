package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.alm.write.AlmStaleWriteGuard;
import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The HTTP layer of the write API — the half {@code RecordServiceContractTest} does not reach.
 *
 * <p>That suite proves the service does the right thing against a real ALM. It says nothing about
 * what a browser receives, and the mapping from outcome to status code is where this API is easiest
 * to get quietly wrong.
 *
 * <p><strong>The case this class exists for is {@link UnknownOutcome}.</strong> An ALM 5xx may have
 * committed the row, so the response has to carry a third state that neither 2xx nor 4xx expresses.
 * The chosen mapping is 502 with {@code "outcome": "UNKNOWN"} in the body — and the reason it needs a
 * test rather than a comment is that 502 is the one status a client is most likely to treat as
 * "failed, retry", which for a write that may already have landed produces duplicates.
 */
@WebMvcTest(RecordController.class)
@Import(RecordControllerTest.Credentials.class)
class RecordControllerTest {

    /**
     * Dummy credentials. Not secrets and not a masking question: {@code AlmCredentials} is only here
     * because the controller resolves a default project from it, and these values never leave the
     * test JVM.
     */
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
    private RecordService records;

    @MockitoBean
    private LinkService links;

    @MockitoBean
    private AttachmentService attachments;

    @MockitoBean
    private ParameterService parameters;

    @MockitoBean
    private RbtService rbt;

    @MockitoBean
    private RunService runs;

    @MockitoBean
    private InstanceService instances;

    @MockitoBean
    private VersionControlService versionControl;

    @MockitoBean
    private FavoritesService favorites;

    @MockitoBean
    private DuplicateService duplicates;

    @Test
    @DisplayName("duplicate: 201 with the copy's counts when its create committed; 502 when that create is unknown")
    void duplicateRoute() throws Exception {
        WriteDto.WriteResponse ok = new WriteDto.WriteResponse("COMMITTED", "77", false, false, null, null, List.of());
        org.mockito.Mockito.when(duplicates.duplicate(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("tests"),
                org.mockito.ArgumentMatchers.eq("5"))).thenReturn(new DuplicateService.Result(ok, "T (copy)", 1, 0, 3, 0));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/records/tests/5/duplicate")
                        )
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.stepsCopied").value(3))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.record.id").value("77"));

        WriteDto.WriteResponse unknown = new WriteDto.WriteResponse("UNKNOWN", null, false, false, null, null, List.of());
        org.mockito.Mockito.when(duplicates.duplicate(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("defects"),
                org.mockito.ArgumentMatchers.eq("6"))).thenReturn(new DuplicateService.Result(unknown, "D (copy)", 0, 0, 0, 0));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/records/defects/6/duplicate")
                        )
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadGateway());
    }

    @Test
    @DisplayName("P6 probe 57: saving a favorite reaches the service with the grid's view, 201 when committed")
    void saveFavoriteRoute() throws Exception {
        org.mockito.Mockito.when(favorites.save(org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.eq("defects"),
                        org.mockito.ArgumentMatchers.eq(new FavoritesService.SaveRequest("Open", java.util.Map.of(
                                "status", "Open"), "id", true, java.util.List.of("id")))))
                .thenReturn(new WriteDto.WriteResponse("COMMITTED", "1001", false, false, "", "saved",
                        java.util.List.of()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/records/defects/favorites")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Open\",\"filters\":{\"status\":\"Open\"},\"sort\":\"id\","
                                + "\"desc\":true,\"columns\":[\"id\"]}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.id")
                        .value("1001"));
    }

    @Test
    @DisplayName("P6 #177: a version-control POST reaches the service with its operation and comment")
    void versionControlRoute() throws Exception {
        org.mockito.Mockito.when(versionControl.apply(org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.eq("tests"), org.mockito.ArgumentMatchers.eq("57"),
                        org.mockito.ArgumentMatchers.eq("check-in"), org.mockito.ArgumentMatchers.eq("done")))
                .thenReturn(new WriteDto.WriteResponse("COMMITTED", "57", false, false, "", "checked in", java.util.List.of()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/records/tests/57/versions/check-in")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"done\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.outcome")
                        .value("COMMITTED"));
    }

    @Nested
    @DisplayName("manual runs")
    class Runs {

        @Test
        @DisplayName("starting one is a POST on the instance's runs, 201 with the new run's id")
        void start() throws Exception {
            when(runs.start(any(), eq("11"))).thenReturn(committed("26"));

            mvc.perform(post("/api/records/test-instances/11/runs"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").value("26"));
        }

        @Test
        @DisplayName("adding a test to a set forwards the set and the test, 201 with the instance id")
        void addInstance() throws Exception {
            when(instances.add(any(), eq("501"), eq("44"))).thenReturn(committed("13"));

            mvc.perform(post("/api/records/test-sets/501/instances")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"testId\":\"44\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").value("13"));
        }
    }

    @Nested
    @DisplayName("test parameters")
    class Parameters {

        @Test
        @DisplayName("adding one passes plain text through, 201 on commit")
        void add() throws Exception {
            when(parameters.create(any(), eq("22"), eq("browser"), eq("which one"), eq("firefox")))
                    .thenReturn(committed("31"));

            mvc.perform(post("/api/records/tests/22/parameters")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"browser\",\"description\":\"which one\","
                                    + "\"defaultValue\":\"firefox\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").value("31"));
        }

        @Test
        @DisplayName("⚠️ a duplicate name is a 400 refusal with ALM's message, not a 502")
        void duplicateIs400() throws Exception {
            when(parameters.create(any(), any(), any(), any(), any())).thenReturn(
                    new WriteDto.WriteResponse("REJECTED", null, false, false,
                            "qccore.general-error", "Duplicate Test Parameter: 'browser'",
                            List.of()));

            mvc.perform(post("/api/records/tests/22/parameters")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"Browser\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value("Duplicate Test Parameter: 'browser'"));
        }

        @Test
        @DisplayName("editing one passes plain text and the raw baseline through, 200 on commit")
        void edit() throws Exception {
            when(parameters.update(any(), eq("22"), eq("31"), eq("browser2"), eq(null), eq(""),
                    eq(Map.of("name", List.of("browser"))))).thenReturn(committed("31"));

            mvc.perform(put("/api/records/tests/22/parameters/31")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"browser2\",\"defaultValue\":\"\","
                                    + "\"expectedValues\":{\"name\":\"browser\"}}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.outcome").value("COMMITTED"));
        }
    }

    private static WriteDto.WriteResponse committed(String id) {
        return new WriteDto.WriteResponse("COMMITTED", id, false, false, "", "committed", List.of());
    }

    // ==========================================================================================

    @Nested
    @DisplayName("linking")
    class Linking {

        @Test
        @DisplayName("names a tab and a table, never a link collection")
        void linkRouteForwardsTheTabAndTable() throws Exception {
            when(links.link(any(), eq("requirements"), eq("217"), eq("cov"), eq("tbl"), eq("21")))
                    .thenReturn(committed("3"));

            mvc.perform(post("/api/records/requirements/217/links/cov/tbl")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"targetId\":\"21\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").value("3"));

            // The URL carries no collection to write to. That is the shape of the guard, not a
            // convenience: the link collection and both field names come back from the same
            // metadata that drew the tab, so the reachable writes are the ones the client was shown.
            verify(links).link(any(), eq("requirements"), eq("217"), eq("cov"), eq("tbl"), eq("21"));
        }

        @Test
        @DisplayName("a refusal from the service is a 400 that says which value was wrong")
        void aRefusalIs400() throws Exception {
            when(links.link(any(), any(), any(), any(), any(), any()))
                    .thenThrow(new IllegalArgumentException("targetId must be a record id, got 'x'"));

            mvc.perform(post("/api/records/requirements/217/links/cov/tbl")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"targetId\":\"x\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value(
                            org.hamcrest.Matchers.containsString("must be a record id")));
        }

        @Test
        @DisplayName("⚠️ an unresolved UNKNOWN link is 502, like every other write")
        void anUnknownLinkIs502() throws Exception {
            // Probe 38 produced exactly this: the derived coverage body answered HTTP 500 and the
            // row committed. The status describes the upstream; the body's outcome is the authority.
            when(links.link(any(), any(), any(), any(), any(), any())).thenReturn(
                    new WriteDto.WriteResponse("UNKNOWN", "", false, true, "", "unresolved",
                            List.of()));

            mvc.perform(post("/api/records/requirements/217/links/cov/tbl")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"targetId\":\"21\"}"))
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.outcome").value("UNKNOWN"));
        }
    }

    @Nested
    @DisplayName("the ordinary paths")
    class HappyPaths {

        @Test
        @DisplayName("a create is 201 and returns the new id")
        void createIs201() throws Exception {
            when(records.create(any(), eq("requirements"), any())).thenReturn(committed("7001"));

            mvc.perform(post("/api/records/requirements")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"name\":\"ALTALM-x\"}}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.outcome").value("COMMITTED"))
                    .andExpect(jsonPath("$.id").value("7001"));
        }

        @Test
        @DisplayName("an update is 200 and forwards the caller's baseline values")
        void updateIs200() throws Exception {
            when(records.update(any(), eq("requirements"), eq("7001"), any(), any()))
                    .thenReturn(committed("7001"));

            mvc.perform(put("/api/records/requirements/7001")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"name\":\"new\"},"
                                    + "\"expectedValues\":{\"name\":\"old\"}}"))
                    .andExpect(status().isOk());

            // The baseline has to survive the hop. Dropping it would silently downgrade every edit
            // to last-writer-wins while the API still looked like it took one.
            // A single JSON string arrives as a one-element list: below the controller every field
            // is a list, matching ALM's model, where `values` is an array on every field.
            verify(records).update(any(), eq("requirements"), eq("7001"),
                    eq(Map.of("name", List.of("new"))), eq(Map.of("name", List.of("old"))));
        }

        @Test
        @DisplayName("omitted expectedValues arrive as an empty map, not a null that reads as one")
        void absentBaselineIsEmpty() throws Exception {
            when(records.update(any(), any(), any(), any(), any())).thenReturn(committed("7001"));

            mvc.perform(put("/api/records/requirements/7001")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"name\":\"new\"}}"))
                    .andExpect(status().isOk());

            verify(records).update(any(), any(), any(), any(), eq(Map.of()));
        }

        @Test
        @DisplayName("a delete is 200")
        void deleteIs200() throws Exception {
            when(records.delete(any(), eq("requirements"), eq("7001")))
                    .thenReturn(committed("7001"));

            mvc.perform(delete("/api/records/requirements/7001"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.outcome").value("COMMITTED"));
        }
    }

    @Nested
    @DisplayName("an UNKNOWN outcome — the status that must not be read as 'it failed'")
    class UnknownOutcome {

        @Test
        @DisplayName("an unresolved UNKNOWN is 502, and the body says UNKNOWN rather than an error")
        void unresolvedUnknownIs502() throws Exception {
            when(records.create(any(), any(), any())).thenReturn(new WriteDto.WriteResponse(
                    "UNKNOWN", null, false, false, "qccore.general-error",
                    "ALM returned a server error and the outcome is genuinely unknown", List.of()));

            mvc.perform(post("/api/records/requirements")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"name\":\"ALTALM-x\"}}"))
                    .andExpect(status().isBadGateway())
                    // ⚠️ The 502 describes the upstream, not the row. A client branching on status
                    // alone will retry a write that may already have committed; the body is what it
                    // must actually read.
                    .andExpect(jsonPath("$.outcome").value("UNKNOWN"))
                    .andExpect(jsonPath("$.verified").value(false));
        }

        @Test
        @DisplayName("a VERIFIED unknown gets the success status - proceed - but stays UNKNOWN in the body")
        void verifiedUnknownIs200() throws Exception {
            when(records.create(any(), any(), any())).thenReturn(new WriteDto.WriteResponse(
                    "UNKNOWN", "7001", true, false, "qccore.general-error",
                    "a follow-up query found the record", List.of()));

            mvc.perform(post("/api/records/requirements")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"name\":\"ALTALM-x\"}}"))
                    .andExpect(status().isCreated())
                    // The outcome does NOT get upgraded to COMMITTED. "The row exists" and "the
                    // write succeeded" are different claims and only the first has evidence.
                    .andExpect(jsonPath("$.outcome").value("UNKNOWN"))
                    .andExpect(jsonPath("$.verified").value(true))
                    .andExpect(jsonPath("$.id").value("7001"));
        }
    }

    @Nested
    @DisplayName("refusals, and keeping them distinguishable")
    class Refusals {

        @Test
        @DisplayName("a validator refusal is 422 and lists EVERY problem, not the first")
        void validationIs422() throws Exception {
            when(records.create(any(), any(), any())).thenThrow(
                    new AlmWriteValidator.RejectedException(List.of(
                            new AlmWriteValidator.Problem("nmae", "unknown-field", "no such field"),
                            new AlmWriteValidator.Problem("estimate", "not-a-number", "not a number"))));

            mvc.perform(post("/api/records/requirements")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"nmae\":\"x\",\"estimate\":\"high\"}}"))
                    .andExpect(status().isUnprocessableEntity())
                    // Not "REJECTED": this body never left the BFF, and conflating the two makes
                    // "ALM refused it" indistinguishable from "we refused to ask".
                    .andExpect(jsonPath("$.outcome").value("INVALID"))
                    .andExpect(jsonPath("$.problems.length()").value(2))
                    .andExpect(jsonPath("$.problems[0].code").value("unknown-field"))
                    .andExpect(jsonPath("$.problems[1].code").value("not-a-number"));
        }

        @Test
        @DisplayName("an ALM refusal is 400 and carries ALM's own error id")
        void almRejectionIs400() throws Exception {
            when(records.create(any(), any(), any())).thenReturn(new WriteDto.WriteResponse(
                    "REJECTED", null, false, false, "qccore.required-field-missing",
                    "Required field missing", List.of()));

            mvc.perform(post("/api/records/requirements")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"name\":\"x\"}}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.outcome").value("REJECTED"))
                    .andExpect(jsonPath("$.errorId").value("qccore.required-field-missing"));
        }

        @Test
        @DisplayName("a version conflict is 409, distinct from both refusal kinds")
        void conflictIs409() throws Exception {
            when(records.update(any(), any(), any(), any(), any()))
                    .thenThrow(new AlmStaleWriteGuard.ConflictException("'name' changed since this record was read"));

            mvc.perform(put("/api/records/requirements/7001")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"name\":\"new\"},"
                                    + "\"expectedValues\":{\"name\":\"old\"}}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error").value("version-conflict"));
        }

        @Test
        @DisplayName("a denied project is 403")
        void deniedIs403() throws Exception {
            // The message names a pseudonym rather than the project - that property belongs to
            // AlmAccessPolicy and is tested there. What this asserts is that the handler surfaces
            // it as 403 rather than letting a SecurityException become a 500.
            when(records.create(any(), any(), any())).thenThrow(
                    new AlmAccessPolicy.AccessDeniedException("WRITE DENIED: PROJECT-3 is not on the allowlist"));

            mvc.perform(post("/api/records/requirements")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"name\":\"x\"}}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("access-denied"));
        }

        @Test
        @DisplayName("a collection this API will not write is 400, naming why")
        void unwritableCollectionIs400() throws Exception {
            when(records.create(any(), eq("runs"), any())).thenThrow(
                    new IllegalArgumentException("'runs' is readable but not writable through this API"));

            mvc.perform(post("/api/records/runs")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"name\":\"x\"}}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("bad-request"));
        }

        @Test
        @DisplayName("a malformed project parameter is 400 before the service is called")
        void malformedProjectIs400() throws Exception {
            mvc.perform(post("/api/records/requirements?project=no-slash-here")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"name\":\"x\"}}"))
                    .andExpect(status().isBadRequest());

            verify(records, never()).create(any(), any(), any());
        }
    }

    @Nested
    @DisplayName("the comment route, which exists so a comment cannot take the replacing path")
    class Comments {

        @Test
        @DisplayName("a comment is 200 and goes to comment(), never to update()")
        void commentRoutes() throws Exception {
            when(records.comment(any(), any(), any(), any(), any(), any()))
                    .thenReturn(committed("7001"));

            mvc.perform(post("/api/records/requirements/7001/comments")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"comment\":\"a note\",\"author\":\"Alice\"}"))
                    .andExpect(status().isOk());

            verify(records).comment(any(), eq("requirements"), eq("7001"), eq("Alice"),
                    eq("a note"), eq(Optional.empty()));
            // update() would REPLACE the memo and delete every earlier comment, with a 200 and
            // nothing to notice (probe 30).
            verify(records, never()).update(any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("an absent author falls back to Alt-ALM rather than to the service account")
        void authorFallback() throws Exception {
            when(records.comment(any(), any(), any(), any(), any(), any()))
                    .thenReturn(committed("7001"));

            mvc.perform(post("/api/records/requirements/7001/comments")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"comment\":\"a note\"}"))
                    .andExpect(status().isOk());

            // Every write goes out under one service-account key, so ALM's identity says nothing
            // about who typed this. The banner carries a claim; naming it "Alt-ALM" is honest about
            // that, whereas borrowing the account's username would imply an authentication that
            // did not happen.
            verify(records).comment(any(), any(), any(), eq("Alt-ALM"), eq("a note"), any());
        }

        @Test
        @DisplayName("an empty comment is 400 - it would rewrite the field for nothing")
        void emptyCommentIs400() throws Exception {
            mvc.perform(post("/api/records/requirements/7001/comments")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"comment\":\"   \"}"))
                    .andExpect(status().isBadRequest());

            verify(records, never()).comment(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("an entity with no comment field is 404, which is a real answer")
        void noCommentFieldIs404() throws Exception {
            when(records.commentField(any(), eq("run-steps"))).thenReturn(Optional.empty());

            mvc.perform(get("/api/records/run-steps/comment-field"))
                    .andExpect(status().isNotFound());
        }

        @Test
        @DisplayName("the comment field is returned by name when the entity has one")
        void commentFieldIsReturned() throws Exception {
            when(records.commentField(any(), eq("defects"))).thenReturn(Optional.of("dev-comments"));

            mvc.perform(get("/api/records/defects/comment-field"))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.field").value("dev-comments"));
        }
    }

    @Nested
    @DisplayName("project resolution")
    class ProjectResolution {

        @Test
        @DisplayName("an explicit DOMAIN/PROJECT is honoured rather than silently defaulted")
        void explicitProject() throws Exception {
            when(records.delete(any(), any(), any())).thenReturn(committed("7001"));

            mvc.perform(delete("/api/records/requirements/7001?project=OTHER/PROJ2"))
                    .andExpect(status().isOk());

            verify(records).delete(eq(new AlmProjectRef("OTHER", "PROJ2")), eq("requirements"),
                    eq("7001"));
        }

        @Test
        @DisplayName("no project parameter means the credentialed one")
        void defaultProject() throws Exception {
            when(records.delete(any(), any(), any())).thenReturn(committed("7001"));

            mvc.perform(delete("/api/records/requirements/7001"))
                    .andExpect(status().isOk());

            verify(records).delete(eq(new AlmProjectRef("DOM", "PROJ")), eq("requirements"),
                    eq("7001"));
        }
    }

    @Nested
    @DisplayName("a field value is a string OR an array — the multi-value wire shape")
    class FieldValueShapes {

        @Test
        @DisplayName("an array arrives as several values, in the order sent")
        void arrayBecomesSeveralValues() throws Exception {
            when(records.update(any(), eq("requirements"), eq("7001"), any(), any()))
                    .thenReturn(committed("7001"));

            mvc.perform(put("/api/records/requirements/7001")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"target-rel\":[\"1005\",\"1006\"]}}"))
                    .andExpect(status().isOk());

            // Value order is the caller's and is passed through. Field order is re-ranked by
            // AlmEntityBody because ALM's is load-bearing; order WITHIN a field is not ours to sort.
            verify(records).update(any(), eq("requirements"), eq("7001"),
                    eq(Map.of("target-rel", List.of("1005", "1006"))), any());
        }

        @Test
        @DisplayName("an empty array clears the field")
        void emptyArrayClears() throws Exception {
            when(records.update(any(), eq("requirements"), eq("7001"), any(), any()))
                    .thenReturn(committed("7001"));

            mvc.perform(put("/api/records/requirements/7001")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"target-rel\":[]}}"))
                    .andExpect(status().isOk());

            // Empty here, turned into the single empty value probe 33 verified further down —
            // AlmEntityBody owns that translation so there is one place it happens.
            verify(records).update(any(), eq("requirements"), eq("7001"),
                    eq(Map.of("target-rel", List.of())), any());
        }

        @Test
        @DisplayName("a NUMBER is refused rather than coerced to a string")
        void numbersAreRefused() throws Exception {
            // ⚠️ toString() would turn 1005 into "1005" and 1005.0 into "1005.0", and ALM answers
            // the second with a message about the field rather than about the JSON — a long way
            // from the cause. Refusing names the actual problem.
            mvc.perform(put("/api/records/requirements/7001")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"target-rel\":[1005]}}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("a nested object is refused too, naming the field")
        void objectsAreRefused() throws Exception {
            mvc.perform(put("/api/records/requirements/7001")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fields\":{\"name\":{\"value\":\"x\"}}}"))
                    .andExpect(status().isBadRequest());
        }
    }

    @Nested
    @DisplayName("attachments")
    class Attachments {

        @Test
        @DisplayName("an upload passes the browser's filename and bytes through, 201 on commit")
        void upload() throws Exception {
            when(attachments.upload(any(), eq("requirements"), eq("7"), eq("report.pdf"), any()))
                    .thenReturn(committed("9"));

            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .multipart("/api/records/requirements/7/attachments")
                            .file(new org.springframework.mock.web.MockMultipartFile(
                                    "file", "report.pdf", "application/pdf", new byte[]{1, 2})))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").value("9"));
        }

        @Test
        @DisplayName("an unresolved UNKNOWN upload is 502 with the outcome in the body")
        void unknownUpload() throws Exception {
            when(attachments.upload(any(), any(), any(), any(), any())).thenReturn(
                    new WriteDto.WriteResponse("UNKNOWN", null, false, false, "", "unresolved",
                            List.of()));

            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .multipart("/api/records/requirements/7/attachments")
                            .file(new org.springframework.mock.web.MockMultipartFile(
                                    "file", "a.txt", "text/plain", new byte[]{1})))
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.outcome").value("UNKNOWN"));
        }

        @Test
        @DisplayName("⚠️ D1: a cross-site multipart upload is refused before the controller — nothing reaches ALM")
        void crossSiteUploadRefused() throws Exception {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .multipart("/api/records/requirements/7/attachments")
                            .file(new org.springframework.mock.web.MockMultipartFile(
                                    "file", "a.txt", "text/plain", new byte[]{1}))
                            .header("Host", "localhost:8080")
                            .header("Origin", "https://evil.example"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("cross-site-request"));
            verify(attachments, never()).upload(any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("D1: the same upload from the app's own origin goes through")
        void sameOriginUploadAllowed() throws Exception {
            when(attachments.upload(any(), any(), any(), any(), any())).thenReturn(committed("9"));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .multipart("/api/records/requirements/7/attachments")
                            .file(new org.springframework.mock.web.MockMultipartFile(
                                    "file", "a.txt", "text/plain", new byte[]{1}))
                            .header("Host", "localhost:8080")
                            .header("Origin", "http://localhost:8080"))
                    .andExpect(status().isCreated());
        }

        @Test
        @DisplayName("detach routes the attachment id, not the record id, to the delete")
        void detach() throws Exception {
            when(attachments.delete(any(), eq("requirements"), eq("7"), eq("12")))
                    .thenReturn(committed("12"));

            mvc.perform(delete("/api/records/requirements/7/attachments/12"))
                    .andExpect(status().isOk());
            verify(records, never()).delete(any(), any(), any());
        }
    }
}

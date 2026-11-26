package ai.surgeone.altalm.bff.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * Plan item D1: a request another website made a browser send is refused before it reaches a
 * controller. The case this class exists for is {@link Forgery#crossSiteMultipartUpload()} — a
 * multipart POST is a CORS "simple" request, so nothing else in the stack stops it — and its sibling
 * {@link HostCheck#rebinding()}, the one way an Origin-vs-Host comparison is fooled.
 */
class RequestOriginGuardTest {

    private static final String SERVER = "alt-alm.office:8080";

    /** The office server as the default would see it: its own name, plus loopback. */
    private static final Set<String> OWN = Set.of("alt-alm.office", "localhost", "127.0.0.1", "[::1]");

    private static RequestOriginGuard guard(List<String> hosts, List<String> origins) {
        return new RequestOriginGuard(hosts, origins, OWN);
    }

    private final RequestOriginGuard deployed = guard(List.of(), List.of());

    private static MockHttpServletRequest request(String method, String host) {
        MockHttpServletRequest r = new MockHttpServletRequest(method, "/api/records/requirements/7/attachments");
        if (host != null) {
            r.addHeader("Host", host);
        }
        return r;
    }

    private static MockHttpServletRequest write(String origin) {
        MockHttpServletRequest r = request("POST", SERVER);
        if (origin != null) {
            r.addHeader("Origin", origin);
        }
        return r;
    }

    /** Runs the filter; returns the refusal code, or null when the request reached the chain. */
    private static String run(RequestOriginGuard guard, MockHttpServletRequest r) throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();
        guard.doFilter(r, response, chain);
        if (chain.getRequest() != null) {
            return null;
        }
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentType()).startsWith("application/json");
        String body = response.getContentAsString();
        assertThat(body).contains("\"detail\":");
        return body.replaceAll("(?s).*\"error\":\"([^\"]+)\".*", "$1");
    }

    private static boolean passes(RequestOriginGuard guard, MockHttpServletRequest r) throws Exception {
        return run(guard, r) == null;
    }

    @Nested
    @DisplayName("forgeries are refused")
    class Forgery {

        @Test
        @DisplayName("⚠️ a cross-site multipart upload — the CORS simple request D1 exists for")
        void crossSiteMultipartUpload() throws Exception {
            MockHttpServletRequest r = write("https://evil.example");
            r.setContentType("multipart/form-data; boundary=x");
            assertThat(run(deployed, r)).isEqualTo("cross-site-request");
        }

        @ParameterizedTest
        @ValueSource(strings = {"PUT", "PATCH", "DELETE", "post", "delete"})
        @DisplayName("every unsafe method, whatever its case")
        void everyUnsafeMethod(String method) throws Exception {
            MockHttpServletRequest r = request(method, SERVER);
            r.addHeader("Origin", "http://evil.example");
            assertThat(run(deployed, r)).isEqualTo("cross-site-request");
        }

        @Test
        @DisplayName("Origin: null — a sandboxed frame or data: page")
        void nullOrigin() throws Exception {
            assertThat(run(deployed, write("null"))).isEqualTo("cross-site-request");
        }

        @ParameterizedTest
        @ValueSource(strings = {"not a url", "http://", "alt-alm.office:8080", "http://alt-alm.office:8080/path",
                "http://user@alt-alm.office:8080", "", "http://alt-alm.office:99999", "http://alt-alm.office:8080?x",
                "http://evil.example,alt-alm.office:8080", "1http://alt-alm.office:8080"})
        @DisplayName("a malformed Origin is refused, not ignored")
        void malformedOrigin(String origin) throws Exception {
            assertThat(run(deployed, write(origin))).isEqualTo("cross-site-request");
        }

        @Test
        @DisplayName("the same host on another port is another origin")
        void otherPort() throws Exception {
            assertThat(passes(deployed, write("http://alt-alm.office:9000"))).isFalse();
        }

        @Test
        @DisplayName("a lookalike host that merely contains the server's name")
        void lookalikeHost() throws Exception {
            assertThat(passes(deployed, write("http://alt-alm.office.evil.example:8080"))).isFalse();
        }

        @ParameterizedTest
        @ValueSource(strings = {"cross-site", "same-site", "Cross-Site"})
        @DisplayName("Sec-Fetch-Site naming another site, with no Origin")
        void fetchMetadataWithoutOrigin(String site) throws Exception {
            MockHttpServletRequest r = write(null);
            r.addHeader("Sec-Fetch-Site", site);
            assertThat(run(deployed, r)).isEqualTo("cross-site-request");
        }

        @Test
        @DisplayName("Sec-Fetch-Site cross-site wins over an Origin that happens to match")
        void fetchMetadataWinsOverOrigin() throws Exception {
            MockHttpServletRequest r = write("http://" + SERVER);
            r.addHeader("Sec-Fetch-Site", "cross-site");
            assertThat(passes(deployed, r)).isFalse();
        }
    }

    @Nested
    @DisplayName("the app's own requests pass")
    class OwnRequests {

        @Test
        @DisplayName("a same-origin write from the deployed page")
        void sameOrigin() throws Exception {
            assertThat(passes(deployed, write("http://" + SERVER))).isTrue();
            assertThat(passes(deployed, write("http://" + SERVER + "/"))).as("trailing slash").isTrue();
        }

        @Test
        @DisplayName("Sec-Fetch-Site same-origin and none are fine")
        void fetchMetadataSameOrigin() throws Exception {
            for (String site : List.of("same-origin", "none")) {
                MockHttpServletRequest r = write("http://" + SERVER);
                r.addHeader("Sec-Fetch-Site", site);
                assertThat(passes(deployed, r)).as(site).isTrue();
            }
        }

        @Test
        @DisplayName("hosts compare case-insensitively, default ports are stripped")
        void normalisation() throws Exception {
            MockHttpServletRequest r = request("POST", "Alt-ALM.Office:80");
            r.addHeader("Origin", "http://alt-alm.office");
            assertThat(passes(deployed, r)).isTrue();

            MockHttpServletRequest tls = request("POST", "alt-alm.office");
            tls.setScheme("https");
            tls.addHeader("Origin", "https://alt-alm.office:443");
            assertThat(passes(deployed, tls)).isTrue();
        }

        @Test
        @DisplayName("the scheme is not compared, so a TLS-terminating proxy keeps working")
        void schemeIgnored() throws Exception {
            MockHttpServletRequest r = request("POST", "alt-alm.office");
            r.addHeader("Origin", "https://alt-alm.office");
            assertThat(passes(deployed, r)).isTrue();
        }

        @Test
        @DisplayName("an IPv6 literal")
        void ipv6() throws Exception {
            MockHttpServletRequest r = request("POST", "[::1]:8080");
            r.addHeader("Origin", "http://[::1]:8080");
            assertThat(passes(deployed, r)).isTrue();
        }

        @ParameterizedTest
        @ValueSource(strings = {"alm_box.corp", "srv.2b", "alm.corp.1x"})
        @DisplayName("names java.net.URI cannot parse — underscore, a top label starting with a digit")
        void namesUriRejects(String name) throws Exception {
            RequestOriginGuard g = guard(List.of(name + ":8080"), List.of());
            MockHttpServletRequest r = request("POST", name + ":8080");
            r.addHeader("Origin", "http://" + name + ":8080");
            assertThat(passes(g, r)).isTrue();
        }

        @Test
        @DisplayName("no Origin and no Sec-Fetch-Site: curl, scripts, tests — not a page, not a forgery")
        void nonBrowserClient() throws Exception {
            assertThat(passes(deployed, write(null))).isTrue();
        }

        @Test
        @DisplayName("reads are never checked for origin — a cross-site GET changes nothing")
        void readsPass() throws Exception {
            MockHttpServletRequest r = request("GET", SERVER);
            r.addHeader("Origin", "https://evil.example");
            r.addHeader("Sec-Fetch-Site", "cross-site");
            assertThat(passes(deployed, r)).isTrue();
        }
    }

    @Nested
    @DisplayName("allowed-origins")
    class AllowedOrigins {

        private final RequestOriginGuard dev = guard(List.of(), List.of("http://localhost:5173"));

        @Test
        @DisplayName("a configured origin passes — with the same-site label a browser actually sends")
        void configuredOrigin() throws Exception {
            MockHttpServletRequest r = request("POST", "localhost:8080");
            r.addHeader("Origin", "http://localhost:5173");
            r.addHeader("Sec-Fetch-Site", "same-site"); // localhost is trustworthy; ports do not make a site
            assertThat(passes(dev, r)).isTrue();
            assertThat(passes(deployed, r)).as("without the entry").isFalse();
        }

        @Test
        @DisplayName("it trusts that exact origin only — another port on the same host is still refused")
        void exactOnly() throws Exception {
            MockHttpServletRequest r = request("POST", "localhost:8080");
            r.addHeader("Origin", "http://localhost:5174");
            r.addHeader("Sec-Fetch-Site", "same-site");
            assertThat(passes(dev, r)).isFalse();
        }
    }

    @Nested
    @DisplayName("the Host check — DNS rebinding")
    class HostCheck {

        @Test
        @DisplayName("⚠️ a rebinding page agrees with itself — Host and Origin match — and is refused by default, reads included")
        void rebinding() throws Exception {
            MockHttpServletRequest w = request("POST", "evil.example:8080");
            w.addHeader("Origin", "http://evil.example:8080");
            assertThat(run(deployed, w)).isEqualTo("unknown-host");
            assertThat(run(deployed, request("GET", "evil.example:8080"))).isEqualTo("unknown-host");

            RequestOriginGuard off = guard(List.of("*"), List.of());
            assertThat(passes(off, w)).as("why the check exists: with it off, the rebinding write passes").isTrue();
        }

        @Test
        @DisplayName("by default the machine's own names pass on any port")
        void ownNamesByDefault() throws Exception {
            assertThat(passes(deployed, request("GET", "ALT-ALM.office:8080"))).isTrue();
            assertThat(passes(deployed, request("GET", "localhost:5173"))).isTrue();
            assertThat(passes(deployed, request("GET", "127.0.0.1"))).isTrue();
        }

        @Test
        @DisplayName("a configured list replaces the default, and compares hostnames — not ports")
        void configuredList() throws Exception {
            RequestOriginGuard pinned = guard(List.of("alm-ui.corp", "10.0.0.5:8080", "tls.corp:443"), List.of());
            assertThat(passes(pinned, request("GET", "alm-ui.corp:8080"))).as("portless entry, :8080 request").isTrue();
            assertThat(passes(pinned, request("GET", "10.0.0.5"))).isTrue();
            MockHttpServletRequest tls = request("GET", "tls.corp");
            tls.setScheme("https");
            assertThat(passes(pinned, tls)).as(":443 entry, browser omits the port").isTrue();
            assertThat(passes(pinned, request("GET", "alt-alm.office:8080"))).as("default no longer applies").isFalse();
        }

        @Test
        @DisplayName("without a Host header, the container's server name is used")
        void missingHostHeader() throws Exception {
            MockHttpServletRequest r = new MockHttpServletRequest("GET", "/api/modules");
            r.setServerName("localhost");
            assertThat(passes(deployed, r)).isTrue();
            r.setServerName("evil.example");
            assertThat(passes(deployed, r)).isFalse();
        }

        @Test
        @DisplayName("an unparseable Host is refused")
        void garbageHost() throws Exception {
            assertThat(passes(deployed, request("GET", "alt-alm.office:8080/x"))).isFalse();
        }

        @Test
        @DisplayName("the real default includes loopback")
        void realOwnNames() {
            assertThat(RequestOriginGuard.ownNames()).contains("localhost", "127.0.0.1", "[::1]");
        }
    }

    @Nested
    @DisplayName("configuration")
    class Configuration {

        @Test
        @DisplayName("the production constructor binds both comma lists from the environment")
        void bindsFromEnvironment() throws Exception {
            MockEnvironment env = new MockEnvironment()
                    .withProperty("alt-alm.security.allowed-hosts", "alm-ui.corp:8080, 10.0.0.5")
                    .withProperty("alt-alm.security.allowed-origins", "http://localhost:5173");
            RequestOriginGuard g = new RequestOriginGuard(env);

            assertThat(passes(g, request("GET", "alm-ui.corp:8080"))).isTrue();
            assertThat(passes(g, request("GET", "10.0.0.5:8080"))).isTrue();
            assertThat(passes(g, request("GET", "evil.example:8080"))).as("the list was read").isFalse();

            MockHttpServletRequest r = request("POST", "10.0.0.5:8080");
            r.addHeader("Origin", "http://localhost:5173");
            assertThat(passes(g, r)).as("allowed-origins was read").isTrue();
        }

        @Test
        @DisplayName("an entry that does not parse fails startup rather than allowing everything")
        void badConfiguration() {
            assertThatThrownBy(() -> guard(List.of("http://has-a-scheme/"), List.of()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("allowed-hosts");
            assertThatThrownBy(() -> guard(List.of(), List.of("localhost:5173")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("allowed-origins");
        }
    }
}

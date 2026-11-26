package ai.surgeone.altalm.bff.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Refuses a request another website made a browser send (plan item D1, 2026-11-26).
 *
 * <p><strong>Why this exists.</strong> Alt-ALM runs on the office LAN with no login, by user decision
 * (ADR 0004 Addendum 2): anyone who can open the page may write, and that is accepted. What that
 * decision does <em>not</em> cover is a page on some outside website, open in an office browser,
 * making that browser talk to the BFF. {@code POST …/attachments} is {@code multipart/form-data} — a
 * CORS "simple" request, sent with no preflight — so without this check a hostile page could upload a
 * file into any enrolled project. The JSON routes are already protected by their preflight, which
 * fails for want of CORS configuration; this guard does not rely on that.
 *
 * <h2>1. Host check — every method, on by default</h2>
 * <p>An Origin-vs-Host comparison alone has a known hole: <em>DNS rebinding</em>. A page at
 * {@code evil.example:8080} whose name is re-pointed at the office server sends a {@code Host} and an
 * {@code Origin} that agree, and the browser, believing it same-origin, lets it read responses as well
 * as write. The defence is to know the server's own names and refuse any other {@code Host}.
 * <ul>
 *   <li>{@code alt-alm.security.allowed-hosts} lists them. <strong>Hostnames are compared, not
 *       ports</strong>: a rebinding attacker controls the name, never the port, and comparing ports
 *       only creates ways to lock real users out ({@code :443} vs none, {@code servername} vs
 *       {@code servername:8080}). A {@code :port} in an entry is accepted and ignored.</li>
 *   <li>When it is <strong>unset</strong>, the default is this machine's own names: the loopback
 *       names, its hostname and canonical name, and the address of every network interface. Users
 *       reaching the server by machine name or IP need no configuration; a DNS alias does, and
 *       forgetting it shows up as a loud 403 on the first page load rather than a silent hole.</li>
 *   <li>{@code *} turns the check off — an explicit, logged choice, never a default.</li>
 * </ul>
 *
 * <h2>2. Origin check — POST / PUT / PATCH / DELETE</h2>
 * <ol>
 *   <li>An {@code Origin} listed in {@code alt-alm.security.allowed-origins} passes. It is consulted
 *       first, so an explicitly trusted origin is not undone by step 2 — browsers label a different
 *       port on {@code localhost} as {@code same-site}.</li>
 *   <li>{@code Sec-Fetch-Site} of {@code cross-site} or {@code same-site} is refused. ⚠️ Browsers send
 *       Fetch Metadata only to <em>potentially trustworthy</em> origins (HTTPS or localhost), so on the
 *       office deployment — plain HTTP to a server name — it is normally absent and step 3 is the check
 *       that works there.</li>
 *   <li>An {@code Origin}, when present, must name this server: its host and port must equal the
 *       request's {@code Host}. {@code Origin: null} (sandboxed frames, {@code data:} pages) and a
 *       malformed value are refused. Every current browser sends {@code Origin} on a cross-origin
 *       form post.</li>
 *   <li>With neither header the request did not come from a web page (curl, scripts, tests) and is
 *       not a forgery — it passes. Reaching the BFF at all is the LAN decision.</li>
 * </ol>
 *
 * <p>Default ports ({@code :80} for http, {@code :443} for https) are stripped before Origin and Host
 * are compared, because browsers omit them from {@code Origin}; hosts compare case-insensitively; the
 * scheme is not compared, so a TLS-terminating proxy does not break same-origin writes. Hosts are
 * parsed by hand rather than with {@code java.net.URI}, whose RFC 2396 grammar rejects real names
 * (an underscore, a top label starting with a digit) that browsers and Tomcat accept.
 *
 * <p>The refusal happens in a servlet filter — before the dispatcher parses a multipart body — as a 403
 * with JSON the SPA recognises. Nothing reaches ALM.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestOriginGuard extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(RequestOriginGuard.class);

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    /** {@code [ipv6]}, or a name/IPv4 of letters, digits and {@code . _ ~ % -}; then an optional port. */
    private static final Pattern AUTHORITY =
            Pattern.compile("^(\\[[0-9A-Fa-f:.]+\\]|[A-Za-z0-9._~%-]+)(?::(\\d{1,5}))?$");

    private static final String ANY_HOST = "*";

    /** Hostnames only (no ports), lower-cased. Null means the host check is off. */
    private final Set<String> allowedHosts;
    /** {@code host[:port]} in the normal form {@link #authority} produces. */
    private final Set<String> allowedOrigins;

    @Autowired // two constructors: Spring must be told which one is the bean's
    public RequestOriginGuard(Environment environment) {
        this(bindList(environment, "alt-alm.security.allowed-hosts"),
                bindList(environment, "alt-alm.security.allowed-origins"),
                RequestOriginGuard::ownNames);
    }

    /** For tests: the two lists as they would arrive from configuration, with a fixed set of own names. */
    RequestOriginGuard(List<String> allowedHosts, List<String> allowedOrigins, Set<String> ownNames) {
        this(allowedHosts, allowedOrigins, () -> ownNames);
    }

    private RequestOriginGuard(List<String> hosts, List<String> origins,
            java.util.function.Supplier<Set<String>> ownNames) {
        List<String> entries = hosts.stream().map(String::trim).filter(e -> !e.isEmpty()).toList();
        if (entries.contains(ANY_HOST)) {
            this.allowedHosts = null;
            LOG.warn("alt-alm.security.allowed-hosts=* — the Host check is OFF; DNS rebinding is not defended");
        } else if (entries.isEmpty()) {
            this.allowedHosts = Collections.unmodifiableSet(ownNames.get());
            LOG.info("alt-alm.security.allowed-hosts is unset; allowing this machine's own {} names. "
                    + "Add any DNS alias users type to reach the server.", allowedHosts.size());
        } else {
            Set<String> names = new LinkedHashSet<>();
            for (String e : entries) {
                names.add(parseAuthority(e).map(Authority::host)
                        .orElseThrow(() -> badEntry("allowed-hosts", "host or host:port", e)));
            }
            this.allowedHosts = Collections.unmodifiableSet(names);
        }
        Set<String> o = new LinkedHashSet<>();
        for (String e : origins.stream().map(String::trim).filter(x -> !x.isEmpty()).toList()) {
            o.add(originAuthority(e).orElseThrow(() -> badEntry("allowed-origins", "scheme://host[:port]", e)));
        }
        this.allowedOrigins = Collections.unmodifiableSet(o);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        Optional<Refusal> refusal = refusalFor(request);
        if (refusal.isPresent()) {
            LOG.warn("Refused {} {}: {} (Host={}, Origin={}, Sec-Fetch-Site={})", request.getMethod(),
                    request.getRequestURI(), refusal.get().reason(), request.getHeader("Host"),
                    request.getHeader("Origin"), request.getHeader("Sec-Fetch-Site"));
            refuse(response, refusal.get());
            return;
        }
        chain.doFilter(request, response);
    }

    /** Why a request was refused: the code goes to the browser, the reason only to the log. */
    record Refusal(String code, String reason) {
    }

    /** Empty when the request may proceed. */
    Optional<Refusal> refusalFor(HttpServletRequest request) {
        String scheme = request.getScheme() == null ? "http" : request.getScheme();
        // HTTP/1.1 always carries Host; without one (HTTP/1.0, MockMvc) use what the container resolved.
        String hostHeader = request.getHeader("Host");
        Optional<String> host = hostHeader != null
                ? parseAuthority(hostHeader).map(a -> authority(a, scheme))
                : Optional.ofNullable(request.getServerName())
                        .flatMap(n -> parseAuthority(n.contains(":") && !n.startsWith("[") ? "[" + n + "]" : n))
                        .map(a -> authority(new Authority(a.host(), request.getServerPort()), scheme));

        if (allowedHosts != null
                && (host.isEmpty() || !allowedHosts.contains(hostOnly(host.get())))) {
            return Optional.of(new Refusal("unknown-host", "Host is not one of this server's names"));
        }
        if (SAFE_METHODS.contains(request.getMethod().toUpperCase(Locale.ROOT))) {
            return Optional.empty();
        }

        String origin = request.getHeader("Origin");
        Optional<String> originAuthority = origin == null ? Optional.empty() : originAuthority(origin);
        if (originAuthority.isPresent() && allowedOrigins.contains(originAuthority.get())) {
            return Optional.empty();
        }

        String site = request.getHeader("Sec-Fetch-Site");
        if (site != null) {
            String s = site.trim().toLowerCase(Locale.ROOT);
            if (s.equals("cross-site") || s.equals("same-site")) {
                return Optional.of(new Refusal("cross-site-request", "Sec-Fetch-Site is " + s));
            }
        }
        if (origin == null) {
            return Optional.empty(); // not sent by a web page: no forgery to stop
        }
        if (originAuthority.isEmpty()) {
            return Optional.of(new Refusal("cross-site-request", "Origin is null or malformed"));
        }
        if (host.isPresent() && host.get().equals(originAuthority.get())) {
            return Optional.empty();
        }
        return Optional.of(new Refusal("cross-site-request", "Origin is another site"));
    }

    private static void refuse(HttpServletResponse response, Refusal refusal) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        // Fixed text: the reason goes to the log, not back to a page that may be hostile.
        String detail = refusal.code().equals("unknown-host")
                ? "Alt-ALM was reached by a server name it does not recognise, so it refused the request. "
                        + "If this is the right server, an administrator needs to add the name to "
                        + "alt-alm.security.allowed-hosts."
                : "Alt-ALM refused a request that came from another website. Nothing was sent to ALM.";
        response.getWriter().write("{\"error\":\"" + refusal.code() + "\",\"detail\":\"" + detail + "\"}");
    }

    // ---------------------------------------------------------------------------------------------
    // Parsing. Pure functions, package-private for tests.

    record Authority(String host, int port) {
    }

    /** {@code host}, {@code host:port}, {@code [v6]} or {@code [v6]:port}; empty if it is anything else. */
    static Optional<Authority> parseAuthority(String value) {
        if (value == null) {
            return Optional.empty();
        }
        Matcher m = AUTHORITY.matcher(value.trim());
        if (!m.matches()) {
            return Optional.empty();
        }
        String host = m.group(1).toLowerCase(Locale.ROOT);
        int port = -1;
        if (m.group(2) != null) {
            port = Integer.parseInt(m.group(2));
            if (port < 1 || port > 65535) {
                return Optional.empty();
            }
        }
        return Optional.of(new Authority(host, port));
    }

    /**
     * {@code scheme://host[:port]} → {@code host[:port]} in normal form. Empty for {@code "null"}, for
     * anything carrying a path, query, fragment or credentials, and for anything unparseable.
     */
    static Optional<String> originAuthority(String origin) {
        String o = origin.trim();
        int sep = o.indexOf("://");
        if (sep <= 0) {
            return Optional.empty();
        }
        String scheme = o.substring(0, sep).toLowerCase(Locale.ROOT);
        if (!scheme.matches("[a-z][a-z0-9+.-]*")) {
            return Optional.empty();
        }
        String rest = o.substring(sep + 3);
        if (rest.endsWith("/")) {
            rest = rest.substring(0, rest.length() - 1); // a bare trailing slash is still just an origin
        }
        if (rest.isEmpty() || rest.contains("/") || rest.contains("?") || rest.contains("#")
                || rest.contains("@")) {
            return Optional.empty();
        }
        return parseAuthority(rest).map(a -> authority(a, scheme));
    }

    /** Lower-cased {@code host[:port]}, with the scheme's default port stripped. */
    static String authority(Authority a, String scheme) {
        String sch = scheme.toLowerCase(Locale.ROOT);
        boolean defaultPort = a.port() == -1
                || (a.port() == 80 && sch.equals("http"))
                || (a.port() == 443 && sch.equals("https"));
        return defaultPort ? a.host() : a.host() + ":" + a.port();
    }

    /** {@code host[:port]} → {@code host}, keeping an IPv6 literal's brackets. */
    private static String hostOnly(String authority) {
        if (authority.startsWith("[")) {
            return authority.substring(0, authority.indexOf(']') + 1);
        }
        int colon = authority.lastIndexOf(':');
        return colon < 0 ? authority : authority.substring(0, colon);
    }

    /**
     * This machine's own names, the default host allowlist. Every lookup is best-effort: a machine
     * whose hostname does not resolve still gets loopback and its interface addresses.
     */
    static Set<String> ownNames() {
        Set<String> names = new LinkedHashSet<>(List.of("localhost", "127.0.0.1", "[::1]"));
        try {
            InetAddress local = InetAddress.getLocalHost();
            addName(names, local.getHostName());
            addName(names, local.getCanonicalHostName());
        } catch (IOException e) {
            LOG.debug("Could not resolve this machine's own hostname", e);
        }
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress address : Collections.list(nic.getInetAddresses())) {
                    String a = address.getHostAddress();
                    int zone = a.indexOf('%');
                    if (zone >= 0) {
                        a = a.substring(0, zone); // fe80::1%eth0 → fe80::1; browsers send no zone
                    }
                    addName(names, a.contains(":") ? "[" + a + "]" : a);
                }
            }
        } catch (SocketException | NullPointerException e) {
            LOG.debug("Could not list network interfaces", e);
        }
        return names;
    }

    private static void addName(Set<String> names, String name) {
        if (name != null && !name.isBlank()) {
            parseAuthority(name).ifPresent(a -> names.add(a.host()));
        }
    }

    private static List<String> bindList(Environment environment, String key) {
        return Binder.get(environment).bind(key, String[].class).map(List::of).orElse(List.of());
    }

    private static IllegalStateException badEntry(String key, String shape, String entry) {
        // Fail startup rather than silently allowing nothing — or everything.
        return new IllegalStateException("alt-alm.security." + key + " has an entry that is not a valid "
                + shape + ": " + entry);
    }
}

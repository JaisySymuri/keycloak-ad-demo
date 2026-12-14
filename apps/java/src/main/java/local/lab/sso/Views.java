package local.lab.sso;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/** HTML for the Java app. The Node and PHP apps render the same layout, so the three look alike. */
@Component
public class Views {

    private static final long SSO_GAP = 15;   // seconds between password entry and token issue above which the login counts as SSO
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);

    private final String css;
    private final Map<String, String> apps = new LinkedHashMap<>();

    public Views(@Value("${NODE_URL}") String node, @Value("${JAVA_URL}") String java, @Value("${PHP_URL}") String php) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/style.css")) {
            css = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        apps.put("Node.js", node);
        apps.put("Java", java);
        apps.put("PHP", php);
    }

    static String esc(Object o) { return o == null ? "" : HtmlUtils.htmlEscape(String.valueOf(o)); }
    static String utc(Instant t) { return t == null ? "" : UTC.format(t); }
    static String ago(long s) { return s < 120 ? s + " s" : Math.round(s / 60.0) + " min"; }

    public String page(HttpServletRequest req, String title, OidcUser user, String body) {
        String links = apps.entrySet().stream()
            .map(e -> "<a class=\"" + ("Java".equals(e.getKey()) ? "me" : "") + "\" href=\"" + esc(e.getValue()) + "/\">" + e.getKey() + "</a>")
            .collect(Collectors.joining());
        String who;
        if (user != null) {
            CsrfToken csrf = (CsrfToken) req.getAttribute(CsrfToken.class.getName());
            who = "<span class=\"who\">" + esc(user.getPreferredUsername()) + "</span>"
                + "<form method=\"post\" action=\"/logout\">"
                + (csrf != null ? "<input type=\"hidden\" name=\"" + esc(csrf.getParameterName()) + "\" value=\"" + esc(csrf.getToken()) + "\">" : "")
                + "<button>Log out</button></form>";
        } else {
            who = "<a class=\"btn\" href=\"/login\">Log in</a>";
        }
        return "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<title>" + esc(title) + " · SSO test · Java</title><style>:root{--c:#e76f00}" + css + "</style></head><body>"
            + "<header><span class=\"badge\">Java app</span>"
            + "<nav><a href=\"/\">Home</a><a href=\"/admin\">Admin</a></nav>"
            + "<span class=\"apps\">Apps: " + links + "</span>" + who
            + "</header><main>" + body + "</main></body></html>";
    }

    public String userCard(OidcUser u) {
        List<String> groups = groups(u);
        String g = groups.isEmpty() ? "<i>none</i>"
            : groups.stream().map(x -> "<span class=\"tag\">" + esc(x) + "</span>").collect(Collectors.joining());
        String name = String.join(" ", nz(u.getGivenName()), nz(u.getFamilyName())).trim();
        return "<div class=\"card\"><h2>Signed in as " + esc(u.getPreferredUsername()) + "</h2><table>"
            + "<tr><th>Username</th><td>" + esc(u.getPreferredUsername()) + "</td></tr>"
            + "<tr><th>Name</th><td>" + esc(name) + "</td></tr>"
            + "<tr><th>Email</th><td>" + esc(u.getEmail()) + "</td></tr>"
            + "<tr><th>Groups</th><td>" + g + "</td></tr>"
            + "<tr><th>User id (sub)</th><td><code>" + esc(u.getSubject()) + "</code></td></tr></table></div>";
    }

    public String ssoCard(OidcUser u) {
        var idToken = u.getIdToken();
        Instant authTime = idToken.getAuthenticatedAt();
        Instant iat = idToken.getIssuedAt();
        long gap = (authTime != null && iat != null) ? iat.getEpochSecond() - authTime.getEpochSecond() : 0;
        boolean sso = authTime != null && gap > SSO_GAP;
        String h = sso ? "✔ Signed in by SSO: no password was asked for this app" : "You entered your password for this login";
        String p = sso
            ? "Keycloak already had a session for you (password entered " + ago(gap) + " before this app's login), so it sent you straight back."
            : "This app started the Keycloak session. Now open the other apps above: they should log you in without a password prompt.";
        return "<div class=\"card " + (sso ? "good" : "info") + "\"><h2>" + h + "</h2><p>" + p + "</p><table>"
            + "<tr><th>Keycloak session id (sid)</th><td><code>" + esc(idToken.getClaimAsString("sid")) + "</code></td></tr>"
            + "<tr><th>Password entered at (auth_time)</th><td>" + utc(authTime) + "</td></tr>"
            + "<tr><th>This app's tokens issued at (iat)</th><td>" + utc(iat) + "</td></tr></table>"
            + "<p class=\"who\">SSO works when all three apps show the <b>same session id</b> and the <b>same password time</b>.</p></div>";
    }

    public String claimsTable(Map<String, Object> claims) {
        StringBuilder sb = new StringBuilder("<table>");
        claims.forEach((k, v) -> sb.append("<tr><th>").append(esc(k)).append("</th><td><code>")
            .append(esc(v instanceof Instant i ? i.getEpochSecond() + "  (" + utc(i) + ")" : v)).append("</code></td></tr>"));
        return sb.append("</table>").toString();
    }

    /** AccessDeniedHandler: a signed-in user without KC-Admins gets a 403 page. */
    public void forbidden(HttpServletRequest req, HttpServletResponse res, AccessDeniedException e) throws IOException {
        OidcUser u = SecurityContextHolder.getContext().getAuthentication() != null
            && SecurityContextHolder.getContext().getAuthentication().getPrincipal() instanceof OidcUser o ? o : null;
        String body;
        if (u != null) {
            List<String> groups = groups(u);
            body = "<div class=\"card bad\"><h2>403 Forbidden</h2><p>You are signed in as <b>" + esc(u.getPreferredUsername())
                + "</b>, but the admin page needs group <b>" + SecurityConfig.ADMIN_GROUP + "</b>.</p><p>Your groups: "
                + (groups.isEmpty() ? "<i>none</i>" : esc(String.join(", ", groups))) + "</p></div>";
        } else {
            body = "<div class=\"card bad\"><h2>403 Forbidden</h2><p>" + esc(e.getMessage()) + "</p></div>";
        }
        res.setStatus(HttpServletResponse.SC_FORBIDDEN);
        res.setContentType("text/html;charset=UTF-8");
        res.getWriter().write(page(req, "Forbidden", u, body));
    }

    static List<String> groups(OidcUser u) {
        List<String> g = u.getIdToken().getClaimAsStringList("groups");
        return g == null ? List.of() : g;
    }

    private static String nz(String s) { return s == null ? "" : s; }
}

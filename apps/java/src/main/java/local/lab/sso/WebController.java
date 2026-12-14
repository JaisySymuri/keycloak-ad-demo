package local.lab.sso;

import java.net.URI;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.WebAttributes;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class WebController {

    private final Views views;

    public WebController(Views views) { this.views = views; }

    @GetMapping(value = "/", produces = MediaType.TEXT_HTML_VALUE)
    public String home(HttpServletRequest req, @AuthenticationPrincipal OidcUser user) {
        if (user == null) {
            return views.page(req, "Home", null, """
                <div class="card"><h2>You are not logged in</h2>
                  <p>Click <b>Log in</b> to sign in with your AD account through Keycloak.
                  If you already signed in to one of the other apps in this browser, you will come straight back
                  without a password prompt. That's SSO.</p>
                  <a class="btn" href="/login">Log in</a></div>""");
        }
        return views.page(req, "Home", user, views.userCard(user) + views.ssoCard(user));
    }

    /** Only reached by members of KC-Admins (see SecurityConfig); others get the 403 page. */
    @GetMapping(value = "/admin", produces = MediaType.TEXT_HTML_VALUE)
    public String admin(HttpServletRequest req, @AuthenticationPrincipal OidcUser user) {
        return views.page(req, "Admin", user,
            "<div class=\"card good\"><h2>Admin area</h2><p>Access granted: <b>" + Views.esc(user.getPreferredUsername())
            + "</b> is a member of <b>" + SecurityConfig.ADMIN_GROUP + "</b>.</p></div>"
            + "<div class=\"card\"><h2>All ID token claims</h2>" + views.claimsTable(user.getIdToken().getClaims()) + "</div>");
    }

    /** Our "login page": go straight to Keycloak (the only identity provider). */
    @GetMapping("/login")
    public ResponseEntity<Void> login() {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create("/oauth2/authorization/keycloak")).build();
    }

    @GetMapping(value = "/login-error", produces = MediaType.TEXT_HTML_VALUE)
    public String loginError(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        Object ex = s == null ? null : s.getAttribute(WebAttributes.AUTHENTICATION_EXCEPTION);
        String msg = ex instanceof AuthenticationException ae ? ae.getMessage() : "Login failed.";
        return views.page(req, "Error", null, "<div class=\"card bad\"><h2>Login error</h2><pre>" + Views.esc(msg)
            + "</pre><a class=\"btn\" href=\"/\">Back to home</a></div>");
    }
}

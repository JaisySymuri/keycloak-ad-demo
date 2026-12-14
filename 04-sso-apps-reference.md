# 04 · SSO apps: how they work

Reference for the three apps set up in [03-sso-apps-setup.md](03-sso-apps-setup.md).
Read this to understand or change the apps. It isn't needed to reproduce the setup.

## Pages (the same in all three apps)

| Page | What it does |
|---|---|
| `/` Home | Logged out: a **Log in** button. Logged in: username, name, email, groups, `sub`, and the **SSO panel** |
| `/admin` | AD group `KC-Admins` only: lists every ID token claim. Anyone else signed in gets a **403** page that lists their groups |
| **Log out** button | Ends the app's session, then sends the browser to Keycloak's end-session endpoint (`id_token_hint` + `post_logout_redirect_uri`) |
| Header | Links to the other two apps, so moving between apps is one click |

**SSO panel:**
- **Blue:** *"You entered your password for this login"*. Keycloak issued this app's tokens within 15 s of the password entry.
- **Green:** *"✔ Signed in by SSO"*. The tokens came more than 15 s after the password was entered, so Keycloak reused an existing session.
- The panel also shows the Keycloak session id (`sid`), the password time (`auth_time`) and the time this app's tokens were issued (`iat`).
  When SSO works, all three apps show the same `sid` and `auth_time`.

## Stack and code

| App | Client | Port | Stack | Code |
|---|---|---|---|---|
| Node.js | `sso-node` | 3001 | Node 26 LTS, express 5, express-session, openid-client 6, jose 6 | [apps/node/app.js](apps/node/app.js), [views.js](apps/node/views.js) |
| Java | `sso-java` | 8081 | Java 17, Spring Boot 4.1, Spring Security OAuth2 Client | [SecurityConfig.java](apps/java/src/main/java/local/lab/sso/SecurityConfig.java), [WebController.java](apps/java/src/main/java/local/lab/sso/WebController.java), [Views.java](apps/java/src/main/java/local/lab/sso/Views.java), [application.yml](apps/java/src/main/resources/application.yml) |
| PHP | `sso-php` | 8082 | PHP 8.1 built-in web server, jumbojett/openid-connect-php 1.0 | [apps/php/public/index.php](apps/php/public/index.php) (front controller), [src/views.php](apps/php/src/views.php) |

The three apps share one stylesheet design (`apps/php/src/style.css`, also copied into the Java resources and the Node views), so they look alike.

## Files in the project

| Path | Purpose |
|---|---|
| `apps.env` | Shared, non-secret settings: issuer, CA file, the three app URLs |
| `apps/<app>/.env` | Secrets (`KC_CLIENT_SECRET`, plus `SESSION_SECRET` for Node). Mode 600, git-ignored. Templates: `.env.example` |
| `run-node.sh`, `run-java.sh`, `run-php.sh` | Load `apps.env` and `.env`, check that Keycloak resolves and its TLS verifies, then start the app |
| `lib-run.sh` | Helpers shared by the run scripts |
| `keycloak-clients/*.json` | The three Keycloak clients, ready to import |
| `lab-root-ca.pem` | `LAB-ROOT-CA` certificate, trusted by all three apps |
| `logs/` | App output when started as in doc 03 B8 |

## How each requirement is met

| Requirement | Node.js | Java | PHP |
|---|---|---|---|
| Discover endpoints from the issuer | `oidc.discovery()` on first use | `issuer-uri` at startup | jumbojett discovery |
| PKCE S256 + state + nonce | explicit | `OAuth2AuthorizationRequestCustomizers.withPkce()` | `setCodeChallengeMethod('S256')` |
| Verify the ID token (signature, iss, aud, exp, nonce) | openid-client | Spring Security | jumbojett |
| New session id after login | `req.session.regenerate()` | Spring's session-fixation protection | `session_regenerate_id(true)` |
| `/admin` only for `KC-Admins` | checks the `groups` claim | `groups` → authority `GROUP_KC-Admins` | checks the `groups` claim |
| Logout | POST `/logout` | POST `/logout` with CSRF token, `OidcClientInitiatedLogoutSuccessHandler` | POST `/logout` |
| Back-channel logout | `POST /backchannel-logout`: verified with jose (JWKS, iss, aud, events, no nonce), sessions found by `sid` | Spring `oidcLogout().backChannel()` | `POST /backchannel-logout.php`: `verifyLogoutToken()`, sessions found by `sid` (files in `apps/php/var/sid-map/`) |
| Trust `LAB-ROOT-CA` | `NODE_EXTRA_CA_CERTS` | `apps/java/truststore.p12` (JDK CAs + LAB-ROOT-CA, created by `run-java.sh`) | `setCertPath()` |

## Design notes

- **Cookie names:** browsers share cookies across ports on the same host, so each app's session cookie has its own name
  (`sso_node_session`, `JSESSIONID`, `sso_php_session`). That stops the apps overwriting each other's sessions.
- **Logout is a POST:** cookies are `SameSite=Lax`, so a link or form on another site can't log you out.
- **Sessions:** kept in memory (Node, Java) or in files under `apps/php/var/` (PHP). Restarting an app logs everyone out of
  that app only; the Keycloak SSO session continues.
- **Secrets:** read only from the environment (`.env`), never from code.
- **Test-only choices:** plain HTTP and PHP's built-in server. For real use, put the apps behind HTTPS with `Secure`
  cookies, and use a shared session store (e.g. Redis) so back-channel logout works across restarts and multiple instances.
  Hardening before production is in [06-sso-design-plan.md §8](06-sso-design-plan.md).

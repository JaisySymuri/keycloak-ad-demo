# 06 · Design plan: Single Sign-On with Keycloak + AD users (realm `jaisy`) for Node.js, Java and PHP apps

> **Reference: the design written before the build.** To reproduce the setup, follow docs 01–03; where this plan
> differs from them, they are correct. Differences: the finished apps are in `apps/` (Spring Boot 4.1, not 3;
> back-channel logout implemented in all three), and the clients are imported from `keycloak-clients/`.
> This doc remains the reference for the design, for hardening (§8), and for the optional Kerberos desktop SSO (§9, not done).


**Goal:** users from AD (`lab.local`) sign in **once** and are then logged in to three web apps (Node.js, Java, PHP).
Signing out of one signs them out of all. Optionally, users on domain-joined Windows PCs sign in **without typing a
password** (Kerberos).

Builds on the finished AD integration (see [02-keycloak-ad-integration.md](02-keycloak-ad-integration.md)): realm `jaisy`, provider `lab-ad` over
LDAPS, AD groups in Keycloak.

## 1. How it works

```
             ┌──────────── realm jaisy (keycloak.company.local:8443) ────────────┐
 browser ──► │ login page / Kerberos ──► lab-ad (LDAPS) ──► AD WIN-N1DE007DP7R     │
   ▲  │      │ SSO session cookie (one login for all apps)                        │
   │  │      └─────▲───────────────────▲───────────────────▲──────────────────────┘
   │  │   OIDC     │ code flow+PKCE    │                   │
   │  └──► Node.js app (sso-node) · Java/Spring app (sso-java) · PHP app (sso-php)
   │        each app keeps its own session and reads username, email and groups from the ID token
```

- **Protocol:** OpenID Connect, Authorization Code flow with PKCE (S256). Each app is a *confidential* client with
  a client secret.
- **SSO:** the first app redirects to Keycloak, and the user logs in with their AD credentials. Keycloak sets its session
  cookie. When the second app redirects there, Keycloak sees the cookie and returns immediately, with no login prompt.
- **Single logout:** an app's logout calls Keycloak's `end_session_endpoint`. Keycloak then tells the other apps
  through **back-channel logout**, a server-to-server POST.
- **Authorization:** apps read the `groups` claim (`KC-Admins`, `KC-Users`) from the ID token. Keycloak's own Java,
  Node and PHP "adapters" are deprecated, so use standard OIDC libraries:

| App | Library |
|---|---|
| Node.js | `openid-client` v6 + `express-session` |
| Java | Spring Boot 3 + `spring-boot-starter-oauth2-client` (Spring Security 6.2+) |
| PHP | `jumbojett/openid-connect-php` |

## 2. Decisions and placeholders

| Item | Assumed for the test (change if needed) |
|---|---|
| App host | `<app-host>`: one test machine running all three apps |
| App URLs | Node `http://<app-host>:3001` · Java `http://<app-host>:8081` · PHP `http://<app-host>:8082` |
| Session length | Keep the realm defaults: idle 30 min, max 10 h |
| Who may log in | Any user in `OU=KeycloakTest`. The `/admin` page in each app is limited to group `KC-Admins` |
| Desktop SSO (Kerberos) | Phase 6, optional. Needs a domain-joined Windows PC |

HTTP is fine for the apps in a lab. In production, put them behind HTTPS: cookies need `Secure`, and
Keycloak's post-logout redirects should use https.

---

## 3. Phase 0: Prerequisites (do first)

### 0.1 Fix Keycloak's TLS certificate ⚠ server-wide change

> ✅ **Done 2026-12-14 (Keycloak restarted 14:26 WIB).** Strict TLS check `curl --cacert lab-root-ca.pem` → 200; hostname check `0 (ok)`; all realms up; LDAPS OK. Cert issued by `LAB-ROOT-CA` (template WebServer, valid to 2028-12-13,
> SAN `keycloak.company.local` + IP `192.168.1.192`). `keycloak.conf` now points to
> `/home/klavis/keycloak-new-fullchain.crt` (leaf + CA) and `/home/klavis/keycloak-new.key` (mode 600).
> Backup: `/opt/keycloak/conf/keycloak.conf.bak-20261214-cert`. The old `keycloak.crt`/`keycloak.key` are kept for rollback.
> Note: `certreq` already writes PEM; don't run `certutil -encode` on it (that double-encodes the file).

The current certificate `/home/klavis/keycloak.crt` is self-signed, and its SAN (the list of names it's valid for) is
only `localhost, 127.0.0.1`. Node, Java and PHP check the SAN, so they refuse `https://keycloak.company.local:8443`
even if they trust the certificate.

**Recommended:** issue a new certificate from the domain CA **`LAB-ROOT-CA`**. Domain PCs already trust that CA, so
browsers stop warning, and app servers only need to trust one CA file, `~/jaisy/lab-root-ca.pem`.

1. On the Keycloak VM, create a key and a certificate request:
   ```bash
   openssl req -new -newkey rsa:2048 -nodes -keyout ~/keycloak-new.key -out ~/jaisy/keycloak.csr \
     -subj "/CN=keycloak.company.local" -addext "subjectAltName=DNS:keycloak.company.local"
   chmod 600 ~/keycloak-new.key
   ```
2. On the CA, after copying `keycloak.csr` over:
   ```powershell
   certreq -submit -attrib "CertificateTemplate:WebServer" keycloak.csr keycloak.cer
   ```
   Export it as Base-64 and copy it back as `~/keycloak-new.crt`.
3. Append the CA to make a full chain, swap the files in `keycloak.conf`
   (`https-certificate-file`, `https-certificate-key-file`), then **restart Keycloak**. The restart briefly
   takes down every realm, so tell the others first.
4. Check: `openssl s_client -connect keycloak.company.local:8443 -CAfile ~/jaisy/lab-root-ca.pem -verify_hostname keycloak.company.local` → `0 (ok)`.

### 0.2 Name resolution

`keycloak.company.local` must resolve on **every app host and client PC**. Use an AD DNS A record
(zone `company.local`, `keycloak` → `192.168.1.192`). Hosts-file entries also work, but Kerberos (Phase 6) needs DNS.

### 0.3 Trust the CA on each app host

| Runtime | How |
|---|---|
| Node.js | `NODE_EXTRA_CA_CERTS=/path/lab-root-ca.pem node app.js` |
| Java | `keytool -importcert -alias lab-root-ca -file lab-root-ca.pem -cacerts -storepass changeit -noprompt` (or use a custom truststore with `-Djavax.net.ssl.trustStore=`) |
| PHP | `$oidc->setCertPath('/path/lab-root-ca.pem')`, or add the CA to the OS store (`update-ca-trust` / `update-ca-certificates`) |

### 0.4 Clocks

Tokens are time-limited (`exp`, `iat`), so app hosts must use NTP. The Keycloak VM is in sync.

---

## 4. Phase 1: Realm settings for SSO (`jaisy`)

> ✅ **Done 2026-12-14:** client scope `groups` (Group Membership mapper, claim `groups`, short names; in the ID token,
> access token and userinfo) created and set as a **realm default scope**, so every new client gets it.

1. **Shared `groups` scope**, so every client gets the `groups` claim without per-client setup:
   - Go to *Client scopes → Create*: name `groups`, protocol OpenID Connect, type **Default**.
   - In it, add a mapper of type **Group Membership**: name `groups`, claim `groups`, Full group path OFF, added to the ID token, access token and userinfo.
2. **Session lengths:** *Realm settings → Sessions*. Keep SSO Session Idle 30 min and Max 10 h for the test.
3. **Optional:** map AD groups to realm roles. Create the roles `app-admin` and `app-user`, then add a `role-ldap-mapper`
   (or assign the roles to the groups) if apps should check roles instead of group names.

## 5. Phase 2: One client per app

Create each client under *Clients → Create client*, all with these settings:
- Client authentication **ON**
- Standard flow **ON**
- Direct access grants **OFF**
- *Advanced* → PKCE method **S256**
- Front channel logout **OFF**
- Backchannel logout session required **ON**

| Client ID | Root URL | Valid redirect URIs | Valid post logout redirect URIs | Backchannel logout URL |
|---|---|---|---|---|
| `sso-node` | `http://<app-host>:3001` | `/callback` | `/` | `http://<app-host>:3001/backchannel-logout` |
| `sso-java` | `http://<app-host>:8081` | `/login/oauth2/code/keycloak` | `/` | `http://<app-host>:8081/logout/connect/back-channel/keycloak` |
| `sso-php` | `http://<app-host>:8082` | `/login.php` | `/` | `http://<app-host>:8082/backchannel-logout.php` |

Copy each client's secret from its *Credentials* tab into that app's environment (`KC_CLIENT_SECRET`).
Never put secrets in source code or git.

kcadm equivalent, for one client:
```bash
./kcadm.sh create clients -r jaisy -s clientId=sso-node -s publicClient=false -s standardFlowEnabled=true \
  -s directAccessGrantsEnabled=false -s rootUrl=http://<app-host>:3001 -s 'redirectUris=["/callback"]' \
  -s 'attributes."pkce.code.challenge.method"=S256' -s 'attributes."post.logout.redirect.uris"=/' \
  -s 'attributes."backchannel.logout.url"=http://<app-host>:3001/backchannel-logout' \
  -s 'attributes."backchannel.logout.session.required"=true' -s frontchannelLogout=false
```

---

## 6. Phase 3: App integration

Every app uses the same issuer, which it discovers from `/.well-known/openid-configuration`:
```
ISSUER=https://keycloak.company.local:8443/realms/jaisy
```

### 6.1 Node.js (Express + openid-client v6)

`npm i express express-session openid-client`, Node 20+, ESM (`"type": "module"`).
```js
// app.js — run: NODE_EXTRA_CA_CERTS=./lab-root-ca.pem KC_CLIENT_SECRET=... node app.js
import express from 'express';
import session from 'express-session';
import * as oidc from 'openid-client';

const ISSUER = 'https://keycloak.company.local:8443/realms/jaisy';
const APP = 'http://<app-host>:3001';
const config = await oidc.discovery(new URL(ISSUER), 'sso-node', process.env.KC_CLIENT_SECRET);

const app = express();
app.use(session({ secret: process.env.SESSION_SECRET, resave: false, saveUninitialized: false,
                  cookie: { httpOnly: true, sameSite: 'lax' } }));

const requireLogin = (req, res, next) => req.session.user ? next() : res.redirect('/login');
const requireGroup = g => (req, res, next) => req.session.user?.groups.includes(g) ? next() : res.status(403).send('Forbidden');

app.get('/login', async (req, res) => {
  const code_verifier = oidc.randomPKCECodeVerifier();
  const state = oidc.randomState();
  req.session.oidc = { code_verifier, state };
  const url = oidc.buildAuthorizationUrl(config, {
    redirect_uri: `${APP}/callback`, scope: 'openid profile email', state,
    code_challenge: await oidc.calculatePKCECodeChallenge(code_verifier), code_challenge_method: 'S256' });
  res.redirect(url.href);
});

app.get('/callback', async (req, res) => {
  const { code_verifier, state } = req.session.oidc ?? {};
  const tokens = await oidc.authorizationCodeGrant(config, new URL(req.originalUrl, APP),
    { pkceCodeVerifier: code_verifier, expectedState: state });
  const c = tokens.claims();
  req.session.regenerate(() => {               // new session id after login
    req.session.user = { username: c.preferred_username, email: c.email, groups: c.groups ?? [], sid: c.sid };
    req.session.idToken = tokens.id_token;
    res.redirect('/');
  });
});

app.get('/', requireLogin, (req, res) => res.json(req.session.user));
app.get('/admin', requireLogin, requireGroup('KC-Admins'), (req, res) => res.send('admin area'));

app.get('/logout', (req, res) => {
  const url = oidc.buildEndSessionUrl(config, { id_token_hint: req.session.idToken, post_logout_redirect_uri: `${APP}/` });
  req.session.destroy(() => res.redirect(url.href));
});

app.listen(3000);
```
**Back-channel logout:** `POST /backchannel-logout` receives a `logout_token`, a JWT signed by Keycloak. Verify it
against the realm JWKS (e.g. with `jose`), then destroy the sessions whose `sid` matches. This needs a session store
that can look sessions up by `sid`, such as Redis. If that's too much for the test, skip it: the Node app then stays
logged in until its own session expires (see test S5).

### 6.2 Java (Spring Boot 3 + Spring Security OAuth2 Client)

Dependencies: `spring-boot-starter-web`, `spring-boot-starter-security`, `spring-boot-starter-oauth2-client`.
```yaml
# application.yml
server:
  port: 8081
spring:
  security:
    oauth2:
      client:
        registration:
          keycloak:
            client-id: sso-java
            client-secret: ${KC_CLIENT_SECRET}
            scope: openid,profile,email
            authorization-grant-type: authorization_code
            redirect-uri: "{baseUrl}/login/oauth2/code/{registrationId}"
        provider:
          keycloak:
            issuer-uri: https://keycloak.company.local:8443/realms/jaisy
            user-name-attribute: preferred_username
```
Spring uses PKCE automatically for public clients. For a confidential client, add an
`OAuth2AuthorizationRequestResolver` with `OAuth2AuthorizationRequestCustomizers.withPkce()`.
```java
@Configuration
@EnableWebSecurity
public class SecurityConfig {
  @Bean
  SecurityFilterChain filterChain(HttpSecurity http, ClientRegistrationRepository repo) throws Exception {
    var oidcLogout = new OidcClientInitiatedLogoutSuccessHandler(repo);
    oidcLogout.setPostLogoutRedirectUri("{baseUrl}/");
    var resolver = new DefaultOAuth2AuthorizationRequestResolver(repo, "/oauth2/authorization");
    resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());

    http.authorizeHttpRequests(a -> a
          .requestMatchers("/admin/**").hasAuthority("GROUP_KC-Admins")
          .anyRequest().authenticated())
        .oauth2Login(o -> o
          .authorizationEndpoint(e -> e.authorizationRequestResolver(resolver))
          .userInfoEndpoint(u -> u.userAuthoritiesMapper(groupsToAuthorities())))
        .logout(l -> l.logoutSuccessHandler(oidcLogout))            // POST /logout (with CSRF token)
        .oidcLogout(l -> l.backChannel(Customizer.withDefaults())); // /logout/connect/back-channel/keycloak
    return http.build();
  }

  @Bean
  GrantedAuthoritiesMapper groupsToAuthorities() {
    return authorities -> {
      Set<GrantedAuthority> out = new HashSet<>(authorities);
      for (GrantedAuthority a : authorities) {
        if (a instanceof OidcUserAuthority o) {
          List<String> groups = o.getIdToken().getClaimAsStringList("groups");
          if (groups != null) groups.forEach(g -> out.add(new SimpleGrantedAuthority("GROUP_" + g)));
        }
      }
      return out;
    };
  }
}
```
Read the user in a controller with `@AuthenticationPrincipal OidcUser user`, then `user.getPreferredUsername()`,
`user.getEmail()` and `user.getClaimAsStringList("groups")`. Start it with the CA trusted
(Phase 0.3) and `KC_CLIENT_SECRET` set.

### 6.3 PHP (jumbojett/openid-connect-php)

`composer require jumbojett/openid-connect-php`, PHP 8.1+, served at `http://<app-host>:8082`.
```php
<?php // oidc.php — shared helper
require __DIR__ . '/vendor/autoload.php';
use Jumbojett\OpenIDConnectClient;
session_start();

function oidc(): OpenIDConnectClient {
    $c = new OpenIDConnectClient('https://keycloak.company.local:8443/realms/jaisy', 'sso-php', getenv('KC_CLIENT_SECRET'));
    $c->setRedirectURL('http://<app-host>:8082/login.php');
    $c->addScope(['openid', 'profile', 'email']);
    $c->setCodeChallengeMethod('S256');
    $c->setCertPath('/etc/pki/keycloak/lab-root-ca.pem');
    return $c;
}
function require_login(): array {
    if (empty($_SESSION['user'])) { header('Location: /login.php'); exit; }
    return $_SESSION['user'];
}
```
```php
<?php // login.php — starts login and handles the callback
require 'oidc.php';
$oidc = oidc();
$oidc->authenticate();                       // redirects to Keycloak, then returns here with ?code=
session_regenerate_id(true);
$_SESSION['user'] = [
    'username' => $oidc->getVerifiedClaims('preferred_username'),
    'email'    => $oidc->getVerifiedClaims('email'),
    'groups'   => $oidc->getVerifiedClaims('groups') ?? [],
    'sid'      => $oidc->getVerifiedClaims('sid'),
];
$_SESSION['id_token'] = $oidc->getIdToken();
header('Location: /');
```
```php
<?php // logout.php
require 'oidc.php';
$idToken = $_SESSION['id_token'] ?? null;
session_destroy();
oidc()->signOut($idToken, 'http://<app-host>:8082/');   // redirects to Keycloak end_session
```
To protect a page, call `$u = require_login();`. For admin pages, add
`if (!in_array('KC-Admins', $u['groups'])) { http_response_code(403); exit; }`.
**Back-channel logout:** in `backchannel-logout.php`, call `$oidc->verifyLogoutToken()`, then delete the PHP sessions
with that `sid`. This needs a session store indexed by `sid` (DB or Redis). It's optional for the test.

---

## 7. Phase 4: SSO tests

Use one browser window for S1–S5. Users: `kc.user2` (KC-Admins + KC-Users), `kc.user3` (no groups).

| # | Test | Expected |
|---|---|---|
| S1 | Open the Node app, get redirected to Keycloak, log in as `kc.user2` | Back on the Node app; shows username, email, groups `[KC-Admins, KC-Users]` |
| S2 | In the **same** browser, open the Java app, then the PHP app | Both log in **with no login prompt** (SSO). Events: `LOGIN` for each client and one SSO session |
| S3 | `/admin` in each app as `kc.user2`, then as `kc.user3` (in a new private window) | kc.user2 allowed; kc.user3 gets 403 |
| S4 | Log out in the Java app | Redirected to Keycloak logout, then back. The Keycloak session ends (*jaisy → Sessions* is empty) |
| S5 | After S4, reload the Node and PHP apps | With back-channel logout: logged out. Without it: still logged in until their own session expires (known limitation) |
| S6 | Disable `kc.user2` in AD, wait for the sync, then try to log in | Refused (`LOGIN_ERROR`) |
| S7 | Wait past SSO idle (or set it to 2 min for the test), then open an app | Asked to log in again |
| S8 | Wrong redirect URI (edit the URL by hand) | Keycloak shows "Invalid parameter: redirect_uri" |

## 8. Phase 5: Hardening before real use

- Apps on HTTPS, with cookies `Secure`, `HttpOnly` and `SameSite=Lax`.
- Tighten the redirect URIs: no wildcards.
- Rotate the client secrets and store them in a secret manager or environment, never in git.
- *Realm settings → Security defenses → Brute force detection* ON. It counts failed logins before AD locks the account.
- Production realm: copy what works from `jaisy` into a properly named realm. Don't run production on the test realm.
- Watch *Events* for `LOGIN_ERROR` and `CODE_TO_TOKEN_ERROR`.

## 9. Phase 6 (optional): Windows desktop SSO with Kerberos

Users on a **domain-joined** Windows PC who are logged in as `LAB\kc.user2` reach the apps without typing a password.

**AD (domain controller):**
1. Create a service account `svc-kc-http` (password never expires). In *Account* options, tick *This account supports Kerberos AES 256 bit encryption*.
2. Register the service name (SPN) and create a keytab file:
   ```powershell
   setspn -S HTTP/keycloak.company.local LAB\svc-kc-http
   ktpass -out keycloak.keytab -princ HTTP/keycloak.company.local@LAB.LOCAL -mapUser LAB\svc-kc-http `
          -pass * -ptype KRB5_NT_PRINCIPAL -crypto AES256-SHA1
   ```
3. Create the DNS **A** record `keycloak.company.local → 192.168.1.192` (not a CNAME).

**Keycloak VM:**
1. Copy the keytab to `/opt/keycloak/conf/keycloak.keytab` (owner `klavis`, mode `600`). It's a secret: keep it
   out of `~/jaisy` and out of git.
2. Create `/etc/krb5.conf`:
   ```
   [libdefaults]
     default_realm = LAB.LOCAL
     dns_lookup_kdc = false
   [realms]
     LAB.LOCAL = { kdc = WIN-N1DE007DP7R.lab.local }
   [domain_realm]
     .lab.local = LAB.LOCAL
   ```
3. In *lab-ad → Kerberos integration*, set:
   - Allow Kerberos authentication **ON**
   - Kerberos realm `LAB.LOCAL`
   - Server principal `HTTP/keycloak.company.local@LAB.LOCAL`
   - Keytab `/opt/keycloak/conf/keycloak.keytab`
   - Use Kerberos for password authentication OFF
4. In *Authentication → browser flow (jaisy)*, set **Kerberos → Alternative**. This only affects realm `jaisy`.

**Client PCs** (by GPO, for the test group):
- Add `https://keycloak.company.local` to the **Local intranet** zone (*Site to Zone Assignment List*, value `1`).
  Edge and Chrome follow this setting.
- Firefox: set `network.negotiate-auth.trusted-uris = keycloak.company.local`.

**Tests:**

| # | Test | Expected |
|---|---|---|
| K1 | Log in to a domain PC as `LAB\kc.user2`, open an app | Logged in with **no** Keycloak password prompt |
| K2 | Same PC, open an app as a non-domain user or in a non-domain browser | Falls back to the username/password form |
| K3 | `klist` on the PC | Shows a ticket for `HTTP/keycloak.company.local` |

## 10. Rollback

Each piece is separate:
- Delete the `sso-*` clients and the `groups` client scope.
- Set Kerberos back to *Disabled* in the browser flow and turn Kerberos off in `lab-ad`.
- Remove the SPN: `setspn -D HTTP/keycloak.company.local LAB\svc-kc-http`.

The certificate change (Phase 0.1) is server-wide: keep the old cert and key so you can revert by editing `keycloak.conf` and restarting.

## 11. Order of work

| Step | Who | Needs |
|---|---|---|
| Phase 0.1 new certificate | AD admin + Keycloak VM (sudo) | ⚠ Keycloak restart: tell the other realm owners |
| Phase 0.2–0.4 DNS / CA trust / NTP | AD admin, app host | — |
| Phase 1–2 realm scope + 3 clients | Claude via kcadm, or the console | Exact app URLs |
| Phase 3 three apps | Developer | Client secrets from Keycloak |
| Phase 4 SSO tests S1–S8 | Tester (needs passwords) | Results recorded in a test report |
| Phase 6 Kerberos (optional) | AD admin + Keycloak VM | Domain-joined Windows PC, GPO access |

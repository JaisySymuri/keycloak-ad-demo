# 07 · Handover: Building the 3 SSO test web apps (Node.js, Java, PHP) against Keycloak

> **Reference: the brief handed to the app builder on 2026-12-14.** The apps were built from it: see
> [03-sso-apps-setup.md](03-sso-apps-setup.md) to reproduce them and [04-sso-apps-reference.md](04-sso-apps-reference.md) for how they work.
> The Node app ended up on port 3001 (3000 is taken by Grafana on the app server).


**For:** whoever builds the test apps on a separate app server.
**Status (2026-12-14):** Keycloak is ready for SSO. The app clients are created once you send the app URLs (§5).
**Full design and sample code:** [06-sso-design-plan.md](06-sso-design-plan.md) (§6 has sample Node.js / Spring Boot / PHP code).

---

## 1. What you're building

Three small web apps that log users in through Keycloak. They're **test apps**: a home page that shows the user's
info, an `/admin` page limited to one AD group, and logout. Users are the AD (Active Directory) accounts in
domain `lab.local`. Keycloak reads them over LDAPS, so you never connect to AD yourself.

What success looks like:
1. Open app A → Keycloak login page → log in with an AD account → back in app A.
2. Open app B and app C in the same browser → **logged in without a password prompt** (that's the SSO).
3. Log out in one app → the Keycloak session ends. The other apps also log out if they implement
   back-channel logout (optional).

## 2. Keycloak facts you need

| Item | Value |
|---|---|
| Keycloak URL | `https://keycloak.company.local:8443` (IP `192.168.1.192`) |
| Realm | `jaisy` |
| **Issuer / discovery** | `https://keycloak.company.local:8443/realms/jaisy` · `…/realms/jaisy/.well-known/openid-configuration` |
| Authorization | `…/realms/jaisy/protocol/openid-connect/auth` |
| Token | `…/realms/jaisy/protocol/openid-connect/token` |
| Userinfo | `…/realms/jaisy/protocol/openid-connect/userinfo` |
| Logout (end session) | `…/realms/jaisy/protocol/openid-connect/logout` |
| JWKS (signing keys) | `…/realms/jaisy/protocol/openid-connect/certs` |
| Protocol / flow | OpenID Connect, **Authorization Code + PKCE (S256)**, confidential client (client secret) |
| Token signing | RS256 |
| Lifetimes | Access token 5 min · SSO session idle 30 min · SSO session max 10 h |
| TLS | Certificate issued by the domain CA **`LAB-ROOT-CA`** (see §3.2) |

Configure your library with the **issuer** only. Every library listed in §6 discovers the rest automatically.

### Claims your app receives (ID token / userinfo)

| Claim | Example (`kc.user2`) | Comes from AD attribute |
|---|---|---|
| `preferred_username` | `kc.user2` | `sAMAccountName` |
| `email` | `kc.user2@lab.local` | `mail` |
| `given_name` / `family_name` | `kc.user2` / `Test` | `givenName` / `sn` |
| `groups` | `["KC-Admins", "KC-Users"]` | AD groups in `OU=KeycloakTest` (short names, no path) |
| `sub` | UUID | Keycloak user id. Use this as the stable user key, **not** the username |
| `sid` | session id | Needed only for back-channel logout |

The `groups` claim is added to every client in the realm automatically, so you don't need to configure it.

## 3. App server prerequisites (do these first)

### 3.1 Network and name resolution
- The app server must reach `192.168.1.192:8443` (HTTPS).
- `keycloak.company.local` must resolve to `192.168.1.192`. Use the AD DNS record if the server uses AD DNS. Otherwise add this line to the hosts file:
  ```
  192.168.1.192   keycloak.company.local
  ```
- **Always use the hostname, never the IP**, in app config. The issuer in tokens is the hostname, and a mismatch fails validation.
- Your **browser PC** needs the same name resolution.

### 3.2 Trust the CA
Copy `lab-root-ca.pem` from `~/jaisy/` on the Keycloak VM (the public certificate, shown below).
Check its fingerprint:
`SHA-256 8D:33:D7:94:B3:6D:00:EE:D2:4D:66:D9:E4:1D:2A:14:17:AD:16:3D:76:8F:BC:A9:CD:C5:29:7E:E1:9E:19:6F`

| Runtime | How to trust it |
|---|---|
| Linux OS store (RHEL/Rocky) | `sudo cp lab-root-ca.pem /etc/pki/ca-trust/source/anchors/ && sudo update-ca-trust` |
| Linux OS store (Debian/Ubuntu) | `sudo cp lab-root-ca.pem /usr/local/share/ca-certificates/lab-root-ca.crt && sudo update-ca-certificates` |
| Node.js | `NODE_EXTRA_CA_CERTS=/path/lab-root-ca.pem` (Node doesn't use the OS store by default) |
| Java | `keytool -importcert -alias lab-root-ca -file lab-root-ca.pem -cacerts -storepass changeit -noprompt` (for the JDK running the app) |
| PHP | OS store is enough for curl, or `$oidc->setCertPath('/path/lab-root-ca.pem')` |

**Check it works.** This must print `200` without `-k`:
```bash
curl -s -o /dev/null -w '%{http_code}\n' https://keycloak.company.local:8443/realms/jaisy/.well-known/openid-configuration
```
> Never "fix" TLS errors by turning off certificate verification (`-k`, `NODE_TLS_REJECT_UNAUTHORIZED=0`,
> trust-all managers). Fix the trust instead.

### 3.3 Time
Turn on NTP (`chronyd` / `systemd-timesyncd`). Tokens carry expiry times, so clock skew causes
"token not yet valid" or "token expired" errors.

## 4. Test accounts (AD, realm `jaisy`)

| User | Status | Groups | Use for |
|---|---|---|---|
| `kc.user2` | enabled | KC-Admins, KC-Users | Main happy path; `/admin` allowed |
| `kc.user3` | enabled | (none) | Logged in but `/admin` forbidden (403) |
| `kc.user1` | **disabled in AD** | KC-Admins, KC-Users | Login must be refused |
| `kc.disabled` | disabled | — | Login must be refused |

Passwords are **not** in this document. Get them from the AD admin through a separate channel.
To change users or groups, change them **in AD** (OU `KeycloakTest`). Keycloak is read-only and syncs every 5 minutes.

## 5. Getting your client registered

Send the Keycloak admin the **real URL of each app**: scheme, host and port, e.g. `http://apps01.lab.local:3000`.
The admin creates these clients and gives you each **client secret through a separate channel**.

| Client ID | Redirect URI (callback) | Post-logout redirect | Back-channel logout URL (optional) |
|---|---|---|---|
| `sso-node` | `<node-url>/callback` | `<node-url>/` | `<node-url>/backchannel-logout` |
| `sso-java` | `<java-url>/login/oauth2/code/keycloak` | `<java-url>/` | `<java-url>/logout/connect/back-channel/keycloak` |
| `sso-php` | `<php-url>/login.php` | `<php-url>/` | `<php-url>/backchannel-logout.php` |

If you want different callback paths, say so: they must match **exactly** what's registered.
Keep secrets in environment variables (`KC_CLIENT_SECRET`), never in code or git.

## 6. Building each app

Use standard OIDC libraries. **Don't** use Keycloak's own "adapters" (`keycloak-connect`, Keycloak Java/Spring
adapters, the old PHP adapters): they're deprecated. Sample code is in [06-sso-design-plan.md](06-sso-design-plan.md) §6.

| App | Stack | Key settings |
|---|---|---|
| Node.js | Node 20+, `express`, `express-session`, `openid-client` v6 | `oidc.discovery(new URL(ISSUER), 'sso-node', secret)`; PKCE + `state`; store `id_token` in the session for logout |
| Java | Spring Boot 3.2+, `spring-boot-starter-oauth2-client` | `issuer-uri` = ISSUER, `user-name-attribute: preferred_username`; map `groups` → authorities `GROUP_<name>`; `OidcClientInitiatedLogoutSuccessHandler` |
| PHP | PHP 8.1+, `composer require jumbojett/openid-connect-php` | `setCodeChallengeMethod('S256')`, `setRedirectURL(<php-url>/login.php)`; `signOut($idToken, <php-url>/)` |

Every app must:
- Request scope `openid profile email`. `groups` comes automatically.
- Verify the ID token. The libraries check signature, issuer, audience and expiry; don't skip it.
- Start a **new app session after login** (prevents session fixation) and store only what's needed: `sub`, username, email, groups, `id_token`.
- **Logout** by clearing the local session, then redirecting to the end-session endpoint with `id_token_hint` and `post_logout_redirect_uri`.
- Authorize `/admin` with `groups` containing `KC-Admins`.

## 7. Test checklist

Use one browser for S1–S4. Use private windows when switching users.

| # | Test | Expected |
|---|---|---|
| S1 | Node app → log in as `kc.user2` | Home shows username, email, groups `[KC-Admins, KC-Users]` |
| S2 | Same browser → Java app, then PHP app | **No login prompt** in either (SSO) |
| S3 | `/admin` on each app as `kc.user2`; then as `kc.user3` | Allowed; 403 |
| S4 | Log out in the Java app | Back on the app's home, logged out. *Keycloak admin → jaisy → Sessions* shows no session for kc.user2 |
| S5 | After S4, reload the Node and PHP apps | With back-channel logout: logged out. Without it: still logged in until their own session ends (acceptable for the test; note it) |
| S6 | Log in as `kc.user1` (disabled in AD) | Refused by Keycloak |
| S7 | Edit the `redirect_uri` in the login URL by hand | Keycloak error "Invalid parameter: redirect_uri" |

The Keycloak admin can confirm each step in *jaisy → Events* (`LOGIN`, `CODE_TO_TOKEN`, `LOGOUT`, `LOGIN_ERROR`).

## 8. Common errors

| Error | Likely cause | Fix |
|---|---|---|
| `unable to verify the first certificate` / `PKIX path building failed` / `SSL certificate problem` | CA not trusted by the runtime | §3.2 (Node needs `NODE_EXTRA_CA_CERTS` even if the OS trusts the CA) |
| `getaddrinfo ENOTFOUND keycloak.company.local` / `UnknownHostException` | Name not resolvable on the app server | §3.1 |
| Keycloak page: **Invalid parameter: redirect_uri** | Callback URL differs from the registered one (scheme, host, port, path, trailing slash) | Use exactly the URL from §5, or ask the admin to update it |
| `invalid_client` / `unauthorized_client` | Wrong client ID or secret, or the client isn't confidential | Check the env var; ask the admin to check the client |
| `issuer mismatch` / `iss` invalid | App configured with the IP or another URL | Use `https://keycloak.company.local:8443/realms/jaisy` exactly |
| `state mismatch` / `invalid_grant: Code not valid` | Session cookie lost between `/login` and the callback (different host name, cookie settings, app restarted with an in-memory session), or the code was reused | Use the same host name all the way through; `SameSite=Lax`; don't refresh the callback page |
| Login works but `groups` is missing | User has no groups (expected for kc.user3), or a custom scope was requested | Check the user's groups in AD; keep the default scopes |
| SSO doesn't happen (prompted again in app B) | Different browser or private window, or the session expired (idle 30 min) | Use the same normal browser window |
| `Token used before issued` / `exp` errors | Clock skew | §3.3 |
| Logout returns to Keycloak with "Invalid redirect uri" | Post-logout redirect not registered | Ask the admin to add it (§5) |

## 9. Don't touch / boundaries

- Work only in realm **`jaisy`**. `master`, `company` and `handal` belong to others. In particular, the `ldap` provider in `master` isn't ours.
- Don't change Keycloak server settings, certificates or `keycloak.conf`, and don't restart Keycloak, without coordinating: every realm goes down during a restart.
- AD test data lives only in `OU=KeycloakTest,DC=lab,DC=local`.

## 10. Reference files (in `~/jaisy/` on the Keycloak VM)

| File | What |
|---|---|
| `06-sso-design-plan.md` | Full SSO design, client settings and **complete sample code** for all three apps, plus optional Kerberos desktop SSO |
| `02-keycloak-ad-integration.md` | How Keycloak ↔ AD was set up and tested (9/9 passed) |
| `05-troubleshooting.md` | Keycloak server-side problems and fixes |
| `lab-root-ca.pem` | CA certificate to trust on app servers |
| `test9-token.sh` | Script that gets a token for a user and prints the claims (handy to see what apps receive) |

### `lab-root-ca.pem` (public certificate, safe to copy)
```
-----BEGIN CERTIFICATE-----
MIIFXzCCA0egAwIBAgIQHtoFN+ZdgplIwm+O/iRhmzANBgkqhkiG9w0BAQsFADBC
MRUwEwYKCZImiZPyLGQBGRYFbG9jYWwxEzARBgoJkiaJk/IsZAEZFgNsYWIxFDAS
BgNVBAMTC0xBQi1ST09ULUNBMB4XDTI2MTIwMzA4NTgwNVoXDTM2MTIwMzA5MDc0
MVowQjEVMBMGCgmSJomT8ixkARkWBWxvY2FsMRMwEQYKCZImiZPyLGQBGRYDbGFi
MRQwEgYDVQQDEwtMQUItUk9PVC1DQTCCAiIwDQYJKoZIhvcNAQEBBQADggIPADCC
AgoCggIBAM3YyxHDKNmEH6fJMFpFwFdCPTi8iYEAs85UmtuSovdc6L2dr50v4YXm
66ofwCLZLlnZZXXfbPcoJhMd7GNIPrr4jKcQBFpWJ0SbQTLVaJ52Wly0QbAK4x0k
E9H3yiF3jt+CEYv5RPBEdbye8l5wJnLsGe1vJHUTcaATXZtr2hVj1JGdM+yRPF81
0trY5Tcdl1FaOsBX+feathfFAN4t+I070EikCes/Xa02Hq8qQ3lga/HybGC6kRhB
nsamrdiRt9X7J57BGV3FH6yUGdikXzkOt6eipe8RjE02fptKRgb9y21PZVgSJDCA
T6f+kFGL6Tgo+/BPDJUlZs/KKso04M5/mAGPdAJ/9U0WmOlcTR9FdBup1f8zebPE
kaS9ZHiMuVWm0cxWyQ2TUeB5XHE+cKGcgCQv6Hwa6QQq41M1ig8H7s8fd0ixpReK
Vgn1ym5EvoeSO49f19mMB70OniP5COKAl/0JmY5wX4ijKPhvquK+pdKAZq6ikHSU
Hqw/2nF9CmN48P1MBdrTugybxIlJfED9V8pHNU75gLofIEiUtuqtFY4409L3/JZe
ghEoVywxdlg+2zq4tbolMFuqRqrc08t1kTvEuN0YxCcnJTHFZZ6qBBcHeWao9ml2
aygwZO/CzBhnIqhQQA7Ixu5O88z73XaqML7oCmZbdzasYnitKoYJAgMBAAGjUTBP
MAsGA1UdDwQEAwIBhjAPBgNVHRMBAf8EBTADAQH/MB0GA1UdDgQWBBSaxAmXEcrw
d+oh65K7c518Ft/tAzAQBgkrBgEEAYI3FQEEAwIBADANBgkqhkiG9w0BAQsFAAOC
AgEAhkKw8y5PmKpxdyR6pt2t8mCqTK4gaESCDnmR+MCpLd+VjnT7/QjK8uH0D2yd
D5SXa/T40Ax8PnvaW5jfvnfRuGyycAFjHtYoIeVguTvKURZ5HI21SMtigsizONSe
qzYNRzF4abHLShbItLWgyhXvSRW2DqZALOiAU3QnLqQjVS7qEymqPM5ZMeEK4BdF
ROAFfmDGajc4KM9ApzsvxoFmJBNopDzY7UKlK4qFc7T4JSU7HMGJ4pa2TqSms1G1
zsHwDixJYvnPyP2IeU5dSQ150UkVMp9tiDqhW4Sf3Pl4sMPlpQqkWIeL93Z4P49z
z3eKdSBUsN5G6hz5w7J76sKiyF5n0sp3H7o6DiWCd6qdoOFUw5WOfZUlel7a/mMI
K6L9LV+hpkqWcCvCl7OyI7HS8vJvRubiWuosJPekfWhewDpyXHMEMoWjsnSLJoal
FDOiqmn0trKNHqBuBBwNfnNvV8jU6lvVEZ53ds/4Wf+raq4HZW+bKz6zuIDT0QFr
80kxfzIimq38ctE/hb46/eUZz8bazYnWU0FwgIDH3WlA/tIn/xX9/yayZLmYUAji
+4A695cOtp0xc6oQUopdcHhYBMBli2dHXPu/DK8GOZzeRLoNh7KYOka3GwldM6o6
CCvE/mzVvgzCwSukeS5FQVLTU68/x9djoTp9jSOwfDb87Uc=
-----END CERTIFICATE-----
```

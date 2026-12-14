# 05 · Troubleshooting

Problems seen while building this setup, with their causes and fixes. The setup docs 01–03 already avoid them.

| Area | Sections |
|---|---|
| Keycloak server | Issues 1–3 |
| AD / LDAP integration (doc 02) | Issues 4–7 |
| SSO apps (doc 03) | Issue 8 |
| General checklist | at the end |

## Environment

| Component | Host | Port(s) |
|---|---|---|
| Keycloak 26.4.5 (this VM) | 192.168.1.192 (`keycloak.company.local`) | 8080 (HTTP), 8443 (HTTPS), 8090 (KriptaKey QR websocket), 7800 (JGroups) |
| PostgreSQL (Keycloak DB) | 192.168.1.192 | 5432 |
| Windows Active Directory | 192.168.1.120 | 389 (LDAP), 636 (LDAPS) |
| KriptaKey server (KKCS) | 192.168.1.162 | 7004 |
| Redis (used by KriptaKey) | 192.168.1.191 | 6379 |

Key files:

| Path | Purpose |
|---|---|
| `/etc/systemd/system/keycloak.service` | systemd unit (runs as `klavis`, `Restart=always`) |
| `/etc/systemd/system/keycloak.service.d/kk.conf` | Drop-in that passes the KriptaKey config path to Java (**required**) |
| `/opt/keycloak/conf/keycloak.conf` | Keycloak config (DB, hostname, TLS cert) |
| `/opt/keycloak/conf/kkconfig.properties` | KriptaKey plugin config |
| `/opt/keycloak/providers/KriptaKey-*.jar` | KriptaKey plugins |
| `/var/log/keycloak/keycloak.log` | Keycloak log (stdout + stderr) |
| `/home/klavis/keycloak-new-fullchain.crt`, `keycloak-new.key` | HTTPS certificate (issued by `LAB-ROOT-CA`, plus the CA) and key |
| `/home/klavis/keycloak.crt`, `keycloak.key` | Old self-signed certificate, kept for rollback |
| `/opt/keycloak/conf/truststores/lab-root-ca.pem` | `LAB-ROOT-CA`, trusted by Keycloak (for LDAPS) |
| `/home/klavis/keycloak.p12` | KriptaKey KKCS client keystore |

---

## Issue 1: Service stuck in `activating (auto-restart)`

### Symptom
```
$ systemctl status keycloak
Active: activating (auto-restart) (Result: exit-code)
Process: ... ExecStart=/opt/keycloak/bin/kc.sh start (code=exited, status=1/FAILURE)
```
Log shows, repeating every ~10 s:
```
ERROR: org.klaviskripta.kriptakey.keycloak.exception.KKGeneralException: Invalid configuration
```

### Root cause
The error comes from the **KriptaKey plugin**, not Keycloak itself. The plugin only reads
`kkconfig.properties` if the Java system property `kk.config.properties` points to the file.
If that property is missing, it throws `Invalid configuration` immediately. The message doesn't
say which setting is wrong, which makes this misleading.

A second problem was also in `kkconfig.properties`: `kk.kkcs.keystore.file` pointed to
`//home/klavis/keycloak/keycloak.p12`, a folder that doesn't exist. The real file is at `/home/klavis/keycloak.p12`.

### Fix
1. Pass the config path to Java through a systemd drop-in:
   ```bash
   sudo mkdir -p /etc/systemd/system/keycloak.service.d
   sudo tee /etc/systemd/system/keycloak.service.d/kk.conf <<'EOF'
   [Service]
   Environment="JAVA_OPTS_APPEND=-Dkk.config.properties=/opt/keycloak/conf/kkconfig.properties"
   EOF
   sudo systemctl daemon-reload
   sudo systemctl restart keycloak
   ```
2. Correct the keystore path in `/opt/keycloak/conf/kkconfig.properties`:
   ```
   kk.kkcs.keystore.file=/home/klavis/keycloak.p12
   ```
   (Original saved as `kkconfig.properties.bak-20261214`.)

### How to diagnose this again
```bash
# 1. What is failing?
tail -50 /var/log/keycloak/keycloak.log

# 2. Full stack trace (shows which class/plugin throws). Runs in the foreground; Ctrl+C to stop.
cd /opt/keycloak && JAVA_OPTS_APPEND="-Dkk.config.properties=/opt/keycloak/conf/kkconfig.properties" \
  bin/kc.sh start --verbose 2>&1 | grep -E 'Caused by|at org.klaviskripta' | head -20

# 3. Do all files referenced by the KriptaKey config exist?
grep -E '\.file=' /opt/keycloak/conf/kkconfig.properties | cut -d= -f2 | xargs -I{} ls -la {}

# 4. Are the dependent services reachable?
for hp in 192.168.1.162:7004 192.168.1.191:6379 192.168.1.192:5432 192.168.1.120:389 192.168.1.120:636; do
  timeout 3 bash -c "</dev/tcp/${hp%:*}/${hp#*:}" 2>/dev/null && echo "$hp open" || echo "$hp UNREACHABLE"
done
```

Things that also cause `Invalid configuration` or similar startup failures:
- The drop-in `kk.conf` was deleted, or `daemon-reload` wasn't run after editing it.
- `kkconfig.properties` moved or renamed, or not readable by user `klavis`.
- A `*.file=` entry pointing to a missing file (keystore, QR logo).
- After a KriptaKey plugin upgrade, check whether the new version needs new keys in `kkconfig.properties`.

---

## Issue 2: Startup looks "stuck" with `JOIN ... timed out` warnings

### Symptom
```
WARN [org.jgroups.protocols.pbcast.GMS] JOIN(Keycloak-VM-xxxxx) sent to Keycloak-VM-yyyyy timed out ... on try N
WARN ... too many JOIN attempts (10): becoming singleton
```

### Explanation
**Not an error.** Keycloak tries to join a cluster using node entries stored in the database (JDBC_PING).
An old entry from a previous run no longer exists, so it times out after ~20 s and runs as a
single node. Startup is complete when you see:
```
Keycloak 26.4.5 on JVM ... started in XXs. Listening on: http://0.0.0.0:8080 and https://0.0.0.0:8443
```
Also, `tail -f` never exits by itself. Press **Ctrl+C**; this stops only the log view, not Keycloak.

### Optional fix (single-node setups)
Add to `/opt/keycloak/conf/keycloak.conf`, then restart:
```
cache=local
```

### Quick health check
```bash
systemctl is-active keycloak
curl -s --cacert ~/jaisy/lab-root-ca.pem -o /dev/null -w '%{http_code}\n' https://keycloak.company.local:8443/realms/master   # expect 200
ss -tlnp | grep -E ':(8080|8443|8090) '
```

---

## Issue 3: Browser shows `DNS_PROBE_FINISHED_NXDOMAIN`

### Symptom
Opening `https://192.168.1.192:8443` redirects to `https://keycloak.company.local:8443/...`, and the
browser says the site can't be reached.

### Root cause
`keycloak.conf` has `hostname=keycloak.company.local`, so Keycloak always redirects to that name.
The client PC couldn't resolve that name to an IP.

### Fix (on each client PC)
Edit `C:\Windows\System32\drivers\etc\hosts` with Notepad **run as Administrator**, add:
```
192.168.1.192   keycloak.company.local
```
Then run `ipconfig /flushdns`. A certificate warning means the PC doesn't trust `LAB-ROOT-CA`.
Domain-joined PCs trust it already. On other PCs, import `lab-root-ca.pem` into *Trusted Root Certification Authorities*.

Linux/macOS clients: add the same line to `/etc/hosts`.

**Alternative for the whole network:** in AD DNS Manager, add an A record `keycloak` →
`192.168.1.192` in a `company.local` zone, so domain-joined PCs don't need hosts entries.

Don't switch `hostname` to the IP. The certificate and the KriptaKey QR websocket
(`kk.qrcode.websocket.wssurl`) both use `keycloak.company.local`.

If the name resolves but the page still won't load, check the VM firewall:
```bash
sudo firewall-cmd --list-ports
sudo firewall-cmd --add-port={8080,8443,8090}/tcp --permanent && sudo firewall-cmd --reload
```

---

## Issue 4: AD provider not visible in the admin console / sync fails with `realm is null`

### Cause
The LDAP provider was created with `kcadm.sh` using `parentId=<realm name>`. `parentId` must be the realm's
**internal id** (a UUID), not its name. The log shows `NullPointerException ... because "realm" is null`.

### Fix
```bash
RID=$(/opt/keycloak/bin/kcadm.sh get realms/<realm> --fields id | jq -r .id)
/opt/keycloak/bin/kcadm.sh update components/<provider-id> -r <realm> -s parentId=$RID
```
**Also:** the periodic "changed users" sync job keeps the wrong realm and keeps logging
`Error occurred during CHANGED users-sync ... "realm" is null` every period. Saving the provider again with the
**same** period does not reschedule it. Change the period value (e.g. 300 → 60) to force a new job,
or restart Keycloak. Check that it works: the log shows `Sync changed users from LDAP to local store: realm: <uuid>`.

---

## Issue 5: AD group sync fails with `GroupsMultipleParents`

### Symptom
*Sync LDAP groups to Keycloak* (or `kcadm ... mappers/<id>/sync`) returns `{"errorMessage":"GroupsMultipleParents"}`
and no groups are created. The server log shows nothing useful.

### Fix
In the group mapper (`ad-groups`), set **Preserve group inheritance = OFF**, then sync again:
```bash
/opt/keycloak/bin/kcadm.sh update components/<group-mapper-id> -r jaisy -s 'config."preserve.group.inheritance"=["false"]'
```
Only turn it on if you need AD nested groups recreated as a Keycloak hierarchy, and every
AD group has exactly one parent group.

---

## Issue 6: LDAPS to AD

Things that went wrong once, and how to avoid them:

| Symptom | Cause | Fix |
|---|---|---|
| `openssl s_client` → `unable to get local issuer certificate` | Keycloak/VM doesn't trust the AD CA | Export the CA (`LAB-ROOT-CA`) as PEM → `/opt/keycloak/conf/truststores/` → **restart Keycloak** |
| Exported PEM contains two certs glued together in one block | PowerShell `$ca.RawData` with two matching certs in the store | Decode and keep one: `base64 -d blob > x.der; openssl x509 -inform DER -in x.der -out ca.pem` |
| LDAPS still untrusted after restart | Keycloak was restarted **before** the cert was copied in | Copy cert first, then restart (certificates load only at startup) |
| Hostname errors with `ldaps://192.168.1.120` | DC cert is only valid for `WIN-N1DE007DP7R.lab.local` | Use the hostname; add it to the VM's `/etc/hosts` |
| *Test authentication* gives `AuthenticationFailure` (AD `data 52e`) after changing the URL | Keycloak doesn't reuse the saved bind password when the URL changes (security) | Re-type the bind password together with the new URL |
| *Test authentication* fails, Bind DN = `cn=Directory Manager` | You're on a **new** provider form, or in another realm (`master` has an unrelated `ldap` provider) | Check the realm switcher says `jaisy`; open the existing `lab-ad` card |
| `kcadm.sh`: `Session has expired` | Admin session is lost after a Keycloak restart | Run `kcadm.sh config credentials ...` again |

Check that LDAPS works: `openssl s_client -connect WIN-N1DE007DP7R.lab.local:636 -CAfile ~/jaisy/lab-root-ca.pem -verify_hostname WIN-N1DE007DP7R.lab.local` → `Verify return code: 0 (ok)`.

---

## Issue 7: Other AD / LDAP integration mistakes

| What happened | Effect | Avoid / fix |
|---|---|---|
| `svc-keycloak` created inside the test OU | It was imported as a normal Keycloak user | Keep the bind account outside the Users DN. `phase0-ad-setup.ps1` now creates it in `CN=Users`. After it was moved, Keycloak removed its local copy at the next sync |
| The default AD `full name` mapper was kept | First name = `cn`, last name empty | Delete it; add a `first name` → `givenName` mapper (doc 02 Step 4) |
| Opened `https://…/realms/jaisy/` to log in | Shows realm info as JSON, not a login page | The user login page is `/realms/jaisy/account` |
| A disabled AD user's login shows `invalid_user_credentials`, not `user_disabled` | Looks like a wrong password | Expected: AD itself refuses the bind for a disabled account |

The correct provider settings are in [02-keycloak-ad-integration.md](02-keycloak-ad-integration.md) Step 3.

---

## Issue 8: SSO apps (doc 03)

| Error | Likely cause | Fix |
|---|---|---|
| Run script: `Cannot resolve keycloak.company.local` | Name not resolvable on the app server | Hosts entry or DNS (doc 03 B3) |
| Run script: `KC_CLIENT_SECRET is not set` | `.env` missing or still `CHANGE_ME` | Doc 03 B6 |
| `unable to verify the first certificate` / `PKIX path building failed` / `SSL certificate problem` | The runtime doesn't trust `LAB-ROOT-CA` | Start the apps with the run scripts, which set up the trust. Node needs `NODE_EXTRA_CA_CERTS` even if the OS trusts the CA. Never turn off TLS verification |
| Keycloak page: **Invalid parameter: redirect_uri** | The app URL differs from the client's redirect URI (scheme, host, port, path, trailing slash) | Make `apps.env` and the Keycloak client match (doc 03 A2/B5) |
| Keycloak page: **Client not found** | Client not created, or created in the wrong realm | Import it into realm `jaisy` (doc 03 A2) |
| `invalid_client` / `unauthorized_client` | Wrong client secret, or client not confidential | Copy the secret from the client's *Credentials* tab again |
| `issuer mismatch` / `iss` invalid | App configured with the IP or another URL | `KC_ISSUER=https://keycloak.company.local:8443/realms/jaisy` exactly |
| `state mismatch` / `invalid_grant: Code not valid` | Session cookie lost between login and callback (another host name, app restarted mid-login), or the callback page was reloaded | Use the same host name throughout; start again from **Log in** |
| Logged in, but `groups` is empty | The user has no groups (expected for kc.user3), or the `groups` client scope is missing | Doc 03 A1; check the user's groups in AD |
| Asked for the password again in the second app | Different browser or private window, or the SSO session expired (idle 30 min) | Use the same normal browser window |
| `Token used before issued` / `exp` errors | Clock skew | Turn on NTP (doc 03 B1) |
| After logout, Keycloak shows "Invalid redirect uri" | Post-logout redirect not registered on the client | Check *Valid post logout redirect URIs* on the client |
| Other apps stay logged in after logout in one app | Keycloak can't reach the app's back-channel URL | Open the app ports to Keycloak (doc 03 B7). Each app logs `back-channel logout: sid=…` when the call arrives |

---

## General troubleshooting checklist

1. `systemctl status keycloak`: is it `active (running)` or looping?
2. `tail -100 /var/log/keycloak/keycloak.log`: first `ERROR` / `Caused by` line.
3. If the error mentions `org.klaviskripta` → check the KriptaKey sections above.
4. Check that dependent hosts are reachable (port check loop above).
5. Server up but browser fails → DNS/hosts (Issue 3) or firewall.
6. Before editing any config file, back it up: `cp -p file file.bak-$(date +%Y%m%d)`.

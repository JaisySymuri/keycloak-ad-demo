# 08 · Test plan: Keycloak ↔ Windows AD Integration (realm `jaisy`)

> **Reference: the original plan for the AD integration, with progress notes.** To reproduce, follow
> [02-keycloak-ad-integration.md](02-keycloak-ad-integration.md), which has the final working configuration
> (LDAPS from the start; `svc-keycloak` created outside the test OU). Where this plan differs, doc 02 is correct.


Goal: connect Keycloak to Windows Active Directory, then confirm AD users can log in to Keycloak and
that their AD groups appear in Keycloak. All testing happens inside a dedicated realm, **`jaisy`**,
so it can't affect other people's realms.

## 1. Environment

| Item | Value |
|---|---|
| Keycloak | 26.4.5 on 192.168.1.192: `https://keycloak.company.local:8443` |
| AD domain controller | `WIN-N1DE007DP7R.lab.local` (192.168.1.120) |
| AD domain / base DN | `lab.local` / `DC=lab,DC=local` |
| LDAP / LDAPS | 389 / 636 (both reachable from the Keycloak VM, checked 2026-12-14) |
| Test realm | `jaisy` |

Why a separate realm isolates the test: a Keycloak realm has its own users, groups, clients, LDAP
providers and login settings. Anything done in `jaisy` stays in `jaisy`.
**Not isolated:** server-wide parts. These are the KriptaKey plugins, `keycloak.conf`, the
truststore and service restarts. Tell others before changing those.

## 2. Scope & success criteria

| # | Test | Pass when |
|---|---|---|
| 1 | LDAP connection | "Test connection" and "Test authentication" succeed |
| 2 | User import/sync | AD test users appear under *jaisy → Users* with correct username, email, first and last name |
| 3 | Login with AD password | Test user logs in to the `jaisy` Account Console with their AD password |
| 4 | Wrong password / disabled user | Login refused; a disabled AD account can't log in |
| 5 | Group mapping | AD groups appear in Keycloak and users are members of the right ones |
| 6 | Change propagation | A change in AD (new user, group membership, disable) shows up after sync |
| 7 | Read-only safety | Keycloak cannot write back to AD (edit mode = READ_ONLY) |
| 8 | LDAPS *(stage 2)* | Same tests pass over `ldaps://…:636` |
| 9 | OIDC token *(optional)* | A test client gets a token carrying the user's groups |

## 3. Phase 0: Prepare AD (on 192.168.1.120)

> ✅ **Done 2026-12-14**: script `phase0-ad-setup.ps1` ran OK; `ldapsearch` as `svc-keycloak@lab.local` returned all 4 accounts with mail + memberOf.

Limit everything to a dedicated OU so the test never reads or touches real users.

1. Create OU: `OU=KeycloakTest,DC=lab,DC=local`
2. Create a **service account** used for binding (read-only, non-admin):
   - `CN=svc-keycloak,OU=KeycloakTest,DC=lab,DC=local`
   - Set "Password never expires" for the test period. A normal Domain User has enough rights to read.
3. Create test users in the OU, each with email, first name and last name filled in:
   - `kc.user1`: normal user
   - `kc.user2`: normal user
   - `kc.disabled`: account disabled (for test #4)
4. Create test groups in the OU and add members:
   - `KC-Admins` → `kc.user1`
   - `KC-Users` → `kc.user1`, `kc.user2`

PowerShell (run on the DC as admin):
```powershell
New-ADOrganizationalUnit -Name "KeycloakTest" -Path "DC=lab,DC=local"
$ou = "OU=KeycloakTest,DC=lab,DC=local"
$pw = Read-Host -AsSecureString "Password for test accounts"
New-ADUser -Name "svc-keycloak" -SamAccountName svc-keycloak -Path $ou -AccountPassword $pw -Enabled $true -PasswordNeverExpires $true
foreach ($u in "kc.user1","kc.user2","kc.disabled") {
  New-ADUser -Name $u -SamAccountName $u -UserPrincipalName "$u@lab.local" -GivenName $u -Surname "Test" `
    -EmailAddress "$u@lab.local" -Path $ou -AccountPassword $pw -Enabled ($u -ne "kc.disabled")
}
New-ADGroup -Name "KC-Admins" -GroupScope Global -Path $ou
New-ADGroup -Name "KC-Users"  -GroupScope Global -Path $ou
Add-ADGroupMember KC-Admins -Members kc.user1
Add-ADGroupMember KC-Users  -Members kc.user1,kc.user2
```

**Checkpoint:** from the Keycloak VM, check that the service account can bind and see the users:
```bash
ldapsearch -x -H ldap://192.168.1.120 -D 'svc-keycloak@lab.local' -W \
  -b 'OU=KeycloakTest,DC=lab,DC=local' '(objectClass=user)' sAMAccountName mail memberOf
```

## 4. Phase 1: Create realm `jaisy`

> ✅ **Done 2026-12-14** via kcadm: enabled, registration off, user and admin events saved for 7 days.
> Other realms on this server: `master`, `company`, `handal`. Don't touch them.

**Admin console:** realm dropdown (top-left) → **Create realm** → Realm name `jaisy` → Enabled → Create.

**Or CLI** (on the Keycloak VM):
```bash
cd /opt/keycloak/bin
./kcadm.sh config credentials --server https://keycloak.company.local:8443 --realm master --user <admin>
./kcadm.sh create realms -s realm=jaisy -s enabled=true
```
If kcadm complains about the self-signed certificate, add `--truststore`, or use `--server http://localhost:8080`.

Recommended realm settings for testing:
- *Realm settings → Login:* leave **User registration OFF** so all users come from AD.
- *Realm settings → Events:* turn on **Save events** for user and admin events. Failed logins then show up under *Events*, which helps with debugging.

## 5. Phase 2: Add the LDAP provider (in realm `jaisy`)

*jaisy → User federation → Add LDAP provider*

> ✅ **Created 2026-12-14** via kcadm as `lab-ad` (component id `ljRF0regTLumBOzI-woclQ`) with the settings below.
> The bind password was set separately by the user, not by Claude.

| Setting | Value | Note |
|---|---|---|
| UI display name | `lab-ad` | |
| Vendor | Active Directory | fills in AD defaults |
| Connection URL | `ldap://192.168.1.120:389` | LDAPS in Phase 5 |
| Bind type | simple | |
| Bind DN | `svc-keycloak@lab.local` | UPN form works with AD |
| Bind credentials | service account password | |
| Edit mode | **READ_ONLY** | never writes to AD (test #7) |
| Users DN | `OU=KeycloakTest,DC=lab,DC=local` | limits to the test OU |
| Username LDAP attribute | `sAMAccountName` | default for AD is `cn`; change it |
| RDN LDAP attribute | `cn` | |
| UUID LDAP attribute | `objectGUID` | |
| User object classes | `person, organizationalPerson, user` | |
| Search scope | Subtree | |
| Import users | ON | copies users into the Keycloak DB |
| Sync registrations | OFF | |
| Periodic changed users sync | ON, e.g. every 300 s | for test #6 |
| Allow Kerberos authentication | OFF | optional, later |

Click **Test connection** → **Test authentication** → **Save** (test #1).

## 6. Phase 3: Mappers

*lab-ad → Mappers*

> ✅ **Done 2026-12-14**: `ad-groups` group mapper added. The AD-default `full name` mapper (splits `cn`) was replaced with `first name` → `givenName`.

1. Check the default mappers: `username` maps to `sAMAccountName`, plus `email` (mail), `first name`
   (givenName) and `last name` (sn).
2. Add a **group-ldap-mapper**:

| Setting | Value |
|---|---|
| Name | `ad-groups` |
| LDAP groups DN | `OU=KeycloakTest,DC=lab,DC=local` |
| Group name LDAP attribute | `cn` |
| Group object classes | `group` |
| Membership LDAP attribute | `member` |
| Membership attribute type | DN |
| Membership user LDAP attribute | `sAMAccountName` |
| Mode | READ_ONLY |
| User groups retrieve strategy | LOAD_GROUPS_BY_MEMBER_ATTRIBUTE |
| Preserve group inheritance | **OFF** (ON caused `GroupsMultipleParents` on sync) |

3. Optional: add a **msad-user-account-control-mapper** (Vendor=AD normally adds it). It makes
   Keycloak respect AD's disabled, locked and must-change-password states (test #4).

## 7. Phase 4: Run the tests

| Step | Action | Check |
|---|---|---|
| 4.1 | *lab-ad → Action → Sync all users* | Users tab: `kc.user1`, `kc.user2`, `kc.disabled` imported with attributes (test #2) |
| 4.2 | Mapper `ad-groups` → *Sync LDAP groups to Keycloak* | Groups tab: `KC-Admins`, `KC-Users`; check memberships (test #5) |
| 4.3 | Open `https://keycloak.company.local:8443/realms/jaisy/account` in a private window, log in as `kc.user1` | Login works with AD password (test #3) |
| 4.4 | Log in with a wrong password; log in as `kc.disabled` | Both refused; *Events* shows `LOGIN_ERROR` (test #4) |
| 4.5 | In AD: create `kc.user3`, add `kc.user2` to `KC-Admins`, disable `kc.user1` | After periodic sync or a manual *Sync changed users*, Keycloak shows the changes (test #6) |
| 4.6 | In Keycloak try to edit `kc.user2`'s email | Refused or read-only (test #7) |
| 4.7 *(opt)* | Create OIDC client `test-app` (Direct access grants ON), add a "Group Membership" mapper, then request a token: see below | Token has a `groups` claim (test #9) |

```bash
curl -s --cacert ~/jaisy/lab-root-ca.pem https://keycloak.company.local:8443/realms/jaisy/protocol/openid-connect/token \
  -d client_id=test-app -d client_secret=<secret> -d grant_type=password \
  -d username=kc.user1 -d password='<pw>' | jq -r .access_token | cut -d. -f2 | base64 -d 2>/dev/null | jq .
```

> ✅ **Test #9 set up 2026-12-14:** client `test-app` (confidential, direct access grants only) with an
> `oidc-group-membership-mapper` named `groups` (claim `groups`, short names). Run `~/jaisy/test9-token.sh [user]`.
> It reads the client secret through kcadm and asks for the user's password, so neither is stored.

Record the result (pass or fail, plus notes) for each test in §10.

## 8. Phase 5: LDAPS

> ✅ **Switched 2026-12-14.** CA = `LAB-ROOT-CA` (valid to 2036, SHA-256 `8D:33:D7:94:…:19:6F`), saved as
> `/opt/keycloak/conf/truststores/lab-root-ca.pem` (copy: `~/jaisy/lab-root-ca.pem`). `/etc/hosts` on the VM has
> `192.168.1.120 WIN-N1DE007DP7R.lab.local`. `lab-ad` URL = `ldaps://WIN-N1DE007DP7R.lab.local:636`, Truststore SPI = Always.

Plain LDAP sends the bind password unencrypted, which is acceptable only in an isolated lab.

1. Make sure the DC has a certificate for LDAPS (AD CS, or a manually issued cert). Check:
   `openssl s_client -connect 192.168.1.120:636 -showcerts </dev/null`
2. Export the CA certificate that signed the DC cert, then copy it to `/opt/keycloak/conf/truststores/lab-ca.pem`.
   Keycloak 26 loads `.pem`/`.p12` files from that folder automatically. ⚠ Doing so **needs a
   Keycloak restart and affects the whole server.** Coordinate with others.
3. Change the connection URL to `ldaps://WIN-N1DE007DP7R.lab.local:636`. Use the hostname, not the IP, so it
   matches the certificate. Add the hostname to the VM's `/etc/hosts` if DNS doesn't resolve it.
4. Run Test connection again, then repeat tests 4.1–4.4 (test #8).

## 9. Risks & rollback

| Risk | Mitigation |
|---|---|
| Changes leak into other realms | Work only in `jaisy`; always check the realm dropdown before changing anything |
| Writing to real AD | Edit mode READ_ONLY; service account is non-admin; Users DN limited to the test OU |
| Locking out AD accounts via failed-login tests | Use only `kc.*` test accounts |
| Server-wide changes (truststore, restart) | Announce first; back up configs (`cp -p file file.bak-$(date +%Y%m%d)`) |
| Keycloak won't start after a change | See [05-troubleshooting.md](05-troubleshooting.md) |

**Full cleanup:**
- Keycloak: *Realm settings → Action → Delete* (realm `jaisy`), or
  `./kcadm.sh delete realms/jaisy`
- AD: `Remove-ADOrganizationalUnit` on `OU=KeycloakTest` (turn off accidental-deletion protection first).

## 10. Results log

| # | Test | Date | Result | Notes |
|---|---|---|---|---|
| 1 | LDAP connection | 2026-12-14 | ✅ Pass | Test connection + authentication OK in console |
| 2 | User import/sync | 2026-12-14 | ✅ Pass | 4 users imported with mail/first/last name; `kc.disabled` imported as disabled. `svc-keycloak` was also imported at first; after moving it to `CN=Users` in AD, Keycloak removed it on its own during sync |
| 3 | Login with AD password | 2026-12-14 | ✅ Pass | `kc.user1` logged in to Account Console; event `LOGIN` |
| 4 | Wrong password / disabled user | 2026-12-14 | ✅ Pass | Both refused, `LOGIN_ERROR`. Disabled user shows `invalid_user_credentials` (not `user_disabled`): AD itself rejects the bind |
| 5 | Group mapping | 2026-12-14 | ✅ Pass | KC-Admins: kc.user1; KC-Users: kc.user1, kc.user2. Needed `preserve.group.inheritance=false` (see troubleshooting doc) |
| 6 | Change propagation | 2026-12-14 | ✅ Pass | New `kc.user3` imported, `kc.user2` added to KC-Admins, `kc.user1` disabled. Periodic sync had to be rescheduled first (troubleshooting Issue 4). Sync period was 60 s during testing; set back to 300 s at 14:02 (first 5-min run 14:07, no errors) |
| 7 | Read-only safety | 2026-12-14 | ✅ Pass | Fields greyed out for kc.user2 in Account Console and for admin in the admin console |
| 8 | LDAPS | 2026-12-14 | ✅ Pass | Over `ldaps://WIN-N1DE007DP7R.lab.local:636`: sync OK; `kc.user2` LOGIN OK; wrong password (`kc.user3`) and AD-disabled `kc.user1` refused with `LOGIN_ERROR` |
| 9 | OIDC token with groups | 2026-12-14 | ✅ Pass | `kc.user2` got a token from `test-app` (event `LOGIN`, grant `password`, 14:01:15). Claims: email, given/family name, `groups: [KC-Admins, KC-Users]` |

## 11. Possible next steps (after the basic test passes)
- Kerberos/SPNEGO single sign-on for domain-joined Windows PCs (needs an SPN and keytab for `HTTP/keycloak.company.local`).
- Testing the KriptaKey authenticators with AD-backed users in `jaisy`.
- Map AD groups to Keycloak realm roles (`role-ldap-mapper`) for app authorization.

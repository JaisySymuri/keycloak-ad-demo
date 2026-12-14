# 02 · Connect Keycloak to Windows AD (realm `jaisy`)

**Before this:** [01-keycloak-server-setup.md](01-keycloak-server-setup.md). Keycloak serves HTTPS and trusts `LAB-ROOT-CA`,
and the Keycloak VM resolves `WIN-N1DE007DP7R.lab.local`.

**At the end of this doc:** realm `jaisy` reads users and groups from AD over **LDAPS** and never writes to AD.
AD users log in with their AD passwords. AD groups, account status and new users sync into Keycloak every 5 minutes.

**Result on 2026-12-14:** all 9 tests in Step 7 passed.

Next: [03-sso-apps-setup.md](03-sso-apps-setup.md)

Work only in realm **`jaisy`**. Other realms on the server (`master`, `company`, `handal`) belong to other people.
`master` has an unrelated `ldap` provider; leave it alone. Before every change, check that the realm selector
(top left) says **jaisy**.

---

## Step 1: Create the AD test objects (on the domain controller)

Run [phase0-ad-setup.ps1](phase0-ad-setup.ps1) in PowerShell **as Administrator**. It asks for two passwords, which must
meet the domain password policy: one for the service account, one shared by the test users. It creates:

| Object | Where | Details |
|---|---|---|
| OU `KeycloakTest` | `DC=lab,DC=local` | All test objects live here |
| Users `kc.user1`, `kc.user2`, `kc.disabled` | the OU | Email `<user>@lab.local`, first name = username, last name `Test`. `kc.disabled` is created disabled |
| Groups `KC-Admins`, `KC-Users` | the OU | `KC-Admins` → kc.user1 · `KC-Users` → kc.user1, kc.user2 |
| Service account `svc-keycloak` | `CN=Users` | Read-only bind account: an ordinary Domain User, password never expires. Kept **outside** the OU so it isn't imported as a user |

## Step 2: Create realm `jaisy`

In the admin console (`https://keycloak.company.local:8443/admin/`, log in to `master`):
1. Open the realm selector → **Create realm**. Realm name `jaisy`, Enabled ON → **Create**.
2. *Realm settings → Login*: leave **User registration** OFF. All users come from AD.
3. *Realm settings → Events*:
   - *User events settings*: Save events ON, expiration 7 days.
   - *Admin events settings*: Save events ON, Include representation ON.

The same with the admin CLI on the Keycloak VM:
```bash
cd /opt/keycloak/bin
./kcadm.sh config credentials --server http://localhost:8080 --realm master --user <admin>   # asks for the password
./kcadm.sh create realms -s realm=jaisy -s enabled=true -s registrationAllowed=false
./kcadm.sh update events/config -r jaisy -s eventsEnabled=true -s adminEventsEnabled=true \
  -s adminEventsDetailsEnabled=true -s eventsExpiration=604800
```

## Step 3: Add the AD provider `lab-ad`

Use the admin console, so you type the bind password there and not on a command line.
Go to *jaisy → User federation → Add Ldap providers* and fill in:

| Setting | Value |
|---|---|
| UI display name | `lab-ad` |
| Vendor | Active Directory |
| Connection URL | `ldaps://WIN-N1DE007DP7R.lab.local:636` (the hostname, not the IP) |
| Use Truststore SPI | Always |
| Bind type | simple |
| Bind DN | `svc-keycloak@lab.local` |
| Bind credentials | the svc-keycloak password |
| Edit mode | **READ_ONLY** |
| Users DN | `OU=KeycloakTest,DC=lab,DC=local` |
| Username LDAP attribute | `sAMAccountName` |
| RDN LDAP attribute | `cn` |
| UUID LDAP attribute | `objectGUID` |
| User object classes | `person, organizationalPerson, user` |
| Search scope | Subtree |
| Import users | ON |
| Sync registrations | OFF |
| Periodic changed users sync | ON, every 300 s |
| Allow Kerberos authentication | OFF |

Click **Test connection**, then **Test authentication**. Both must succeed. Then click **Save**.

If you change the Connection URL later, type the bind password again as well: Keycloak won't reuse the saved password for a new URL.

## Step 4: Set up the mappers

Go to *lab-ad → Mappers*.
1. Keep the defaults: `username` (sAMAccountName), `email` (mail), `last name` (sn) and `MSAD account controls`.
   `MSAD account controls` makes Keycloak respect AD's disabled and locked states.
2. **Delete** the `full name` mapper. It splits `cn` into first and last name, which leaves last names empty.
3. **Add mapper** `first name`: type *user-attribute-ldap-mapper*, LDAP attribute `givenName` → user model attribute `firstName`, Read only ON.
4. **Add mapper** `ad-groups`: type *group-ldap-mapper*:

| Setting | Value |
|---|---|
| LDAP groups DN | `OU=KeycloakTest,DC=lab,DC=local` |
| Group name LDAP attribute | `cn` |
| Group object classes | `group` |
| Preserve group inheritance | **OFF** (ON makes the group sync fail with `GroupsMultipleParents`) |
| Membership LDAP attribute | `member` |
| Membership attribute type | DN |
| Membership user LDAP attribute | `sAMAccountName` |
| Mode | READ_ONLY |
| User groups retrieve strategy | LOAD_GROUPS_BY_MEMBER_ATTRIBUTE |

## Step 5: First sync

1. *lab-ad → Action → Sync all users*. This imports 3 users; `kc.disabled` comes in disabled.
2. *lab-ad → Mappers → ad-groups → Sync LDAP groups to Keycloak*. This creates 2 groups:
   `KC-Admins` (kc.user1) and `KC-Users` (kc.user1, kc.user2).

## Step 6 (optional): Test client `test-app`, for test 9

This client only shows which claims a token carries. The SSO apps in doc 03 don't need it.

1. *jaisy → Clients → Create client*. Client ID `test-app`, then **Next**.
2. Client authentication ON. Standard flow OFF. Direct access grants ON. **Save**.
3. *Client scopes → test-app-dedicated → Add mapper → By configuration → Group Membership*:
   - Name `groups`, Token claim name `groups`
   - Full group path OFF
   - Add to ID token, access token and userinfo: ON

Copy [test9-token.sh](test9-token.sh) and `lab-root-ca.pem` into the same folder on the Keycloak VM (e.g. `~/jaisy/`).

## Step 7: Test

Use a **private browser window** for each login. Users log in at the Account Console:
`https://keycloak.company.local:8443/realms/jaisy/account`.
Each login and failure is listed under *jaisy → Events*.

| # | Test | Expected (all observed on 2026-12-14) |
|---|---|---|
| 1 | *lab-ad* → Test connection / Test authentication | Both succeed |
| 2 | *jaisy → Users* | kc.user1 and kc.user2 enabled, kc.disabled disabled, each with email and first/last name |
| 3 | Log in as `kc.user1` with its AD password | Login works. Event `LOGIN` |
| 4 | Wrong password for `kc.user1`; then log in as `kc.disabled` | Both refused. Event `LOGIN_ERROR invalid_user_credentials` (AD itself rejects a disabled account, so it isn't `user_disabled`) |
| 5 | *jaisy → Groups* | KC-Admins: kc.user1 · KC-Users: kc.user1, kc.user2 |
| 6 | Make the AD changes below, then wait for the periodic sync (or *lab-ad → Action → Sync changed users*) | kc.user3 imported; kc.user2 in KC-Admins; kc.user1 disabled |
| 7 | Try to edit kc.user2's email, as the user in the Account Console and as admin | Fields are read-only in both places |
| 8 | Check that `lab-ad`'s Connection URL is `ldaps://WIN-N1DE007DP7R.lab.local:636` | Tests 1–7 passed over LDAPS (port 636, encrypted) |
| 9 | On the Keycloak VM: `~/jaisy/test9-token.sh kc.user2` (asks for the user's password) | Token claims include `"groups": ["KC-Admins","KC-Users"]`, email, given_name and family_name |

**AD changes for test 6** (on the domain controller). These also create the user state that doc 03 needs:
```powershell
$pw = Read-Host -AsSecureString "Password for kc.user3"
New-ADUser -Name kc.user3 -SamAccountName kc.user3 -UserPrincipalName kc.user3@lab.local -GivenName kc.user3 -Surname Test `
  -EmailAddress kc.user3@lab.local -Path "OU=KeycloakTest,DC=lab,DC=local" -AccountPassword $pw -Enabled $true
Add-ADGroupMember KC-Admins -Members kc.user2
Disable-ADAccount kc.user1
```
To see test 6 sooner, set *Periodic changed users sync* to 60 s, then set it back to 300 s afterwards.

## Final configuration

| Item | Value |
|---|---|
| Realm | `jaisy`: registration off, user and admin events kept 7 days |
| Provider | `lab-ad`: `ldaps://WIN-N1DE007DP7R.lab.local:636`, bind `svc-keycloak@lab.local`, READ_ONLY, Users DN `OU=KeycloakTest,DC=lab,DC=local`, changed users synced every 300 s |
| Mappers | username, email, first name (givenName), last name (sn), MSAD account controls, ad-groups (inheritance off), plus the AD defaults creation date, modify date and Kerberos principal |
| Client | `test-app` with the `groups` mapper (optional) |
| Users | `kc.user2` (KC-Admins, KC-Users) · `kc.user3` (no groups) · `kc.user1` (disabled in AD; KC-Admins, KC-Users) · `kc.disabled` (disabled) |

## Cleanup (only if you want to remove everything)

- Keycloak: *Realm settings → Action → Delete* on realm `jaisy`.
- AD: turn off accidental-deletion protection on `OU=KeycloakTest`, then remove the OU. Also delete `CN=svc-keycloak,CN=Users,DC=lab,DC=local`.
- `lab-root-ca.pem` and the hosts entries can stay, since other realms may use them.

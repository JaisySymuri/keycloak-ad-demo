# 00 · Keycloak + Windows AD + SSO demo: documentation index

This folder documents, step by step, how to go from a freshly installed Keycloak and an existing Windows AD domain to a working
single sign-on demo. In the demo, AD users log in once and are signed in to three web apps (Node.js, Java, PHP).
Everything was built and tested on 2026-12-14.

```
 browser ──► Node / Java / PHP apps (192.168.1.167) ──OIDC──► Keycloak, realm jaisy (192.168.1.192) ──LDAPS──► AD lab.local (192.168.1.120)
```

## Which document do I need?

**To reproduce the setup, follow 01 → 02 → 03 in order.** Each doc starts with what must already be in place and ends with how to check the result.

| # | Document | Read it when you want to… | Where you work |
|---|---|---|---|
| 01 | [Keycloak server setup](01-keycloak-server-setup.md) | Get a newly installed Keycloak running with an HTTPS certificate from the AD CA, trusting that CA | Keycloak VM, AD CA, client PCs |
| 02 | [Keycloak ↔ AD integration](02-keycloak-ad-integration.md) | Create AD test users/groups and realm `jaisy`, connect it to AD over LDAPS, test it (9 tests) | Domain controller, Keycloak admin console |
| 03 | [SSO apps setup](03-sso-apps-setup.md) | Create the three Keycloak clients, install and start the three apps, test SSO | Keycloak admin console, app server, browser |
| 04 | [SSO apps reference](04-sso-apps-reference.md) | Understand or change how the apps work (pages, code, security choices) | — |
| 05 | [Troubleshooting](05-troubleshooting.md) | Fix something that doesn't work (Keycloak start-up, AD/LDAPS, apps) | — |
| 06 | [SSO design plan](06-sso-design-plan.md) | Read the original SSO design, hardening for production, optional Kerberos desktop SSO | Reference |
| 07 | [SSO handover notes](07-sso-handover-notes.md) | See the brief handed to the app builder (Keycloak facts, claims, test accounts) | Reference |
| 08 | [AD integration plan](08-ad-integration-plan.md) | See the original AD test plan and its progress notes | Reference |

Docs 01–03 are the reproduction path. Docs 06–08 are background: where they differ from 01–03, docs 01–03 are correct.

## Environment

| Item | Value |
|---|---|
| Keycloak | 26.4.5 on `192.168.1.192`, `https://keycloak.company.local:8443`, systemd service `keycloak` (user `klavis`) |
| Realm | `jaisy`. Other realms on the server (`master`, `company`, `handal`) belong to others: don't touch them |
| AD | Domain `lab.local`, DC `WIN-N1DE007DP7R.lab.local` (192.168.1.120), CA `LAB-ROOT-CA` |
| AD test objects | `OU=KeycloakTest,DC=lab,DC=local`. Bind account `svc-keycloak` in `CN=Users` |
| App server | Ubuntu 22.04, `192.168.1.167`. Apps on ports 3001 (Node), 8081 (Java), 8082 (PHP) |
| Test users | `kc.user2` (KC-Admins, KC-Users) · `kc.user3` (no groups) · `kc.user1` (disabled in AD) · `kc.disabled` (disabled) |

Passwords and client secrets aren't in these documents. Get them from the AD or Keycloak admin through a separate channel.

## Other files

| File | Used in | What |
|---|---|---|
| [phase0-ad-setup.ps1](phase0-ad-setup.ps1) | 02 Step 1 | Creates the AD test OU, users, groups and bind account |
| [test9-token.sh](test9-token.sh) | 02 Step 7 | Gets a token for a user and prints its claims, including groups (runs on the Keycloak VM) |
| [lab-root-ca.pem](lab-root-ca.pem) | 01, 03 | `LAB-ROOT-CA` certificate (public). SHA-256 `8D:33:D7:94:…:9E:19:6F` |
| [keycloak-new.crt](keycloak-new.crt) | 01 Step 5 | Keycloak's HTTPS certificate (public), issued by `LAB-ROOT-CA`, valid until 2028-12-13 |
| [keycloak-clients/](keycloak-clients/) | 03 A2 | The three Keycloak clients, ready to import |
| `apps/`, `apps.env`, `run-*.sh`, `lib-run.sh` | 03, 04 | The three apps and their start scripts |

On the Keycloak VM, the docs, `phase0-ad-setup.ps1`, `test9-token.sh` and `lab-root-ca.pem` are also kept in `~/jaisy/`.

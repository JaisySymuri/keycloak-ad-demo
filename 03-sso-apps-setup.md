# 03 · SSO demo: three apps (Node.js, Java, PHP) with one Keycloak login

**Before this:** [02-keycloak-ad-integration.md](02-keycloak-ad-integration.md). Realm `jaisy` gets its users from AD.
`kc.user2` is in KC-Admins and KC-Users, and `kc.user3` exists with no groups.

**At the end of this doc:** three test apps sign users in through Keycloak (OIDC Authorization Code + PKCE).
A user enters the password once and is then signed in to all three. Logging out of one app logs them out of all three.

**Result on 2026-12-14:** every test in Part C gave the expected result.

| App | URL | Keycloak client |
|---|---|---|
| Node.js | http://192.168.1.167:3001 | `sso-node` |
| Java | http://192.168.1.167:8081 | `sso-java` |
| PHP | http://192.168.1.167:8082 | `sso-php` |

The commands assume the project folder is `/home/zabbix/keycloak-demo-webapp` on the app server, Ubuntu 22.04 at
`192.168.1.167`. The project contains the app code, run scripts, `lab-root-ca.pem` and `keycloak-clients/`.
How the apps work inside is described in [04-sso-apps-reference.md](04-sso-apps-reference.md).

---

## Part A: Keycloak (admin console, realm `jaisy`)

### A1. Add the `groups` claim to every client

1. *jaisy → Client scopes → Create client scope*:
   - Name `groups`, Type **Default**, Protocol OpenID Connect
   - Include in token scope ON
   - **Save**
2. In the new scope, go to *Mappers → Configure a new mapper → Group Membership*:
   - Name `groups`, Token claim name `groups`
   - Full group path **OFF**, so names come out as `KC-Admins`, not `/KC-Admins`
   - Add to ID token, access token and userinfo: ON
   - **Save**

Type *Default* makes this a realm default scope. Every client created afterwards includes the user's groups in its tokens.

### A2. Create the three clients

If the app server's IP isn't `192.168.1.167`, first replace the IP in the client files:
`sed -i 's/192\.168\.1\.167/<your-ip>/g' keycloak-clients/*.json`

For each of [sso-node.json](keycloak-clients/sso-node.json), [sso-java.json](keycloak-clients/sso-java.json)
and [sso-php.json](keycloak-clients/sso-php.json):
1. *jaisy → Clients → Import client → Browse*, and pick the file.
   Client ID, Name, Description and Type (*OpenID Connect*) fill in from the file. Leave *Always display in UI* off.
2. **Save**.
3. *Credentials* tab → **Regenerate** next to Client Secret. Copy the secret for Part B, step B6.

The files hold every client setting:
- Confidential client, standard flow only, with PKCE S256.
- Exact redirect, post-logout and back-channel logout URLs.
- Front-channel logout off; *Backchannel logout session required* on.

| Client | Redirect URI | Post-logout redirect | Back-channel logout URL |
|---|---|---|---|
| `sso-node` | `http://192.168.1.167:3001/callback` | `http://192.168.1.167:3001/` | `http://192.168.1.167:3001/backchannel-logout` |
| `sso-java` | `http://192.168.1.167:8081/login/oauth2/code/keycloak` | `http://192.168.1.167:8081/` | `http://192.168.1.167:8081/logout/connect/back-channel/keycloak` |
| `sso-php` | `http://192.168.1.167:8082/login.php` | `http://192.168.1.167:8082/` | `http://192.168.1.167:8082/backchannel-logout.php` |

---

## Part B: App server

### B1. Install the base packages

```bash
sudo apt update
sudo apt install -y openjdk-17-jdk maven php-cli php-curl php-mbstring php-xml curl xz-utils
sudo timedatectl set-ntp true      # token lifetimes depend on correct time
```

### B2. Install Node.js and Composer (in your home folder, no sudo)

```bash
mkdir -p ~/.local/opt ~/.local/bin && cd /tmp

# Node.js LTS. Check the current LTS version at https://nodejs.org (this setup used v26.15.0)
V=v26.15.0
curl -fO https://nodejs.org/dist/$V/node-$V-linux-x64.tar.xz
curl -fO https://nodejs.org/dist/$V/SHASUMS256.txt
grep " node-$V-linux-x64.tar.xz\$" SHASUMS256.txt | sha256sum -c -
tar -xJf node-$V-linux-x64.tar.xz -C ~/.local/opt
ln -sfn ~/.local/opt/node-$V-linux-x64 ~/.local/opt/node
for b in node npm npx; do ln -sf ~/.local/opt/node/bin/$b ~/.local/bin/$b; done

# Composer (verifying the installer's hash is part of the official install procedure)
curl -fsS https://getcomposer.org/installer -o composer-setup.php
[ "$(curl -fsS https://composer.github.io/installer.sig)" = "$(php -r "echo hash_file('sha384','composer-setup.php');")" ] \
  && php composer-setup.php --install-dir=$HOME/.local/bin --filename=composer
rm composer-setup.php

export PATH=$HOME/.local/bin:$PATH     # Ubuntu's ~/.profile adds this automatically at your next login
```

### B3. Resolve the Keycloak hostname

Skip this if DNS already resolves the name:
```bash
echo '192.168.1.192   keycloak.company.local' | sudo tee -a /etc/hosts
```
Each app trusts `LAB-ROOT-CA` through the project's `lab-root-ca.pem`. The run scripts set this up, so the OS trust store doesn't change.

### B4. Install the app dependencies and build the Java app

```bash
cd /home/zabbix/keycloak-demo-webapp
(cd apps/node && npm ci)
(cd apps/php  && composer install)
(cd apps/java && mvn -q -B package -DskipTests)
```

### B5. Set the app URLs

`apps.env` holds the settings shared by all three apps. Set the URLs the browser will use. They must match the clients created in A2:
```
KC_ISSUER=https://keycloak.company.local:8443/realms/jaisy
KC_CA_FILE=/home/zabbix/keycloak-demo-webapp/lab-root-ca.pem
NODE_URL=http://192.168.1.167:3001
JAVA_URL=http://192.168.1.167:8081
PHP_URL=http://192.168.1.167:8082
```
Node uses port 3001 because Grafana already uses 3000 on this server.

### B6. Store the client secrets

```bash
cd /home/zabbix/keycloak-demo-webapp
for a in node java php; do cp apps/$a/.env.example apps/$a/.env; chmod 600 apps/$a/.env; done
sed -i "s/^SESSION_SECRET=.*/SESSION_SECRET=$(openssl rand -hex 32)/" apps/node/.env
```
In each file, replace `CHANGE_ME` in `KC_CLIENT_SECRET=` with the secret copied in A2:

| File | Secret of client |
|---|---|
| `apps/node/.env` | `sso-node` |
| `apps/java/.env` | `sso-java` |
| `apps/php/.env` | `sso-php` |

### B7. Open the app ports

Only needed if the ufw firewall is active. The browser PC uses these ports, and so does Keycloak for back-channel logout:
```bash
sudo ufw allow 3001,8081,8082/tcp
```

### B8. Start the apps

```bash
cd /home/zabbix/keycloak-demo-webapp
mkdir -p logs
for a in node java php; do nohup ./run-$a.sh > logs/$a.log 2>&1 & done
```
The Java app needs about 10 seconds to start.

To stop the apps:
```bash
pkill -f 'node app.js'; pkill -f 'sso-java.jar'; pkill -f 'php -d variables_order=EGPCS'
```

---

## Part C: Test SSO in the browser

The browser PC must resolve `keycloak.company.local` and trust `LAB-ROOT-CA` (doc 01, Step 8).
Use **one normal browser window** (not private) and log in as `kc.user2`.

| # | Do this | Expected result |
|---|---|---|
| S1 | Open http://192.168.1.167:3001 → **Log in** | Keycloak login page. After you log in, Node's home shows `kc.user2`, the email, groups **KC-Admins, KC-Users**, and a blue panel: *"You entered your password for this login"* |
| S2 | Click **Java** in the header → **Log in**, then **PHP** → **Log in** | **No password prompt** in either. Each shows a green panel: *"✔ Signed in by SSO: no password was asked for this app"* |
| S3 | Compare the SSO panels of the three apps | Same **Keycloak session id** and same **Password entered at** in all three |
| S4 | Open **Admin** in each app | "Admin area", listing all ID token claims |
| S5 | In a private window, log in as `kc.user3` → **Admin** | **403 Forbidden**, "Your groups: none" |
| S6 | Back in the first window, click **Log out** in the Java app | Java's home page, logged out |
| S7 | Reload the Node and PHP apps | Both logged out too (back-channel logout) |
| S8 | Try to log in as `kc.user1` (disabled in AD) | Keycloak refuses the login |
| S9 | In the Keycloak login URL, change `redirect_uri` by hand | Keycloak error *"Invalid parameter: redirect_uri"* |

When these results match, SSO works: one password entry gives one Keycloak session, which all three apps share for login and logout.

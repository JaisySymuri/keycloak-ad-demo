# 01 · Keycloak server: first-time setup

**Starting point:** Keycloak 26.4.5 is installed in `/opt/keycloak` on the Keycloak VM `192.168.1.192`.
It runs as the systemd service `keycloak` (user `klavis`), uses PostgreSQL, and has the KriptaKey plugins in
`/opt/keycloak/providers/`. The Windows AD domain `lab.local` runs on `WIN-N1DE007DP7R.lab.local` (192.168.1.120),
with the certificate authority **`LAB-ROOT-CA`**.

**At the end of this doc:** Keycloak starts cleanly and serves `https://keycloak.company.local:8443` with a certificate
issued by `LAB-ROOT-CA`. It also trusts `LAB-ROOT-CA`, which it needs for LDAPS to AD (doc 02).

⚠ Steps 5–6 restart Keycloak, which briefly takes down every realm on the server (`master`, `company`, `handal`,
`jaisy`). Tell the other realm owners first.

Next: [02-keycloak-ad-integration.md](02-keycloak-ad-integration.md)

---

## Step 1: Give the KriptaKey plugin its config file

Keycloak won't start until the KriptaKey plugin knows where its config is. On the Keycloak VM:
```bash
sudo mkdir -p /etc/systemd/system/keycloak.service.d
sudo tee /etc/systemd/system/keycloak.service.d/kk.conf <<'EOF'
[Service]
Environment="JAVA_OPTS_APPEND=-Dkk.config.properties=/opt/keycloak/conf/kkconfig.properties"
EOF
sudo systemctl daemon-reload
```
In `/opt/keycloak/conf/kkconfig.properties`, make sure the keystore path points to the real file:
```
kk.kkcs.keystore.file=/home/klavis/keycloak.p12
```

## Step 2 (optional): Run as a single node

Without this, each start waits about 20 s for cluster `JOIN` timeouts. To avoid that, add this line to `/opt/keycloak/conf/keycloak.conf`:
```
cache=local
```

## Step 3: Name resolution on the Keycloak VM

Skip this if DNS already resolves both names. Otherwise, add them to `/etc/hosts`:
```bash
echo '192.168.1.192   keycloak.company.local'    | sudo tee -a /etc/hosts
echo '192.168.1.120   WIN-N1DE007DP7R.lab.local' | sudo tee -a /etc/hosts
```
The DC's name is required for LDAPS: its certificate is valid for the hostname only, not the IP.

## Step 4: Export `LAB-ROOT-CA` and install it in Keycloak's trust store

1. On the domain controller, in PowerShell:
   ```powershell
   $ca = Get-ChildItem Cert:\LocalMachine\Root | Where-Object Subject -like "*LAB-ROOT-CA*" | Select-Object -First 1
   "-----BEGIN CERTIFICATE-----`r`n" + [Convert]::ToBase64String($ca.RawData, 'InsertLineBreaks') + "`r`n-----END CERTIFICATE-----" |
     Out-File lab-root-ca.pem -Encoding ascii
   ```
   `Select-Object -First 1` matters: without it, two copies of the certificate end up in one block.
2. Copy `lab-root-ca.pem` to the Keycloak VM, into two places:
   - `/opt/keycloak/conf/truststores/lab-root-ca.pem`: Keycloak loads every file in this folder at startup.
   - `~/jaisy/lab-root-ca.pem`: the copy you'll hand to app servers.
3. Compare its fingerprint with the expected value:
   ```bash
   openssl x509 -in ~/jaisy/lab-root-ca.pem -noout -fingerprint -sha256
   # SHA256 Fingerprint=8D:33:D7:94:B3:6D:00:EE:D2:4D:66:D9:E4:1D:2A:14:17:AD:16:3D:76:8F:BC:A9:CD:C5:29:7E:E1:9E:19:6F
   ```

## Step 5: Give Keycloak an HTTPS certificate from `LAB-ROOT-CA`

1. On the Keycloak VM, as user `klavis`, create a key and a certificate request:
   ```bash
   cd /home/klavis
   openssl req -new -newkey rsa:2048 -nodes -keyout keycloak-new.key -out keycloak.csr \
     -subj "/C=ID/O=Keycloak/OU=IT/CN=keycloak.company.local" \
     -addext "subjectAltName=DNS:keycloak.company.local,IP:192.168.1.192"
   chmod 600 keycloak-new.key
   ```
2. Copy `keycloak.csr` to the CA server. Submit it with the WebServer template:
   ```powershell
   certreq -submit -attrib "CertificateTemplate:WebServer" keycloak.csr keycloak.cer
   ```
   `keycloak.cer` is already PEM. Don't run `certutil -encode` on it.
3. Copy `keycloak.cer` back to the Keycloak VM as `/home/klavis/keycloak-new.crt`. Build the full chain (server cert + CA):
   ```bash
   cat /home/klavis/keycloak-new.crt ~/jaisy/lab-root-ca.pem > /home/klavis/keycloak-new-fullchain.crt
   ```
4. Back up `keycloak.conf`, then point it at the new files:
   ```bash
   sudo cp -p /opt/keycloak/conf/keycloak.conf /opt/keycloak/conf/keycloak.conf.bak-$(date +%Y%m%d)
   ```
   In `/opt/keycloak/conf/keycloak.conf`:
   ```
   hostname=keycloak.company.local
   https-certificate-file=/home/klavis/keycloak-new-fullchain.crt
   https-certificate-key-file=/home/klavis/keycloak-new.key
   ```
   Keep the old certificate and key files. To roll back, point `keycloak.conf` at them again and restart.

## Step 6: Restart Keycloak once

Steps 1, 2, 4 and 5 all take effect with a single restart:
```bash
sudo systemctl restart keycloak
```
Startup is complete when `/var/log/keycloak/keycloak.log` shows
`Keycloak 26.4.5 on JVM ... started in ...s. Listening on: http://0.0.0.0:8080 and https://0.0.0.0:8443`.

## Step 7: Open the firewall ports

Only needed if firewalld is active on the VM:
```bash
sudo firewall-cmd --add-port={8080,8443,8090}/tcp --permanent && sudo firewall-cmd --reload
```
These ports are 8080 (HTTP), 8443 (HTTPS) and 8090 (the KriptaKey QR websocket).

## Step 8: Prepare the PCs that use Keycloak in a browser

1. **Name resolution:** do one of these.
   - In AD DNS Manager, add a `company.local` zone with an A record `keycloak` → `192.168.1.192`. Domain-joined PCs
     then resolve the name. Use an A record, not a CNAME.
   - Or add `192.168.1.192   keycloak.company.local` to each PC's hosts file. On Windows that's
     `C:\Windows\System32\drivers\etc\hosts`; edit it in Notepad run as Administrator, then run `ipconfig /flushdns`.
2. **Trust:** domain-joined PCs already trust `LAB-ROOT-CA`. On other PCs, import `lab-root-ca.pem` into
   *Trusted Root Certification Authorities*.

Keycloak's admin console is now at `https://keycloak.company.local:8443/admin/`, with no certificate warning.

Don't change `hostname` in `keycloak.conf` to the IP: the certificate and the KriptaKey QR websocket both use
`keycloak.company.local`.

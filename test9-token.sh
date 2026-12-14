#!/usr/bin/env bash
# Test #9: get an OIDC token from realm 'jaisy' for an AD user and show the claims (incl. AD groups).
# Usage: ./test9-token.sh [username]   (default: kc.user2)
# Needs: kcadm.sh logged in (to read the test-app client secret), curl, jq, and lab-root-ca.pem next to this script.
# The user's password is asked for interactively and never stored or printed.
set -euo pipefail

USER_NAME="${1:-kc.user2}"
KC=https://keycloak.company.local:8443
REALM=jaisy
CLIENT=test-app
KCADM=/opt/keycloak/bin/kcadm.sh

CID=$($KCADM get clients -r "$REALM" -q clientId=$CLIENT 2>/dev/null | jq -r '.[0].id')
[ -n "$CID" ] && [ "$CID" != null ] || { echo "Client $CLIENT not found in realm $REALM (is kcadm logged in?)"; exit 1; }
SECRET=$($KCADM get clients/"$CID"/client-secret -r "$REALM" | jq -r .value)

read -rsp "Password for $USER_NAME: " PW; echo

RESP=$(curl -s --cacert "$(dirname "$0")/lab-root-ca.pem" "$KC/realms/$REALM/protocol/openid-connect/token" \
  --data-urlencode grant_type=password \
  --data-urlencode client_id=$CLIENT \
  --data-urlencode "client_secret=$SECRET" \
  --data-urlencode "username=$USER_NAME" \
  --data-urlencode "password=$PW")
unset PW SECRET

if ! echo "$RESP" | jq -e .access_token >/dev/null 2>&1; then
  echo "Token request refused:"; echo "$RESP" | jq .; exit 1
fi

decode() { local p; p=$(echo "$1" | cut -d. -f2 | tr '_-' '/+'); while [ $(( ${#p} % 4 )) -ne 0 ]; do p="$p="; done; echo "$p" | base64 -d; }

echo "== Access token claims for $USER_NAME"
decode "$(echo "$RESP" | jq -r .access_token)" | jq '{iss, azp, preferred_username, email, given_name, family_name, groups, exp: (.exp|todate)}'

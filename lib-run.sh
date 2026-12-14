# Shared helpers for run-*.sh (sourced, not executed).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export PATH="$HOME/.local/bin:$PATH"

load_env() {   # $1 = app dir name (node|java|php)
  set -a; . "$ROOT/apps.env"
  [ -f "$ROOT/apps/$1/.env" ] || { echo "Missing $ROOT/apps/$1/.env: copy .env.example and put the client secret in it." >&2; exit 1; }
  . "$ROOT/apps/$1/.env"; set +a
  case "${KC_CLIENT_SECRET:-}" in ''|CHANGE_ME*) echo "KC_CLIENT_SECRET is not set in apps/$1/.env" >&2; exit 1;; esac
}

preflight() {  # checks from handover §3: name resolution and CA trust (never bypass TLS)
  local host; host=$(echo "$KC_ISSUER" | sed -E 's#https://([^:/]+).*#\1#')
  getent hosts "$host" >/dev/null || { echo "Cannot resolve $host. Add '192.168.1.192   $host' to /etc/hosts (handover §3.1)." >&2; exit 1; }
  local code; code=$(curl -s -o /dev/null -w '%{http_code}' --cacert "$KC_CA_FILE" "$KC_ISSUER/.well-known/openid-configuration" || true)
  [ "$code" = 200 ] || { echo "Keycloak discovery returned '$code' (expected 200). Check network/CA (handover §3)." >&2; exit 1; }
}

port_of() { echo "$1" | sed -E 's#.*:([0-9]+)/?$#\1#'; }

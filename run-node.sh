#!/usr/bin/env bash
# Starts the Node.js SSO test app (client sso-node).
. "$(dirname "$0")/lib-run.sh"
load_env node; preflight
export NODE_EXTRA_CA_CERTS="$KC_CA_FILE"     # Node doesn't use the OS trust store
cd "$ROOT/apps/node" && exec node app.js

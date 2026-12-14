#!/usr/bin/env bash
# Starts the PHP SSO test app (client sso-php) on PHP's built-in web server.
. "$(dirname "$0")/lib-run.sh"
load_env php; preflight
mkdir -p "$ROOT/apps/php/var/sessions" "$ROOT/apps/php/var/sid-map"
cd "$ROOT/apps/php"
export PHP_CLI_SERVER_WORKERS=4               # so Keycloak's back-channel call isn't queued behind a browser request
exec php -d variables_order=EGPCS -d session.gc_maxlifetime=28800 -S "0.0.0.0:$(port_of "$PHP_URL")" public/index.php

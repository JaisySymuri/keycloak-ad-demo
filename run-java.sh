#!/usr/bin/env bash
# Starts the Java SSO test app (client sso-java). Builds it first if needed.
. "$(dirname "$0")/lib-run.sh"
load_env java; preflight
cd "$ROOT/apps/java"
[ -f target/sso-java.jar ] || mvn -q -B package -DskipTests
# JVM trust store = the JDK's default CAs + LAB-ROOT-CA (no sudo needed; handover §3.2)
TS="$ROOT/apps/java/truststore.p12"
if [ ! -f "$TS" ]; then
  JH=$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")
  keytool -importkeystore -srckeystore "$JH/lib/security/cacerts" -srcstorepass changeit \
          -destkeystore "$TS" -deststoretype PKCS12 -deststorepass changeit -noprompt >/dev/null 2>&1
  keytool -importcert -alias lab-root-ca -file "$KC_CA_FILE" -keystore "$TS" -storepass changeit -noprompt >/dev/null
fi
exec java -Djavax.net.ssl.trustStore="$TS" -Djavax.net.ssl.trustStorePassword=changeit -Djavax.net.ssl.trustStoreType=PKCS12 \
     ${JAVA_OPTS:-} -jar target/sso-java.jar --server.port="$(port_of "$JAVA_URL")"

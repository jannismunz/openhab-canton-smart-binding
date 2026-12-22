#!/usr/bin/env bash
# Builds the Canton Smart Binding against the real openHAB 5.2.5 API.
#
# The API jars are taken from an unpacked openHAB 5.2.5 distribution (the official release zip,
# https://github.com/openhab/openhab-distro/releases/download/5.2.5/openhab-5.2.5.zip):
#   OPENHAB_DIST=/path/to/openhab-5.2.5 ./build.sh
# They are copied to lib-oh/ (not part of the source tree, not packed into the bundle).
# Requires JDK 21. Runs all tests, then writes target/org.openhab.binding.cantonsmart-<version>.jar and its SHA-256.
set -euo pipefail
cd "$(dirname "$0")"

OH_VERSION=5.2.5
API_JARS=(
  "org/openhab/core/bundles/org.openhab.core/$OH_VERSION/org.openhab.core-$OH_VERSION.jar"
  "org/openhab/core/bundles/org.openhab.core.thing/$OH_VERSION/org.openhab.core.thing-$OH_VERSION.jar"
  "org/openhab/core/bundles/org.openhab.core.config.core/$OH_VERSION/org.openhab.core.config.core-$OH_VERSION.jar"
  "org/openhab/core/bundles/org.openhab.core.config.discovery/$OH_VERSION/org.openhab.core.config.discovery-$OH_VERSION.jar"
  "org/ops4j/pax/logging/pax-logging-api/2.3.3/pax-logging-api-2.3.3.jar"
  "org/osgi/org.osgi.service.component/1.5.1/org.osgi.service.component-1.5.1.jar"
)

if [ ! -f "lib-oh/org.openhab.core.thing-$OH_VERSION.jar" ]; then
  : "${OPENHAB_DIST:?set OPENHAB_DIST to an unpacked openHAB $OH_VERSION distribution}"
  mkdir -p lib-oh
  for j in "${API_JARS[@]}"; do cp "$OPENHAB_DIST/runtime/system/$j" lib-oh/; done
  cp "$OPENHAB_DIST"/runtime/lib/boot/osgi.core-*.jar lib-oh/
fi
CP=$(ls lib-oh/*.jar | tr '\n' ':')

VERSION=$(grep '^Bundle-Version:' MANIFEST.MF | awk '{print $2}' | sed -E 's/\.([a-z][a-z0-9]*)$/-\1/')
rm -rf target && mkdir -p target/classes target/test-classes

echo "== compile (javac --release 21, -Xlint:all -Werror)"
javac --release 21 -proc:none -Xlint:all -Xlint:-processing -Xlint:-classfile -Werror -cp "$CP" -d target/classes \
  $(find src/main/java -name '*.java')
javac --release 21 -proc:none -cp "$CP:target/classes" -d target/test-classes $(find src/test/java -name '*.java')

echo "== tests"
java -ea -cp "$CP:target/classes:target/test-classes" org.openhab.binding.cantonsmart.internal.AllTests

echo "== package"
cp -r src/main/resources/* target/classes/
mkdir -p target/classes/META-INF && cp NOTICE LICENSE target/classes/META-INF/
JAR="target/org.openhab.binding.cantonsmart-$VERSION.jar"
# fixed timestamps for a reproducible archive
jar --create --date=2026-12-03T00:00:00Z --file "$JAR" --manifest MANIFEST.MF -C target/classes .
if unzip -l "$JAR" | grep -E "org/openhab/core/|org/slf4j/" >/dev/null; then
  echo "ERROR: openHAB or SLF4J classes inside the bundle" >&2; exit 1
fi
(cd target && sha256sum "$(basename "$JAR")" > "$(basename "$JAR").sha256")
echo "Built $JAR"
cat "$JAR.sha256"

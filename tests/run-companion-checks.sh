#!/usr/bin/env bash
# Compile and run the phone companion checks with a plain JDK (no Android SDK, no JUnit).
# Usage, from anywhere: bash tests/run-companion-checks.sh
set -euo pipefail
cd "$(dirname "$0")/.."
out=work-tests/companion
rm -rf "$out"
mkdir -p "$out"
# --release 8 keeps the shared code to APIs that Android 9 (API 28) also provides.
javac -Xlint:-options -encoding UTF-8 --release 8 -d "$out" \
  launcher/src/com/chand/minimalhome/companion/*.java \
  tests/com/chand/minimalhome/companion/CompanionCheck.java
java -cp "$out" com.chand.minimalhome.companion.CompanionCheck

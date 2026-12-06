#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build/break-tests
javac --release 17 -encoding UTF-8 -d build/break-tests \
    app/src/main/java/app/dayline/core/BreakRules.java tests/BreakTest.java
java -cp build/break-tests BreakTest

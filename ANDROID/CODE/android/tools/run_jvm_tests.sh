#!/bin/sh
# Runs the pure-Java tests (core/ + src/test) on a plain JDK. No Android SDK, no Gradle needed.
# Sandbox setup once:  apt-get update && apt-get install -y openjdk-21-jdk-headless junit4 libandroid-json-org-java
# Usage (from the android folder):  sh tools/run_jvm_tests.sh            (all tests)
#                                    sh tools/run_jvm_tests.sh TaskOpsTest (one class)
set -e
cd "$(dirname "$0")/.."
OUT=/tmp/ksm_jvm_out
rm -rf "$OUT"; mkdir -p "$OUT"
CP="/usr/share/java/junit4.jar:/usr/share/java/hamcrest-core.jar:/usr/share/java/json-android.jar"
SRC=app/src/main/java/com/ksm/central/v2/core
TST=app/src/test/java/com/ksm/central/v2/core
# core/ must use Java 8 APIs only: compile with -source 8 -target 8 (a warning about bootstrap is expected)
java -m jdk.compiler/com.sun.tools.javac.Main -nowarn -source 8 -target 8 -cp "$CP" -d "$OUT" $SRC/*.java $TST/*.java 2>&1 | grep -v "^warning: \[options\]\|^[0-9]* warning" || true
cp -r app/src/test/resources/. "$OUT"/ 2>/dev/null || true
# the prompt templates asset the app ships and the copy the tests read must stay identical (tools/make_prompt_fixtures.py writes both)
cmp -s app/src/main/assets/prompt_templates.json app/src/test/resources/prompt_templates.json || { echo "STOP: app/src/main/assets/prompt_templates.json differs from the test copy; rerun tools/make_prompt_fixtures.py"; exit 1; }
if [ -n "$1" ]; then CLASSES="com.ksm.central.v2.core.$1"
else CLASSES=$(cd $TST && ls *Test.java | sed 's/\.java$//' | sed 's/^/com.ksm.central.v2.core./' | tr '\n' ' '); fi
java -cp "$OUT:$CP" org.junit.runner.JUnitCore $CLASSES 2>&1 | tail -25

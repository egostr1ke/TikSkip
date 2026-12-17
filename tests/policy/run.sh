#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
{ printf 'package com.tikskip\n'; sed -n '/^internal object AdAuditPolicy {$/,/^}$/p' updates/AdDetector.kt; } > "$work/AdAuditPolicy.kt"
if [[ -n "${KOTLIN_GRADLE_LIB:-}" ]]; then
  stdlib=$(find "$KOTLIN_GRADLE_LIB" -maxdepth 1 -name 'kotlin-stdlib-*.jar' -print -quit)
  java -cp "$KOTLIN_GRADLE_LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -classpath "$stdlib" -d "$work/policy.jar" \
    "$work/AdAuditPolicy.kt" tests/policy/AdAuditPolicyTest.kt
  java -cp "$work/policy.jar:$stdlib" com.tikskip.AdAuditPolicyTestKt
else
  kotlinc "$work/AdAuditPolicy.kt" tests/policy/AdAuditPolicyTest.kt -include-runtime -d "$work/policy.jar"
  java -jar "$work/policy.jar"
fi

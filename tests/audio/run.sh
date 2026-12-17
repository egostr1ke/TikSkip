#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
base=27181731476d80dcc2026cf9e30362a53d546ca1
{ printf 'package com.tikskip\n'; sed -n '/^internal class AudioFrames/,$p' updates/AudioProbe.kt; } > "$work/AudioCore.kt"
{
    printf 'package com.tikskip\n'
    git show "$base:updates/AudioProbe.kt" |
        sed -n '/^private class HarryMatcher/,$p' |
        sed 's/^private class HarryMatcher/internal class BaselineMatcher/'
} > "$work/BaselineMatcher.kt"
input=("$work/AudioCore.kt" "$work/BaselineMatcher.kt" tests/audio/AudioProbeHostTest.kt)
if [[ -n ${KOTLIN_GRADLE_LIB:-} ]]; then
    cp=$(printf '%s:' "$KOTLIN_GRADLE_LIB"/kotlin-stdlib-*.jar "$KOTLIN_GRADLE_LIB"/annotations-*.jar)
    cp=${cp%:}
    java -cp "$KOTLIN_GRADLE_LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
        -no-stdlib -no-reflect -classpath "$cp" -d "$work/checks.jar" "${input[@]}"
    java -cp "$work/checks.jar:$cp" com.tikskip.AudioProbeHostTestKt
else
    kotlinc "${input[@]}" -include-runtime -d "$work/checks.jar"
    java -jar "$work/checks.jar"
fi

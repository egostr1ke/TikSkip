#!/usr/bin/env bash
# Offline comparison only: input signed 16-bit little-endian mono PCM at 16000 Hz.
set -euo pipefail
if [[ $# -lt 1 ]]; then echo "Usage: $0 input.pcm [other.pcm ...]" >&2; exit 2; fi
repo="$(cd "$(dirname "$0")/../.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
{ printf 'package com.tikskip\n'; sed -n '/^internal class AudioFrames/,$p' "$repo/updates/AudioProbe.kt"; } > "$work/AudioCore.kt"
if [[ -n ${KOTLIN_GRADLE_LIB:-} ]]; then
    stdlib="$(find "$KOTLIN_GRADLE_LIB" -maxdepth 1 -name 'kotlin-stdlib-*.jar' -print -quit)"
    java -cp "$KOTLIN_GRADLE_LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
        -no-stdlib -no-reflect -classpath "$stdlib" -d "$work/checks.jar" \
        "$work/AudioCore.kt" "$repo/tests/audio/AudioReplay.kt"
    java -cp "$work/checks.jar:$stdlib" com.tikskip.AudioReplayKt "$@"
else
    kotlinc "$work/AudioCore.kt" "$repo/tests/audio/AudioReplay.kt" -include-runtime -d "$work/checks.jar"
    java -jar "$work/checks.jar" "$@"
fi

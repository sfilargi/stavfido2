#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Run a command in the Android toolchain container with $PWD mounted at /work.
# Gradle caches persist in the docker volume stavfido2-gradle.
#   docker/android.sh ./gradlew test        (from the repository root)
set -euo pipefail
IMAGE="${ANDROID_IMAGE:-stavfido2-android:latest}"
args=(--rm -i --init -v "$PWD:/work" -v stavfido2-gradle:/gradle -w /work)
[ -t 0 ] && [ -t 1 ] && args+=(-t)
# ANDROID_ENV="NAME1 NAME2": forward these variables by name (values stay off the command line).
for v in ${ANDROID_ENV:-}; do args+=(-e "$v"); done
[ $# -eq 0 ] && set -- bash
exec docker run "${args[@]}" "$IMAGE" "$@"

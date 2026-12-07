#!/usr/bin/env bash
# Runs the single verification command (./gradlew check). Shared by the local gates.
# On success prints nothing and returns 0; on failure writes the Gradle output to stderr and returns 1.
set -u
# The repository root is derived from this script's location. Not using git rev-parse because inside a git hook
# GIT_DIR is set, and in a worktree it is an absolute path, so --show-toplevel returns the current directory.
cd "$(dirname "$0")/.." || exit 1

out="$(./gradlew check -q 2>&1)"
status=$?
if [ $status -ne 0 ]; then
    # Failed test details come first, so keep the beginning.
    printf '%s\n' "$out" | head -n 120 >&2
    exit 1
fi

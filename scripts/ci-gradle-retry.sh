#!/usr/bin/env bash
# CI helper: run a Gradle invocation and retry only recognised infrastructure flakes.
# Real compile/test failures are never retried, so they stay visible on the first attempt.
set -uo pipefail

cd "$(dirname "$0")/.."

attempts="${CI_GRADLE_ATTEMPTS:-3}"
log="gradle-attempt.log"
flake='429|LockOutOfDate|Could not acquire lock|Timeout waiting to lock|MavenArtifactFetcher|Connection reset|Read timed out|TLS handshake timeout|Could not resolve'

for ((attempt = 1; attempt <= attempts; attempt++)); do
  echo "::group::Gradle attempt ${attempt}/${attempts}"
  bash gradlew "$@" --stacktrace 2>&1 | tee "$log"
  rc=${PIPESTATUS[0]}
  echo "::endgroup::"
  if [ "$rc" -eq 0 ]; then
    exit 0
  fi
  if [ "$attempt" -eq "$attempts" ] || ! grep -Eqi "$flake" "$log"; then
    exit "$rc"
  fi
  echo "::notice::Infrastructure flake detected, retrying Gradle (attempt $((attempt + 1))/${attempts})"
  sleep "${CI_GRADLE_RETRY_DELAY:-20}"
done

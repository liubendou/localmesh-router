#!/usr/bin/env bash
set -euo pipefail

# Reproducible local timing & verification benchmark for LocalMesh Router.
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JSON_OUT=0
NON_INTERACTIVE=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --json) JSON_OUT=1; shift ;;
    -y|--yes|--non-interactive) NON_INTERACTIVE=1; shift ;;
    *) echo "Usage: $0 [--json] [--yes]" >&2; exit 2 ;;
  esac
done

if [[ -z "${JAVA_HOME:-}" && -d "${HOME}/.aibridge/jdks/jdk-21" ]]; then
  export JAVA_HOME="${HOME}/.aibridge/jdks/jdk-21"
fi
if [[ -z "${ANDROID_HOME:-}" && -d "${HOME}/Android/Sdk" ]]; then
  export ANDROID_HOME="${HOME}/Android/Sdk"
fi

t0="$(date +%s)"
cargo test --manifest-path "${REPO_ROOT}/Cargo.toml" --workspace >/dev/null
t1="$(date +%s)"
(cd "${REPO_ROOT}/android" && ./gradlew testDebugUnitTest --no-daemon >/dev/null)
t2="$(date +%s)"

RUST_SEC=$((t1 - t0))
ANDROID_SEC=$((t2 - t1))

if [[ "${JSON_OUT}" -eq 1 ]]; then
  printf '{"ok":true,"rust_test_seconds":%s,"android_unit_test_seconds":%s,"non_interactive":%s}\n' \
    "${RUST_SEC}" "${ANDROID_SEC}" "$([[ "${NON_INTERACTIVE}" -eq 1 ]] && echo true || echo false)"
else
  echo "Benchmarks complete: rust_test=${RUST_SEC}s, android_unit_test=${ANDROID_SEC}s"
fi

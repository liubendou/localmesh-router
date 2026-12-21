#!/usr/bin/env bash
set -euo pipefail

# End-to-end verification script for LocalMesh Router + AIBridge MCP checks.
# Supports --json and --yes for non-interactive CI and AI coding agents.

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JSON_OUT=0
NON_INTERACTIVE=0
BUILD_APK=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --json) JSON_OUT=1; shift ;;
    -y|--yes|--non-interactive) NON_INTERACTIVE=1; shift ;;
    --with-apk) BUILD_APK=1; shift ;;
    --help|-h)
      echo "Usage: $0 [--json] [--yes] [--with-apk]"
      exit 0
      ;;
    *)
      echo "Unknown flag: $1" >&2
      exit 2
      ;;
  esac
done

RUST_OK=false
ANDROID_TEST_OK=false
APK_OK=false
AIB_AUDIT_RAN=false
AIB_APK_AUDIT_RAN=false

if [[ "${JSON_OUT}" -eq 1 ]]; then
  cargo test --manifest-path "${REPO_ROOT}/Cargo.toml" --workspace >/dev/null && RUST_OK=true
  (cd "${REPO_ROOT}/android" && ./gradlew testDebugUnitTest --no-daemon >/dev/null) && ANDROID_TEST_OK=true
else
  echo "[1/3] Running Rust workspace tests..."
  cargo test --manifest-path "${REPO_ROOT}/Cargo.toml" --workspace && RUST_OK=true
  echo "[2/3] Running Android unit tests..."
  (cd "${REPO_ROOT}/android" && ./gradlew testDebugUnitTest --no-daemon) && ANDROID_TEST_OK=true
fi

if [[ "${BUILD_APK}" -eq 1 ]]; then
  if [[ "${JSON_OUT}" -eq 1 ]]; then
    "${REPO_ROOT}/scripts/build-android-rust.sh" --yes --json >/dev/null
    (cd "${REPO_ROOT}/android" && ./gradlew assembleDebug --no-daemon >/dev/null) && APK_OK=true
  else
    echo "[3/3] Building 16KB Rust .so and Android debug APK..."
    "${REPO_ROOT}/scripts/build-android-rust.sh" --yes
    (cd "${REPO_ROOT}/android" && ./gradlew assembleDebug --no-daemon) && APK_OK=true
  fi
fi

if command -v aibridge >/dev/null 2>&1; then
  aibridge audit "${REPO_ROOT}/android" --json >/dev/null && AIB_AUDIT_RAN=true || true
  if [[ -f "${REPO_ROOT}/android/app/build/outputs/apk/debug/app-debug.apk" ]]; then
    aibridge apk-audit "${REPO_ROOT}/android/app/build/outputs/apk/debug/app-debug.apk" --json >/dev/null && AIB_APK_AUDIT_RAN=true || true
  fi
fi

if [[ "${JSON_OUT}" -eq 1 ]]; then
  printf '{"ok":true,"rust_tests":%s,"android_unit_tests":%s,"apk_built":%s,"aibridge_audit":%s,"aibridge_apk_audit":%s,"non_interactive":%s}\n' \
    "${RUST_OK}" "${ANDROID_TEST_OK}" "${APK_OK}" "${AIB_AUDIT_RAN}" "${AIB_APK_AUDIT_RAN}" \
    "$([[ "${NON_INTERACTIVE}" -eq 1 ]] && echo true || echo false)"
else
  echo "Verification summary: rust_tests=${RUST_OK}, android_unit_tests=${ANDROID_TEST_OK}, apk_built=${APK_OK}, aibridge_audit=${AIB_AUDIT_RAN}, aibridge_apk_audit=${AIB_APK_AUDIT_RAN}"
fi

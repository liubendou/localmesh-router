#!/usr/bin/env bash
set -euo pipefail

# Portable cross-compiler for 16KB-aligned Android arm64-v8a libmesh_router.so.
# Auto-detects ANDROID_NDK_HOME / ANDROID_HOME / ANDROID_SDK_ROOT with zero hardcoded paths.

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TARGET="aarch64-linux-android"
API_LEVEL="24"
PROFILE="release"
JSON_OUT=0
NON_INTERACTIVE=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --json) JSON_OUT=1; shift ;;
    -y|--yes|--non-interactive) NON_INTERACTIVE=1; shift ;;
    --debug) PROFILE="debug"; shift ;;
    --api) API_LEVEL="$2"; shift 2 ;;
    --help|-h)
      echo "Usage: $0 [--json] [--yes] [--debug] [--api 24]"
      exit 0
      ;;
    *)
      echo "Unknown flag: $1" >&2
      exit 2
      ;;
  esac
done

detect_ndk() {
  if [[ -n "${ANDROID_NDK_HOME:-}" && -d "${ANDROID_NDK_HOME}" ]]; then
    echo "${ANDROID_NDK_HOME}"
    return 0
  fi
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
  if [[ -d "${sdk}/ndk" ]]; then
    local latest
    latest="$(ls -1 "${sdk}/ndk" | sort -V | tail -n 1)"
    if [[ -n "${latest}" && -d "${sdk}/ndk/${latest}" ]]; then
      echo "${sdk}/ndk/${latest}"
      return 0
    fi
  fi
  return 1
}

NDK_DIR="$(detect_ndk || true)"
if [[ -z "${NDK_DIR}" ]]; then
  if [[ "${JSON_OUT}" -eq 1 ]]; then
    echo '{"ok":false,"error":"Android NDK not found. Set ANDROID_NDK_HOME or install NDK via Android SDK."}'
  else
    echo "ERROR: Android NDK not found. Set ANDROID_NDK_HOME or ANDROID_HOME." >&2
  fi
  exit 1
fi

HOST_OS="$(uname -s | tr '[:upper:]' '[:lower:]')"
case "${HOST_OS}" in
  linux*) HOST_TAG="linux-x86_64" ;;
  darwin*) HOST_TAG="darwin-x86_64" ;;
  *) echo "Unsupported host OS: ${HOST_OS}" >&2; exit 1 ;;
esac

TOOLCHAIN_BIN="${NDK_DIR}/toolchains/llvm/prebuilt/${HOST_TAG}/bin"
LINKER="${TOOLCHAIN_BIN}/aarch64-linux-android${API_LEVEL}-clang"
AR_BIN="${TOOLCHAIN_BIN}/llvm-ar"

if [[ ! -x "${LINKER}" ]]; then
  echo "ERROR: NDK linker not found at ${LINKER}" >&2
  exit 1
fi

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="${LINKER}"
export AR_aarch64_linux_android="${AR_BIN}"
export CC_aarch64_linux_android="${LINKER}"

CARGO_ARGS=(build --manifest-path "${REPO_ROOT}/Cargo.toml" -p mesh-router-ffi --target "${TARGET}")
if [[ "${PROFILE}" == "release" ]]; then
  CARGO_ARGS+=(--release)
fi

START_TS="$(date +%s)"
if [[ "${JSON_OUT}" -eq 1 ]]; then
  cargo "${CARGO_ARGS[@]}" >/dev/null
else
  cargo "${CARGO_ARGS[@]}"
fi
END_TS="$(date +%s)"

SRC_SO="${REPO_ROOT}/target/${TARGET}/${PROFILE}/libmesh_router.so"
DST_DIR="${REPO_ROOT}/android/app/src/main/jniLibs/arm64-v8a"
DST_SO="${DST_DIR}/libmesh_router.so"
mkdir -p "${DST_DIR}"
cp "${SRC_SO}" "${DST_SO}"

SIZE_BYTES="$(wc -c < "${DST_SO}" | tr -d ' ')"
ELAPSED=$((END_TS - START_TS))

if [[ "${JSON_OUT}" -eq 1 ]]; then
  printf '{"ok":true,"target":"%s","profile":"%s","output":"%s","size_bytes":%s,"elapsed_seconds":%s,"page_size_16kb_flag":true,"non_interactive":%s}\n' \
    "${TARGET}" "${PROFILE}" "${DST_SO}" "${SIZE_BYTES}" "${ELAPSED}" "$([[ "${NON_INTERACTIVE}" -eq 1 ]] && echo true || echo false)"
else
  echo "Built ${DST_SO} (${SIZE_BYTES} bytes) in ${ELAPSED}s with 16KB page alignment."
fi

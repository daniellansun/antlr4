#!/usr/bin/env bash
# Shared packaged-artifact lookup helpers for CI verification scripts.
# Intended to be sourced by .github/scripts/verify-*.sh under `set -euo pipefail`.

find_single_file() {
  local dir="$1"
  local pattern="$2"
  shift 2
  local found=""
  local count=0
  local candidate
  local exclude
  local skip
  for candidate in "${dir}"/${pattern}; do
    [ -f "${candidate}" ] || continue
    skip=0
    if [ "$#" -gt 0 ]; then
      for exclude in "$@"; do
        case "${candidate}" in
          ${exclude})
            skip=1
            break
            ;;
        esac
      done
    fi
    if [ "${skip}" -eq 0 ]; then
      found="${candidate}"
      count=$((count + 1))
    fi
  done
  if [ "${count}" -ne 1 ]; then
    echo "ERROR: Expected exactly 1 file matching ${dir}/${pattern}, found ${count}" >&2
    exit 1
  fi
  printf '%s' "${found}"
}

find_runtime_jar() {
  local dir="${1:-runtime/Java/target}"
  find_single_file "${dir}" "antlr4-runtime-*.jar" \
    "*-sources.jar" "*-javadoc.jar" "*-tests.jar"
}

find_tool_jar() {
  local dir="${1:-tool/target}"
  find_single_file "${dir}" "antlr4-*.jar" \
    "*-complete.jar" "*-sources.jar" "*-javadoc.jar" "*-tests.jar"
}

find_complete_jar() {
  local dir="${1:-tool/target}"
  find_single_file "${dir}" "antlr4-*-complete.jar"
}

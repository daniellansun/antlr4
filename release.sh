#!/usr/bin/env bash
set -euo pipefail

DRY_RUN=0
PASS_ARGS=()
for arg in "$@"; do
  if [ "${arg}" = "--dry-run" ]; then
    DRY_RUN=1
  else
    PASS_ARGS+=("${arg}")
  fi
done

if [ "${DRY_RUN}" -eq 0 ]; then
  if command -v git >/dev/null 2>&1 && git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    if [ -n "$(git status --porcelain)" ]; then
      echo "ERROR: Working tree has uncommitted changes. Commit or stash before cutting a release (or pass --dry-run)." >&2
      exit 1
    fi
  fi
else
  PASS_ARGS+=("-Dcentral.skipUpload=true")
fi

JAVA_BIN="java"
if [ -n "${JAVA_HOME:-}" ] && [ -x "${JAVA_HOME}/bin/java" ]; then
  JAVA_BIN="${JAVA_HOME}/bin/java"
fi
JAVA_VER_OUT="$("${JAVA_BIN}" -version 2>&1 || true)"
case "${JAVA_VER_OUT}" in
  *'version "1.8.'*)
    ;;
  *)
    ALLOW_NON_JDK8=0
    for arg in ${PASS_ARGS[@]+"${PASS_ARGS[@]}"}; do
      case "${arg}" in
        -Drelease.java.version.range=*) ALLOW_NON_JDK8=1 ;;
      esac
    done
    if [ "${ALLOW_NON_JDK8}" -eq 0 ]; then
      echo "ERROR: Release builds require OpenJDK 8 (or pass -Dmaven.compiler.release=8 -Drelease.java.version.range=[1.8,))." >&2
      printf '%s\n' "${JAVA_VER_OUT}" >&2
      exit 1
    fi
    ;;
esac

export TZ=UTC
AVAILABLE_LOCALES="$(locale -a 2>/dev/null || true)"
if grep -qiE '^C\.(UTF-?8|utf8)$' <<< "${AVAILABLE_LOCALES}"; then
  export LC_ALL=C.UTF-8
elif grep -qiE '^en_US\.(UTF-?8|utf8)$' <<< "${AVAILABLE_LOCALES}"; then
  export LC_ALL=en_US.UTF-8
else
  export LC_ALL=C
fi
export MAVEN_OPTS="${MAVEN_OPTS:+${MAVEN_OPTS} }-Dfile.encoding=UTF-8 -Duser.language=en -Duser.timezone=UTC"

mvn clean deploy -Prelease \
  -Dmaven.build.cache.enabled=false \
  -Dantlr.testinprocess=true \
  -Djava.awt.headless=true \
  -DJDK_SOURCE_ROOT=../runtime/Java/src \
  -Dperformance.package= \
  ${PASS_ARGS[@]+"${PASS_ARGS[@]}"}

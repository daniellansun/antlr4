#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "${SCRIPT_DIR}"

DRY_RUN=0
ALLOW_NON_JDK8=0
ALLOW_SNAPSHOT=0
ALLOW_TAGGED_HEAD=0
PASS_ARGS=()
for arg in "$@"; do
  if [ "${arg}" = "--dry-run" ]; then
    DRY_RUN=1
  else
    case "${arg}" in
      -Drelease.java.version.range=*) ALLOW_NON_JDK8=1 ;;
      -Drelease.allowSnapshot=true) ALLOW_SNAPSHOT=1 ;;
      -Drelease.allowTaggedHead=true) ALLOW_TAGGED_HEAD=1 ;;
    esac
    PASS_ARGS+=("${arg}")
  fi
done

PROJECT_VERSION=""
OUTPUT_TIMESTAMP=""
if [ -f "pom.xml" ]; then
  PROJECT_VERSION="$(awk '/<version>/{ sub(/.*<version>/, ""); sub(/<\/version>.*/, ""); gsub(/^[[:space:]]+|[[:space:]]+$/, ""); print; exit }' pom.xml)"
  OUTPUT_TIMESTAMP="$(awk '/<project\.build\.outputTimestamp>/{ sub(/.*<project\.build\.outputTimestamp>/, ""); sub(/<\/project\.build\.outputTimestamp>.*/, ""); gsub(/^[[:space:]]+|[[:space:]]+$/, ""); print; exit }' pom.xml)"
fi

if [ "${DRY_RUN}" -eq 0 ]; then
  if command -v git >/dev/null 2>&1 && git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    if [ -n "$(git status --porcelain)" ]; then
      echo "ERROR: Working tree has uncommitted changes. Commit or stash before cutting a release (or pass --dry-run)." >&2
      exit 1
    fi
    if [ "${ALLOW_TAGGED_HEAD}" -eq 0 ]; then
      EXISTING_TAGS="$(git tag --points-at HEAD 2>/dev/null || true)"
      if [ -n "${EXISTING_TAGS}" ]; then
        echo "ERROR: HEAD is already tagged (${EXISTING_TAGS//$'\n'/, }). Refusing duplicate release deploy (pass --dry-run or -Drelease.allowTaggedHead=true to override)." >&2
        exit 1
      fi
    fi
  fi
  if [ "${ALLOW_SNAPSHOT}" -eq 0 ]; then
    case "${PROJECT_VERSION}" in
      *-SNAPSHOT)
        echo "ERROR: Refusing real release deploy of SNAPSHOT version '${PROJECT_VERSION}'. Bump POM versions first, pass --dry-run, or override with -Drelease.allowSnapshot=true." >&2
        exit 1
        ;;
    esac
  fi
  if [ -n "${OUTPUT_TIMESTAMP}" ]; then
    TS_DATE="${OUTPUT_TIMESTAMP%%T*}"
    HEAD_DATE=""
    if command -v git >/dev/null 2>&1 && git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
      HEAD_DATE="$(git show -s --format=%cs HEAD 2>/dev/null || true)"
    fi
    TODAY_UTC="$(date -u +%Y-%m-%d 2>/dev/null || true)"
    REF_DATE="${HEAD_DATE:-${TODAY_UTC}}"
    if [ -n "${REF_DATE}" ] && [[ "${TS_DATE}" < "${REF_DATE}" ]]; then
      echo "WARNING: pom.xml <project.build.outputTimestamp> (${OUTPUT_TIMESTAMP}) predates ${REF_DATE}. Update it before cutting a release." >&2
    fi
  fi
else
  # Single --dry-run rule: always append after caller args so Maven's last -D wins.
  PASS_ARGS+=("-Dcentral.skipUpload=true")
fi

if [ -n "${JAVA_HOME:-}" ]; then
  if [ -x "${JAVA_HOME}/bin/java" ]; then
    JAVA_BIN="${JAVA_HOME}/bin/java"
  elif [ -x "${JAVA_HOME}/bin/java.exe" ]; then
    JAVA_BIN="${JAVA_HOME}/bin/java.exe"
  else
    echo "ERROR: JAVA_HOME is set to '${JAVA_HOME}', but no executable bin/java was found." >&2
    exit 1
  fi
else
  JAVA_BIN="java"
fi

if [ "${ALLOW_NON_JDK8}" -eq 0 ]; then
  JAVA_VER_OUT="$("${JAVA_BIN}" -version 2>&1 || true)"
  case "${JAVA_VER_OUT}" in
    *'version "1.8.'*)
      ;;
    *)
      echo "ERROR: Release builds require OpenJDK 8 (or pass -Dmaven.compiler.release=8 -Drelease.java.version.range=[1.8,))." >&2
      printf '%s\n' "${JAVA_VER_OUT}" >&2
      exit 1
      ;;
  esac
fi

export TZ=UTC
AVAILABLE_LOCALES="$(locale -a 2>/dev/null || true)"
if grep -qiE '^C\.(UTF-?8|utf8)$' <<< "${AVAILABLE_LOCALES}"; then
  export LC_ALL=C.UTF-8
elif grep -qiE '^en_US\.(UTF-?8|utf8)$' <<< "${AVAILABLE_LOCALES}"; then
  export LC_ALL=en_US.UTF-8
else
  export LC_ALL=C
fi
export MAVEN_OPTS="${MAVEN_OPTS:+${MAVEN_OPTS} }-Dfile.encoding=UTF-8 -Duser.language=en -Duser.timezone=UTC -Djava.awt.headless=true"

mvn clean deploy -Prelease \
  -Dmaven.build.cache.enabled=false \
  -Dantlr.testinprocess=true \
  -DJDK_SOURCE_ROOT=../runtime/Java/src \
  -Dperformance.package= \
  ${PASS_ARGS[@]+"${PASS_ARGS[@]}"}

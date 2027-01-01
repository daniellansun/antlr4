---
trigger: glob
description: GitHub Actions CI workflow security, multi-CDN Maven installation, Node 24 action compatibility, and Surefire flag hygiene.
globs:
  - ".github/workflows/*.yml"
  - ".github/workflows/*.yaml"
---

# GitHub Actions CI Workflow Invariants

## Maven Provisioning & Caching
- Never download Maven directly from `archive.apache.org` via bare `wget -q` without retries or caching (`archive.apache.org` applies `Vary: Slow,Glacial` rate limiting under parallel GitHub Actions matrices and exits with `wget` code `4`).
- Download Maven CDN-first (`repo.maven.apache.org` → `dlcdn.apache.org` → `archive.apache.org` fallback) using `curl --fail --show-error --silent --location --proto '=https' --proto-redir '=https' --tlsv1.2 --retry 3 --retry-delay 2 --retry-all-errors --connect-timeout 15 --max-time 90`.
- Always pin `MAVEN_VERSION` and official `MAVEN_SHA512` in workflow `env`, verify `sha512sum -c` inside the mirror loop, truncate the `mktemp` archive with `: > "${TMP_ZIP}"` to preserve `0600` permissions, extract into a same-filesystem staging directory under `${HOME}/.cache`, clean temp artifacts in `trap ... EXIT`, and atomically `mv` into place.
- Cache `${HOME}/.cache/apache-maven-${MAVEN_VERSION}` with `actions/cache`, and validate cache hits with `[ -x "${MAVEN_DIR}/bin/mvn" ] && "${MAVEN_DIR}/bin/mvn" --version >/dev/null 2>&1` so truncated or corrupted caches self-heal by re-downloading.

## Actions Runtime, Security & Matrix Hygiene
- Keep all GitHub Actions on Node 24 native majors (`actions/checkout@v7`, `actions/setup-java@v6`, `actions/cache@v6`, `codecov/codecov-action@v7`) and verify live `action.yml` `runs.using`, supported `inputs`, and composite sub-action refs via `gh api` whenever bumping an action.
- Declare least-privilege workflow `permissions: { contents: read }`, `persist-credentials: false` on `actions/checkout`, PR-only `concurrency` (`cancel-in-progress: ${{ github.event_name == 'pull_request' }}`), and explicit job/step `timeout-minutes`.
- On `actions/setup-java@v6`, omit `check-latest: true` (it disables the built-in 7-day stale-metadata fallback), and set `set-default: false` + `cache-jdk: true` on non-default Test JDK legs so Build JDK 8 remains `PATH`/`JAVA_HOME` default.
- On non-JDK-8 Surefire legs (`-Djvm="$TEST_JVM"`), pass `-Djava.awt.headless=true` via `MAVEN_OPTS` and `-DargLine="-ea -Djava.awt.headless=true"` only—do not duplicate `-Djava.awt.headless=true` as a bare Maven CLI property (triggers Surefire duplicate-property warnings).
- Execute `mvn verify` across all matrix legs (running both Surefire unit tests and `runtime/Java` Failsafe OSGi/packaging ITs), and place the JDK 8 Gate G5 Reproducible Builds step strictly **after** `codecov/codecov-action` (so `mvn clean` never deletes `jacoco.xml`), running `mvn artifact:check-buildplan`, `TZ=UTC mvn clean install -Prelease -Dgpg.skip=true -DskipTests -DskipITs`, and `TZ=America/Los_Angeles mvn clean verify artifact:compare -Prelease -Dgpg.skip=true -Dtest=NonExistentUnitTest -Dsurefire.failIfNoSpecifiedTests=false -Dbuildinfo.ignoreJavadoc=false`, with an `EXIT` trap deleting `${HOME}/.m2/repository/me/sunlan/*/${PROJECT_VER}` whenever `${PROJECT_VER}` is non-SNAPSHOT so `actions/cache` never retains disposable release builds.

## Pre-Commit Workflow Verification
- Before finishing any workflow change, validate YAML syntax (`ruby -ryaml -e 'YAML.load_file(...)'`), shell syntax (`bash -n`), and an isolated temp-directory dry-run of the Maven installer covering cold download + SHA-512 verify, warm cache hit, and corrupted-cache self-healing (e.g., deleting `boot/` while keeping `bin/mvn` executable).

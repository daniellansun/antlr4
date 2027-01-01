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
- Cache `${HOME}/.cache/apache-maven-${MAVEN_VERSION}` with SHA-pinned `actions/cache`, validate cache hits with `[ -x "${MAVEN_DIR}/bin/mvn" ] && "${MAVEN_DIR}/bin/mvn" --version >/dev/null 2>&1` (and on Windows `[ -s "${MAVEN_DIR}/bin/mvn.cmd" ]` + `mvn.cmd --version`) so truncated or corrupted caches self-heal by re-downloading, guard `cygpath -w` inside `pwsh` fallback (so Linux runners never crash), verify `[ -x "${JAVA_HOME_POSIX}/bin/jar" ]` in `jar xf` fallback, `chmod +x` all `bin/mvn*`, and export `MAVEN_HOME` and `M2_HOME` to `GITHUB_ENV`.

## Actions Runtime, Security & Matrix Hygiene
- Pin all 5 external GitHub Actions (`actions/checkout`, `actions/setup-java`, `actions/cache`, `codecov/codecov-action`, `graalvm/setup-graalvm`) to immutable 40-char commit SHAs with `# vX.Y.Z` comments on Node 24 native majors, and verify live `action.yml` `runs.using`, supported `inputs`, and composite sub-action refs via `gh api` whenever bumping an action.
- Declare least-privilege workflow `permissions: { contents: read }`, `persist-credentials: false` on `actions/checkout`, PR-only `concurrency` (`cancel-in-progress: ${{ github.event_name == 'pull_request' }}`), and explicit job/step `timeout-minutes`.
- Pin runners to `ubuntu-24.04` and `windows-2025` (never floating `windows-latest` or EOL `ubuntu-22.04`), always predicate OS-specific steps on `runner.os == 'Linux'` / `runner.os == 'Windows'` (never hardcode a runner image label in `if:`), gate `test`/`graalvm` on a `changes` doc-filtering preflight (excluding `LICENSE.txt`, which is packaged into JARs), and enforce an `if: always()` `build-gate` aggregator asserting every `needs.<job>.result` is `'success'` or `'skipped'`.
- On `actions/setup-java`, omit `check-latest: true` (it disables the built-in 7-day stale-metadata fallback), and set `set-default: false` + `cache-jdk: true` on non-default Test JDK legs so Build JDK 8 remains `PATH`/`JAVA_HOME` default.
- `.mvn/jvm.config` supplies `-Xmx1g -Djava.awt.headless=true` for Maven and root `pom.xml` (`MB-05`) supplies `-ea -Djava.awt.headless=true`, `antlr.testinprocess=true`, `JDK_SOURCE_ROOT`, and `performance.package=` to Surefire/Failsafe forks across all legs (including `-Djvm="${TEST_JVM}"`)—never duplicate bare `-Djava.awt.headless=true` on the Maven CLI (triggers Surefire duplicate-property warnings).
- Execute `mvn verify` across all matrix legs (with `-Pnative-image` passed directly on the GraalVM leg to eliminate redundant rebuilds); upload `runtime/Java`, `tool`, and `antlr4-maven-plugin` `jacoco.xml` to Codecov guarded on same-repo events so external fork PRs without `CODECOV_TOKEN` never abort Gate G5; place Gate G5 strictly **after** Codecov, running `mvn artifact:check-buildplan`, `TZ=UTC mvn clean install -Prelease -Dgpg.skip=true -Dmaven.test.skip=true`, `TZ=America/Los_Angeles mvn clean verify artifact:compare -Prelease -Dgpg.skip=true -Dmaven.test.skip=true -Dbuildinfo.ignoreJavadoc=false`, and unconditionally `TZ=America/Los_Angeles mvn -pl runtime/Java test-compile failsafe:integration-test failsafe:verify` (using hoisted `<systemPropertyVariables>`), with an unconditional `EXIT` trap deleting `${HOME}/.m2/repository/me/sunlan/*/${PROJECT_VER}` (for both SNAPSHOT and non-SNAPSHOT). Keep the 4 Linux `MB-23` CI gates active: `release.sh --dry-run` + negative guards (JDK 8), JDK 25 build-JDK `--release 8` smoke test, Gradle relocation smoke check (JDK 21, cleaning `~/.m2`), and Gate G4 consumer AP + JPMS `--module-path` smoke checks.

## Pre-Commit Workflow Verification
- Before finishing any workflow change, validate YAML syntax (`ruby -ryaml -e 'YAML.load_file(...)'`), shell syntax (`bash -n`), and an isolated temp-directory dry-run of the Maven installer covering cold download + SHA-512 verify, warm cache hit, and corrupted-cache self-healing (e.g., deleting `boot/` while keeping `bin/mvn` executable).

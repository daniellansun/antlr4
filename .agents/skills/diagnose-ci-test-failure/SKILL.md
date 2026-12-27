---
name: diagnose-ci-test-failure
description: Triage and fix a failing GitHub Actions `build` run (.github/workflows/build-test.yml) on this repository, including intermittent/flaky test failures that do not reproduce on a fast workstation. Use when the user reports a failing Actions run or job URL. Do NOT use for performance regressions (use diagnose-and-verify-runtime-regression) or general code review (use grok-code-review).
---

# GitHub Actions Test Failure Triage

## Step 1: Gather Facts via the Public API (no login required)
Job logs (`/actions/jobs/<id>/logs`) return `403` without credentials; never try to bypass that. Use the public endpoints instead:
```sh
curl -fsSL https://api.github.com/repos/daniellansun/antlr4/actions/jobs/<JOB_ID>                 # matrix name, failing step
curl -fsSL https://api.github.com/repos/daniellansun/antlr4/check-runs/<JOB_ID>/annotations       # exit code, warnings
curl -fsSL "https://api.github.com/repos/daniellansun/antlr4/actions/runs?branch=opt&per_page=8"  # pass/fail history
```

## Step 2: Classify Before Touching Code
- Run `git diff --stat <last-green-sha> <failing-sha>`. If only docs/rules changed and the same source tree passed earlier, treat it as a **flaky test**, not a regression.
- If the failing test name is still unknown after Step 3, ask the user to paste the `<<< FAILURE` / `Tests in error` section of the log.

## Step 3: Reproduce Under CI-Like Conditions
Run the exact `mvn test` command from `build-test.yml` (same `-D` flags and `MAVEN_OPTS`), pinned to 2 CPUs like a GitHub runner, for at least 3 iterations. Use `-Dmaven.test.failure.ignore=true` so every module runs, and exclude the headless-AWT `TreeViewer`/PostScript GUI tests locally (they need fontconfig; they pass on CI):
```sh
for i in 1 2 3; do
  MAVEN_OPTS="-Xmx1g -Djava.awt.headless=true" taskset -c 0-1 mvn test -DENABLE_JACOCO=true \
    -Dantlr.testinprocess=true -Djava.awt.headless=true -DJDK_SOURCE_ROOT=../runtime/Java/src \
    -Dperformance.package= -Dmaven.test.failure.ignore=true -Dsurefire.failIfNoSpecifiedTests=false \
    -Dtest='<GUI exclusions>' > /tmp/ci_repro_$i.log 2>&1
  grep -hE "<<< (FAILURE|ERROR)" */target/surefire-reports/*.txt runtime/Java/target/surefire-reports/*.txt
done
```
Surefire reports are overwritten each iteration, so read the assertion message from `/tmp/ci_repro_<i>.log`.

## Step 4: Fix the Root Cause, Then Prove Stability
- Fix the race or shared-state bug in the test or code itself. Never just add retries or `@Ignore`.
- **Sweep sibling tests before closing a flake:** When a failure stems from 2-vCPU scheduling, JaCoCo instrumentation slowdown, or GC retention, audit sibling tests across `runtime/Java/test`, `tool/test`, and `antlr4-maven-plugin/src/test` for the same antipatterns before finishing:
  - Fixed `Thread.sleep(...)` synchronization or short timeout windows shared across non-timeout sub-tests (replace with `LockSupport.getBlocker(...)` polling and isolated timeout fixtures).
  - Same-frame `local = null; System.gc()` `WeakReference` checks (move allocation into a separate static helper frame under Zulu 8 + JaCoCo).
  - Background stress threads lacking `try/finally` stop flags, bounded `join(...)`, `assertFalse(t.isAlive())`, or `AtomicReference<Throwable>` propagation.
  - Concurrent Takari `TestMavenRuntime` `lookupConfiguredMojo` calls (configure `Antlr4Mojo` sequentially on the test thread, then run `mojo.execute()` concurrently).
  - `System.currentTimeMillis()`-only temp directories (add a monotonic `AtomicLong` suffix) or tight `< 5 s` wall-clock assertions under JaCoCo (widen to `>= 10–15 s`).
- Re-run the single test on 2 CPUs `>= 20` times (`mvn -q -o -pl <module> test -Dtest='Class#method'` in a loop), then the full module suite with JaCoCo.
- Commit/push only on explicit instruction, then stop: do not poll CI afterwards (the user reports new failures).

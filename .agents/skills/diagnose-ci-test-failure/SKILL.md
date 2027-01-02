---
name: diagnose-ci-test-failure
description: Triage and fix a failing GitHub Actions `build` run (.github/workflows/build-test.yml) on this repository, including intermittent/flaky test failures that do not reproduce on a fast workstation. Use when the user reports a failing Actions run or job URL. Do NOT use for performance regressions (use diagnose-and-verify-runtime-regression) or general code review (use grok-code-review).
---

# GitHub Actions Test Failure Triage

## Step 1: Gather Facts (Prefer Authenticated `gh`, Fallback to Public API)
1. When the GitHub plugin (`gh` CLI) is connected, inspect failing step names, annotations, and failed logs directly:
```sh
gh run view <RUN_ID> --job <JOB_ID> --log-failed
gh api repos/daniellansun/antlr4/actions/jobs/<JOB_ID> --jq '{name, conclusion, steps: [.steps[] | {number, name, conclusion, started_at, completed_at}]}'
gh api repos/daniellansun/antlr4/check-runs/<JOB_ID>/annotations
gh run list --branch <BRANCH> --limit 10
```
2. If unauthenticated (`gh` unavailable), `/actions/jobs/<id>/logs` returns `403` (never try to bypass that); use public endpoints instead—and always inspect **all** matrix jobs in `/actions/runs/<RUN_ID>/jobs?per_page=50` (not just the single `<JOB_ID>` reported) so simultaneous multi-OS failures (e.g., Linux JDK 8 + JaCoCo vs. Windows `tool`) are caught together:
```sh
curl -fsSL "https://api.github.com/repos/daniellansun/antlr4/actions/runs/<RUN_ID>/jobs?per_page=50"  # full OS/JDK matrix status
curl -fsSL "https://api.github.com/repos/daniellansun/antlr4/actions/jobs/<JOB_ID>"                    # matrix name, failing step & duration
curl -fsSL "https://api.github.com/repos/daniellansun/antlr4/check-runs/<JOB_ID>/annotations"          # exit code, log line number, warnings
curl -fsSL "https://api.github.com/repos/daniellansun/antlr4/actions/runs?branch=<BRANCH>&per_page=8"  # pass/fail history
```
Compare each failed job's check-run annotation line number (`.github:<line>`) and step duration against a local `mvn verify` log to narrow the exact failing module (e.g., `runtime/Java` vs. `tool` vs. `antlr4-maven-plugin`).

## Step 2: Classify Before Touching Code
- **Check the failing step name first:** Separate **infrastructure/setup failures** (e.g., `Set up Maven` CDN/cache errors, post-Codecov dirty working tree before `Verify Linux Release Script` from missing `cleanup: true`), **GraalVM Native Image AOT failures** (`Verify GraalVM Native Image CLI`: closed-world `STNoSuchPropertyException` / `warning(22)` from unregistered concrete subclasses in `reflect-config.json` or MSYS2 `SIGPIPE`), and **unit/IT test failures** (`Verify with Maven`). Do not misdiagnose an infra/AOT step failure as a flaky unit test—yet also inspect recent failed runs in `gh run list` to catch latent CI test flakes.
- Run `git diff --stat <last-green-sha> <failing-sha>`. If only docs/rules changed and the same source tree passed earlier, treat it as a **flaky test**, not a regression.
- If the failing test name is still unknown after Step 3 (e.g., unauthenticated `403` on `/logs` plus a 1/64 identity-hash flake or Windows-only failure), give the user **direct clickable job URLs** (`https://github.com/daniellansun/antlr4/actions/runs/<RUN_ID>/job/<JOB_ID>`) for each distinct failure class (e.g., 1 Linux job + 1 Windows job) and ask them to paste the `<<< FAILURE` / `Tests in error` section rather than guessing blindly.

## Step 3: Reproduce Under CI-Like Conditions
Run the exact `verify` command from `build-test.yml` (`.mvn/jvm.config` and root `pom.xml` supply `-Xmx1g`, `-ea`, `-Djava.awt.headless=true`, `antlr.testinprocess=true`, `JDK_SOURCE_ROOT`, and `performance.package=` automatically—never duplicate `-Djava.awt.headless=true` on the CLI), pinned to 2 CPUs like a GitHub runner, for at least 3 iterations (use `-Dmaven.test.failure.ignore=true` so every module runs; only exclude PostScript/GUI tests locally if the host lacks fontconfig, and stress-test headless `TestGuiAndTestRig` directly when fontconfig is installed):
```sh
for i in 1 2 3; do
  taskset -c 0-1 ./mvnw verify -DENABLE_JACOCO=true \
    -Dmaven.test.failure.ignore=true -Dsurefire.failIfNoSpecifiedTests=false > /tmp/ci_repro_$i.log 2>&1
  grep -hE "<<< (FAILURE|ERROR)" */target/surefire-reports/*.txt runtime/Java/target/surefire-reports/*.txt \
    */target/failsafe-reports/*.txt runtime/Java/target/failsafe-reports/*.txt 2>/dev/null || true
done
```
Surefire reports are overwritten each iteration, so read the assertion message from `/tmp/ci_repro_<i>.log`.

### Windows-Only Failure Simulation on Linux
When all `ubuntu-24.04` matrix jobs pass and `windows-2025` jobs fail:
1. **ST4 `AutoIndentWriter` CRLF mismatches:** Reproduce byte-for-byte on Linux by running suspected `tool/test` classes with `java -ea -Dline.separator=$'\r\n' -cp ... org.junit.runner.JUnitCore <TestClass>` (ST4 reads `line.separator` dynamically).
2. **`JarURLConnection` / `JarFileFactory` handle locks:** Inspect `/proc/self/fd` immediately after closing `InputStream` + `URLClassLoader` on temp JARs across JDK 8/17/25—any remaining open FD to a temp `.jar` guarantees a Windows `FileSystemException` during `Files.deleteIfExists`/`deleteTree`.
3. **Windows `core.autocrlf` `.g4` fixtures:** Convert repository `.g4` fixtures to `\r\n` in memory and assert `DirectG4Parser` / `Antlr3GrammarParserFallback` AST + token parity.
4. **Windows `8.3` temp paths (`RUNNER~1`), `Properties` backslashes & MSYS2 scripts:** Audit `toRealPath()` parity, `Properties` `\\` escaping, `MojoTestSupport.containsPath`, `release.bat` System32 `findstr.exe`, and `set -euo pipefail` pipes (no `| head`, use `| sed -n`).

### GraalVM Native Image AOT Failure Triage
When `graalvm` (`verify-native-image.sh`) fails with `STNoSuchPropertyException`, `warning(22)`, or missing resources:
1. Run `TestNativeImageReflectConfig` (its live worker-thread ST4 audit catches unregistered concrete subclasses of `GrammarAST`/`OutputModelObject`/`STWriter` without needing a local GraalVM toolchain).
2. Update `tool/resources/META-INF/native-image/me.sunlan/antlr4/{reflect-config.json,resource-config.json,native-image.properties}` and add a reproducing smoke case to `.github/scripts/verify-native-image.sh`.

## Step 4: Fix the Root Cause, Then Prove Stability
- Fix the race or shared-state bug in the test or code itself. Never just add retries or `@Ignore`.
- **If fixing `.github/workflows/build-test.yml`:** Follow `.agents/rules/ci-workflow-invariants.md`, validate YAML (`ruby -ryaml`), `bash -n`, live `gh api` action schemas (`node24`), and a temp-dir dry-run verifying cold download + SHA-512, warm cache hit, and corrupted-cache self-healing.
- **Sweep sibling tests before closing a flake:** When a failure stems from 2-vCPU scheduling, JaCoCo instrumentation slowdown, Swing EDT races, or GC retention, audit sibling tests across `runtime/Java/test`, `tool/test`, and `antlr4-maven-plugin/src/test` for the same antipatterns before finishing:
  - Off-EDT Swing `JFileChooser` creation/navigation (including headless `TreeViewer.generateSVGFile` before `showSaveDialog` throws `HeadlessException`): always run via `SwingUtilities.invokeAndWait` even when `GraphicsEnvironment.isHeadless() == true`.
  - Fixed `Thread.sleep(...)` synchronization or short timeout windows shared across non-timeout sub-tests (replace with `LockSupport.getBlocker(...)` polling and isolated timeout fixtures).
  - Same-frame `local = null; System.gc()` `WeakReference` checks (move allocation into a separate static helper frame under Zulu 8 + JaCoCo).
  - Background stress threads/pools lacking `try/finally` stop flags, bounded `CyclicBarrier.await`/`Future.get`/`join(...)` (`>= 15 s`), `AtomicReference<Throwable>` propagation, or placing `assertTrue(pool.awaitTermination(...))`/`assertFalse(t.isAlive())` inside `finally` (record boolean state in `finally` with `InterruptedException` flag restoration, interrupt hung peers only *after* recording hang state, and assert after `finally` so primary failures are never masked).
  - `System.nanoTime() < deadline` wraparound comparisons (use `System.nanoTime() - deadline < 0L`), non-ASCII default-charset test payloads (`LC_ALL=C` failure), and JVM-order-dependent `getDeclaredFields()[i]`/`getDeclaredMethods()[i]` lookups.
  - Simultaneous unclaimed `ColdEdgeSingleFlight.InFlight` handles in unit tests (`1/64` direct-mapped hash collision returns `null` bypass and NPEs in `complete`/`completeIfEpoch`): always complete the first `InFlight` before claiming a second (unless explicitly testing collision via `ColdEdgeSingleFlight.slotIndex(...)`) and assert `tok instanceof ColdEdgeSingleFlight.InFlight`.
  - Windows portability regressions across `tool/test` and `antlr4-maven-plugin/src/test`: hardcoded Unix `'/'` assertions against `java.io.File.getPath()` (compare against `new File(expected).getPath()`), non-absolute `"/abs/..."` passed to `NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), ...)` (use a real OS-absolute path), unnormalized `ST.render()` outputs compared against deterministic `'\n'` direct emitters or single-line `gnu` `ErrorManager.panic` (`replace("\r\n", "\n")` / `cap.err().replace("\r", "")`; sweep modified `tool/test` classes under `-Dline.separator=$'\r\n'`), bare `URL.openStream()` on `jar:` URLs without `conn.setUseCaches(false)` (pins `JarFile` handles in `JarFileFactory` and breaks Windows `deleteTree`/`Files.deleteIfExists`; verify `0` open FDs via `/proc/self/fd` and assert `setUseCaches(false)` in tests), and unguarded `Files.createSymbolicLink(...)` calls (always wrap in `catch (UnsupportedOperationException | IOException ignored)`).
  - Concurrent Takari `TestMavenRuntime` `lookupConfiguredMojo` calls (configure `Antlr4Mojo` sequentially on the test thread, then run `mojo.execute()` concurrently).
  - `System.currentTimeMillis()`/`System.nanoTime()`-only temp directories (add a monotonic `AtomicLong` suffix) or tight `2–5 s` JUnit `@Test(timeout = ...)` / wall-clock assertions under JaCoCo (widen to `>= 15 s`).
- Re-run the fixed/hardened test classes on 2 CPUs `>= 20` times (`taskset -c 0-1` via `JUnitCore` under `LC_ALL=C -ea` on OpenJDK 8 and OpenJDK 25), then run the full OpenJDK 8 + JaCoCo reactor suite plus cross-JDK (`11`/`17`/`21`/`25` where installed, `0` `--add-opens`) `runtime/Java` verification.
- Commit/push only on explicit instruction, then stop: do not poll CI afterwards (the user reports new failures).

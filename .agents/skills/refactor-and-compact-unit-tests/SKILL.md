---
name: refactor-and-compact-unit-tests
description: Run a multi-iteration, zero-production-edit unit test refactoring and compaction campaign across ANTLR 4 (`runtime/Java/test`, `tool/test`, `antlr4-maven-plugin/src/test`) using production-only JaCoCo probe profiling, shared clean-room test DSLs, honesty/anti-minification metrics, strict zero per-file coverage regression gating, and dual independent read-only peer review. Use when consolidating or significantly reducing unit test LOC/duplication without weakening verification or touching production code. Do NOT use for adding coverage to uncovered production code (use multi-iteration-jacoco-coverage), performance optimization/benchmarking (use multi-iteration-perf-optimization or cross-jdk-perf-verification), or general production-code reviews (use grok-code-review).
---

# Multi-Iteration Unit Test Refactoring & Compaction Workflow

Use this workflow to structurally compact and modernize ANTLR 4's Java unit test suites while keeping production code `100%` untouched, guaranteeing `0` per-file JaCoCo coverage regressions, and preserving full behavioral verification strength and readability.

## Phase 0: Immutable Baseline, Probe Profiling & Disjoint Partitioning
1. **Capture immutable OpenJDK 8 JaCoCo baseline:** Run the authoritative full 8-module reactor (`mvn clean test -DENABLE_JACOCO=true -Dgpg.skip=true -Dantlr.testinprocess=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package=`) and snapshot `runtime/Java/target/site/jacoco/jacoco.xml`, `tool/target/site/jacoco/jacoco.xml`, and `antlr4-maven-plugin/target/site/jacoco/jacoco.xml` into an out-of-tree scratch directory (`<scratch>/baseline_jacoco/`).
2. **Profile production-only unique probes per test class:** Run a per-test-class JaCoCo probe profiler filtering `ExecutionData.getName()` strictly against compiled production classes in `target/classes` (never include test classes, which inflate probe uniqueness) to identify high-overlap wave/chunk/coverage suites vs. unique-probe anchors.
3. **Verify cross-domain boundaries & build automated auditor:**
   - Partition all unit-test Java files into 4 strictly disjoint domains (`runtime-core`, `runtime-atn`, `tool-core`, `tool-codegen-mojo`) and verify cross-domain symbol references via single-pass identifier-set intersection (`BaseTest`/`ErrorQueue` and `HdrTarget`/`CovTarget`/`PlainTarget` signatures frozen).
   - Never globally exclude directory name `"target"` when walking `tool/test` (`tool/test/org/antlr/v4/codegen/target/` is a Java package); exclude only module build `<module>/target/`.
   - Create `<scratch>/check_metrics.py` auditing: (a) `0` non-test files modified (`git status --short`), (b) per-module and total file count, LOC, unfolded 1-statement-per-line LOC, semicolon count, max file LOC, max `@Test` method LOC, lines `> 160` chars, and BSD-3-Clause headers, and (c) per-module and **per-sourcefile** 4-counter JaCoCo deltas (`LINE`, `BRANCH`, `METHOD`, `INSTRUCTION`) flagging every file with `dL < 0` or `dB < 0`.

## Phase 1..K: Disjoint Compaction, Honesty Polish & Coverage Closure (Max 3 Iterations)
*(Invoke `swarm` only if the user explicitly requested `/swarm`; otherwise delegate the 4 disjoint domains via standard subagents or execute sequentially.)*
1. **Structural compaction — never minification:**
   - Extract focused, clean-room BSD-3-Clause shared test DSLs per domain (`RuntimeCoreTestSupport`, `LexerTestSupport`, `ParserTestSupport`, `ATNTestHelpers`, `DfaTestHelpers`, `StubRecognizers`, `ToolTestSupport`, `ScriptedTreeTestSupport`, `CodegenTestSupport`, `MojoTestSupport`).
   - Consolidate chronological wave/chunk/iter/coverage suites into cohesive subsystem suites and replace repetitive boilerplate with data-driven tables/loops.
   - **Hard style & anti-cheating bounds:** Every file `< 950` LOC (never `>= 1,000` LOC), every `@Test` method `<= 250` LOC, `0` stacked multi-statement lines (`; ... ;` outside `for (...)`), `0` lines `> 160` chars, `100%` BSD-3-Clause headers, `0` assertion-free `@Test` methods, `0` assertions wrapped inside `catch (Throwable)`, `0` tautological assertions, and `0` dropped ABI/bytecode/regression/performance contracts (e.g., `TestHppcApiBoundary`, `RuntimeMetaData.VERSION` `ConstantValue`/no-`<clinit>` checks, `TestPerformance.testExponentialInclude`).
2. **Local isolated verification per domain (zero concurrent `mvn`):**
   - Compile into `/tmp/chk-refactor-<domain>` with OpenJDK 8 `javac -proc:none -source 8 -target 8 -Xlint -Xlint:-serial -Werror`, placing `/tmp/chk-refactor-<domain>` strictly **before** `target/test-classes` on `-cp`.
   - Verify local OpenJDK 8 (`-ea` + JaCoCo AND `-da`), OpenJDK 17 (`0` `--add-opens`), and OpenJDK 25 (`0` `--add-opens`), plus both headless (`-Djava.awt.headless=true`) and non-headless (`DISPLAY=:99`) AWT for GUI tests. Delete `/tmp/chk-refactor-<domain>` before handoff.
3. **Authoritative reactor gate after each iteration:**
   - Run the clean OpenJDK 8 full 8-module Maven reactor with `-DENABLE_JACOCO=true` and run `<scratch>/check_metrics.py`.
   - Remediate **every** per-file JaCoCo regression (`dL < 0` or `dB < 0`) deterministically (e.g., pigeonhole hash-collision pairs for open-table rehash loops, non-headless EDT + timer dismissal for Swing dialogs, `CountDownLatch`-synchronized CAS contention) until per-file regressions hit `0`.

## Dual Independent Read-Only Peer Review & Final Sign-Off
1. Dispatch 2 independent read-only peer reviewers—one for `runtime/Java/test/**`, one for `tool/test/**` + `antlr4-maven-plugin/src/test/**`—to conduct an adversarial audit checking:
   - `0` production files modified and `0` leaked artifacts (`antlr-*.log`, `/tmp/chk-*`);
   - Migration fidelity of deleted high-value regression/ABI/bytecode suites vs. baseline `HEAD`;
   - Assertion strength (no dead reflection helpers masked by `catch (Throwable)`, no swallowed JUnit assertions, no missing `fail()`, no tautologies, post-call invariant assertions on optimizer defensive guards);
   - Concurrency/AWT/global-state hygiene (`AtomicReference<Throwable>`, `try/finally` thread/flag/log cleanup, bounded `join`/`await`, backdated incremental mtime checks, dual headless/non-headless GUI safety, `0` `org.objectweb.asm` in plugin tests);
   - Honesty metrics (both raw LOC and unfolded 1-statement-per-line LOC + statement counts clear the reduction target).
2. Remediate **100%** of `BLOCKER` and `MAJOR` findings in the final iteration, re-run all verification gates, and obtain explicit `APPROVE` sign-off from both reviewers.

## Final Cross-JDK, Stress & Cleanup Verification
1. Confirm OpenJDK 8 full 8-module reactor + JaCoCo (`8/8 BUILD SUCCESS`, `0` failures/errors, `0` javac warnings, `0` per-file JaCoCo regressions, `0` leaked `antlr-*.log`).
2. Confirm OpenJDK 8 `-da` runtime suite, OpenJDK 8 headless GUI suite, OpenJDK 17 & 25 full `runtime/Java` + portable `tool` suites (`0` `--add-opens`), `20/20` `taskset -c 0-1` `antlr4-maven-plugin` concurrency stress (from `Cwd = antlr4-maven-plugin/`), and OpenJDK 8 full-reactor `mvn javadoc:javadoc`.
3. Delete `<scratch>` and verify `git status --short` touches exclusively unit test files; stop without `git commit` or `git push` unless explicitly instructed.

## Success Criteria
- `0` files modified outside `runtime/Java/test/**`, `tool/test/**`, and `antlr4-maven-plugin/src/test/**`.
- Target LOC reduction (e.g., `> 50%`) achieved genuinely on both raw LOC and unfolded 1-statement-per-line LOC with `0` files `>= 1,000` LOC and `0` `@Test` methods `> 250` LOC.
- `>=` baseline JaCoCo Line, Branch, and Method coverage across every module with **`0` per-file coverage regressions**.
- `100%` pass across OpenJDK 8 (`-ea`/`-da`/headless/non-headless), OpenJDK 17 & 25 (`0` `--add-opens`), `20/20` 2-CPU Maven plugin stress, `mvn javadoc:javadoc`, and dual independent `APPROVE` sign-off.

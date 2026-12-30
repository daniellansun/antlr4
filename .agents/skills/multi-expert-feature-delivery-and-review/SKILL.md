---
name: multi-expert-feature-delivery-and-review
description: Execute a spec-driven feature or architectural implementation across ANTLR 4 with immutable baseline staging, strict LOC/bytecode/ABI/JaCoCo/3-JDK zero-regression gates, and a multi-round 5-to-8-expert independent review panel (Performance Engineering, Systems Architecture, SonarCloud, Java/Concurrency, Security, Algorithm, ANTLR 4 Compiler, and Senior Peer Review) until unanimous K/K unconditional APPROVE. Use when implementing an approved design plan under zero-regression and world-class code-quality requirements. Do NOT use for standalone structural code reviews without implementation (use grok-code-review), open-ended JFR/Roofline optimization campaigns (use multi-iteration-perf-optimization), standalone 3-JDK perf report generation (use cross-jdk-perf-verification), or coverage-only campaigns (use multi-iteration-jacoco-coverage).
---

# Multi-Expert Spec Delivery & Adversarial Sign-Off Workflow

Use this workflow to take an approved architectural/optimization plan in `doc/opt-plans/` from baseline commit to production-grade, zero-regression delivery backed by 5–8 independent domain reviewers (standard 5-expert panel for focused subsystem features; full 8-expert panel separating Java, Security, Algorithm, and ANTLR 4 Compiler specialists for cross-cutting runtime/codegen/plugin waves).

## Step 1: Freeze Baseline Artifacts & Plan Invariants
1. Compare root `pom.xml` `<version>` against `git describe --tags --abbrev=0` to confirm the exact `@since <next release>` tag (never `-SNAPSHOT`).
2. Build and copy immutable baseline JARs (`antlr4-runtime`, `antlr4`, `antlr4-complete`, plus plugin/test classpath files) from the baseline commit into an out-of-tree scratch directory before making any edits.
3. Enumerate all hard gates from the plan upfront: module-boundary exclusions (e.g., `0` edits in `runtime/Java`), LOC ceilings (`< 1,000` on existing files, `< 450` on new production classes), Java 8 `major 52`, `0` non-GUI `invokedynamic`, `0` new `$SwitchMap`, `0` new external deps, ABI superset parity, and zero-regression 3-JDK performance targets.

## Step 2: Modular Clean-Room Implementation
1. Implement each phase using focused, single-responsibility collaborators (decomposing storage, indexing, staging streams, sandbox checks, and test harnesses early so no class exceeds LOC or cognitive-complexity budgets).
2. Preserve full multi-line Javadocs (`@param`, `@return`, `@throws`, `@since`) on every `public`/`protected` API and keep optional cold-path helpers behind exact superclass/interface return descriptors (JVMS §4.10.1.2) and `null`/flag guards so default hot/cold paths load `0` optional implementation classes.
3. Follow clean-room BSD-3-Clause provenance and SonarCloud quality gates from the first edit (`0` new `S1181` `Throwable`/`Error` catches, `Objects.requireNonNull` instead of `S1695`, `<= 15` cognitive complexity, `<= 7` params, `Locale.ROOT`, proper resource cleanup with `addSuppressed`).

## Step 3: Full Static, Functional, Coverage & 3-JDK Zero-Regression Verification
1. **Authoritative OpenJDK 8 Reactor + JaCoCo:** Run `mvn clean test -DENABLE_JACOCO=true -Dgpg.skip=true -Dantlr.testinprocess=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package=` (use `-am -Dsurefire.failIfNoSpecifiedTests=false` for any intermediate `-pl <module>` runs). Inspect per-file JaCoCo XML line/branch coverage across all new and modified classes (`0` per-file regressions; close all reachable branches on new classes).
2. **Packaging, Strict Javadoc & Batched Bytecode/ABI Gates:** Package with OpenJDK 8, run `mvn javadoc:javadoc -pl <modules> -am -Dmaven.javadoc.failOnError=true -Dgpg.skip=true`, and inspect the generated `apidocs/.../*.html` **Method Summary** for every newly added `public`/`protected` API (JDK 8 `javadoc` can silently truncate summary sentences on `..` inside `{@code [...]}` or raw `<`/`>` even when exiting `0`). Run a batched (`~100–120` classes per `javap` call) audit verifying `0` unintended module `.class` diffs, 100% `major 52`, `0` non-GUI `invokedynamic`, `0` new `$SwitchMap`, `0` missing/changed `public`/`protected` ABI symbols, C2 hot-method `code_length <= 325 B`, packaged-JAR `-verbose:class` delta across JDK 8/17/25, and multi-mode SHA-256 + `javap -c -p` output parity.
3. **Quiet-Host 3-JDK Benchmarks & Side-by-Side C2 Verification:** Confirm zero stale runaway JVMs (`uptime` + `ps --sort=-pcpu`), then run segmented (`< 5 min` per stage) **1-scenario-per-JVM** rotated `AB`/`BA` Cold + Warm + stress + allocation (`ThreadMXBean`) benchmarks on OpenJDK 8, 17, and 25 against the staged baseline JARs (never pack heterogeneous stress workloads into one JVM where cross-workload uncommon traps starve Tier-4 promotion). Whenever a C2 anomaly or `< 1.00×` cell appears, capture side-by-side **baseline vs. candidate** `-XX:+PrintCompilation -XX:+PrintInlining` and JFR profiles before concluding or editing hot loops, and fix every verified regression before proceeding.
4. **Cross-JDK Portable & `20/20` Stress Gates:** Run portable `runtime/Java` suites across all installed OpenJDK 11/17/21/25 toolchains with `0` `--add-opens`, and run `20/20` consecutive `taskset -c 0-1 java -ea -cp ... org.junit.runner.JUnitCore <TestClass>` stress loops on concurrency, soundness, and plugin tests (compile once; never invoke 20 full Maven builds).

## Step 4: Multi-Round 5-to-8-Expert Independent Review Panel
1. **Round 1 Parallel Launch:** Invoke 5 (or 8 for cross-cutting runtime/codegen/plugin waves) disjoint read-only `research` subagents in parallel via `invoke_subagent` (never `swarm`) covering:
   - **Performance Engineering Principal** (Cold `-verbose:class`, live 3-JDK `-XX:+PrintInlining`, C2 `code_length`/GPRs, 7-mode JOL, allocation/syscalls, 3-JDK benchmark rigor)
   - **Senior Systems Architect** (modularity, LOC caps, ABI superset, Javadoc completeness, spec alignment)
   - **SonarCloud Principal** (bugs, resource leaks, `S1181`/`S1166`/`S1695`/`S2095`/`S2259`/`S3776`/`S899`, duplication)
   - **Senior Java & Concurrency Principal** (JMM publication, lock ordering, atomicity on error/quota failure, JDK 8–25 portability)
   - **Security Senior Expert** (untrusted AOT/serialized blob bounds validation, ClassLoader/reflection anti-spoofing, sandbox/symlink/path-traversal, clean-room BSD-3-Clause provenance — combined with Java on 5-expert panels, standalone on 8-expert panels)
   - **Algorithm Senior Expert** *(8-expert panel)* (complexity bounds, minimization/closure termination, hash/search invariants, overflow safety)
   - **ANTLR 4 Compiler Expert** *(8-expert panel)* (ATN/DFA prediction & `EpsilonClosure` parity, line/col semantics, ST4 vs. DirectJava & `-split-parser` codegen parity, opt-in target gating)
   - **Senior Peer Reviewer** (end-to-end correctness, JaCoCo branch gaps, assertion strength, edge-case & flake resistance)
2. **Leave Reviewers Idle While Remediating:** Do **not** kill review subagents between rounds. Batch-fix every `BLOCKING`, `MAJOR`, and valid `MINOR` finding, then re-run **all** verification gates (clean OpenJDK 8 reactor + JaCoCo, strict Javadoc, batched `javap`/ABI/`-verbose:class`, fresh 3-JDK isolated benchmarks, `20/20` `taskset -c 0-1` stress, and OpenJDK 17/25 portable suites).
3. **Selective Multi-Round Targeted Re-Audit:** Send exact finding-to-`file:line` remediation maps plus fresh verbatim logs via `send_message` in parallel to **all experts who returned `REQUEST_CHANGES` plus any previously `APPROVE`d expert whose domain (e.g., Performance/C2 or Compiler semantics) was modified by a remediation or subsequent tuning iteration**. Repeat rounds until **all `K / K` experts issue unconditional `APPROVE`** (`0 BLOCKING`, `0 MAJOR`).
4. **Cleanup:** Terminate all review subagents (`manage_subagents{Action:"kill_all"}`), update the plan document status header if applicable, verify `git status --short` has zero stray files, and do not `git commit` or `git push` unless explicitly instructed.

## Success Criteria
- Full OpenJDK 8 clean reactor (`-ea`, JaCoCo) and OpenJDK 17/25 (`0` `--add-opens`) suites pass with `0` failures/errors and `0` per-file coverage regressions.
- All static gates pass (`major 52`, `0` non-GUI `invokedynamic`, `0` new `$SwitchMap`, `0` ABI breaks, `0` new external deps, clean strict `javadoc`, LOC caps met).
- Isolated 1-scenario-per-JVM 3-JDK benchmarks confirm zero regression against the staged baseline across Cold, Warm, stress, and allocation metrics.
- All `K / K` (5/5 or 8/8) independent review experts return unconditional `APPROVE` after live-file re-verification, and all review subagents are cleaned up.

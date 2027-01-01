---
name: multi-iteration-jacoco-coverage
description: Run a multi-iteration project-wide JaCoCo line and branch coverage campaign across ANTLR 4 (`runtime/Java`, `tool`, `antlr4-maven-plugin`) with structural ceiling stratification, disjoint domain test engineering, independent quality review, and cross-JDK verification. Use when systematically raising repository line/branch coverage toward 100% (single-agent, subagent-delegated, or `/swarm` when explicitly invoked by the user). Do NOT use for performance benchmarking/optimization (use multi-iteration-perf-optimization or cross-jdk-perf-verification), single CI flake debugging (use diagnose-ci-test-failure), or general code-quality reviews (use grok-code-review).
---

# Multi-Iteration JaCoCo Line & Branch Coverage Workflow

Use this workflow to drive overall repository execution (line) and branch coverage toward 100% through genuine, high-signal, cross-JDK tests while preserving zero performance, C2, JOL, or ABI regressions.

## Phase 0: Authoritative Baseline & Structural Ceiling Map
1. Run a clean OpenJDK 8 full-reactor JaCoCo pass (`mvn clean test -DENABLE_JACOCO=true -Dgpg.skip=true -Dantlr.testinprocess=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package=`) and confirm `0` failures and `0` errors across all JaCoCo-enabled modules (`runtime/Java`, `tool`, `antlr4-maven-plugin`).
2. Parse every module's `target/site/jacoco/jacoco.xml` in an out-of-tree scratch directory (`<scratch>/`) to emit exact per-module and project-wide Line, Branch, Instruction, and Method coverage plus exact missed line numbers and partial branch counts.
3. Stratify all uncovered lines and branches explicitly into:
   - **Hand-written non-GUI** (primary target),
   - **CLI/PostScript GUI** (`Interpreter`, `TestRig`, `PostScriptDocument` — headless-testable),
   - **AWT/Swing GUI** (`TreeViewer`, `JFileChooserConfirmOverwrite`, `STViz` — headless-blocked in CI),
   - **Generated ANTLR 3 parsers/walkers** (`ANTLRLexer`, `ANTLRParser`, `ActionSplitter`, `ATNBuilder`, `BlockSetTransformer`, `GrammarTreeVisitor`, `LeftRecursiveRuleWalker`, `SourceGenTriggers`), and
   - **Structural JDK-8 ceilings** (`MAX_CAPACITY` `1<<29`/`1<<30` OOM guards, `-ea` `assert`-false branches, JDK-9+/21+ version-gated branches such as `VirtualThread` and `COMPACT_STRINGS_JVM`, `System.exit`, JaCoCo throw-before-probe artifacts, and ANTLR 3 `"impossible:"` `synpred` catches).
4. Partition gaps into 4 strictly disjoint domains: `runtime-core` (`runtime` top-level + `tree` + `misc`), `runtime-atn` (`atn` + `dfa` + `msll`), `tool-core` (`tool` outside `codegen`), and `tool-codegen-mojo` (`tool` `codegen` + `antlr4-maven-plugin`).

## Phase 1..N: Disjoint Iterate, Review & Re-Measure (Repeat Until Ceiling or Stop)
*(Note: Invoke the `swarm` tool only when the user explicitly requests `/swarm`; otherwise execute the same disjoint roles sequentially or via standard subagents.)*
1. **Freeze production code by default:** Achieve coverage via high-signal JUnit 4 tests (`< 900` LOC/file, BSD-3-Clause, `0` undeclared external deps). Edit production code ONLY for real bugs uncovered by tests (or strictly audited dead code) with explicit reviewer + coordinator approval, preserving Java 8 `major 52`, C2 bytecode budgets, `+0 B` JOL, and `0` ABI diffs.
2. **Zero concurrent `mvn` & clean local verification:** Compile and run each domain's new tests in an isolated scratch dir (`/tmp/chk-<role>`, deleted before handoff) with OpenJDK 8 `javac -proc:none -source 8 -target 8 -Xlint -Xlint:-serial -Werror`, placing `/tmp/chk-<role>` strictly **before** `target/test-classes` on `-cp`. Verify portability on OpenJDK 17 & 25 (`-ea -Djava.awt.headless=true`, `0` `--add-opens`).
3. **High-leverage domain techniques:**
   - **Legacy ANTLR 3 walkers bypassed by `Direct*`:** Exercise via direct grammar parity tests AND scripted `CommonTreeNodeStream` (explicitly initializing `this.eof`) / scripted `ANTLRStringStream` with quiet error capture (`emitErrorMessage`/`ErrorManager`).
   - **Concurrency & CAS retries:** Use deterministic `equals()`-hook interference or `CyclicBarrier`-synchronized threads rather than GC or sleep timing.
   - **Maven plugin & `HelpMojo`:** Use a pure-JDK child-first `ClassLoader` loading a static `HelpMojo` subclass to swap XML descriptors, guard read-only directory checks with `setWritable(false) && !Files.isWritable(...)`, and never share `TestResources.getBasedir` across threads.
   - **Global static flags & GUI:** Save/restore `STGroup.trackCreationEvents` and `STGroup.verbose` in `try/finally`; branch `-gui`/`Trees.inspect` tests on `GraphicsEnvironment.isHeadless()`; capture expected JUL/Mojo warnings in `try/finally`.
4. **Independent peer-review & Windows/concurrency static audit gate:** Reject empty try-catch coverage padding, assertion-free calls, tautologies, uncaptured stdout/stderr/JUL noise, undeclared deps, or unauthorized production edits before running Maven. In addition, run an automated static scan across all newly added or edited `TestCov*` files verifying: (a) every `Files.createSymbolicLink(...)` across both `tool/test` and `antlr4-maven-plugin/src/test` is guarded by `catch (UnsupportedOperationException | IOException ignored)`; (b) zero hardcoded Unix `'/'` assertions against `java.io.File.getPath()` or `FileSystems.getDefault()` (`resolveUnjailed` uses a real OS-absolute path; `File.getPath()` compares against `new File(expected).getPath()`); (c) assertions on ST4-rendered single-line `gnu` `ErrorManager.panic` output normalize `'\r'`; (d) zero `System.nanoTime() < deadline` wraparound checks (use `System.nanoTime() - deadline < 0L`); and (e) zero simultaneous unclaimed `ColdEdgeSingleFlight.InFlight` handles (`complete` before claiming a second unless computing colliding keys via `ColdEdgeSingleFlight.slotIndex(...)`).
5. **Authoritative JaCoCo re-measurement & rebalancing:** Run the clean OpenJDK 8 reactor build (`-DENABLE_JACOCO=true`), update `<scratch>/iter<K>_gaps.json`, check `0` counter reconciliation diffs, and redeploy any domain that hits its JDK-8 reachable ceiling onto remaining high-gap domains (such as generated ANTLR 3 frontends/walkers).

## Final Verification & Cleanup
1. Confirm full OpenJDK 8 reactor PASS (`0` failures, `0` errors, `0` `-Xlint` warnings on new tests), clean `mvn javadoc:javadoc` across all modules, and `0` `javap -c -p` diff on compiled benchmark recognizers if any `tool/src` bugfix was made.
2. Run all new test suites on OpenJDK 17 and OpenJDK 25 (`-ea -Djava.awt.headless=true`, `0` `--add-opens`), re-confirm the Windows + concurrency static audit gate is clean on the final diff, and run `20/20` 2-CPU (`taskset -c 0-1`) passes on concurrency/timing tests and the `antlr4-maven-plugin` suite.
3. Delete `<scratch>` and any `/tmp/chk-*` directories, verify `git status -uall --short` contains only intended files, and stop without `git commit` or `git push` unless explicitly instructed.

## Success Criteria
- Measured OpenJDK 8 JaCoCo Line, Branch, Instruction, and Method coverage advances cleanly across all targeted modules with `0` test failures/errors and `0` flaky runs.
- Every new test enforces genuine behavioral assertions, passes on OpenJDK 8, 17, and 25 (`0` `--add-opens`), and leaves clean headless CI logs.
- Any remaining uncovered lines/branches are transparently classified into structural/platform/GUI/generated ceilings.

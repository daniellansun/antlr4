---
name: multi-iteration-perf-optimization
description: Run an end-to-end Roofline-bounded, JFR-driven multi-iteration performance optimization wave across ANTLR 4 runtime, Tool/codegen, UnicodeData, and Maven plugin with strict disjoint ownership, independent peer review, single-slice ablation/rollback, and cross-JDK verification handoff. Use when executing a multi-round optimization campaign (whether single-agent, subagent-delegated, or `/swarm` when explicitly invoked by the user). Do NOT use for standalone verification/report generation without code changes (use cross-jdk-perf-verification), single-regression triage (use diagnose-and-verify-runtime-regression), or roadmap/review adjudication without implementation (use adjudicate-and-integrate-opt-plan).
---

# Multi-Iteration Performance Optimization Workflow

Use this workflow to drive systematic, zero-regression performance iterations across `runtime/Java`, `tool`, and `antlr4-maven-plugin` until measurements converge on hardware/algorithmic ceilings.

## Phase 1: Baseline Freeze, Roofline Model & Pre-Coding Review
1. **Stage immutable baseline artifacts** (`antlr4-runtime.jar`, `antlr4-tool.jar`, `antlr4-complete.jar`, `benchmarks.jar`, `parsers-only.jar`) from the target baseline commit into an out-of-tree scratch directory (`<scratch>/baseline/`).
2. **Establish Roofline / Amdahl ceilings** before editing code: measure the cold-JVM `EmptyMain` floor on the modular Tool classpath, record baseline cycles/char, cycles/token, and irreducible public-API allocations, and capture primed JDK 17 JFR CPU + allocation profiles across flagship workloads (`RealCorpusBench`, `HiddenCrlfBench`, `WalkOnlyBench`, `GroovyParseHarness`, Cold `org.antlr.v4.Tool`).
3. **Draft & peer-review ranked blueprints:** Partition proposals into strictly disjoint file-ownership domains (`lexer/stream`, `parser/ATN/walker`, `tool/codegen/unicode/maven-plugin`). Reject C2/JOL/ABI traps, already-implemented ideas, and negative-ROI micro-tweaks **before** writing code; confirm exact `code_length` budgets, `+0 B` JOL ceilings, and `< 1,000`-LOC / `<= 0`-growth limits upfront.

## Phase 2: Disjoint-Ownership Iterate, Review, Ablate & Lock (Repeat Until Ceiling)
*(Note: Invoke the `swarm` tool only when the user explicitly requests `/swarm`; otherwise execute the same disjoint roles sequentially or via standard subagents. During `/swarm` runs, manage model switches centrally from the coordinator and explicitly forbid workers from self-switching into rate-limited `429` models even when `models` listings report `100%` quota.)*
1. **Complete all planned deliverables before polish rounds:** Finish and gate 100% of originally committed roadmap/plan deliverables before entering post-plan JFR/C2 polish iterations.
2. **Disjoint implementation & local pre-flight:** Each domain edits strictly its assigned files and runs quick `javac --release 8 -Xlint -Xlint:-serial` + targeted 3-JDK JUnit (`-ea`) into an isolated `/tmp/chk-<role>` directory (deleted immediately after), with **zero concurrent `mvn` invocations** in the repository.
3. **Independent peer-review gate:** Audit every diff line-by-line before benchmarking for Java 8 `major 52`, `0` external deps/`Unsafe`/`VarHandle`/`--add-opens`/new non-GUI `invokedynamic`, clean-room BSD-3-Clause provenance, `@since <next release>` tags, ABI superset parity, JMM ordering, LOC caps, and C2 bytecode budgets (`.agents/skills/hotspot-jol-bytecode-audit/SKILL.md`).
4. **Single-owner build, static gates & 3-JDK ablation:** A single verification runner executes the OpenJDK 8 reactor build (`./mvnw clean verify -DENABLE_JACOCO=true -Pjmh`, confirming `0` untracked `dependency-reduced-pom.xml`), JDK 17/25 portable suites, ABI/JOL/LOC/`javap`/`LogCompilation`/SHA-256 gates, and alternating isolated-JVM 3-JDK benchmarks against `<scratch>/baseline/`.
5. **Zero-regression ablation & surgical rollback:** Whenever any metric regresses (`> 1.5%` outside variance) or trips C2/JOL/ABI gates, run single-slice ablation—using `ThreadMXBean.getCurrentThreadCpuTime()` + `-XX:+PrintCompilation` / `-XX:+PrintInlining` on 2-vCPU hosts to separate cold-DFA deopts from KVM steal noise—immediately revert any falsified slice, and record its empirical root cause for the final report.
6. **Lock clean checkpoint & re-profile:** Save verified JARs + JSON checkpoints to `<scratch>/iter<N>_clean/`. Capture a fresh JFR snapshot after major shifts to uncover newly exposed secondary cliffs (e.g., cold `try/finally` helpers silently inlined into hot loops) and stop iterating cleanly once remaining hot paths hit Roofline ceilings.

## Phase 3: Final Authoritative Verification, Report & Cleanup
1. Hand off the locked candidate to `.agents/skills/cross-jdk-perf-verification/SKILL.md` for the full 3-JDK campaign, programmatic English report generation under `doc/perf-reports/`, and automated Markdown/arithmetic integrity audit (`0` errors).
2. Run a final independent peer review over both the complete `git diff <baseline>` and the generated report (including honest disclosure of physical ceilings, reverted hypotheses, any residual `< 1.00×` confounders, and unmounted downstream repos).
3. Delete `<scratch>`, confirm `0` untracked `dependency-reduced-pom.xml` files and that `git status --short` contains only intended source, test, and report files, and stop without running `git commit` or `git push` unless explicitly instructed.

## Success Criteria
- Every iteration checkpoint is backed by `0`-failure OpenJDK 8 reactor + JDK 17/25 portable tests, `9/9` SHA-256 bit-identity, `0` ABI/JOL/LOC violations, and empirical single-slice ablation on any dip.
- All falsified hypotheses are cleanly reverted and documented with root-cause evidence.
- Final report passes automated integrity audit (`0` errors) and independent peer sign-off with a clean working tree.

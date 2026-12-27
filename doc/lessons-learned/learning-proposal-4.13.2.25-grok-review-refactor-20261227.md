# Learning Proposal — Grok Review Adjudication, Single-Author Java Codegen & Cross-JDK Verification (`4.13.2.25-SNAPSHOT`)

- **Date:** `2026-12-27`
- **Status:** Approved & Applied (`2026-12-27`)
- **Source Commit:** `2b3b217ed` (baseline `96be174ac` / `5ec04b5a3`, following [learning-proposal-4.13.2.25-ci-docs-readme-20261227.md](learning-proposal-4.13.2.25-ci-docs-readme-20261227.md) and [performance-verification-report-4.13.2.25-grok-review-refactor-vs-96be174ac-jdk8-17-25-20261227.md](../perf-reports/performance-verification-report-4.13.2.25-grok-review-refactor-vs-96be174ac-jdk8-17-25-20261227.md))

This document archives the distilled, reusable engineering invariants promoted into existing scoped workspace rules and on-demand skills under `.agents/` after adjudicating [code-review-718eaccc-5ec04b5a.md](../code-reviews/code-review-718eaccc-5ec04b5a.md), implementing Architecture C single-author Java codegen, decomposing `ATNCacheSupport`, resolving 12 P1 defects, running two Cold Tool optimization iterations, and verifying OpenJDK 8/17/25 plus downstream Groovy repositories.

> [!NOTE]
> **Update-Existing Discipline & Rule-Budget Safety:** Every lesson fit cleanly into existing scoped `trigger: glob` rules and on-demand skills—zero new `.agents/` files were created and always-on [AGENTS.md](../../AGENTS.md) (`9,108 B`) remained untouched. All modified rule files stay comfortably below the `24,000 B` per-file cap.

---

## Summary of Applied Changes & Verified Byte Budgets

| Target File | Action | Prior Size | Applied Size | Budget Status (`24,000 B` rule cap) |
| :--- | :--- | ---: | ---: | :--- |
| [codegen-and-tool-invariants.md](../../.agents/rules/codegen-and-tool-invariants.md) | **Update** (lock-free `Appendable`/`StringBuilder` `DirectJavaWriter` replacing stale `StringWriter` guidance, atomic 3-view `renderSplitParserAndWrite`, Architecture C single-author `children == null` static Cold Tool dispatch, package-private `abstract class` ABI trap, `if / else if` vs. enum `$SwitchMap`, shared helper placement vs. `-perf-lint` classloads, `//` top-level `Java.stg` comments, `St4JavaFragmentBridge` batching & null-guards, zero-classload `BasicSemanticChecks` hook, and `Antlr4Mojo` `S2095` stream close) | `17,324 B` | `19,006 B` | Safe (`+1,682 B`, `4,994 B` headroom) |
| [runtime-soundness-and-gc-invariants.md](../../.agents/rules/runtime-soundness-and-gc-invariants.md) | **Update** (`ATNCacheSupport` `<clinit>` isolation & strict-DAG package-private helpers, `ShadowFullDFA.structuralEpoch` Dekker visibility guard, `FlatParserDfaTable.walkMulti` `st <= -2` decode, `FlatCstBuilder.end()` `try/finally`, `FlatCstBuilderOps` overflow + validation-before-pop ordering, and `PredicateCse` `maxPredIndex + 1` wraparound guard) | `18,431 B` | `19,487 B` | Safe (`+1,056 B`, `4,513 B` headroom) |
| [runtime-hotspot-invariants.md](../../.agents/rules/runtime-hotspot-invariants.md) | **Update** (C2-bounded deduplication guardrail: `LexerKeywordTable.signature` `17 B` unification vs. monomorphic `30–32 B` `matchesInner*` leaves, and cold-only `TokenListSupport` offloading) | `20,895 B` | `21,290 B` | Safe (`+395 B`, `2,710 B` headroom) |
| [opt-plans-and-benchmarks.md](../../.agents/rules/opt-plans-and-benchmarks.md) | **Update** (upfront quantitative lower-bound proof rule for blanket `> 50%` compaction requests, `/proc/loadavg` + `-f 4` / `5`-pair / settled `w50/i15` & `w150/i20` deconfounding on shared VMs, and exact GFM TOC slug + zero-raw-tab report hygiene) | `12,423 B` | `13,548 B` | Safe (`+1,125 B`, `10,452 B` headroom) |
| [verify-downstream-groovy/SKILL.md](../../.agents/skills/verify-downstream-groovy/SKILL.md) | **Update** (narrow quiet-host daemon check from `pgrep -af gradle` to `pgrep -af 'GradleDaemon\|gradle-launcher\|gradlew'`) | `5,687 B` | `5,817 B` | Skill (on-demand, `+130 B`) |
| [cross-jdk-perf-verification/SKILL.md](../../.agents/skills/cross-jdk-perf-verification/SKILL.md) | **Update** (`javap -protected` package-private class-header reset for ABI diffs, standalone top-level `<nmethod level='4'>` LogCompilation parsing, exact GFM TOC slug & zero-raw-tab report audit) | `9,292 B` | `9,712 B` | Skill (on-demand, `+420 B`) |

---

## 1. Architecture C Single-Author Codegen & Cold Tool Classload / Lock Hygiene (`2b3b217ed`)

### Root Causes
1. **Stale `StringWriter` monitor overhead (`DirectJavaWriter`):** `StringWriter` wraps a `synchronized StringBuffer`, incurring `~150,000+` uncontended monitor operations per `Java.g4` compile (amplified on OpenJDK 17/25 after JEP 374 removed biased locking).
2. **Iteration 1 Cold Tool classload & dispatch regression (`426 → 424` vs. Iteration 2 `426 → 419`):** Introducing `JavaChildEmitter$Direct`, `DirectJavaRuleEmitter$1` (enum `switch` `$SwitchMap`), `PendingRender`, and `RenderedOutput` regressed JDK 25 Cold Tool to `0.944×–0.951×`. Switching Cold Tool to static `children == null` dispatch, ordered `if / else if` on `RuleFunction.EntryKind`, sequential non-split writes + atomic 3-`String` `renderSplitParserAndWrite`, and lock-free `Appendable`/`StringBuilder` lifted JDK 25 Cold Tool to `1.012×–1.021×` and JDK 17 to `1.002×–1.029×` with `−7` fewer `org.antlr.v4.*` classes across all 3 JDKs.
3. **Accidental `public` nested class ABI leak:** Declaring a nested `static final class` inside a package-private `interface` makes the nested class implicitly `public` in bytecode; a package-private `abstract class` avoids ABI leakage.
4. **Cold Tool zero-classload coupling (`TestGrammarPerfLinter`):** Calling `RuleBytecodeEstimator.estimateTestSetInline` from `CompactSwitchOptimizer` loaded `RuleBytecodeEstimator` when `-perf-lint` was off; hosting the shared helper on `CompactSwitchOptimizer` preserved zero extra Cold Tool classloads.
5. **ST4 template & bridge traps:** Top-level ST4 group comments outside templates require `//` (not `<! ... !>`, which fails `PrecompiledSTGroupGenerator`); `St4JavaFragmentBridge` must batch multi-op `!separateWithNewline` `List<ST>` under `_ind1.._ind3` strictly when `w.isAtStartOfLine() && !indent.isEmpty()` and null-guard `templates.getInstanceOf(...)`.
6. **Maven plugin stream leak (`S2095`):** `Antlr4Mojo.CustomTool.getOutputFileWriter` leaked `OutputStream` when `new OutputStreamWriter(os, encoding)` threw `UnsupportedEncodingException`.

### Applied Updates
- **[codegen-and-tool-invariants.md](../../.agents/rules/codegen-and-tool-invariants.md):** Replaced stale `StringWriter` wording with lock-free `Appendable`/`StringBuilder` + atomic `renderSplitParserAndWrite`, codified Architecture C Cold Tool classload/ABI/ST4-bridge invariants, and added `CustomTool.getOutputFileWriter` `S2095` stream-close protection.

---

## 2. Runtime Utility Decomposition, P1 Soundness Guards & C2-Bounded Deduplication (`2b3b217ed`)

### Root Causes
1. **God-utility `<clinit>` coupling (`ATNCacheSupport`, `899 → 122` LOC):** Static fields/helpers in `ATNCacheSupport` eagerly pulled 8 unused `Parser`/`RuleContext`/`ParseTree` runtime classes into Cold Tool; splitting into strict-DAG package-private collaborators (`ATNLl1TableSupport`, `InvokingReturnStateSupport`, `ParserSimulatorColdSupport`) eliminated both `<clinit>` coupling and the `InvokingReturnStateSupport <-> ShadowFullDFA` cycle.
2. **Six runtime P1 safety defects:** Missing `final int structuralEpoch` Dekker guard on `ShadowFullDFA`, missing 1-token negative `st <= -2` start-transition decode in `FlatParserDfaTable.walkMulti`, unguarded cleanup in `FlatCstBuilder.end()`, `<< 1` / negative `minCap` overflow & premature `_precedenceStack.pop()` before validation in `FlatCstBuilderOps.exitRuleSlow`, and `maxPredIndex + 1` wraparound in `PredicateCseSupport`/`PredicateCseTable`.
3. **C2-bounded deduplication boundary (`LexerKeywordTable`, `TokenList`):** Collapsing `LexerKeywordTable`'s 4 typed `classify` probes into a generic interface would break C2 `<= 35 B` monomorphic leaf inlining; unifying only pure integer `signature` (`17 B`) while keeping `matchesInner{String,Bytes,Chars,Ints}` (`30–32 B`) monomorphic and offloading only cold `TokenList` mutations to `TokenListSupport` preserved `0`-diff hot-path bytecode.

### Applied Updates
- **[runtime-soundness-and-gc-invariants.md](../../.agents/rules/runtime-soundness-and-gc-invariants.md):** Codified runtime utility `<clinit>` isolation, strict-DAG helper decomposition, `ShadowFullDFA.structuralEpoch`, and the 5 verified P1 overflow/cleanup/decode invariants.
- **[runtime-hotspot-invariants.md](../../.agents/rules/runtime-hotspot-invariants.md):** Added clause `(e)` codifying C2-bounded primitive-helper deduplication and cold-only mutation offloading.

---

## 3. Compaction Lower-Bound Proofs, Shared-VM Benchmarking & Audit Tooling (`2b3b217ed`)

### Root Causes
1. **Blanket `> 50%` production-LOC target vs. hard invariants:** Three independent lower bounds (upstream+ABI `52.2%`, non-code/Javadoc/braces `~48.6%`, C2-pinned engines `~45.5%`) proved a `> 50%` production cut is mathematically impossible without breaking ABI, C2 budgets, or readability.
2. **Shared-VM `loadavg` spikes & `pgrep` false matches:** `pgrep -af gradle` false-matched wrapper shells carrying `gradle` in `PATH`; shared cloud host load bursts (`loadavg ~1.95`) caused transient 2-fork JMH, 3-pair warm Tool, and `w24/i7` dips that reversed to `1.010×–1.056×` under `-f 4` JMH, `5`-pair warm Tool, and settled `w50/i15` confirmation.
3. **Verification script & Markdown generator edge cases:** Naive `javap -protected` parsers misattributed package-private methods unless resetting `currentClass = None` on non-public class headers; HotSpot `-XX:+LogCompilation` emits `<nmethod level='4'>` as a standalone top-level element; GFM TOC slugs preserve `--` from ` & `; and unescaped Python `'\t'` literals can inject raw tab characters into Markdown prose.

### Applied Updates
- **[opt-plans-and-benchmarks.md](../../.agents/rules/opt-plans-and-benchmarks.md):** Added upfront quantitative lower-bound proof requirement for blanket compaction targets, shared-VM `/proc/loadavg` + high-fork/settled confirmation protocol, and exact GFM slug + zero-raw-tab report hygiene.
- **[verify-downstream-groovy/SKILL.md](../../.agents/skills/verify-downstream-groovy/SKILL.md):** Narrowed Step 3 quiet-host check to `pgrep -af 'GradleDaemon|gradle-launcher|gradlew'`.
- **[cross-jdk-perf-verification/SKILL.md](../../.agents/skills/cross-jdk-perf-verification/SKILL.md):** Updated Step 2.2 (`javap -protected` class-header reset), Step 2.4 (standalone top-level `<nmethod level='4'>` parsing), and Step 4.2 (GFM slug + zero-raw-tab automated check).

---

## Explicitly Excluded (Not Persisted into Rules/Skills)
- Session-specific commit SHAs (`96be174ac`, `2b3b217ed`), one-off benchmark tables, and temporary `/tmp` scratch paths (preserved in git history and the performance report).
- General Java/Git fundamentals already covered by baseline behavior or [AGENTS.md](../../AGENTS.md).

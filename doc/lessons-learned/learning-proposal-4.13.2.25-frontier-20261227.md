# Learning Proposal — Frontier Automatic Optimization Wave (`4.13.2.25-SNAPSHOT`)

- **Date:** `2026-12-27`
- **Status:** Approved & Applied (`2026-12-27`)
- **Source Wave:** Frontier Automatic Optimization wave (`b7ceae432`..`faabd829b`, 20/20 planned deliverables + 2 JFR/C2 polish rounds + cross-JDK verification on OpenJDK 8/17/25)
- **Related Artifacts:**
  - Plan: [frontier-automatic-optimization-plan-4.13.2.25.md](../opt-plans/frontier-automatic-optimization-plan-4.13.2.25.md)
  - Verification Report: [performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md](../perf-reports/performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md)

This document archives the distilled engineering lessons, real production/downstream bugs caught, HotSpot C2/JOL/GC invariants, and benchmarking/swarm workflow improvements promoted into workspace rules and skills under `.agents/` and `AGENTS.md`.

> [!WARNING]
> **Critical Rule-Budget Fix Included:** [runtime-hotspot-invariants.md](../../.agents/rules/runtime-hotspot-invariants.md) had reached **`33,964 B`**, exceeding the **`24,000 B` per-file rule cap** (lines 51–60, totaling `10,360 B`, were silently truncated on line boundaries when loaded). Rather than appending further, this update splits it cleanly into two `trigger: glob` rules—both comfortably under `21 KB`—restoring full visibility of all existing rules and adding the newly verified frontier invariants.

---

## Summary of Applied Changes & Verified Byte Budgets

| Target File | Action | Prior Size | Applied Size | Budget Status (`24,000 B` rule cap) |
| :--- | :--- | ---: | ---: | :--- |
| [runtime-hotspot-invariants.md](../../.agents/rules/runtime-hotspot-invariants.md) | **Split & Update** (retain C2/JOL + JMM sections; add frontier C2/`AtnOptRegistry`/SingleFlight/FlatCst invariants) | `33,964 B` *(truncated)* | `20,895 B` | Safe (`−13,069 B`, `3,105 B` headroom) |
| [runtime-soundness-and-gc-invariants.md](../../.agents/rules/runtime-soundness-and-gc-invariants.md) | **Create** (migrate all 23 soundness bullets verbatim + add `ClassValue` GC-pinning & `tryFastSll` static-reject invariants) | `—` | `17,779 B` | Safe (`6,221 B` headroom) |
| [AGENTS.md](../../AGENTS.md) | **Update** (+1 index line under `## Detailed Rules & Skills`) | `8,650 B` | `8,884 B` | Safe (`15,116 B` headroom; always-on rule stays compact) |
| [codegen-and-tool-invariants.md](../../.agents/rules/codegen-and-tool-invariants.md) | **Update** (+3 bullets: `F09-Lexer` ordering, `-perf-lint` routing, `TestSetInline.ranges`/`_la`/LL(2) EOF parity) | `15,359 B` | `16,693 B` | Safe (`7,307 B` headroom) |
| [opt-plans-and-benchmarks.md](../../.agents/rules/opt-plans-and-benchmarks.md) | **Update** (+2 bullets: paired same-JVM ratio medians, empirical live probes & literal `-verbose:class` disclosure) | `11,345 B` | `12,423 B` | Safe (`11,577 B` headroom) |
| [cross-jdk-perf-verification/SKILL.md](../../.agents/skills/cross-jdk-perf-verification/SKILL.md) | **Update** (Step 4 report audit checks: paired ratios, `-verbose:class` breakdown, exact `Target` flags & JOL counts) | `8,845 B` | `9,292 B` | Skill (on-demand) |
| [multi-iteration-perf-optimization/SKILL.md](../../.agents/skills/multi-iteration-perf-optimization/SKILL.md) | **Update** (Phase 2: finish 100% of planned deliverables before polish rounds; central swarm model switching on `429`) | `5,452 B` | `5,843 B` | Skill (on-demand) |
| [adjudicate-and-integrate-opt-plan/SKILL.md](../../.agents/skills/adjudicate-and-integrate-opt-plan/SKILL.md) | **Update** (Step 2: empirically probe live hot-path coverage before deferring/rejecting roadmap items) | `4,685 B` | `4,909 B` | Skill (on-demand) |

---

## 1. Split & Update `runtime-hotspot-invariants.md` + Create `runtime-soundness-and-gc-invariants.md`

### Why
1. [runtime-hotspot-invariants.md](../../.agents/rules/runtime-hotspot-invariants.md) crossed `24,000 B` at line 51 (`24,278 B`), silently dropping 10 lines (`10,360 B`) of critical ClassLoader-leak, precedence-LL(1), `CodePointFrontierScanner`, and deterministic-test rules.
2. This wave uncovered high-impact C2, JMM, GC/ClassLoader, and soundness invariants directly validated by `apache/groovy` (`Groovy12142`/`Groovy12332`), JFR/C2 polish rounds, and post-merge testing.

### A. Updates to `.agents/rules/runtime-hotspot-invariants.md`
- **Retained** `## HotSpot C2 & Object Layout Guardrails` and `## JMM Publication & Concurrency Ordering`.
- **Moved** `## Verified Runtime Soundness Traps` (all 23 existing bullets verbatim) into [runtime-soundness-and-gc-invariants.md](../../.agents/rules/runtime-soundness-and-gc-invariants.md).
- **Added to `## HotSpot C2 & Object Layout Guardrails`:**
  - **Per-token lookup thresholds, `CommonToken.getText()` `InlineSmallCode`, `FlatParserDfaTable` & `FlatCst` C2 guardrails:**
    - *Keyword tables (`F02-KW`):* Enforce `MIN_FACTORED_KEYWORDS = 12` (small 6-keyword lexers like `GroovyLikeLexer` regress under table overhead), gate `CodePointFrontierScanner`/`CodePointLexerRunner` with `DFAState.FLAG_KEYWORD_CHECK = 8` in plain `prePubFlags` (`+0 B` JOL, `0` calls on non-ID tokens), store `mode0KeywordTable` directly on `AtnOptRegistry`, and prefer `<= 32 B` `matchesString`/`matchesInner` char loops over JDK 17/25 `183 B` `String.regionMatches` (`ArraysSupport.mismatch` overhead on 2–6 char keywords).
    - *Flat parser DFA (`F20`):* Gate strictly on inline `!dfa.isPrecedenceDfa()` + `MIN_FLAT_STATES = 16` + `SKIP` sentinel + `minAllow` single-compare LL-conflict skip (`hasSllConflicts`) via a direct COW `volatile FlatParserDfaTable[]` (avoiding 4-level `AtomicReferenceArray` chases and LL `EDGE_BAIL` double-walks), and keep `execDFASllWarmMulti` (`<= 325 B`) flat rather than delegating to a `> 240 B` helper that trips `already compiled into a big method`.
    - *`CommonToken.getText()` (`F22-TEXT`):* Never wire `TokenTextCache` via a non-`DEFAULT` `CommonTokenFactory` (breaks `_factory == CommonTokenFactory.DEFAULT` checks disabling `FlatLexerTable`, `CodePointFrontierScanner`, and packed `TokenList`); fast-path 1-char `start == stop` ASCII tokens before multi-char literal lookup, and outline multi-char/non-ASCII resolution into a `> 325 B` 2-GPR helper (`resolveMultiOrNonAsciiText`) so `CommonToken.getText()` stays safely below JDK 8/17 `InlineSmallCode`.
    - *Flat CST (`F05a`):* Never materialize a `ParserRuleContext` spine eagerly when `DefaultErrorStrategy.tryFastSync` returns `probe == 0` (nullable `?`/`*` exit caused `+184%` parse-only allocation); latch deferred epsilon-sync state in primitive `int` fields (flushing only on cold recovery or non-EOF `end()`), reuse Loom-safe bootstrap `SoftReference` scratch pools, and pass caller invoking state directly as `int _inv`.
- **Added to `## JMM Publication & Concurrency Ordering`:**
  - **Shared `AtnOptRegistry` epoch publication & zero-classload Cold Tool hygiene:** Bundle lazy ATN optimization caches (`fixedLiterals`, `modeKeywordTables`, `modeMinterms`, `modeMintermEdges`, `flatParserDfas`, `dfaEvictor`, `coldSingleFlight`) behind ONE `volatile AtnOptRegistry` reference on `ATN` (`+0 B` on high-cardinality `DFA`/`DFAState`/`CommonToken`, keeps `ATN.java < 1,000` LOC). Never let `AtnOptRegistry` `implements` an optional subsystem interface (e.g., `DfaEvictor.EvictionCallback`, which eagerly loads that class during Cold Tool). Synchronize `resetKeywordModeDfas()` against `publishKeywordTable()` (returning `NO_KEYWORD_TABLE` on stale epoch), and in `ATN.invalidateClosureTables()` reset any `modeToDFA[m]` that held a real keyword table so suppressed-keyword DFAs never mislex.
  - **`ColdEdgeSingleFlight` contention & Thread-leak hygiene:** Never retain a `volatile Thread` on static `_ATN` (pins `Thread` + `ClassLoader`); track flight ownership via primitive `volatile long firstColdThreadId`, gate strictly on heavy cold edges (`s.configs.size() >= 64` parser / `s0 >= 32` lexer), and spin read-only (`<= 8 µs` on `> 1` CPU) before `WaiterNode` + `LockSupport.parkNanos` to prevent futex-park regressions on sub-µs edges.

### B. Created `.agents/rules/runtime-soundness-and-gc-invariants.md`
- Same frontmatter scope (`trigger: glob`, `globs: ["runtime/Java/src/**/*.java", "runtime/Java/test/**/*.java"]`).
- Contains all 23 previously existing `## Verified Runtime Soundness Traps` bullets (verified verbatim, restoring visibility of lines 51–60) **plus 2 new bullets:**
  - **`ClassValue` GC/ClassLoader pinning (`JDK-8136353`, caught by `apache/groovy` `Groovy12142`/`Groovy12332`):** Never allow any `ClassValue<T>` value to retain a strong reference to `ATN`, `DFA`, or the `Class<?>` key itself—even transitively through helper resolvers (e.g., `RuntimeSymbolResolver.parserClass` or `CachedEntry.atn`)—which permanently pins `SoftReference<AtnWrapper>` and dynamic `GroovyClassLoader`s. Wrap both `ATN` and `Class<?>` inside `WeakReference` and CAS-refresh expired entries without permanently degrading policy (e.g., `ClassPredPolicy`) to `DYNAMIC`.
  - **`ParserATNSimulator.tryFastSll` static-reject certificate & `FLAG_LOCAL_EXACT_CONFLICT`:** Compute `FLAG_LOCAL_EXACT_CONFLICT` via `!state.configs.hasSemanticContext()` inside `setAcceptState` (which executes *before* `predicateDFAState` populates `s.predicates`), gate `tryFastSll` on `!reportAmbiguities`, and return `0` immediately whenever `ATN.Ll1Table.decode(raw) < 0` (`LL1_NO_VIABLE_ALT` static reject certificate) so rejected lookaheads never fall through into a local-exact-conflict `dfa.s0`.

### C. Registered in `AGENTS.md`
- Added an index bullet under `## Detailed Rules & Skills` pointing to `.agents/rules/runtime-soundness-and-gc-invariants.md` and refined the `.agents/rules/runtime-hotspot-invariants.md` summary line to match its focused scope.

---

## 2. Updated `.agents/rules/codegen-and-tool-invariants.md`

### Why
Three real soundness/compatibility traps surfaced during `F09-Lexer`, `F28`/`F10-Diag`, `F14-COMPACT`, `F04-HUGE`, `F03-LL2`, and `F05a`.

### Applied Additions
1. **Lexer post-diagnostic ATN passes (`F09-Lexer`):** `ATNOptimizer.optimize` runs *before* `checkEpsilonClosureBlocks` (`LexerATNFactory`); any lexer quantifier simplifier MUST execute strictly *after* `checkEpsilonClosureBlocks` (preserving Error #153 `EPSILON_CLOSURE`) and rebuild `atn.decisionToDFA` in lockstep whenever `decisionToState` is pruned or renumbered.
2. **Opt-in informational lint routing (`-perf-lint`):** `ErrorManager.emit(ErrorType, ANTLRMessage)` ignores `ErrorSeverity.INFO`; route opt-in informational lint strictly via `ErrorManager.info(String)` / `Tool.info(String)` so locked `ErrorType.java` stays `<= 0` Δ and `-Werror` never fails builds.
3. **`TestSetInline.ranges`, `switch (_la = ...)` & bounded LL(2) EOF parity:** When folding contiguous token ranges into `TestSetInline.ranges`, require `expr.ranges == null || expr.ranges.length == 0` in `MatchSet` before `_matchSetMask`, count `bitsets.length + ranges.length` in `LL1AltBlock`, parenthesize `(_la >= a && _la <= b)` in `MatchNotSet`, update `switch (_la = ...)` bindings and `_la` local declarations in lockstep across `Java.stg`, `JavaSplitParser.stg`, and `DirectJavaChoiceEmitter`, and remember `LL1Analyzer.LOOK(s, EMPTY_LOCAL)` omits `Token.EOF` on `RuleStopState` (explicitly union `Token.EOF` when computing bounded LL(2) follow sets).

---

## 3. Updated `.agents/rules/opt-plans-and-benchmarks.md`

### Why
Caught directly during the `F20` live probe (overturning an unverified deferral) and the final report peer audit (unpaired cross-JVM `F05a` ratio division, literal `-verbose:class` accounting, exact `Target` flag names, JOL count parity).

### Applied Additions
1. **Paired same-JVM ratio medians (never divide unpaired cross-JVM medians):** Whenever comparing two modes measured inside the same isolated JVM per run (e.g., default vs. `-flat-cst`), compute each run's paired ratio first and report the median of those per-run ratios—never compute `median(modeA_runs) / median(modeB_runs)` across different JVMs.
2. **Empirically probe hot-path coverage & verify `-verbose:class` literally:** Before deferring or rejecting a proposal based on assumed runtime coverage (e.g., `fastEdges` coverage on warm parser DFAs, where a live corpus probe proved `96.6%` Java / `92.9%` GroovyLike multi-token non-terminal states had `fastEdges == null`), measure live coverage first. Before claiming `0` extra classes loaded in Cold Tool reports, verify literal `-verbose:class` deltas—distinguishing `0` heavy optimization-engine classes from lightweight structural field types or automatic ATN passes—and cross-check every reported `Target.supports*()` flag name, secondary probe run, and JOL `+0 B` class count directly against live source/JSON.

---

## 4. Targeted Updates to Existing Skills (`.agents/skills/*/SKILL.md`)

1. **[cross-jdk-perf-verification/SKILL.md](../../.agents/skills/cross-jdk-perf-verification/SKILL.md) (Step 4):**
   - Require paired same-JVM per-run ratios before taking medians (banning cross-JVM median division).
   - Require literal `-verbose:class` loaded-class breakdown (`0` heavy opt-engine vs. lightweight structural/ATN-pass classes), disclosure of all secondary probe runs, and automated verification of exact `Target.supports*()` flag names and JOL `+0 B` class counts.
2. **[multi-iteration-perf-optimization/SKILL.md](../../.agents/skills/multi-iteration-perf-optimization/SKILL.md) (Phase 2):**
   - Require completing 100% of originally planned roadmap deliverables before entering post-plan polish iterations.
   - During `/swarm` runs, manage model switches centrally from the coordinator and explicitly forbid workers from self-switching into rate-limited (`429`) models even when `models` listings report `100%` quota.
3. **[adjudicate-and-integrate-opt-plan/SKILL.md](../../.agents/skills/adjudicate-and-integrate-opt-plan/SKILL.md) (Step 2):**
   - Require running a fast empirical live probe over benchmark corpora before deferring or rejecting a hot-path proposal based on assumed existing-path coverage.

---

## Explicitly Excluded (Not Persisted into Rules/Skills)
- **Session-specific commit SHAs, temporary `/tmp` scratch paths, and wave-specific benchmark tables:** Archived in [performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md](../perf-reports/performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md) rather than loaded into reusable agent rules/skills.
- **General Java / Maven / Git knowledge:** Already covered by existing rules or baseline model knowledge.

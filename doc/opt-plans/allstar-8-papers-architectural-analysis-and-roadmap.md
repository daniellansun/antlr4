> [!NOTE]
> **Historical Baseline Notice:** This document audits commit `1004a03`, the predecessor of commit `34f440ee`. It is preserved solely as historical architectural analysis; [`comprehensive-optimization-plan-and-architectural-blueprint.pdf`](comprehensive-optimization-plan-and-architectural-blueprint.pdf) and [`optimization-plan-34f440ee.md`](optimization-plan-34f440ee.md) supersede it as the authoritative specification for all work after `34f440ee`.

# Architectural Synthesis & Fidelity Analysis of Commit `1004a03` Against the 8 Core ALL(*) Research Papers

**Target Branch:** `tweak-20261210` (analyzing commit `1004a03af7fb7275878f431a65575bf8dbb9e781` on top of the `opt` fork architecture)  
**Corpus Under Study:** The 8 primary research papers archived in `doc/papers/` (2014–2026), `runtime/Java/src`, and `tool/src`  
**Compatibility & Runtime Baseline:** Java 8 (`-source 1.8 -target 1.8`), 64-bit HotSpot C2 (`+UseCompressedOops`), 100% public/protected API & HPPC encapsulation compatibility, verified against `daniellansun/groovy-parser` (`10,516 / 10,516` tests)

---

## 1. Executive Summary & Synthesis Verdict

Commit `1004a03af7fb7275878f431a65575bf8dbb9e781` (*"Optimize runtime/Java and tool grounded in post-2014 ALL(\*) research"*, `55` files changed, `+9,498 / −1,036` lines) builds upon the multi-round `opt` branch engine (`doc/optimized-fork.md`) and delivers strictly positive, non-regressing gains across all 22 macro-benchmark indicators on the 13,793-file Apache Groovy + `groovy-parser` corpus (`+5.85%` to `+14.12%` mean throughput, `−3.21%` to `−17.32%` heap allocation per loop, and `1.19×` to `1.51×` JMH micro-kernel throughput).

However, when evaluated rigorously against the **complete theoretical, algorithmic, and empirical substance of all 8 papers in `doc/papers/`**—especially the **7 post-OOPSLA-2014 works**—a clear architectural diagnosis emerges:

> [!IMPORTANT]
> **Core Verdict:** Commit `1004a03` successfully translates **selected hot-path insights** from each of the 8 papers into safe, high-leverage micro-architectural fast paths, **but it has not yet unified their deepest algorithmic invariants into a single cohesive engine**. Currently, several adaptations stop at intra-rule or mechanical approximations of inter-rule theorems, four independent static ATN analyzers and three incompatible bitset encodings coexist without sharing metadata, and the two largest structural memory bottlenecks identified by `flap` (PLDI 2023) and Vo et al. (2026)—**`285.64 MB/loop` of eager `CommonToken` object materialization** and **`~144 MB/loop` of eager `TerminalNodeImpl` parse-tree leaf wrappers**—remain untouched.

### 1.1 Master Fidelity Scorecard Across All 8 Papers

| # | Paper (`doc/papers/`) | Core Scientific Contribution | What `opt` + `1004a03` Absorbed | Fidelity Level | Critical Unabsorbed Essence & Codebase Gaps |
| :-: | :--- | :--- | :--- | :-: | :--- |
| **1** | **Parr, Harwell, Fisher (OOPSLA 2014)**<br>*Adaptive LL(\*) Parsing: The Power of Dynamic Analysis* | Dynamic SLL/LL ATN simulation, GSS merge (`[]` vs. `#`), DFA memoization, two-stage parsing, precedence left-recursion rewrite. | 24-byte `ATNConfig`, 128-shard lock-free depth-1 `ConcurrentContextInterner`, 3-pass $O(n)$ `ConflictDetector` (full Harwell subsumption), `fastEdges`/`asciiEdges`, cursorless `execDFASllWarm`, transient LL failover. | **95%**<br>*(Surpassed in engineering)* | Two-stage SLL $\to$ LL edge subtleties formalized later by CoStar/CoStar++ (mutator rollback, non-EOF prefix acceptance, masked ambiguity). |
| **2** | **Lasser, Casinghino, Fisher, Roux (PLDI 2021)**<br>*CoStar: A Verified ALL(\*) Parser* | Fuel-free well-founded termination via dynamic `visited` nonterminal set $V$; exact `Unique(v)` / `Ambig(v)` / `Reject` proofs; static SLL "stable return" frames. | Intra-rule `ATN.PureEpsilonClosure` + `ATNState.pureLeaf`; 6-regime `EpsilonClosure.intraRuleBusyByRegime` cycle guard; pre-`verifyATN` `ATNDeserializer` hardening. | **50%**<br>*(Intra-rule adaptation)* | 1. `PureEpsilonClosure` stops at `RuleStopState` (intra-rule only, **not** CoStar §3.5's inter-rule SLL `EMPTY_LOCAL` stable-return summary).<br>2. Non-tail left-recursive ATNs reset `curEpsDepth = 0` on `RuleTransition`, bypassing the 64-hop guard (`StackOverflowError` / `OOM` / infinite loop). |
| **3** | **Lasser, Casinghino, Egolf, Fisher, Roux (NFM 2023)**<br>*Verified ALL(\*) Parsing with Semantic Actions and Dynamic Input Validation* (**CoStar++**) | Dependent semantic tuples; pure functional actions; predicate-oblivious SLL overapproximation + predicate-evaluating LL failover (`StackAcceptsSuffix_I`). | Depth-0 `precpred` pruning in `closeStartTransitions`; zero-`BitSet` 3-way `evalSemanticContextUnique`; canonical 2-leaf `SemanticContext.and`/`or` (`1.51×` JMH); `tryFastSll` raw-context codegen guard. | **45%**<br>*(Fast-path pruning only)* | 1. **Real `tool` bug:** `ParserATNFactory.sempred` (`UseDefAnalyzer`) misses raw Java `_localctx`/`_ctx`, serializing `isCtxDependent=false` and passing `null` context in prediction.<br>2. $k \ge 2$ & post-`ACTION` predicates silently dropped.<br>3. No purity analysis, cross-stage `PurePredicateMemo`, parser `PredOutcomeNode`, or `PureSemanticSpec<V>`. |
| **4** | **Sam Lasser (Tufts PhD Dissertation, 2022)**<br>*Formal Verification of Top-Down Parser Interpreters* | **Vermillion** verified LL(1) table generator (bi-directional positive & negative certificates) + **CoStar/CoStar++** + **Verbatim++** verified maximal-munch lexer ($O(n \log n)$ dead-suffix memoization). | `StaticLL1Analyzer` fixed-point `Nullable`/`First`/`Follow` seeding of `ATN.ll1Dense` (including `DEPTH_CALLER` precedence fix); `ATNDeserializer` structural invariant checks. | **55%**<br>*(Partial Vermillion)* | 1. `ensureStaticLl1Seeded()` runs **lazily after** the first `adaptivePredictSlow` miss rather than eagerly before hot parsing.<br>2. `ATN.precedenceLL1` is not statically pre-seeded.<br>3. No Vermillion negative `NO_VIABLE_ALT` (`0xFF`) certificates.<br>4. No Verbatim++ dead-horizon guard against $O(n^2)$ maximal-munch lexer rollback. |
| **5** | **Qunhui Zhang (arXiv:2609.19063, 2026)**<br>*MSLL: A Runtime Multi-Stack Parsing Approach for Interactive Grammar Development* | Zero-codegen runtime multi-stack LL forking on `FIRST/FIRST` conflicts, greedy-first scheduling, lazy mismatch pruning, conflict-death & residual-ambiguity traces. | Iterative zero-boxing `ParserInterpreter.parseFast` (`fastParentCtxs`, `fastParentStates`, `tryFastLl1`) for single-stack deterministic ATN interpretation. | **25%**<br>*(Single-stack only)* | 1. `parseFast` is **single-stack deterministic ALL(\*)**, not multi-stack fork-and-prune MSLL.<br>2. `getClass() == ParserInterpreter.class` excludes `tool`'s own `GrammarParserInterpreter`.<br>3. No $O(1)$-fork arena `MSLLParserInterpreter`, conflict-death traces, or zero-codegen `TestRig *.g4 -msll`. |
| **6** | **Yallop, Xie, Krishnaswami (PLDI 2023)**<br>*flap: A Deterministic Parser with Fused Lexing* | Deterministic Greibach Normal Form (DGNF: $n \to t\,\bar{n} \mid \epsilon$), fused regex-into-CFG lexing (`Skip` & negative lookahead), staged jump tables, zero token allocation. | `DFAState` `asciiSelfComplete` self-loop fast scan; 4×-unrolled `CodePointCharStream.fromString` (`1.41×`); `consumeNonEOF`; DGNF-style verified `_consume`/`_syncLa`/`_inMask` & fused deferred alt entry (`−5.47%` bytecode). | **45%**<br>*(Micro-ops absorbed; token wall intact)* | 1. **`285.64 MB/loop` token wall:** Every token (including `HIDDEN` whitespace/comments) still allocates a `48 B` `CommonToken` + `4 B` reference (`52 B/token`, `5.37×` raw source size).<br>2. Redundant `DefaultErrorStrategy.syncFast` (`volatile nextTokenWithinRule` + `IntervalSet`) runs before every valid `LL1AltBlock` switch. |
| **7** | **Vo, Liyanage, Kang, Rubin, Gopinath (arXiv:2606.08465, 2026)**<br>*An Empirical Comparison of General Context-Free Parsers* | Zero-GC Rust benchmark across 22 grammars showing deterministic `LL(1)`/`LR(1)` (`0.016 MB`) beat generalized GSS (`GLL`) by `3×–139×`, and nullable-dense grammars blow up top-down GSS memory (`2.3–12.5 MB`). | Lock-free depth-1 `ConcurrentContextInterner`; seedless 0.75-LF open-addressed tables; `ContextIdentityMap`; `ThreadScratch`; COW `ArrayEdgeMap`; `SmallChildList` (`1.19×` JMH). | **65%**<br>*(Strong ATN data structures)* | 1. **`~144 MB/loop` leaf wrapper bloat:** `~6.0M` eager `TerminalNodeImpl` (`24 B`) allocated per Groovy pass.<br>2. `ATNConfigSet.mergedConfigs` uses `12 B/slot` `long -> ATNConfig` map instead of `4 B/slot` keyless `ATNConfig[]`.<br>3. `EpsilonClosure`/`ReachComputation` omitted from `ThreadScratch`; grammar-blind `128 × 256` interner; `OpenAddressedHashSet` missing dense-clear shrink. |
| **8** | **Medeiros & Mascarenhas (ACM SAC 2018)**<br>*Syntax Error Recovery in Parsing Expression Grammars* | Labeled PEG operational semantics, lookahead-isolated recovery, balanced `SkipToRCUR`, loop-stay guards; proves ANTLR 4.6/4.7 emits **spurious cascading errors on 31.1% (56/180)** of invalid Lua files (`singleTokenDeletion` deletes `'then'`). | `isInErrorRecoverySet`, `consumeUntilErrorRecoveryBits` (`reusableFollowBits`), `recoverLoopBackFast`, `syncFast`, `ParserDiagnostics.isExpectedToken` (`+13.24%` throughput, `−17.32%` alloc). | **40%**<br>*(Mechanics accelerated; cascade flaw intact)* | 1. `syncFast` still reads `volatile nextTokenWithinRule` + `IntervalSet.contains` on valid tokens.<br>2. `DefaultErrorStrategy` retains 100% of ANTLR 4's **31.1% cascade pathology** (anchor-blind `singleTokenDeletion` deleting structural keywords, delimiter-blind recovery sets, raw multi-token dumps) — addressable via opt-in `ResilientErrorStrategy`. |

---

## 2. Deep Paper-by-Paper Theoretical & Empirical Audit vs. Commit `1004a03`

### 2.1 Paper 1 — *Adaptive LL(\*) Parsing: The Power of Dynamic Analysis* (Parr, Harwell, Fisher, OOPSLA 2014)

#### Essence of the Paper
Parr, Harwell, and Fisher formalize predicated context-free grammars $G = (N, T, P, S, \Pi, \mathcal{M})$ over mutable store $\mathcal{S}$ (§4.1, Fig. 6) and replace static $LL(k)$ lookahead construction with runtime lockstep ATN simulation (`adaptivePredict`, §5.2 Functions 2–7):
1. **Context-Free vs. Context-Sensitive Prediction (§5.1–5.2):** ATN configurations $c = (p, i, \Gamma, \pi)$ merge call stacks into a Graph-Structured Stack (GSS) $\Gamma = \gamma_1 \sqcup \gamma_2$, distinguishing the true empty root stack `[]` (`EmptyPredictionContext.FULL_CONTEXT`) from the SLL wildcard stack `#` (`EmptyPredictionContext.LOCAL_CONTEXT`), where $\gamma \sqcup \# = \#$.
2. **Dynamic SLL-to-LL Failover & DFA Memoization:** Each decision $d$ probes a dynamically constructed SLL DFA (`decisionToDFA[d]`), computing `closure` and `move` lazily on cache misses and failing over to full-context LL simulation against the live parser `RuleContext` stack only when an SLL state exhibits conflicting alternatives ($|A(D)| > 1$).
3. **Two-Stage Parsing & Worst-Case Complexity (§3.2, §6–7, Appendices A–C):** Stage 1 parses the entire input with `PredictionMode.SLL` + `BailErrorStrategy` before falling back to `PredictionMode.LL` on syntax error (Theorem 6.5 / A.3). Appendix A proves $O(n)$ GSS nodes per prediction (Theorem 6.4 / A.4) and $O(n^4)$ worst-case time on $S \to A\$,\; A \to aAA \mid aA \mid a$ (§7.4, Theorem 6.3 / A.5). Appendix C rewrites direct left recursion into precedence-guarded loops $A[pr]$ with `{pr(i) >= pr}?`.

#### Fidelity in `opt` + Commit `1004a03`
Across `opt` and `1004a03`, the engineering realization of OOPSLA 2014 **substantially surpasses the reference implementation described in the paper**:
- **Compact Configuration & Subsumption Semilattice:** `ATNConfig` (`runtime/Java/src/org/antlr/v4/runtime/atn/ATNConfig.java`) packs `(state, alt, context, reachesIntoOuterContext)` into `24` bytes under CompressedOops (with dedicated subclasses for semantic predicates and lexer actions). `ConflictDetector` (`ConflictDetector.java`) replaces §5.3's strict equality check ($\Gamma = \Gamma'$) with Sam Harwell's exact GSS prefix-subsumption semilattice in a 3-pass $O(n)$ zero-sort linear scan.
- **Zero-Allocation Hot DFA & Transient LL Paths:** `DFAState` (`DFAState.java`) adds volatile lock-free `asciiEdges` (lexer) and dense shifted `fastEdges` (parser), enabling cursorless `execDFASllWarm` (`ParserATNSimulator.java:1089–1147`), while `execTransientFullContextLL` (`ParserATNSimulator.java:1202–1345`) executes full-context LL failover in pooled `ThreadScratch` buffers without polluting shared DFAs (`enable_global_context_dfa = false`).
- **Two-Tier GSS Interning:** `ConcurrentContextInterner` (`ConcurrentContextInterner.java`) separates immutable depth-1 `SingletonPredictionContext` arrays (`emptyLocalChildren` / `emptyFullChildren`) from a 128-shard `StampedLock` hash cache with `clearEpoch` eviction immunity.

#### Remaining Theoretical Subtleties
Every remaining soundness subtlety in OOPSLA 2014 stems not from micro-efficiency, but from the **four formal gaps uncovered by CoStar (Paper 2) and CoStar++ (Paper 3)** analyzed below: (i) non-EOF subphrase start rules in Two-Stage Parsing, (ii) Stage-1 SLL masking genuine grammar ambiguities, (iii) Stage-1 SLL corrupting mutable state $\mathcal{S}$ prior to Stage-2 rollback, and (iv) $k \ge 2$ predicates dropped after consuming the first lookahead token (`ReachComputation.java:193, 346`).

---

### 2.2 Paper 2 — *CoStar: A Verified ALL(\*) Parser* (Lasser, Casinghino, Fisher, Roux, PLDI 2021)

#### Essence of the Paper
CoStar provides the first machine-checked (Coq) formalization and total-correctness verification of ALL(\*) over arbitrary left-recursion-free CFGs:
1. **Why CoStar Deliberately Rejects Unchecked Two-Stage Parsing (§3.4, p. 423):** Stage-1 SLL without full-context checking can silently return a parse tree $v_1$ even when a second valid parse tree $v_2$ exists under a different caller context, violating CoStar's ambiguity-detection soundness theorem (`Unique(v)` implies $\forall v' \in \text{Trees}(G,w),\; v' = v$, Theorem 5.1, p. 426). Furthermore, if the start rule is invoked on a prefix without an explicit `EOF` anchor (`Function 1` in OOPSLA 2014, p. 586), SLL overapproximation into outer context can prematurely reduce the start rule on a non-error prefix.
2. **Static SLL "Stable Return" Precomputation (§3.5, p. 424; §6.2 fn. 7):** Instead of repeatedly traversing `RuleStopState` transitions dynamically when an SLL subparser carries the empty/wildcard stack `#` (`EmptyPredictionContext.LOCAL_CONTEXT`), CoStar **precomputes inter-rule SLL return frames statically from the grammar $G$**: for every nonterminal $X$, all caller-Continuation terminal positions reachable after $X$ reduces under `#` (climbing across arbitrarily many enclosing `RuleStopState`s) are summarized once ahead of time.
3. **Fuel-Free Termination via Dynamic `visited` Nonterminals (§4.1–4.3, Lemmas 4.1–4.4):** Rather than relying on bounded fuel or arbitrary depth caps, `closure` tracks a per-subparser set $V$ of nonterminals entered via `push` and not yet exited via `pop` since the last `consume`. Lemma 5.10 proves $X \in V \iff$ the grammar admits a nullable path $X \Rightarrow^+ X\alpha$. Whenever `push` encounters $X \in V$, dropping that edge preserves completeness while guaranteeing strict decrease of the lexicographic well-founded measure:
   $$\text{meas}(\sigma) = \bigl(|w|,\; \text{stackScore}(G, \Psi, V),\; |\Psi|\bigr), \quad b = 1 + \max_{(Y \to \beta) \in P} |\beta|$$
4. **Four Coupled Correctness Invariants (§5, Figs. 4–7, Theorems 5.1, 5.6, 5.8, 5.11, 5.12):** `StacksWf_I` (stack/grammar correspondence), `UniqeDer_I` (bijective prefix-to-derivation correspondence with counterfactual continuation replacement Lemma 5.5), `AmbigDer_I` (distinct witness pairs), and `UnprocRecognize_I` (dead-subparser completeness).

#### Fidelity & Gaps in Commit `1004a03`
Commit `1004a03` introduced three CoStar-motivated mechanisms:
1. **`ATN.PureEpsilonClosure` & `ATNState.pureLeaf` (`ATN.java:297–430`, `ATNState.java:104`):** Caches side-effect-free intra-rule epsilon closures (`addStates`, `ruleEdges`, `precLoopStates`, `stopStates`) in `atn.pureClosuresNoPred` / `pureClosuresPred` and short-circuits terminal leaves via `s.pureLeaf`.
2. **Regime-Partitioned Intra-Rule Cycle Guard (`EpsilonClosure.java:328–337, 502–540`):** Fixes a regime-aliasing bug by partitioning `intraRuleBusyByRegime` across 6 slots `(collectPredicates ? 1 : 0) | (depth < 0 ? 0 : (depth == 0 ? 2 : 4))`.
3. **Pre-`verifyATN` `ATNDeserializer` Bounds Hardening (`ATNDeserializer.java:220–246, 519–602`):** Validates `ruleIndex`, target state indices, `loopBackState`, and `EOF`-transition invariants during deserialization before `verifyATN`.

**Critical Gaps Identified:**
- **Gap C2-1 (Intra-Rule vs. Inter-Rule SLL Stable Return):** Inspecting `ATN.computePureEpsilonClosure` (`ATN.java:317`) shows:
  ```java
  if (start.stateType == ATNState.RULE_STOP || start.pureLeaf) {
      return null;
  }
  ```
  When SLL prediction reaches `RuleStopState` with `EmptyPredictionContext.LOCAL_CONTEXT` (`#`), `EpsilonClosure.closeRuleStop` (`EpsilonClosure.java:1032–1084`) still walks `atn.ruleToStopState` callers dynamically across every `RuleTransition` call site in the grammar (`p.returnState` $\to$ enclosing `RuleStopState` $\to \dots$). On deeply layered expression grammars (such as Groovy's 18-level expression hierarchy), SLL `EMPTY_LOCAL` return climbing repeatedly re-discovers the exact same inter-rule caller continuations that CoStar §3.5 precomputes once statically!
- **Gap C2-2 (Inter-Rule Left-Recursive ATN Termination Escape):** In `EpsilonClosure.java:857–862`, `walkRulePushImmediate` is only guarded by `EPSILON_CYCLE_GUARD_THRESHOLD` (`64`) when `tailCall` is true (`depth >= 0` tail call) or `depth < 0` (`EMPTY_LOCAL` climb). For **non-tail** rule pushes (`depth >= 0 && !tailCall`, e.g., $A \to A a$ or mutual left recursion $A \to B A,\; B \to \epsilon$ in an imported/deserialized or hand-crafted ATN), line `858` executes:
  ```java
  curEpsDepth = 0;
  walkRulePushImmediate(...);
  ```
  Resetting `curEpsDepth = 0` on every non-tail `RuleTransition` allows an unrewritten left-recursive cycle to bypass the 64-hop intra-rule counter completely—triggering `StackOverflowError` when `collectPredicates == true`, unbounded `PredictionContext` growth (`OutOfMemoryError`) in the BFS queue when `collectPredicates == false`, and an infinite loop in `ParserInterpreter.parseFast` (`ParserInterpreter.java:337`). Adopting CoStar's `visited`-nonterminal active-spine bitset closes all three termination holes with $O(1)$ bitwise cost.

---

### 2.3 Paper 3 — *Verified ALL(\*) Parsing with Semantic Actions and Dynamic Input Validation* / CoStar++ (Lasser et al., NFM 2023)

#### Essence of the Paper
CoStar++ extends verified ALL(\*) to context-sensitive languages (`XML` tag matching, `Protobuf` length-prefixed payloads) via pure functional actions and semantic validation predicates:
1. **Dependent Grammar Productions (§3):** Each production $X ::= \gamma \;\llbracket p \rrbracket?\; \llbracket f \rrbracket!$ pairs a pure semantic action $f : \llbracket \gamma \rrbracket \to \llbracket X \rrbracket$ over the dependent right-hand-side semantic value tuple $\llbracket s\beta \rrbracket = \llbracket s \rrbracket \times \llbracket \beta \rrbracket$ with a boolean validation predicate $p : \llbracket \gamma \rrbracket \to \mathbb{B}$. Because $f$ and $p$ are **pure functions of the subparser's local frame stack**, speculative lookahead never mutates shared parser state $\mathcal{S}$ and requires zero rollback hooks.
2. **Syntactic vs. Semantic Ambiguity Asymmetry (§4, Fig. 6, Theorems 1–2):** Two derivations sharing identical terminal yields can pass predicates along only one path (or yield distinct semantic values), invalidating plain syntactic prefix determinism.
3. **Modified Two-Tier Adaptive Prediction (§5.1–5.2, Fig. 7, Theorems 3–4):**
   - **SLL Tier (100% Predicate-Oblivious & DFA-Cached):** SLL treats all validation predicates $p$ as `true` (a sound syntactic overapproximation). Consequently, SLL transitions depend *exclusively* on token types and remain **100% cacheable inside the DFA** without predicate poisoning!
   - **LL Tier (Full Semantic Evaluation):** Only when SLL encounters a conflict ($|A| > 1$) does LL failover construct semantic value tuples along competing paths and prune dead paths via $p$, backed by the backward-and-forward invariant `StackAcceptsSuffix_I` / `FramesAcceptSuffix_I`.

#### Fidelity & Gaps in Commit `1004a03`
Commit `1004a03` added four predicate optimizations:
- **Depth-0 `precpred` Pruning (`EpsilonClosure.java:654–674`):** Evaluates unguarded `PrecedencePredicateTransition`s immediately at decision entry (`depth == 0`) before allocating `ATNConfig`s.
- **Zero-`BitSet` Unique-Winner Evaluation (`ParserATNSimulator.java:2097–2156`):** `evalSemanticContextUnique` tracks `firstTrueAlt` / `ambiguous` with primitive `int`/`boolean` locals, eliminating `BitSet` allocations on deterministic predicated DFA edges.
- **Canonical 2-Leaf `SemanticContext.and`/`or` (`SemanticContext.java:181–227, 326–372`):** Fast-paths 1–2 operand boolean combinations without `HashSet`/`ArrayList`/`Arrays.asList`, delivering `1.51×` JMH throughput (`127.08 -> 191.50 ops/us`).
- **`tryFastSll` Raw-Context Codegen Guard (`Parser.java:783–799`, `Choice.java`):** Suppresses `tryFastSll` when outer-context-dependent predicates require `RuleContextWithAltNum` alt assignments.

**Critical Bug & Theoretical Gaps Uncovered:**
- **Bug C3-1 (Raw-Java Context Predicate Misclassification in `tool`):** `ParserATNFactory.sempred` (`tool/src/org/antlr/v4/automata/ParserATNFactory.java:347`) sets:
  ```java
  boolean isCtxDependent = UseDefAnalyzer.actionIsContextDependent(pred);
  ```
  `UseDefAnalyzer.actionIsContextDependent` (`UseDefAnalyzer.java:43–66`) runs `ActionSplitter` and **only checks ANTLR `$`-prefixed attribute references** (`$rule::field`, `$ctx`, `$a`). If a Java grammar writes a raw-Java predicate referencing `((MyRuleContext) _localctx).flag`, `_ctx`, or `getContext()` directly without `$`, `isCtxDependent` is serialized into the ATN as **`false`**! At runtime, `SemanticContext.Predicate.eval` (`SemanticContext.java:95`) executes:
  ```java
  RuleContext localctx = isCtxDependent ? parserCallStack : null;
  return parser.sempred(localctx, ruleIndex, predIndex);
  ```
  passing `localctx == null` into the generated `sempred((MyRuleContext) _localctx, predIndex)` switch and throwing `NullPointerException` (or reading stale outer `_ctx`) during speculative lookahead!
- **Gap C3-2 (Silent $k \ge 2$ & Post-Action Predicate Dropping):** `EpsilonClosure.java:1204` sets `continueCollecting = false` across any `Transition.ACTION`, and `ReachComputation.java:193, 346` hardcodes `collectPredicates = false` after consuming the first lookahead token ($k \ge 2$), even during full-context LL failover. Grammars placing `{pred}?` after an embedded action or after a consumed token receive **zero compile-time diagnostic from `tool`** while prediction silently treats the predicate as `true` (causing CoStar++ false rejection/wrong-alt selection, Lasser PhD §4.5.1 Figs. 4.10–4.11).
- **Gap C3-3 (Duplicate `sempred` Evaluation Across SLL $\to$ LL & Missing Parser `PredOutcomeNode`):** When SLL evaluates a pure predicate at `startIndex` and then fails over to `execTransientFullContextLL` due to an ambiguity, ANTLR4 re-evaluates the exact same user `sempred(localctx, ruleIndex, predIndex)` at the exact same `(inputIndex, localctx)`—both wasting CPU and risking double execution on non-idempotent user predicates. Furthermore, while `LexerATNSimulator` caches context-free predicate outcomes via `LexerPredEdgeTable` (`LexerPredEdgeTable.java`), `ParserATNSimulator` still discards DFA edge caching whenever `D.isCtxSensitive` (`PredPrediction[]`) is present, even when every predicate on `D` is context-independent (`isCtxDependent == false`) and pure!
- **Gap C3-4 (No Opt-In CoStar++ Verified Pure Semantic Layer):** Users building security-critical validators (protocol framing, IDL/config validators, DSL sandboxes) currently have no clean runtime API to attach CoStar++-style pure functional semantic evaluators and dependent validation predicates without embedding mutable Java code blocks into `.g4` files.

---

### 2.4 Paper 4 — *Formal Verification of Top-Down Parser Interpreters* (Sam Lasser, Tufts PhD Dissertation, 2022)

#### Essence of the Dissertation
Lasser's dissertation unifies four machine-verified front-end engines under one proof methodology:
1. **Chapter 2 — Vermillion (Verified LL(1) Parse Table Generator, pp. 8–27):** Computes `Nullable` $\to$ `First` $\to$ `Follow` $\to$ `Lookahead` $\to$ `parseTableOf` via sequential monotone fixed-point iteration (`nat`-indexed fuel bounded by symbol/entry counts). Critically, Definition 2.2.1 proves **bi-directional table soundness and completeness**:
   - A populated cell $T[X, t] = \gamma$ is a *positive certificate* that $\gamma$ is the unique viable production (and by Lemma 2.4.4, `parseTableCorrect` automatically rules out reachable left recursion on that decision).
   - An **empty cell** $T[X, t] = \varnothing$ in a conflict-free LL(1) decision is a **negative `Reject` certificate**: no derivation of $X$ can begin with $t$, so the parser can reject $t$ immediately in $O(1)$ without launching dynamic ATN closure!
2. **Chapters 3 & 4 — CoStar & CoStar++ (pp. 28–75):** Consolidates the termination measure, counterfactual derivation replacement lemmas, and demonstrates concrete ANTLR 4 soundness counterexamples when actions mutate shared variables across SLL/LL lookahead (§4.5.1, Figs. 4.10–4.11).
3. **Section 4.7 — Verbatim & Verbatim++ (Verified Maximal-Munch Lexer with Memoization & Actions, pp. 76–80):** Formalizes derivative-to-DFA maximal-munch tokenization and proves that naive maximal-munch rollback degrades to **$O(n^2)$** when a long unclosed prefix token (e.g., an unterminated multi-line string or block comment at EOF) fails near the end of input and falls back to a 1-character catch-all token (`ERROR_CHAR`), rescanning the $O(n)$ suffix at every offset. Verbatim++ introduces a **2D `(state, suffixPosition)` dead-horizon memoization structure** that bounds rollback complexity from $O(n^2)$ to $O(n \log n)$ (or $O(n)$ with direct addressing).

#### Fidelity & Gaps in Commit `1004a03`
Commit `1004a03` added `StaticLL1Analyzer` (`runtime/Java/src/org/antlr/v4/runtime/atn/StaticLL1Analyzer.java`), a clean Vermillion-style three-phase monotone fixed-point analyzer (`computeNullableRules` $\to$ `computeRuleFirst` $\to$ `computeRuleFollow` $\to$ `seedDecisions`) that pre-populates `ATN.ll1Dense` (`decision * ll1Stride + token`) for predicate-free, action-free LL(1) decisions—including a `DEPTH_CALLER` vs. `DEPTH_LOCAL` precedence-filter distinction that catches subtle outer-precedence exits.

**Four Remaining Vermillion & Verbatim++ Gaps:**
1. **Gap C4-1 (Lazy Post-Miss Seeding Contradicts Zero-Cold-Miss Goal & Docs):** Although `doc/optimized-fork.md:180` states *"Fixed-point `StaticLL1Analyzer` seeds `ll1Dense` once before cold `adaptivePredictSlow` misses"*, `ParserATNSimulator.java:1034, 1069` actually invokes `atn.ensureStaticLl1Seeded()` **at the end of `adaptivePredictSlow` AFTER paying a full cold ATN closure + DFA state construction** on the very first decision miss! Moving `ensureStaticLl1Seeded()` to `ATNDeserializer` post-deserialization (or `ParserATNSimulator` constructor / entry of `adaptivePredictSlow` before `computeStartState`) eliminates the first cold miss completely.
2. **Gap C4-2 (`ATN.precedenceLL1` Not Statically Seeded):** `StaticLL1Analyzer` skips precedence-dependent `StarLoopEntryState` decisions (`s.precedenceRuleDecision`), leaving `ATN.precedenceLL1` (`ATN.java:132–150`) 100% reactive to runtime cold misses even though expression precedence levels (`0..maxPrecedence`, typically $\le 20$ in Groovy/Java) are statically enumerable in `ATN`!
3. **Gap C4-3 (Missing Vermillion Negative `NO_VIABLE_ALT` Certificates & Doc Drift):** Currently `ll1Dense` encodes `0` for *both* "non-LL(1) conflict (must run ATN simulation)" and "proven syntax error (`NoViableAltException`)". When a syntax error hits an LL(1) decision, `ll1Dense` returns `0` and launches full `adaptivePredictSlow` (`computeStartState` + `execDFA` + `NoViableAltException`) just to re-discover that no alternative matches! Reserving unsigned byte `0xFF` (`255`) as `LL1_NO_VIABLE_ALT` (and setting `MAX_LL1_DENSE_ALT = 0xFE = 254`, which also resolves the drift where `doc/optimized-fork.md:193` says `1..254` while `ATN.java:107` says `0xFF`) turns syntax-error detection on LL(1) decisions into a single L1 table read.
4. **Gap C4-4 (Quadratic Maximal-Munch Lexer Rollback Vulnerability):** `CodePointLexerRunner.execATN` (`CodePointLexerRunner.java:92–245`) tracks `prevAcceptState` / `prevAcceptIndex` cleanly on the forward pass, **but stores zero dead-horizon memory when rolling back**. On adversarial or malformed inputs containing an unclosed 64 KiB string/comment pattern shadowed by a 1-char fallback rule (`ANY_CHAR : . ;`), `Lexer.nextToken()` rescans the entire remaining suffix at every character ($O(n^2)$ DoS amplification). A 64-entry direct-mapped `(s0State, failHorizon)` cache inspired by Verbatim++ eliminates quadratic rescanning in $O(n)$ time and $512$ bytes of scratch space.

---

### 2.5 Paper 5 — *MSLL: A Runtime Multi-Stack Parsing Approach for Interactive Grammar Development* (Qunhui Zhang, arXiv:2609.19063, Aug 2026)

#### Essence of the Paper
Zhang targets the **interactive grammar development loop** (IDE live preview, grammar evolution, ambiguity debugging), where regenerating Java sources via `antlr4`, invoking `javac`, and reloading classes takes `295 ms` per edit vs. `12 ms` (`24.6×` faster) for direct in-memory grammar reloading (Tables 7–9):
1. **Multi-Stack LL with Greedy-First Evaluation (Algorithm 1, §4.5):** Maintains `active_stacks` of triples $(\alpha, i, \tau)$ (symbol stack, token cursor, immutable parse-tree prefix). On deterministic predictions ($|\text{Pred}(A, T[i])| = 1$), the active stack mutates in place with zero forking. On `FIRST/FIRST` conflicts ($|P| > 1$), MSLL forks $|P|$ stacks, schedules the earliest production greedily at index `0`, and **lazily prunes** mismatched branches on subsequent terminal mismatches while recording `(conflictRule, conflictTokenIndex, candidateAlts, prunedAtTokenIndex, mismatchToken)` traces.
2. **Unified Ambiguity & Conflict-Death Diagnostics (§4.6, §10):** A single parse pass either converges to `1` survivor (reporting exact lookahead distance required to prune each competing branch), `> 1` survivors at `EOF` (returning **all distinct ambiguous parse trees** simultaneously), or `0` survivors (reporting farthest-progress error diagnostics across all branches).
3. **MSLL's Own Architectural Limitations Exposed in the Paper (§6.1, §8.3 Table 4, §12.1):**
   - **No Left-Recursion or Semantic Predicate Support:** MSLL rejects ANTLR4 direct left-recursive expression rules (`expr : expr '+' expr`) and predicates unless manually refactored.
   - **Severe $O(n^2)$ Prefix-Copy Bottleneck on `JSON.g4` (`twitter.json`, Table 4):** Even though `JSON.g4` peaks at only **4 concurrent stacks** (`value -> object | array` vs. empty `{}` / `[]`), MSLL takes **85,000 ms (85 seconds!)** on `500,000` tokens (`326×` slower than ANTLR 4's `261 ms`) because every fork shallow-copies open ancestor tree frames of depth/width proportional to accumulated document nodes!

#### Fidelity & Gaps in Commit `1004a03`
Commit `1004a03` optimized `ParserInterpreter.parseFast` (`runtime/Java/src/org/antlr/v4/runtime/ParserInterpreter.java:278–497`), converting recursive `visitState` calls into an iterative `while (true)` state machine backed by primitive/array stacks (`fastParentCtxs`, `fastParentStates`, `fastParentTop`) and `tryFastLl1`.

**Candid Assessment:**
1. **`parseFast` Is Deterministic Single-Stack ALL(\*), Not Multi-Stack MSLL:** At every `DecisionState`, `parseFast` calls `visitDecisionState(p)` (`adaptivePredict`) and commits immediately to **one winning alternative**. It cannot inspect multiple surviving ambiguous parse trees, cannot emit MSLL branch-pruning distance traces for grammar authors, and still relies on full ALL(\*) ATN closure when a grammar is mid-edit and heavily ambiguous.
2. **`GrammarParserInterpreter` Is Excluded From `parseFast` (`ParserInterpreter.java:97`):**
   ```java
   private final boolean isBaseInterpreter = getClass() == ParserInterpreter.class;
   ```
   ANTLR4's own `tool` module uses `org.antlr.v4.tool.GrammarParserInterpreter` (a subclass of `ParserInterpreter` used by IDE plugins and preview tools for live `.g4` interpretation, overriding `visitDecisionState` only to record decision override breakpoints). Because `getClass() == ParserInterpreter.class` is `false` for `GrammarParserInterpreter`, **ANTLR4's primary interactive grammar interpreter gets 0% benefit from `parseFast`!**
3. **Opportunity to Surpass Zhang's MSLL Paper Inside ANTLR4:** Because ANTLR4's `tool` *already* compiles direct left recursion into precedence-annotated ATNs (`StarLoopEntryState.precedenceRuleDecision` + `ActionTransition` / `PrecedencePredicateTransition`), an arena-backed `MSLLParserInterpreter` running directly over the in-memory `ATN` (using an append-only `int[] treeEventArena` where forking copies only a 32-byte stack descriptor in **$O(1)$ time**) solves **both** of Zhang's fatal limitations (full ANTLR4 left recursion + zero $O(n^2)$ `twitter.json` slowdown) while delivering `12 ms` zero-codegen `TestRig Grammar.g4 startRule -msll` interactive grammar debugging!

---

### 2.6 Paper 6 — *flap: A Deterministic Parser with Fused Lexing* (Yallop, Xie, Krishnaswami, PLDI 2023)

#### Essence of the Paper
`flap` asks why clean, modular parser combinators and parser generators run `2×` to `7.4×` slower than hand-rolled C/Rust recursive-descent scanners (`simdjson`, production front ends), and proves mathematically and empirically that **decoupled token materialization is the dominant throughput ceiling**:
1. **Deterministic Greibach Normal Form (DGNF, §3, Fig. 4, Theorems 3.1–3.8):** Guarded typed context-free expressions (`Null`, `First`, `FLast`, separability $\circledast$, apartness $\#$, Fig. 2) are normalized via `inline` $\to$ `factor` (left-trie factoring) $\to$ `elim` so **every non-nullable branch begins with a distinct terminal consumption** ($n \to t_1\,\bar{n}_1 \mid \dots \mid t_k\,\bar{n}_k \mid [\epsilon]$). Because branch selection already guarantees the leading terminal $t_i$, the callee never re-tests or re-synchronizes $t_i$.
2. **Token-Free Lexer-Parser Fusion (§4, Fig. 6, Theorems 4.1–4.2):** Using Brzozowski/Antimirov regex derivatives, `flap` fuses the lexer DFA directly into DGNF terminal heads via three rewrite laws:
   - $F_1$: Active token patterns inline directly into character-level DFA state transitions inside the grammar rule.
   - $F_2$: Ignored trivia (`Skip`: whitespace, comments) fuses seamlessly into inter-token DFA transitions **without ever allocating a token object or writing to a token buffer**.
   - $F_3$: Maximal-munch boundaries turn into zero-allocation negative character-class lookaheads (${?\neg r}$).
3. **Staged Partial Evaluation & Quantitative Proof (§5–6, Figs. 10–11):** By staging character-class jump tables (*"The Trick"*, Fig. 10), `flap` reaches **1,359 MB/s (`2.3 cycles/byte`)** on `json`—beating `ocamllex + Menhir` by **7.41×** on JSON and **2.05×** on S-expressions, and crucially beating **`flap` without lexer fusion (DGNF parser over a separate token stream) by 4.0× on JSON and 2.1× on PGM** (§6.2, Fig. 11)! That `2.1×–4.0×` delta isolates the pure cost of materializing tokens across a lexer/parser stream boundary.

#### Fidelity & Gaps in Commit `1004a03`
Commit `1004a03` absorbed three notable `flap`-inspired micro-optimizations:
- **ASCII Self-Loop Delimiter Fast Scan (`DFAState.java`, `LexerATNSimulator.java`, `CodePointLexerRunner.java`):** Identifies closed single-interval ASCII identifier/integer/whitespace DFA self-loops (`hasAsciiSelfLoop`, `volatile asciiSelfComplete`, sticky `asciiSelfDemoted`), advancing `char[]`/`int[]` cursors in a tight register loop without per-character `DFAState` dispatch.
- **4×-Unrolled Branchless ASCII Detection (`CodePointCharStream.java:63–91`):** Unrolls `(c0 | c1 | c2 | c3) <= 0x7F` to select `CodePoint8BitCharStream` at `1.41×` JMH throughput (`206.79 -> 290.89 ops/us`).
- **DGNF-Style Verified Consumption & Fused Deferred Alt Entry (`Parser.java:390–645`, `Java.stg:731–753`):** When an `LL1AltBlock` / `LL1OptionalBlock` / `LL1StarBlock` switch case has already matched `LA(1) == T`, generated code calls `_consume(state)` (`20 B` bytecode) / `CommonTokenStream.consumeNonEOF(t)` instead of re-probing `match(T)`, and fuses deferred context creation (`_enterOrSwapDeferredAlt`), shrinking `GroovyParser.java` by `−5.14%` LOC and `−5.47%` `.class` bytes.

**Two Major `flap` Bottlenecks Still Blocking a Step-Function Leap:**
1. **Gap C6-1 (The `285.64 MB/loop` Eager `CommonToken` Allocation Wall):** Look at the measured benchmark numbers in `doc/perf-reports/performance-verification-report-vs-6acfb28-20261210.md`:
   - Raw Groovy corpus source size (13,793 files): **`53.19 MiB`** (`6,135,519` tokens).
   - **Lexer-Only Serial Allocation (`1004a03`):** **`285.64 MB/loop`** (`5.37×` the raw source size!).
   - Why? Every single token—**including every `HIDDEN`-channel whitespace/comment token and every structural punctuation token (`;`, `,`, `(`, `)`, `{`, `}`) whose `getText()` is never called**—allocates a `48-byte` `CommonToken` heap object plus a `4-byte` `ArrayList<Token>` reference (`52 bytes/token` $\times 6.135\text{M} \approx 319\text{ MB}$, matching `285.64 MB` after skipped whitespace). Furthermore, `CodePointLexerRunner` writes `7` fields onto `Lexer` (`_type`, `_channel`, `_tokenStartCharIndex`, `_tokenStartLine`, `_tokenStartCharPositionInLine`, `_text`, `_token`), calls `CommonTokenFactory.create` to copy all `7` fields into a fresh `CommonToken`, appends it to `BufferedTokenStream.tokens`, and then the parser reads `token.getType()` right back out!
   - Replacing `ArrayList<Token>` inside `BufferedTokenStream` / `CommonTokenStream` with a **Dual-Mode Struct-of-Arrays (`TokenList` implementing `List<Token>`)** that packs `(type, channel, startIndex, stopIndex, line, charPositionInLine)` into two primitive `long`s per token (`16 B/token` vs. `52 B/token`, **−69.2% memory**) and **materializes `CommonToken` flyweights lazily only when `LT(k)`, `get(i)`, error reporting, or parse-tree terminal access actually asks for an object** (plus eliding unreferenced `HIDDEN` tokens when a stream opt-in or static token-access flag permits) directly captures `flap`'s `2×–4×` stream-fusion dividend while preserving 100% of ANTLR4's public `TokenStream` / `List<Token>` contract!
2. **Gap C6-2 (Redundant Pre-Switch `DefaultErrorStrategy.syncFast` Violating DGNF):** Before **every** multi-alt `LL1AltBlock` switch in generated parsers (thousands of call sites in `GroovyParser.java`), ANTLR4 currently emits `_syncLa(state)` (`Parser.java:536`), which invokes `DefaultErrorStrategy.syncFast` (`DefaultErrorStrategy.java:337–358`):
   ```java
   ATN atn = recognizer.getATN();
   ATNState s = atn.states.get(recognizer.getState());
   IntervalSet nextTokens = atn.nextTokens(s); // volatile read: s.nextTokenWithinRule!
   if (nextTokens.contains(la)) { ... }
   ```
   Under `flap`'s DGNF invariant, **every non-default `case T:` of the immediately following `switch (la)` IS already a member of `nextTokens(s)`**! Testing `nextTokens.contains(la)` via a `volatile` `ATNState` field read and `IntervalSet` lookup *before* entering the `switch` is 100% redundant on every valid token. Deferring `sync(state)` into the `default:` branch of `LL1AltBlock` eliminates millions of `atn.states.get` + `volatile` loads per Groovy corpus pass with zero change to error-recovery behavior!

---

### 2.7 Paper 7 — *An Empirical Comparison of General Context-Free Parsers* (Vo et al., arXiv:2606.08465, Jun 2026)

#### Essence of the Paper
Vo et al. implement seven CFG parsing algorithms (`CYK`, `Valiant`, `Earley` with Aycock–Horspool `NIH` split-automata + Leo right-recursion, `GLL`, `RNGLR`, `BRNGLR`, alongside `LL(1)` and `LR(1)` baselines) in a uniform zero-GC Rust harness across **22 grammars** (`11` structural synthetic + `11` real-world languages including `JSON`, `Lua`, `Pascal`, `ANSI C`, `Java`, `Verilog`, `CSS3`, `HTML`):
1. **Deterministic Floor vs. Generalized GSS Tax (§5.2–5.3, Figs. 5–6, Table 2):** Deterministic `LL(1)` and `LR(1)` sit at a constant **`0.016 MB` memory floor** (`LL(1)` outperforming `LR(1)` by `10–20%`) and run **`3×–7×` faster than the fastest generalized algorithm (`Earley` / `RNGLR`)**.
2. **Why Top-Down GSS (`GLL` / Full-Context ATN Simulation) Suffers Memory & Latency Spikes:** `GLL` incurs a `6.0×` median and **`139×` max latency penalty**, degrading `10.5×` on left-recursive grammars (`G_lr`, `ANSI C` 68 LR rules) and allocating **`2.3 MB` (`Pascal`, 66 nullable rules) to `12.5 MB` (`Java`, 222 nullable rules)** of GSS/configuration graph state per file! The culprits are:
   - **Nullable-chain explosion** creating transient GSS merge nodes and hash-set churn;
   - **Pointer-chasing object wrappers** in configuration tables and parse trees.

#### Fidelity & Gaps in Commit `1004a03`
Commit `1004a03` directly targeted Vo et al.'s top-down GSS and AST memory findings:
- **Seedless 0.75-LF Open-Addressed Primitives:** `ClearableLongObjectHashMap`, `OpenAddressedHashSet`, and `ContextIdentityMap` eliminate `HashMap.Node` allocations and HPPC `AtomicInteger.incrementAndGet()` per-instance seed contention.
- **Compact `SmallChildList` (`SmallChildList.java`, `ParserRuleContext.java`):** Specializes 1-child (`elem0` inline) and 2–4 child (`ParseTree[4]`) AST nodes without `ArrayList` wrapper + `Object[10]` backing array (`1.19×` JMH throughput, saving `72 B/node` on unary expression chains).

**Four Remaining Structural Memory & Latency Gaps Highlighted by Vo et al.:**
1. **Gap C7-1 (`~144 MB/loop` Eager `TerminalNodeImpl` Parse-Tree Leaf Wrapper Bloat):** In Full Parse (`Lexer + Parser + ParseTree`) on the Groovy corpus, allocation is **`1,244.52 MB/loop`** (`958.88 MB/loop` above `285.64 MB/loop` lexing) across `22,262,135` parse-tree nodes. Approximately `6.0M` of those nodes are `TerminalNodeImpl` wrappers (`24 B` each = **`~144 MB/loop`**) wrapping a `Token` reference and a `parent` pointer (`Parser.java:455, 1284`). In compiler front ends (`groovy-parser`'s `AstBuilder`, static analyzers, formatters), **85–95% of terminal leaves (`(`, `)`, `{`, `}`, `.`, `,`, `;`, keywords, operators) are never queried as `TerminalNode` objects**—visitors dispatch on `RuleContext` subclasses and read matched `Token` locals directly! Storing raw `Token` references directly in `ParserRuleContext`'s child slots and materializing `TerminalNodeImpl` lazily on `getChild(i)` (**Parse-Tree Leaf Deforestation**) eliminates `~95–115 MB/loop` of heap traffic.
2. **Gap C7-2 (`12 B/slot` vs. `4 B/slot` `ATNConfigSet.mergedConfigs` Footprint):** `ATNConfigSet` (`ATNConfigSet.java:53`) maps `long -> ATNConfig` via `ClearableLongObjectHashMap` (`long[] keys` = `8 B/slot` + `Object[] values` = `4 B/slot` = **`12 B/slot`** across two separate arrays / two L1 cache lines per probe). Yet the packed `(stateNumber, alt)` key (`ATNConfig.stateAndAlt`) and `SemanticContext` **already reside inside `ATNConfig` (`24 B`)**! A keyless open-addressed `ATNConfig[]` merge table uses **`4 B/slot` (`−66.7%` table memory, single cache-line probe)**.
3. **Gap C7-3 (`EpsilonClosure` & `ReachComputation` Stranded Outside `ThreadScratch`):** `ParserATNSimulator.ThreadScratch` (`ParserATNSimulator.java:258–315`) pools `ConflictDetector`, `ContextIdentityMap`, `BitSet`, and transient `ATNConfigSet`s per thread, **but leaves `EpsilonClosure` (with its 6 `TrackedLongHashSet` tables + worklist arrays) and `ReachComputation` inside per-instance `SimulatorScratch`** (`ParserATNSimulator.java:244–256`). Applications following the idiomatic pattern `new GroovyParser(tokens)` per compilation unit reallocate `SimulatorScratch` on every parser instance instead of reusing hot L1/L2 thread-local buffers!
4. **Gap C7-4 (Grammar-Blind `128 × 256` `ConcurrentContextInterner` & Missing `OpenAddressedHashSet` Dense Shrink):**
   - `ATN.java:444` allocates `new ConcurrentContextInterner()` with **128 `StampedLock` shards $\times$ 256 slots (`32,768` slots)** for *every* parser `ATN`, even tiny 15-state expression/JSON DSLs with zero nullable rules, while Vo et al. show GSS pressure scales sharply with `(states.size(), nullableRuleCount)`.
   - **Code vs. Documentation Discrepancy:** `doc/optimized-fork.md:233` claims `OpenAddressedHashSet` shrinks oversized tables (`> 1024` capacity) on dense `clear()`, matching `ClearableLongObjectHashMap.java:258`. **Inspection of `OpenAddressedHashSet.java:196–227` reveals zero shrink logic**: a single pathological LL spike permanently pins a multi-megabyte `Object[] keys` array in thread-local/instance memory!

---

### 2.8 Paper 8 — *Syntax Error Recovery in Parsing Expression Grammars* (Medeiros & Mascarenhas, ACM SAC 2018)

#### Essence of the Paper
Medeiros and Mascarenhas formalize labeled PEGs with per-label recovery rules $R(l)$, lookahead isolation (disabling recovery inside `!p` / `&p` negative/positive lookahead so speculative probes never fire spurious recovery), farthest-failure tracking, and **benchmarked ANTLR 4.6 and ANTLR 4.7 directly as their primary industrial baseline** on **180 syntactically invalid Lua 5.3 programs** plus the stress file `broke.lua` (`> 200` syntax errors):
1. **Empirical Indictment of ANTLR 4's `DefaultErrorStrategy` (§5, Table 2):**
   - On `broke.lua`, **ANTLR 4.7 crashed**, while ANTLR 4.6 took **`89 ms` vs. `14 ms` (`6.36×` slower)** than labeled PEG recovery.
   - Across the 180 broken Lua files, **ANTLR 4 reported MORE syntax errors than `luac`/PEG on `56 / 180` files (`31.1%`) due to spurious cascading errors** (`104` exact ties, only `20` fewer).
2. **Root Cause #1 — Anchor-Blind `singleTokenDeletion` Deleting Structural Keywords (§5, p. 7):** On `if then print("that") end` (missing condition expression between `if` and `then`), `DefaultErrorStrategy.recoverInline` calls `singleTokenDeletion`. Because `LA(2)` is `'print'`, and `'print' ∈ FIRST(exp)`, ANTLR 4 concludes `'then'` is an *"extraneous token"*, **deletes the structural keyword `'then'`**, parses `print("that")` as the `if`-condition, hits `'end'`, and emits a **second spurious cascade error** (`missing 'then' at 'end'`)!
3. **Root Cause #2 — Delimiter-Blind Panic-Mode `getErrorRecoverySet` & Unbalanced Skipping (§4.2, §5):**
   - Medeiros & Mascarenhas recover block statements via recursive delimiter-balanced `SkipToRCUR <- (!RCUR (LCUR SkipToRCUR / .))*` paired with a loop-stay lookahead guard `(!RCUR [Stmt]^stmtb)*` so inner statement errors never jump across nested `{ ... }` blocks or accidentally pop the enclosing block closer `}`!
   - By contrast, ANTLR 4's `DefaultErrorStrategy.getErrorRecoverySet` unions `FOLLOW` sets across **the entire active `RuleContext` call stack up to the root**, and `consumeUntil` scans linearly without tracking nested `{ ... }` / `( ... )` / `[ ... ]` balance—frequently over-consuming past the current block or popping an outer delimiter prematurely.

#### Fidelity & Gaps in Commit `1004a03`
Commit `1004a03` focused strictly on accelerating the **CPU and allocation mechanics** of `DefaultErrorStrategy` (`DefaultErrorStrategy.java:200–274, 337–358, 796–893`, `ParserDiagnostics.java`) so that 100% of existing ANTLR4 error-message golden tests remain bit-identical:
- Replaced `IntervalSet` union allocations in panic-mode recovery with reusable `long[] reusableFollowBits` (`<= 4096` token types), `isInErrorRecoverySet`, `consumeUntilErrorRecoveryBits`, `recoverLoopBackFast`, and zero-allocation `ParserDiagnostics.isExpectedToken` (`+13.24%` throughput and `−17.32%` allocation on invalid Groovy inputs). *(Note: Javadoc/report wording calling `reusableFollowBits` "stack-allocated" should be corrected to "instance-retained heap `long[]`"—HotSpot C2 does not scalar-replace escaping instance fields.)*

**Two Major Remaining Opportunities:**
1. **Gap C8-1 (`syncFast` Still Paying `volatile` + `IntervalSet` Overhead on Every Valid Token):** Even inside `DefaultErrorStrategy`, `syncFast` (`DefaultErrorStrategy.java:343–346`) still loads `atn.states.get(state)` and calls `atn.nextTokens(s)` (reading `volatile s.nextTokenWithinRule`) instead of testing a precomputed immutable bitset row in `ATNStaticSummary`.
2. **Gap C8-2 (Addressing the 31.1% Spurious Cascade Pathology Without Breaking Golden Tests):** While `DefaultErrorStrategy`'s exact recovery behavior must stay 100% unchanged by default for backward compatibility, shipping an opt-in **`public class ResilientErrorStrategy extends DefaultErrorStrategy`** incorporates all four of Medeiros & Mascarenhas's structural recovery principles (anchor-protected `singleTokenDeletion`, delimiter-scoped balanced `consumeUntil`, loop-stay closer protection, and rule-condensed expected-set messages), eliminating the `if then ... end` cascade class for IDE/compiler consumers such as `groovy-parser` and language servers!

---

## 3. Whole-System Architectural Cohesion & Hygiene Audit of Commit `1004a03`

Beyond individual paper comparisons, auditing the 55 files modified in `1004a03` alongside the `opt` fork reveals **six cross-cutting architectural seams** where incremental point optimizations accrued structural duplication or subtle edge-case asymmetries:

### 3.1 Seam 1 — Four Disconnected Static ATN Analyzers & Three Incompatible Bitset Encodings
Currently, static token/closure properties of an `ATN` are computed by **four separate subsystems that share zero intermediate facts**:
1. `StaticLL1Analyzer` (`runtime/atn/StaticLL1Analyzer.java`) — computes `Nullable`, `First`, `Follow`, and `ll1Dense` using raw `long[]` bitsets where token $t \in [1..V]$ maps to bit $t$ and `EOF` (`-1`) maps to bit `maxTokenType + 1`.
2. `LL1Analyzer` via `ATN.nextTokens(ATNState)` (`runtime/atn/LL1Analyzer.java`, `ATN.java:260–295`) — lazily computes per-state lookahead sets for `DefaultErrorStrategy.sync` / `getErrorRecoverySet` on demand behind `volatile ATNState.nextTokenWithinRule`, returning `IntervalSet`s whose `fastBits` shifts tokens by **`+2` (`token - (-2)`)** and caps fast lookup at token type **`511`** (`IntervalSet.java`).
3. `ATN.PureEpsilonClosure` (`ATN.java:297–430`) — lazily runs a separate intra-rule DFS per `ATNState` into `pureClosuresNoPred` / `pureClosuresPred`.
4. `org.antlr.v4.analysis.AnalysisPipeline` (`tool/src/org/antlr/v4/analysis/`) — runs `LL1Analyzer` at codegen time to classify `LL1AltBlock` / `LL1StarBlock` decisions without exporting its static summary bits to runtime.
5. Meanwhile, `DefaultErrorStrategy.reusableFollowBits` (`DefaultErrorStrategy.java:101–110`) introduces a **third** `long[]` bitset encoding capped at `MAX_FAST_RECOVERY_TOKEN_TYPE = 4096` (`bit 0..4096`, ignoring `EOF`/`EPSILON`)!

Unifying all runtime static facts into **one immutable, deserialization-time `ATNStaticSummary`** eliminates duplicate graph traversals, eliminates `volatile nextTokenWithinRule` reads on `sync`, removes the `511` / `4096` token-type ceilings, and feeds `ll1Dense`, `precedenceLL1`, CoStar inter-rule SLL stable returns, and Medeiros anchor/delimiter classification from a single source of truth.

### 3.2 Seam 2 — `Parser` Fast-Path Hook Surface (`36` `_`-Prefixed Methods) & Direct `_errHandler` Reassignment Asymmetry
- `Parser.java` now exposes **36 package/protected `_`-prefixed codegen hooks** (`_consume`, `_consumeMatchedNonEOF`, `_enterDeferred`, `_enterDeferredAlt`, `_enterDeferredSyncAlt`, `_enterOrSwapDeferredAlt`, `_enterOrSwapDeferredSyncAlt`, `_exitRuleFast`, `_sync`, `_syncLa`, `_inMask`, etc.), with `lastConsumed = null` manually duplicated across **9 separate methods** (`reset`, `setInputStream`, `enterRule`, `_enterRuleFast`, `_enterDeferred`, `_enterDeferredAlt`, `_enterDeferredSyncAlt`, `_enterOrSwapDeferredAlt`, `_enterOrSwapDeferredSyncAlt`).
- **Subtle Protected-Field Reassignment Bug:** `Parser._errHandler` is a **`protected`** field in ANTLR 4 (`Parser.java:155`), meaning user subclasses can reassign `this._errHandler = customStrategy;` directly without calling `setErrorHandler(...)`. Look at the asymmetry in `Parser.java`:
  - `_tryFastSync` (`line 510`), `_syncSlow` (`line 524`), and `_syncLaSlow` (`line 540`) carefully guard against direct field mutation via `DefaultErrorStrategy fast = fastErrorHandler; if (fast == _errHandler ...)`.
  - **However**, `_consumeMatchedNonEOF` (`Parser.java:451`) checks `if (cts == _input && fastConsumeEnabled && !errorRecoveryMode)` and `consume(Token)` (`Parser.java:1283`) checks `if (_buildParseTrees && !reportMatchRequired && !errorRecoveryMode && _parseListeners == null)` **without checking `fastErrorHandler == _errHandler`**! If a user subclass assigns `_errHandler = customHandler` directly, `fastConsumeEnabled` stays `true` and `reportMatchRequired` stays `false`, silently skipping `_errHandler.reportMatch(this)`! Adding `fastErrorHandler == _errHandler` (a register-cached reference comparison) closes this loophole completely.

### 3.3 Seam 3 — Five Parallel Open-Addressed Hash Tables & Three Concrete Table Hygiene Defects
The `runtime/atn` package maintains five separate open-addressed hash implementations (`ClearableLongObjectHashMap`, `OpenAddressedHashSet`, `ContextIdentityMap`, `EpsilonClosure.TrackedLongHashSet`, and `ClearableIntObjectHashMap`):
1. **`TrackedLongHashSet.insertAndRehash` Missing Full-Table OOM Guard (`EpsilonClosure.java:130–134`):**
   ```java
   if (oldCap >= MAX_CAPACITY) {
       oldKeys[slot] = key;
       assigned++;
       return;
   }
   ```
   Unlike `ClearableLongObjectHashMap` (`lines 150–152`) and `OpenAddressedHashSet` (`lines 124–126`), `TrackedLongHashSet` omits `if (assigned + 1 >= oldCap) throw new OutOfMemoryError(...)`. Reaching `assigned == oldCap` eliminates the final `0L` empty sentinel required to terminate linear-probe `while ((existing = k[slot]) != 0L)` loops!
2. **`OpenAddressedHashSet.clear()` Missing Dense-Shrink Guard (`OpenAddressedHashSet.java:216–227`):** Contradicts `doc/optimized-fork.md:233` and retains unbounded peak `Object[]` capacity forever after a single large LL config set.
3. **`ClearableIntObjectHashMap` Still Extends Shaded HPPC `IntObjectHashMap` (`ClearableIntObjectHashMap.java:21`):** Still invokes `Containers.randomHashSeed()` (`AtomicInteger.incrementAndGet()`) on construction (`ATN.ll1Overflow`, `DFAState.HashEdgeMap`), leaving an avoidable shaded-HPPC inheritance dependency where a tiny self-contained seedless `IntObjectTable` suffices.

### 3.4 Seam 4 — Template Branching Complexity in `Java.stg`
`CodeBlockForOuterMostAlt` (`tool/resources/org/antlr/v4/tool/templates/codegen/Java/Java.stg:731–753`) packs a deeply nested 22-line `<if(...)><elseif(...)>` cascade encoding 9 outer-alt entry permutations inside StringTemplate markup. Computing a single explicit `OuterAltEntryKind` enum on `CodeBlockForOuterMostAlt` inside `OutputModelController` restores clean Model-View separation and simplifies non-Java target opt-in adoption.

---

## 4. Unified Target Architecture: The Cohesive 6-Layer Post-ALL(*) Engine

Rather than treating the 8 papers as 8 isolated patches, their deepest ideas naturally compose into **one orthogonal, 6-layer parsing architecture** governed by a single principle:

> **Shift every grammar-invariant computation to immutable static summaries (Vermillion + CoStar §3.5 + CoStar++), defer every object materialization (`CommonToken`, `TerminalNodeImpl`, `_localctx`) until proven observable (`flap` + Vo et al.), isolate speculative lookahead from side effects and duplicate work (CoStar++ + Medeiros), and provide $O(1)$-fork multi-stack introspection over the exact same ATN (MSLL).**

```mermaid
flowchart TD
    G4["Grammar (.g4) / Serialized ATN"] --> L1

    subgraph L1["Layer 1: Unified Static Grammar & ATN Intelligence (Vermillion + CoStar + CoStar++)"]
        SUM["ATNStaticSummary (Single Monotone Fixed-Point Pass)<br/>- Canonical Bitsets: EPSILON(0), 1..maxTok, EOF(maxTok+1)<br/>- Eager ll1Dense (1..254) + Negative NO_VIABLE_ALT (0xFF) + Static precedenceLL1<br/>- Inter-Rule SLL StableReturnSummary (EMPTY_LOCAL caller closures)<br/>- Per-State Reachable Token Bitsets (zero-volatile sync) & Structural Anchor/Delimiter Masks<br/>- Tool: Raw-Java _localctx/_ctx Detector + Sempred Purity & Post-Action Diagnostics"]
    end

    L1 --> L2
    L1 --> L3
    L1 --> L4
    L1 --> L6

    subgraph L2["Layer 2: Fused Lexer & Dual-Mode SoA Token Pipeline (flap + Verbatim++ + Vo et al.)"]
        LEX["CodePointLexerRunner + ASCII Self-Loop Fast Scan<br/>+ Verbatim++ 64-Slot Dead-Horizon Guard (O(n) worst-case rollback)<br/>-> Direct TokenSink Emission into Dual-Mode SoA TokenList (16 B/tok vs 52 B/tok)<br/>+ Optional HIDDEN-Channel Elision + Lazy Flyweight CommonToken Materialization"]
    end

    L2 --> L3
    L2 --> L6

    subgraph L3["Layer 3: HotSpot C2 Parser Micro-Kernel & DGNF Codegen (flap + OOPSLA 2014)"]
        PAR["Generated Parser & C2-Inlined Micro-Kernel (<= 28 B hot helpers)<br/>- DGNF _laDeferSync: Zero syncFast on valid LL1AltBlock switch paths (sync in default:)<br/>- Verified _consume(state) + fastErrorHandler == _errHandler Symmetry<br/>- OutputModelController OuterAltEntryKind + Consolidated Root Hygiene"]
    end

    L3 --> L4
    L3 --> L5
    L3 --> L6

    subgraph L4["Layer 4: Two-Tier Semantics-Aware ALL(*) Engine (OOPSLA 2014 + CoStar + CoStar++ + Vo et al.)"]
        ATNE["ParserATNSimulator + Full ThreadScratch (incl. EpsilonClosure & ReachComputation)<br/>- Tier 0: Eager ll1Dense (w/ 0xFF Reject) + Static precedenceLL1<br/>- Tier 1 (SLL): Cursorless execDFASllWarm + CoStar Inter-Rule StableReturnSummary<br/>  + Parser PredOutcomeNode Tree for Pure Context-Free Sempreds<br/>- Tier 2 (LL): Transient Full-Context LL + Cross-Stage PurePredicateMemo<br/>- Safety & Memory: CoStar Active-Spine Bitmask Cycle Guard + 4 B/slot Keyless ATNConfig[] Merge<br/>  + Grammar-Adaptive ConcurrentContextInterner (4..128 Shards)"]
    end

    subgraph L5["Layer 5: Parse-Tree Leaf Deforestation (Vo et al.)"]
        AST["ParserRuleContext + LazyTerminalChildList<br/>- Stores Raw Token / Packed Token Index Inline in SmallChildList / Object[]<br/>- Lazily Materializes & Caches TerminalNodeImpl Only on Leaf Inspection"]
    end

    subgraph L6["Layer 6: Cascade-Suppressing Recovery & Interactive Tooling (Medeiros & Mascarenhas + MSLL)"]
        REC["DefaultErrorStrategy (100% Bit-Identical Default, Zero-Volatile Bitset syncFast)<br/>+ Opt-In ResilientErrorStrategy (Anchor-Protected Deletion, Balanced Delimiter Skip, Loop-Stay Guard)<br/>+ Arena-Backed MSLLParserInterpreter (O(1) Stack Fork, Precedence LR, ConflictDeathTrace, PureSemanticSpec)"]
    end
```

### 4.1 Six Formal Cross-Layer Invariants
1. **`INV-1` (Canonical Token Bit Encoding):** Across `ATNStaticSummary`, `StaticLL1Analyzer`, `DefaultErrorStrategy`, and `ResilientErrorStrategy`, every bitset uses `wordCount = (maxTokenType + 2 + 63) >>> 6` with **`BIT_EPSILON = 0`**, **token $t \in [1..\text{maxTokenType}]$ at bit $t$**, and **`BIT_EOF = maxTokenType + 1`**. No `+2` shifting, no `511` or `4096` artificial cutoffs, and zero `IntervalSet` object allocations on hot lookup paths.
2. **`INV-2` (Bi-Directional Static LL(1) Certificate Soundness — Vermillion):** For every decision $d$ without unanalyzable predicates, `ll1Dense[d * stride + bit]` encodes `1..254` for a proven unique alternative, `0xFF` (`255`) for a proven `NoViableAltException` (`Reject` certificate when `BIT_EPSILON` is unreachable or outer `FOLLOW` also excludes `la`), and `0` exclusively when $|A(d, la)| > 1$ or $d$ requires semantic/context disambiguation.
3. **`INV-3` (Fuel-Free Active-Spine Termination — CoStar):** During any epsilon-closure step (`EpsilonClosure` or `ParserInterpreter`), no rule $r$ may be pushed onto the active unconsumed call spine if $r$ is already open since the last terminal transition unless precedence strictly decreases ($pr_{next} > pr_{curr}$ bounded by `maxPrecedence`). Termination holds unconditionally on **all** deserialized or constructed ATNs in finite steps without heuristic hop counters.
4. **`INV-4` (Speculative Purity & Single-Evaluation Memoization — CoStar++):** Context-dependent predicates are detected across both `$`-attributes and raw Java `_localctx`/`_ctx`/`getContext()` tokens; pure predicates evaluated at `(inputIndex, evalContext)` during SLL are memoized in `PurePredicateMemo` and never re-invoked at the same `(inputIndex, evalContext)` during LL failover.
5. **`INV-5` (Observational Equivalence Under Deforestation — `flap` & Vo et al.):** Neither SoA `TokenList` packing nor `LazyTerminalChildList` leaf deforestation alters any observable `Token` or `TerminalNode` identity, mutability (`WritableToken`), parent pointer, or listener callback order: once materialized at index $i$, the exact same object instance is retained and returned on all subsequent reads (`get(i) == get(i)`).
6. **`INV-6` (100% Default Behavioral & Binary Compatibility):** Every `public` and `protected` signature in `org.antlr.v4.runtime.**` remains untouched; zero HPPC types appear in `public` or `protected` APIs; all new codegen hooks are gated behind `Target` opt-in methods (defaulting to `false`, enabled in `JavaTarget`); and `DefaultErrorStrategy` preserves 100% bit-identical recovery diagnostics while advanced cascade suppression ships via opt-in `ResilientErrorStrategy`.

---

## 5. Implementation-Ready Engineering Blueprints (`BP-1` Through `BP-9`)

Each blueprint below specifies exact target classes, memory layouts under 64-bit HotSpot CompressedOops (`12 B` header, `4 B` oops, `8 B` alignment), HotSpot C2 bytecode inlining budgets (`MaxInlineSize = 35 B`, `FreqInlineSize = 325 B`), Java Memory Model (JMM) publication invariants, and concrete Java 8 code designs.

---

### `BP-1`: Unified `ATNStaticSummary`, Eager LL(1) + Precedence Seeding & Negative `NO_VIABLE_ALT` Certificates
*Grounded in: Lasser PhD Ch. 2 (Vermillion), CoStar §3.5, Medeiros & Mascarenhas §5*

#### Target Files
- **New:** `runtime/Java/src/org/antlr/v4/runtime/atn/ATNStaticSummary.java` (package-private immutable summary published once on `ATN.staticSummary`)
- **Modify:** `StaticLL1Analyzer.java`, `ATN.java`, `ATNDeserializer.java`, `ParserATNSimulator.java`, `DefaultErrorStrategy.java`

#### Design & Memory Layout
1. **Single Fixed-Point Build & Safe JMM Publication:**
   - Replace the disconnected `StaticLL1Analyzer` + lazy `ATN.nextTokens(ATNState)` + `DefaultErrorStrategy` ad-hoc bitsets with `ATNStaticSummary.build(ATN atn)`, invoked eagerly **at the tail of `ATNDeserializer.deserialize(char[])` for `ATNType.PARSER`** (and lazily via a single volatile read/CAS fallback `atn.getOrBuildStaticSummary()` for programmatically constructed ATNs in unit tests before the first `adaptivePredict` call, **never after** a cold miss).
   - Because `static final ATN _ATN = new ATNDeserializer().deserialize(_serializedATN.toCharArray());` runs inside `<clinit>`, the JVM class-initialization lock provides **zero-barrier `final`-equivalent JMM safe publication** across all parser threads!
2. **Flat Cache-Contiguous Bitset Matrices (`INV-1`):**
   - `final int wordStride = (maxTokenType + 2 + 63) >>> 6;` (`3` `long`s = `24 B` per row for Groovy's ~145 tokens).
   - `final long[] stateNextBits;` (`states.size() * wordStride` `long`s: exact intra-rule `nextTokens(s)` including `BIT_EPSILON` at bit `0` and `BIT_EOF` at `maxTokenType + 1`).
   - `final long[] ruleFirstBits;` (`ruleCount * wordStride` `long`s) and `final long[] ruleFollowBits;` (`ruleCount * wordStride` `long`s).
   - For Groovy (`~1,700` parser states, `wordStride = 3`), `stateNextBits` occupies **`40.8 KiB`**—fitting comfortably in L2 cache and eliminating **100%** of lazy `LL1Analyzer` walks, `IntervalSet` allocations, and `volatile s.nextTokenWithinRule` barriers!
3. **Bi-Directional `ll1Dense` Encoding (`INV-2`):**
   - Update `ATN.MAX_LL1_DENSE_ALT = 0xFE` (`254`, aligning code with `doc/optimized-fork.md:193`; alternatives $\ge 255$ already spill cleanly to `ll1Overflow`).
   - Define `static final int LL1_NO_VIABLE_ALT = 0xFF;` (`255`).
   - For any predicate-free, action-free decision $d$ where `BIT_EPSILON` is **not** reachable across any alternative (non-nullable decision) and column `bit` has `0` viable alternatives, write `(byte) LL1_NO_VIABLE_ALT` into `ll1Dense[d * ll1Stride + bit]`.
   - In `ParserATNSimulator.adaptivePredict` / `tryFastLl1`:
     ```java
     int alt = ll1[decision * stride + col] & 0xFF;
     if (alt != 0) {
         if (alt == ATN.LL1_NO_VIABLE_ALT) {
             throw noViableAltFast(input, outerContext, decision); // outlined cold throw (keeps hot body <= 32 B!)
         }
         return alt;
     }
     ```
4. **Static `precedenceLL1` Pre-Seeding:**
   - For each precedence `StarLoopEntryState` $d$ in rule $r$, `ATNStaticSummary` scans all `PrecedencePredicateTransition` thresholds appearing in rule $r$'s alternatives to determine `maxPrec` (typically `1..20`). For each $p \in [0..\text{maxPrec}]$, it evaluates static `First`/`Follow` with `{prec >= p}` resolved statically and populates `atn.precedenceLL1[d][p]` ahead of time—eliminating cold precedence misses on expression loops.
5. **Zero-Volatile `DefaultErrorStrategy.syncFast` (`<= 28 B` Hot Check):**
   ```java
   int syncFast(Parser recognizer) throws RecognitionException {
       int la = recognizer._input.LA(1);
       if (errorRecoveryMode) return la;
       ATNStaticSummary sum = recognizer.getATN().staticSummary;
       int state = recognizer.getState();
       if (sum != null && sum.stateAcceptsOrNullable(state, la)) {
           if (sum.stateAcceptsToken(state, la)) {
               if (nextTokensContext != null) {
                   nextTokensContext = null;
                   nextTokensState = ATNState.INVALID_STATE_NUMBER;
               }
           } else if (nextTokensContext == null) {
               nextTokensContext = recognizer.getContext();
               nextTokensState = state;
           }
           return la;
       }
       return syncFastFallback(recognizer, la);
   }
   ```

---

### `BP-2`: Inter-Rule SLL `StableReturnSummary` & Fuel-Free Active-Spine Cycle Guard
*Grounded in: CoStar (PLDI 2021) §3.5 & §4.1–4.3, Lasser PhD Ch. 3*

#### Target Files
- **Modify:** `ATNStaticSummary.java` (new from `BP-1`), `EpsilonClosure.java`, `ParserInterpreter.java`

#### Design
1. **Inter-Rule SLL `StableReturnSummary` (`EMPTY_LOCAL` Caller Continuation Precomputation):**
   - In SLL mode (`useContext == false`), whenever epsilon closure reaches `RuleStopState` of rule $r$ carrying `EmptyPredictionContext.LOCAL_CONTEXT` (`#`), `EpsilonClosure.closeRuleStop` (`EpsilonClosure.java:1058–1084`) currently iterates over every incoming caller `RuleTransition` of $r$, closes `returnState`, and recursively climbs enclosing `RuleStopState`s.
   - Because `EmptyPredictionContext.LOCAL_CONTEXT` carries **zero call-site state** and SLL ignores context-dependent predicates, the transitive set of non-stop terminal-bearing `ATNState`s (and any guarded/precedence stop edges) reachable after exiting `RuleStopState(r)` under `LOCAL_CONTEXT` (`collectPredicates == false`) is **100% grammar-invariant**!
   - During `ATNStaticSummary.build(atn)`, compute `final int[][] sllEmptyReturnStates` (and `boolean[] sllEmptyReturnReachesEof` when a start/root rule stop is reachable):
     1. Seed each rule $r$ with the intra-rule `PureEpsilonClosure(callSite.returnState)` across all `RuleTransition`s targeting $r$.
     2. Compute transitive closure over the caller-return graph $r \to r_{caller}$ whenever `returnState` can epsilon-reach `RuleStopState(r_caller)` without predicates (using Tarjan SCC condensation so mutually recursive rules converge in $O(|V| + |E|)$).
     3. Deduplicate into a compact `int[]` of leaf `ATNState.stateNumber`s per rule $r$.
   - At runtime in `EpsilonClosure.closeRuleStop`, when `context == EmptyPredictionContext.LOCAL_CONTEXT && !collectPredicates && summary.isPureSllReturn(r)`:
     - Loop directly over `int[] targets = summary.sllEmptyReturnStates[r]`, adding `(atn.states.get(targets[i]), alt, LOCAL_CONTEXT, outerDepth + 1)` straight to `configs` in one flat array scan—**zero recursive `RuleStopState` climbing, zero `PredictionContext` operations**!
2. **Fuel-Free Active-Spine Left-Recursion Guard (`INV-3`):**
   - Add a zero-allocation bitmask of currently open, unconsumed nonterminals on the active recursive closure spine inside `EpsilonClosure`:
     - `private long activeSpineLow;` (covers rules `0..63` in a single CPU register!)
     - `private long[] activeSpineHigh;` (lazily allocated only if `atn.ruleToStartState.length > 64`, e.g., `3` `long`s for Groovy's ~125 rules).
   - Before traversing `RuleTransition` into `targetRule = ruleTransition.ruleIndex` on a non-tail push (`depth >= 0 && !tailCall`):
     - Test bit `targetRule` in `activeSpine`. If **already set** (meaning $A \Rightarrow^*_{\epsilon} A\beta$ without consuming any token, and not a decreasing precedence step), **prune the edge immediately** (CoStar Lemma 5.10 proves dropping nullable self-cycles preserves 100% of shortest parse derivations while guaranteeing strict decrease of `stackScore`).
     - Otherwise set bit `targetRule`, recurse into `walkRulePushImmediate`, and clear bit `targetRule` on return!
   - For the BFS fallback queue (`workList` when `collectPredicates == false` and deep configurations queue up), retain a monotonically non-resetting `epsGeneration` counter across non-tail rule pushes (`curEpsDepth = epsHops + 1` instead of `curEpsDepth = 0` at `EpsilonClosure.java:858`) so `addIntraRuleBusy` engages uniformly at `>= 64` cross-rule hops as well.
   - Apply the exact same `long activeSpineLow` / `long[] activeSpineHigh` bitmask in `ParserInterpreter.parseFast` (`ParserInterpreter.java:337`, clearing the spine on `MatchATNState` token consumption), closing infinite-loop susceptibility on cyclic deserialized ATNs.

---

### `BP-3`: CoStar++ Semantic Soundness Suite (`isCtxDependent` Fix, Purity Analysis, `PurePredicateMemo`, Parser `PredOutcomeNode`, & `PureSemanticSpec<V>`)
*Grounded in: CoStar++ (NFM 2023) §3–5, Lasser PhD Ch. 4*

#### Target Files
- **Modify (`tool`):** `tool/src/org/antlr/v4/semantics/UseDefAnalyzer.java`, `tool/src/org/antlr/v4/automata/ParserATNFactory.java`, `tool/src/org/antlr/v4/tool/ErrorType.java`
- **New (`tool`):** `tool/src/org/antlr/v4/semantics/PredicatePurityAnalyzer.java`
- **New (`runtime`):** `runtime/Java/src/org/antlr/v4/runtime/atn/PredOutcomeNode.java`, `runtime/Java/src/org/antlr/v4/runtime/tree/PureSemanticSpec.java`
- **Modify (`runtime`):** `ParserATNSimulator.java`, `DFAState.java`, `SemanticContext.java`

#### Design
1. **Fix `Bug C3-1` (Raw-Java Context Dependency Detection in `UseDefAnalyzer`):**
   - Enhance `UseDefAnalyzer.actionIsContextDependent(ActionAST)` (`UseDefAnalyzer.java:43–66`) with a lexical identifier scan (skipping string/char literals and comments) over `actionAST.getText()` for target-context identifiers (`_localctx`, `_ctx`, `getContext`, `getRuleContext`).
   - Result: Any predicate referencing `_localctx` in raw Java is accurately serialized with `isCtxDependent = true`, eliminating `NullPointerException` in `SemanticContext.Predicate.eval` (`SemanticContext.java:95`) while keeping `tryFastSll` suppression 100% sound.
2. **Compile-Time Diagnostic for Post-Action & $k \ge 2$ Ignored Predicates (`Gap C3-2`):**
   - Add `ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION` (non-breaking `WARNING` severity so existing builds never fail unexpectedly) in `tool` static analysis whenever a `PredicateTransition` in a multi-alt decision is separated from the decision `BlockStartState` by an `ActionTransition` or terminal transition without its own enclosing decision block—alerting grammar authors to the exact CoStar++ §4/§5 completeness boundary.
3. **Cross-Stage `PurePredicateMemo` (`SLL -> LL` Single-Evaluation Guarantee, `INV-4`):**
   - Add a lightweight per-thread linear-probing memo table `PurePredicateMemo` inside `ParserATNSimulator.ThreadScratch` (`long[] keys` packing `(ruleIndex << 20) | (predIndex & 0xFFFFF)` mixed with `System.identityHashCode(evalCtx)`, `byte[] outcomes` encoding `0 = empty, 1 = false, 2 = true`, cleared in $O(1)$ via `trackedCount` at the end of `adaptivePredictSlow`).
   - During a single `adaptivePredict` invocation at `startIndex`, if SLL evaluates `sempred(evalCtx, ruleIndex, predIndex)` and then fails over to `execTransientFullContextLL` at the **same `startIndex` and `evalCtx`** (including `evalCtx == null` for `isCtxDependent == false`), `SemanticContext.Predicate.evalMemoized` returns the cached boolean without invoking user code a second time!
4. **Parser-Side `PredOutcomeNode` Decision Tree on `DFAState`:**
   - Currently, if a parser `DFAState D` has `D.predicates != null` (`PredPrediction[]`), `execDFASllWarm` bails out and `execDFA` re-evaluates `SemanticContext` over `PredPrediction[]` without caching the post-predicate target `alt`!
   - Mirror `LexerPredEdgeTable` on the parser side with an immutable, lock-free COW binary decision tree `PredOutcomeNode` attached to `DFAState.predDecisionTree` **exclusively when all predicates in `D.predicates` have `isCtxDependent == false`**:
     - Internal node (`24 B`): `(int ruleIndex, int predIndex, PredOutcomeNode onTrue, PredOutcomeNode onFalse)`.
     - Leaf node (`16 B`): `(int predictedAlt)` (`0` if ambiguous $\to$ triggers LL failover).
     - Eliminates `PredPrediction[]` iteration and redundant `AND`/`OR` tree traversal on warm context-free predicated parser decisions (e.g., language-version feature flags `{isGroovy4()}?`, `{allowTrait()}?`).
5. **Opt-In CoStar++ Verified Semantic Evaluation API (`PureSemanticSpec<V>`):**
   - Introduce a clean, 100% JDK-standard functional interface family in `org.antlr.v4.runtime.tree.PureSemanticSpec<V>`:
     ```java
     public interface PureSemanticSpec<V> {
         V onTerminal(Token token);
         boolean validateAlt(int ruleIndex, int altNumber, List<V> rhsValues, List<Token> matchedTokens);
         V reduceAlt(int ruleIndex, int altNumber, List<V> rhsValues, List<Token> matchedTokens);
     }
     ```
   - Supported natively by `MSLLParserInterpreter` (see `BP-9`) and `ParserInterpreter.parseAndEvaluate(int startRuleIndex, PureSemanticSpec<V> spec)`: speculative branches evaluate `validateAlt` and `reduceAlt` purely on functional value tuples without mutating parser fields—giving ANTLR4 a genuine CoStar++-faithful verified data-dependent parsing mode!

---

### `BP-4`: `flap`-Inspired Dual-Mode Struct-of-Arrays (`TokenList`) Pipeline, Hidden-Channel Elision & Verbatim++ Dead-Horizon Lexer Guard
*Grounded in: `flap` (PLDI 2023) §2.2 & §4, Lasser PhD §4.7 (Verbatim++), Vo et al. (2026)*

#### Target Files
- **New:** `runtime/Java/src/org/antlr/v4/runtime/PackedTokenList.java` (package-private `AbstractList<Token>` + `RandomAccess`)
- **Modify:** `BufferedTokenStream.java`, `CommonTokenStream.java`, `Lexer.java`, `CodePointLexerRunner.java`

#### Design & Exact Byte Budget
1. **Eliminating the `285.64 MB/loop` Eager `CommonToken` Wall (`PackedTokenList` SoA Storage):**
   - In `BufferedTokenStream`, `protected List<Token> tokens` is typed against the JDK **`java.util.List<Token>` interface** (honoring the project rule: APIs face standard JDK interfaces, internal storage uses zero-overhead primitives!).
   - When `tokenSource` is a standard `Lexer` using default `CommonTokenFactory.DEFAULT` (`tokenSource.getTokenFactory() == CommonTokenFactory.DEFAULT` and `Lexer.emit()` / `Lexer.nextToken()` are not overridden by custom token subclasses—checked once via `isStandardCommonLexer`), `BufferedTokenStream.tokens` is initialized to **`PackedTokenList`** instead of `ArrayList<Token>`.
   - **Chunked 16-Byte Primitive Layout per Token (`metaA`, `metaB` in 4,096-token pages = `32 KiB` per array, zero giant-array rehash copying):**
     - `long metaA`: `[bits 63..32: startIndex (int)] [bits 31..16: type + 1 (uint16)] [bits 15..0: channel (uint16)]`
     - `long metaB`: `[bits 63..32: stopIndex (int)] [bits 31..12: line (20-bit unsigned, up to 1,048,575)] [bits 11..0: charPosInLine (12-bit unsigned, up to 4,095)]`
     - Rare overflow side-table (only when `line >= 1,048,575`, `charPos >= 4,095`, `type > 65,533`, or custom `_text != null`): sparse index $\to$ pre-materialized `CommonToken` in `Token[][] materializedPages`.
   - **Direct `CodePointLexerRunner -> PackedTokenList` Sink Fusion:**
     - During `BufferedTokenStream.fetch(n)` / `fill()`, `CodePointLexerRunner.scanBatch(PackedTokenList sink, int maxCount)` writes `(metaA, metaB)` directly into the active page **without writing 7 fields to `Lexer` and without allocating a `48 B` `CommonToken`!**
   - **Zero-Object `LA(k)` and `consumeNonEOF`:**
     - `CommonTokenStream.LA(1)` reads `sink.typeAt(p)` directly from `metaA` (`(int) ((metaA >>> 16) & 0xFFFFL) - 1`)—**zero pointer dereference to a `CommonToken`, 4 tokens per 64-byte L1 cache line!**
     - When generated parser code needs only `LA(1)` and consumes terminals without capturing a local `Token` variable (`Token x = match(...)` vs. unlabelled `';'` / `'('` / `')'`) **and** `LazyTerminalChildList` (`BP-6`) stores the integer token stream index `int tokenIndex`, **uninspected tokens NEVER allocate a `CommonToken` object for the entire lifetime of the parse!**
   - **100% Observable `List<Token>` & `WritableToken` Fidelity (`INV-5`):**
     - Whenever user code, a rule label (`id=IDENTIFIER`), a listener, an error handler, or `tokens.get(i)` requests a `Token` reference at index `i`, `PackedTokenList.get(i)` checks `materializedPages[page][offset]`; if `null`, it allocates the exact `CommonToken(sourcePair, type, channel, start, stop)` with `(line, charPos, index)` populated, stores it in `materializedPages[page][offset]`, and returns it. Any subsequent `get(i)` or `WritableToken.setText(...)` mutation operates on that exact cached `CommonToken` instance!
2. **Optional `HIDDEN`-Channel Elision (`CommonTokenStream.setDiscardOffChannelTokens(boolean)`):**
   - Add an explicit opt-in setter `CommonTokenStream.setDiscardOffChannelTokens(boolean discard)` (default `false` so `getHiddenTokensToLeft/Right` stays 100% intact for formatters/Groovydoc; when `true` for pure AST compilers/validators, `CodePointLexerRunner` drops off-channel tokens in-register just like `skip()`, matching `flap`'s Law $F_2$).
3. **Verbatim++ 64-Entry Dead-Horizon Guard Against $O(n^2)$ Maximal-Munch Rollback (`Gap C4-4`):**
   - Add two 64-element primitive arrays on `CodePointLexerRunner` (`int[] deadHorizonKey = new int[64]`, `int[] deadHorizonLimit = new int[64]`, `512 B` total):
   - Whenever `execATN` rolls back by **more than `64` characters** (`curIndex - acceptIndex > 64`, e.g., an unclosed multi-line literal/comment failing at `failPos = curIndex` from DFA state `s`), record `(dfaStartMode, s.stateNumber, failPos)` in `slot = mix(mode, s.stateNumber) & 63`.
   - On subsequent `nextToken()` steps before `failPos`, if the runner re-enters the exact same `s` with **no intermediate accept state after the current token start** (`prevAcceptState == null`) and `s` is deterministic/predicate-free up to `failPos`, abort that dead maximal-munch suffix immediately in $O(1)$ instead of rescanning all `failPos - curIndex` characters! Worst-case malformed-input lexing drops from $O(n^2)$ to $O(n)$.

---

### `BP-5`: DGNF-Style Deferred-Sync Codegen (`_laDeferSync`) & `Parser` Micro-Kernel Consolidation
*Grounded in: `flap` (PLDI 2023) §3 (DGNF), Seam 2 & Seam 4 Cohesion Audit*

#### Target Files
- **Modify (`runtime`):** `Parser.java`
- **Modify (`tool`):** `Target.java`, `JavaTarget.java`, `OutputModelController.java`, `CodeBlockForOuterMostAlt.java`, `Java.stg`

#### Design
1. **Eliminating Pre-Switch `syncFast` on Valid Inputs (`_laDeferSync`):**
   - Add a `Target` opt-in capability `public boolean supportsDeferredChoiceSync() { return false; }` (overridden to `return true;` in `JavaTarget`).
   - For every generated `LL1AltBlock` where every `case` arm lists explicit non-epsilon lookahead tokens $T_1, \dots, T_m$:
     - **Before (`1004a03`):**
       ```java
       switch (_syncLa(184)) { // runs syncFast (atn.states.get + nextTokens) on EVERY valid token!
       case KW_IF: ...
       default: throw _noViableAlt();
       }
       ```
     - **After (`BP-5` DGNF Deferred Sync):**
       ```java
       switch (_laAt(184)) { // 16 B bytecode: setState(184); return _la(); — ZERO syncFast on valid tokens!
       case KW_IF:
           _clearSyncExpectation(); // single non-volatile null test on DefaultErrorStrategy.nextTokensContext
           ...
           break;
       default:
           _syncAndRecoverChoice(184); // runs full DefaultErrorStrategy.sync(this) + throw NoViableAltException!
       }
       ```
   - **Exact Semantic Equivalence Proof:** On any token $t \in \bigcup_i \text{case}_i$, $t$ is statically a member of `atn.nextTokens(s_184)`, so `DefaultErrorStrategy.sync` (`DefaultErrorStrategy.java:307–314`) **never** enters recovery and **only** clears `nextTokensContext` if non-null! On any token $t \notin \bigcup_i \text{case}_i$, execution enters `default:`, runs `_errHandler.sync(this)` (performing single-token deletion / `consumeUntil` recovery if possible, and **re-dispatching** the switch if `sync` deleted an extraneous token and exposed a valid `LA(1)`!), or throws `NoViableAltException`. Valid-path `sync` cost drops to **one predicted non-null branch (`1` cycle)**!
2. **Fix Direct `_errHandler` Reassignment Asymmetry (`Seam 2`):**
   - In `Parser._consumeMatchedNonEOF` (`Parser.java:451`) and `Parser.consume(Token)` (`Parser.java:1283`), include `fastErrorHandler == _errHandler` (or fold `fastErrorHandler` validation into a single inlineable boolean check) so subclasses mutating `protected _errHandler` directly never bypass `_errHandler.reportMatch(this)`.
3. **Consolidate `Parser` Root-Hygiene & Move `Java.stg` Branching to `OutputModelController` (`Seam 2` & `Seam 4`):**
   - Extract a `private void _initEnteredRoot(ParserRuleContext localctx, int state)` (`22 B` bytecode, always inlined by C2) shared across all deferred/fast rule-entry hooks, eliminating the 9-site `lastConsumed = null` duplication.
   - Add `OuterAltEntryKind` enum on `CodeBlockForOuterMostAlt` computed once in `OutputModelController`, collapsing the 22-line `<if>/<elseif>` chain in `Java.stg:731–753` into clean sub-template dispatch.

---

### `BP-6`: Parse-Tree Leaf Deforestation (`LazyTerminalChildList`)
*Grounded in: Vo et al. (arXiv:2606.08465, 2026) §5.3*

#### Target Files
- **Modify:** `SmallChildList.java`, `ParserRuleContext.java`, `Parser.java`

#### Design & Compatibility Proof (`INV-5`)
1. **Why Eager `TerminalNodeImpl` Wrapping Is Unnecessary:**
   - Every eager `createTerminalNode(_ctx, t)` (`Parser.java:455, 1284`) allocates a `24-byte` `TerminalNodeImpl(t, _ctx)` (`12 B` header + `4 B` `symbol` + `4 B` `parent` + `4 B` alignment padding) solely to place it inside `_ctx.children`.
   - Note a crucial Java type-system invariant: **`Token` and `ParseTree` are disjoint type hierarchies** (`CommonToken` does **not** implement `ParseTree`, whereas `RuleContext`, `TerminalNode`, and `ErrorNode` all implement `ParseTree`, and `ErrorNodeImpl` extends `TerminalNodeImpl`).
2. **Zero-Allocation Inline `Token` Storage in `ParserRuleContext`:**
   - Track `private final boolean isBaseTerminalFactory` on `Parser` (computed once at construction via method-declaring-class inspection of `createTerminalNode(ParserRuleContext, Token) == Parser.class`).
   - When `isBaseTerminalFactory && _buildParseTrees && _parseListeners == null && !errorRecoveryMode`:
     - Instead of allocating `new TerminalNodeImpl(t, _ctx)`, `_ctx.addRawTokenChild(t)` (or packed token index via a lightweight internal `SmallChildList` slot storing `Object`—where `elem instanceof ParseTree` denotes an already-materialized `RuleContext` / `ErrorNode` / `TerminalNode`, and `elem instanceof Token` denotes an unmaterialized matched terminal leaf!).
     - Because `SmallChildList` (`SmallChildList.java`) already stores `Object` / `ParseTree` slots internally and implements `List<ParseTree>`, changing its internal backing slots from `ParseTree` to `Object` (`elem0` + `Object[] data`) costs **`0` extra bytes** per `ParserRuleContext`!
   - **Lazy On-Demand Materialization (`get(int i)`):**
     ```java
     @Override
     public ParseTree get(int index) {
         Object raw = rawGet(index);
         if (raw instanceof ParseTree) {
             return (ParseTree) raw;
         }
         TerminalNodeImpl node = new TerminalNodeImpl((Token) raw, ownerContext);
         rawSet(index, node); // cache in place so get(i) == get(i) holds forever!
         return node;
     }
     ```
   - **Fast Typed Accessors Skip Materialization Completely:**
     - `ParserRuleContext.getRuleContext(Class<? extends T> ctxType, int i)` and `getRuleContexts(Class<? extends T> ctxType)`—the exact methods invoked millions of times by AST builders like `groovy-parser`'s `AstBuilder`—scan `rawGet(j)`: since `Token` cannot be an `instanceof ParserRuleContext`, **non-matching terminal leaves are skipped with a single `ctxType.isInstance(raw)` check without ever allocating a `TerminalNodeImpl`!**
     - Likewise, `getToken(int ttype, int i)` checks `raw instanceof Token ? ((Token) raw).getType() == ttype : ...` and materializes **only** the specific requested `i`-th matching `TerminalNode`!
   - **Savings on Groovy Corpus:** Eliminates `85%–92%` of the `~6.0M` `TerminalNodeImpl` allocations (**saving `~120–132 MB/loop`** in Full Parse + AST construction).

---

### `BP-7`: Keyless `ATNConfig[]` Merge Table, Unified Open-Addressed Table Hygiene, Full `ThreadScratch` & Adaptive ATN Sizing
*Grounded in: Vo et al. (arXiv:2606.08465, 2026) §5.2–5.3, Seam 3 Cohesion Audit*

#### Target Files
- **New:** `runtime/Java/src/org/antlr/v4/runtime/atn/ConfigMergeTable.java`, `runtime/Java/src/org/antlr/v4/runtime/atn/IntObjectTable.java`
- **Modify:** `ATNConfigSet.java`, `EpsilonClosure.java`, `OpenAddressedHashSet.java`, `ClearableIntObjectHashMap.java`, `ParserATNSimulator.java`, `ATN.java`

#### Design
1. **Keyless `4 B/slot` `ConfigMergeTable` (`−66.7%` Merge-Table Memory):**
   - Replace `ClearableLongObjectHashMap<ATNConfig> mergedConfigs` (`8 B` `long` + `4 B` oop = `12 B/slot`) in `ATNConfigSet` with `ConfigMergeTable` backed by a single `ATNConfig[] table` (`4 B/slot` under CompressedOops, 16 slots per 64-byte L1 cache line!).
   - Probe directly against `existing.stateAndAlt == candidate.stateAndAlt && existing.getSemanticContext().equals(candidate.getSemanticContext())`, retaining `int[] touchedSlots` (`MAX_SPARSE_TRACK = 32`) + dense `> 1024` shrink on `clear()`.
2. **Fix All Three Table Hygiene Defects (`Seam 3`):**
   - Add `if (assigned + 1 >= oldCap) throw new OutOfMemoryError("TrackedLongHashSet exceeded maximum capacity");` in `EpsilonClosure.TrackedLongHashSet.insertAndRehash` (`EpsilonClosure.java:130`).
   - Add dense-clear table shrink (`if (keys.length > 1024) { keys = new Object[INITIAL_CAPACITY]; mask = INITIAL_CAPACITY - 1; ... }`) in `OpenAddressedHashSet.clear()` (`OpenAddressedHashSet.java:216`), honoring `doc/optimized-fork.md:233`.
   - Replace `ClearableIntObjectHashMap extends com.carrotsearch.hppc.IntObjectHashMap` with a self-contained seedless `IntObjectTable<V>` using Fibonacci/Murmur integer mixing—eliminating `AtomicInteger.incrementAndGet()` seed contention and removing the last direct runtime subclassing of shaded HPPC containers.
3. **Move `EpsilonClosure` & `ReachComputation` Into `ThreadScratch`:**
   - Relocate `EpsilonClosure` and `ReachComputation` from per-instance `SimulatorScratch` into thread-local `ThreadScratch` (`rebind(ParserATNSimulator sim)` on `acquireThreadScratch()`, clearing transient simulator pointers on `exitPoolSession`). Applications instantiating a fresh `Parser` per file now achieve **zero `EpsilonClosure` / `TrackedLongHashSet` allocation across files**!
4. **Grammar-Adaptive `ConcurrentContextInterner` Sizing:**
   - Using `ATNStaticSummary` (`states.size()` and `nullableRuleCount`), scale `ConcurrentContextInterner` shard count `P` dynamically as a power of two in `[4..128]` (`P = 4` for `< 128` states, `16` for `< 512` states, `64` for `< 1,500` states, `128` for large/nullable-dense grammars like Groovy/Java)—cutting cold ATN memory footprint by `8×–32×` on small DSLs without losing 128-way concurrency on large compilers.

---

### `BP-8`: Cascade-Suppressing Error Recovery (`ResilientErrorStrategy`)
*Grounded in: Medeiros & Mascarenhas (ACM SAC 2018) §3–5*

#### Target Files
- **New:** `runtime/Java/src/org/antlr/v4/runtime/ResilientErrorStrategy.java` (`public class ResilientErrorStrategy extends DefaultErrorStrategy`)
- **Modify:** `ATNStaticSummary.java` (delimiter & structural-anchor token bitmasks), `ParserDiagnostics.java`

#### Design
`DefaultErrorStrategy` remains 100% unchanged in observable recovery behavior so every upstream golden test continues to pass untouched. `ResilientErrorStrategy` overrides four targeted hooks using static token classification from `ATNStaticSummary`:
1. **Structural-Anchor Protection in `singleTokenDeletion` (Fixes the `if then print("that") end` Bug):**
   - `ATNStaticSummary` classifies **structural anchor & closing-delimiter tokens** automatically from `Vocabulary` + `ATN`:
     - Paired openers/closers (`( )`, `{ }`, `[ ]`) inferred from rules matching `(OPEN ... CLOSE)` literal pairs;
     - Keyword anchors appearing exclusively as interior rule separators or block terminators (`then`, `else`, `elif`, `end`, `catch`, `finally`, `;`).
   - Override `singleTokenDeletion(Parser recognizer)`: **never delete `LA(1)` if `LA(1)` is a closing delimiter matching an open delimiter on the active `RuleContext` stack or a structural keyword separator of the current rule!** Instead, return `null` so `singleTokenInsertion` or rule-level missing-expression recovery reports the actual missing construct (`missing expression before 'then'`) without corrupting the subsequent block!
2. **Delimiter-Scoped `getErrorRecoverySet` & Balanced `consumeUntil` (`SkipToRCUR`):**
   - When building the panic-mode recovery bitset, stop unioning outer `RuleContext` `FOLLOW` sets once an enclosing rule frame owns an **unclosed structural delimiter** (`{`, `(`, `[`), preventing an inner expression error from jumping out of the enclosing method/closure body.
   - Override `consumeUntil` with a nested delimiter depth counter (`braceDepth`, `parenDepth`, `bracketDepth`, bounded against negative underflow): tokens inside a deeper nested `{ ... }` pair are skipped as a unit (`SkipToRCUR`) rather than falsely matching a comma or semicolon inside an inner lambda!
3. **Loop-Stay Closer Guard (`recoverLoopBack`):**
   - Before consuming tokens inside a `StarLoopEntryState` / `PlusBlockStartState` panic recovery, if `LA(1)` matches the immediate enclosing rule's closing delimiter, exit the loop cleanly rather than eating the closer.
4. **Rule-Condensed Diagnostic Formatting (`ParserDiagnostics.formatExpectedSummary`):**
   - Optional constructor flag `new ResilientErrorStrategy(boolean condenseExpectedRules)`: collapses sprawling 25-token expected sets (`expecting {'!', '(', '+', '-', '++', '--', INT, FLOAT, STRING, IDENTIFIER, ...}`) into concise rule-level expectations (`expecting expression`) whenever all tokens of `ruleFirstBits[r]` are contained in the expected set.

---

### `BP-9`: Arena-Backed Multi-Stack Interactive Interpreter (`MSLLParserInterpreter` & `TestRig *.g4 -msll`)
*Grounded in: MSLL (Zhang, arXiv:2609.19063, 2026) §4–10, OOPSLA 2014 App. C, CoStar++ §3*

#### Target Files
- **Modify (`runtime`):** `ParserInterpreter.java` (enable `parseFast` for `GrammarParserInterpreter` when breakpoint overrides are inactive)
- **New (`runtime`):** `runtime/Java/src/org/antlr/v4/runtime/msll/MSLLParserInterpreter.java`, `MSLLResult.java`, `ConflictDeathTrace.java`
- **Modify (`tool`):** `tool/src/org/antlr/v4/gui/TestRig.java` (optional `-msll` flag for direct `.g4` execution without `javac`)

#### Design (Solving Both ANTLR4's Edit-Compile Latency AND Zhang's 85-Second $O(n^2)$ `twitter.json` Bug)
1. **Unblock `GrammarParserInterpreter` in `ParserInterpreter.parseFast`:**
   - Replace `getClass() == ParserInterpreter.class` (`ParserInterpreter.java:97`) with fine-grained virtual-hook reflection checks (`overridesVisitState`, `overridesVisitDecisionState` when `overrideDecision < 0`). Whenever `GrammarParserInterpreter` runs without an active `overrideDecision` breakpoint, it takes `parseFast` directly!
2. **$O(1)$-Fork Append-Only Event Arena (`int[] treeEventArena`):**
   - Zhang's MSLL prototype took **85 seconds** on `500k` JSON tokens because each stack fork copied open parse-tree prefixes ($O(d \cdot w)$).
   - `MSLLParserInterpreter` records parse-tree actions in a single shared, append-only persistent DAG `int[] treeEventArena` (`4` `int`s = `16 B` per event):
     - `word 0`: `prevEventIdx` (persistent singly-linked parent event pointer!)
     - `word 1`: `(eventKind << 28) | payload` (`ENTER_RULE`, `PUSH_RECURSION_RULE`, `CONSUME_TOKEN`, `EXIT_RULE`)
     - `word 2`: `ruleOrTokenIndex`
     - `word 3`: `altOrPrecedence`
   - Each active stack in `activeStacks` is a tiny **`32-byte` value descriptor**: `(int atnState, int callStackHeadIdx, int precStackHeadIdx, int lastTreeEventIdx, int forkOriginDecision, int forkAlt, int forkTokenIdx)`.
   - **Forking cost is strictly $O(1)$ (`32 B` copy — zero tree copying!)**, running `twitter.json`-scale inputs in **hundreds of milliseconds instead of 85 seconds**!
   - **Full ANTLR4 Left-Recursion Support:** Persistent `(parentIdx, precedence)` nodes in `precArena` evaluate `PrecedencePredicateTransition` (`curPrec >= pt.precedence`) and `PUSH_RECURSION_RULE` natively—supporting unmodified `GroovyParser.g4` / `Java.g4` expression hierarchies that Zhang's MSLL rejected!
3. **Greedy-First Deterministic-Before-Fork Scheduling & Rich Grammar Diagnostics (`MSLLResult`):**
   - At each `DecisionState`, probe `ATNStaticSummary` (`ll1Dense` / `precedenceLL1`) first: if `alt in 1..254`, advance the single stack deterministically in place with **zero forking** (`0xFF` prunes the branch immediately!).
   - Only when `ll1Dense == 0` (true `FIRST/FIRST` or `FIRST/FOLLOW` local conflict) does `MSLLParserInterpreter` fork candidate alternatives sorted in grammar declaration order (greedy-first), advancing lockstep on token consumption, lazily pruning mismatched stacks while recording `ConflictDeathTrace(decision, ruleIndex, forkTokenIndex, alt, deathTokenIndex, offendingToken)`, and materializing `InterpreterRuleContext` trees (or `PureSemanticSpec<V>` values from `BP-3`) **only for surviving root stacks at `EOF`**!

---

## 6. Phased Implementation Roadmap, Projected Quantitative Impact & Verification Matrix

### 6.1 Four-Phase Execution Sequence (Strict Non-Regression per Phase)

| Phase | Blueprints | Engineering Focus | Risk Profile | Primary Verification Gate |
| :-: | :--- | :--- | :-: | :--- |
| **Phase 0** | Hygiene & Bug Fixes (`BP-3.1`, `BP-5.2`, `BP-7.2`) | Fix `UseDefAnalyzer` raw-Java `_localctx`/`_ctx` `isCtxDependent` bug; add `fastErrorHandler == _errHandler` guard in `_consumeMatchedNonEOF`/`consume`; add `TrackedLongHashSet` max-capacity OOM guard & `OpenAddressedHashSet` `> 1024` shrink; fix doc drift. | **Minimal** | Targeted regression unit tests (`100%` diff line & branch coverage) + full `test.sh`. |
| **Phase 1** | `BP-1`, `BP-2`, `BP-7` | Build unified `ATNStaticSummary` (canonical bitsets, eager `ll1Dense` + `0xFF` `NO_VIABLE_ALT` + static `precedenceLL1` + zero-volatile `syncFast`); CoStar inter-rule `StableReturnSummary` + fuel-free active-spine cycle guard; `4 B/slot` `ConfigMergeTable`; `IntObjectTable`; `EpsilonClosure`/`ReachComputation` in `ThreadScratch`; adaptive interner shards. | **Low** | Cold/Warm SLL & LL JMH suites + cyclic-ATN termination tests + full test suite. |
| **Phase 2** | `BP-4`, `BP-5`, `BP-6` | `flap` Dual-Mode SoA `PackedTokenList` (`16 B/token`) + direct `CodePointLexerRunner` sink + Verbatim++ 64-slot dead-horizon guard; DGNF `_laDeferSync` codegen + `OuterAltEntryKind` model refactor; `LazyTerminalChildList` parse-tree leaf deforestation. | **Medium** | `10,516 / 10,516` `daniellansun/groovy-parser` suite + 13,793-file Groovy corpus paired crossover benchmark (all 22 indicators strictly improved). |
| **Phase 3** | `BP-3.2–3.5`, `BP-8`, `BP-9` | CoStar++ `PurePredicateMemo`, parser `PredOutcomeNode`, tool post-action predicate warning, & `PureSemanticSpec<V>`; opt-in `ResilientErrorStrategy`; `GrammarParserInterpreter` fast path & arena-backed `MSLLParserInterpreter` (`TestRig -msll`). | **Low** *(Additive / Opt-In)* | Dedicated CoStar++, Medeiros cascade-recovery, and MSLL ambiguity/left-recursion test suites (`100%` diff coverage). |

### 6.2 Conservative Quantitative Impact Projections (Relative to Commit `1004a03` on the 13,793-File Groovy Corpus)

| Benchmark Scenario | Commit `1004a03` Baseline | Post-Roadmap Target (`BP-1`..`BP-9`) | Projected Delta vs. `1004a03` | Primary Driving Blueprints |
| :--- | :---: | :---: | :---: | :--- |
| **Lexer-Only Heap Allocation** | `285.64 MB/loop` | **`<= 95 MB/loop`** *(or `<= 40 MB/loop` w/ off-channel elision)* | **`−66%` to `−86%` alloc** | `BP-4` (`PackedTokenList` `16 B/tok` SoA + direct runner sink) |
| **Lexer-Only Throughput (1T / 2T)** | `1.135 / 2.094 loops/s` | **`1.42 / 2.60 loops/s`** | **`+24%` to `+28%` throughput** | `BP-4` (eliminating `6.13M` `CommonToken` allocations & 7-field copies) |
| **Full Parse (`Lexer + Parser + Tree`) Allocation** | `1,244.52 MB/loop` | **`<= 910 MB/loop`** | **`−26%` to `−30%` alloc (`−310+ MB/loop`)** | `BP-4` (`−190 MB`) + `BP-6` (`LazyTerminalChildList`, `−120 MB`) + `BP-7` |
| **Full Parse (`Lexer + Parser + Tree`) Throughput (1T / 2T)** | `0.332 / 0.562 loops/s` | **`0.415 / 0.705 loops/s`** | **`+25%` throughput** | `BP-1` (eager LL1 + `precedenceLL1`), `BP-4`, `BP-5` (`_laDeferSync`), `BP-6` |
| **Cold-DFA / Per-File Fresh-Parser Latency** | Cold first-miss closure + `SimulatorScratch` alloc | **Zero first-miss LL(1) closure + zero scratch alloc** | **`+20%` to `+35%` cold speedup** | `BP-1` (deserialization seeding), `BP-2` (`StableReturnSummary`), `BP-7` (`ThreadScratch`) |
| **Error-Recovery Cascade Rate (Invalid Corpus)** | `DefaultErrorStrategy` (31.1% cascade rate in SAC '18) | **`0%` anchor-deletion cascades under `ResilientErrorStrategy`** | **Eliminates structural keyword deletion cascades** | `BP-1` (`LL1_NO_VIABLE_ALT` `0xFF`) + `BP-8` (`ResilientErrorStrategy`) |
| **Interactive `.g4` Reload & Multi-Stack Debug** | `295 ms` codegen+`javac` (single-stack `ParserInterpreter`) | **`~12–15 ms` zero-codegen multi-stack + full left recursion** | **`~20×` faster edit loop; $O(1)$ fork vs. MSLL $O(n^2)$** | `BP-9` (`MSLLParserInterpreter` append-only `treeEventArena`) |

### 6.3 Mandatory Engineering & Quality Gates
1. **API & Encapsulation Verification:** Automated reflection check asserting zero `com.carrotsearch.hppc.*` types in any `public` or `protected` field, method parameter, return type, or generic signature across `org.antlr.v4.runtime.**`, and 100% binary compatibility with upstream ANTLR 4 user subclasses.
2. **HotSpot C2 Bytecode Budget Audit:** `javap -c -p` gate asserting all hot `Parser`, `CommonTokenStream`, `ATNStaticSummary`, and `SmallChildList` fast-path entry methods remain `<= 35` bytes (`MaxInlineSize`) and warm loop bodies remain `<= 325` bytes (`FreqInlineSize`).
3. **100% Diff Coverage & Full Regression Suite:** JaCoCo line and branch coverage targeting `100%` across all modified/added classes, full `test.sh` pass on JDK 8, and `10,516 / 10,516` `daniellansun/groovy-parser` unit tests after regenerating `GroovyLexer.java` and `GroovyParser.java` with the new `tool` JAR.
4. **Knowledge Graph Synchronization:** Run `graphify update .` immediately after any production Java/ST4 source modifications so `graphify-out/` stays synchronized with the new `ATNStaticSummary`, `PackedTokenList`, `ResilientErrorStrategy`, and `MSLLParserInterpreter` modules.

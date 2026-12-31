# Actions and Semantic Predicates

See also [Actions and Attributes](../actions.md) and [Semantic Predicates](../predicates.md).

## How do I test if an optional rule was matched?

For an optional clause such as:

```antlr
decl : 'var' ID (EQUALS expr)? ;
```

test `$EQUALS != null` or `$expr.ctx != null` in an embedded action (remember that bare `$expr` without `.ctx` triggers `error(67)`). In a [listener or visitor](../listeners.md), test `ctx.EQUALS() != null` or `ctx.expr() != null` on the generated `DeclContext` instead.

---

## Why is my semantic predicate ignored during prediction (Warning 206)?

In ALL(\*), prediction cannot evaluate a semantic predicate that appears **after** a token reference, a non-nullable rule reference, or an embedded action inside a multi-alternative parser decision (because actions cannot run speculatively and tokens advance the input position). The predicate is still evaluated once the committed alternative reaches it, throwing `FailedPredicateException` if `false`.

In this optimized fork, `PredicatePurityAnalyzer` performs an **intra-rule** check at grammar compile time and emits **Warning `206`** (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`, compatible with `-Werror`) whenever such a predicate appears inside the same rule's multi-alternative decision (it does not trace across separate called rules). Move the predicate to the left edge of the alternative if you intend it to guide prediction. On `4.13.2.25-SNAPSHOT`, opt-in **`-perf-lint`** also adds inter-procedural `ActionPredicatePurityLint` (`PL108` for the innermost non-LL(1) conflicting decision whose arm calls a callee rule containing a post-token/post-action semantic predicate ignored during ALL(\*) prediction; `PL109` for action-mutated semantic predicates and conservative `Parser.parseTwoStage()` / SLL DFA invariance advisories) and `AmbiguityCounterexampleLint` (`PL106`/`PL107`, also available standalone via **`-diag-ambiguity`** with dual derivation trees) as informational advisories that do not fail `-Werror`. See [predicates.md](../predicates.md#finding-visible-predicates-and-fork-warning-206).

---

## Why did I get Warning 207 for `_localctx` or `_ctx` in a predicate?

`ActionSplitter` is the sole writer of `PredicateTransition.isCtxDependent`, setting it `true` only when the predicate uses ANTLR `$`-attribute syntax (such as `$ctx`, `$i`, or `$label`). In Java parser grammars, referencing raw Java parser context identifiers (`_ctx`, `_localctx`, `getContext`, `getRuleContext`, or `getInvokingContext`) leaves `isCtxDependent == false`, so `sempred(...)` may receive a `null` local context during prediction (risking `NullPointerException` or interfering with deferred context allocation).

In this fork, `UseDefAnalyzer` emits Java-only **Warning `207`** (`RAW_JAVA_CONTEXT_IN_PREDICATE`) whenever a non-context-dependent parser semantic predicate references raw Java context identifiers or returns `INCONCLUSIVE` from `JavaIdentifierScanner` (e.g., raw `\` outside literals/comments, `\u` inside comments, delimiter-decoding/malformed `\u` escapes in literals, or Java 15+ text blocks `"""`). Replace raw `_ctx`/`_localctx`/`getContext()` references with `$ctx` or rule/token labels. See [predicates.md](../predicates.md#using-context-dependent-predicates-and-fork-warning-207).

---

## How does this fork optimize semantic predicates without breaking side-effecting predicates?

* **Stateless `PredDecisionTree`:** Predicated parser accept states with `>= 2` entries and up to `4` distinct context-independent (`!isCtxDependent`) atomic predicates on `4.13.2.24`—expanded on `4.13.2.25-SNAPSHOT` to `6` atoms (`MAX_ATOMS = 6`, `MAX_NODES = 63`) and mixed semantic + precedence predicate states—are compiled into a zero-allocation binary decision tree, evaluating each atom at most once per decision without caching boolean outcomes on shared `DFAState`s.
* **Allow-listed symbolic predicate memoization & canonical CSE (`PredicateAllowListMatcher`, `PurePredicateMemo`, `PredicateCseSupport`):** Across SLL→LL failover within a single decision—and on `4.13.2.25-SNAPSHOT` (under strict action/listener-free guards via `PredicateCseSupport`) across decisions at the same token index—`PurePredicateMemo` (re-entrant stacked frames, capacity 16) deduplicates a predicate **only** if `Recognizer.getSempredText(ruleIndex, predIndex)` matches `PredicateAllowListMatcher`'s closed pure grammar: on `4.13.2.24`, `true`/`false`, `&&`/`||`/`!`/`()`, and `_input.LA(k)` compared against integers or `Token.EOF`; expanded on `4.13.2.25-SNAPSHOT` (via `PredicateAllowListParser` / `PredicateRuntimeSymbolResolver`, plus public `isForwardOnlyAllowListed` and `evaluateAllowListed`) to `_input.LT(k).getType()`, `IntStream.EOF`, `_input.LT(k).getChannel()` with integers or resolved grammar token/channel constants, `_input.LT(k).getText().equals("...")` / `"...".equals(_input.LT(k).getText())`, and contextual soft-keyword guards `_kw(k, "...")` (generated automatically for `TOKEN_REF<text='...'>`). For Java parser grammars, `JavaFlatDispatchOptimizer.populateAllowListedSempredTexts` (sharing `GrammarPredicateAllowList` with `LookaheadCliffLint`, `ActionPredicatePurityLint`, `ConflictWitnessVerifier` [`-diag-ambiguity`], and `GreenCstCodeGenSupport` [`-green-cst`] on `4.13.2.25-SNAPSHOT`) queries the same runtime matcher at codegen time and `Java.stg` (plus `DirectJavaCodeEmitter` on `4.13.2.25-SNAPSHOT`) conditionally emits `getSempredText` only when allow-listed predicates exist (`0 B` overhead otherwise). Impure user predicates are never silently deduplicated.

See [optimized-fork.md](../optimized-fork.md#cursorless-warm-sll-fast-path-transient-full-context-simulation-allow-listed-predicate-memoization-and-tryfastsll).
# Semantic Predicates

Semantic predicates, `{...}?`, are boolean expressions written in the target language that gate whether parsing may proceed along the guarded path. Predicates may appear anywhere in a parser rule, but **only predicates visible on the left edge of alternatives participate in prediction** (deciding which alternative to enter).

---

## Making Predicated Parsing Decisions

During prediction, ANTLR determines all syntactically viable alternatives and eliminates any guarded by a predicate that evaluates to `false`. If more than one viable alternative remains, ANTLR picks the first one in grammar order:

```antlr
expr : ID '(' expr ')'            // array reference (picked first if ambiguous)
     | {istype()}? ID '(' expr ')' // ctor-style typecast
     | ID '(' expr ')'            // function call
     ;
```

In general, guard `n` ambiguous alternatives with at least `n - 1` predicates rather than relying on fallback ordering.

When multiple visible predicates affect a decision, ANTLR combines them dynamically with `||` (across alternatives of a called rule) and `&&` (along sequential predicates):

```antlr
stat : decl | {java5}? expr ;
decl : ID ID ;
expr : {istype()}? ID '(' expr ')'
     | {isfunc()}? ID '(' expr ')'
     ;
```

In `stat`, predicting the second alternative evaluates `java5 && (istype() || isfunc())`; once inside `expr`, each alternative tests its own predicate individually.

### Validating Predicates & `<fail=...>`

When a predicate appears inside a committed alternative (or a single-alternative rule) and evaluates to `false`, the parser throws `FailedPredicateException`:

```antlr
prog : {false}?<fail='always disabled'> 'return' INT ;
```

In Java, ANTLR generates:

```java
setState(...);
if (!(false)) throw createFailedPredicateException("false", "always disabled");
```

The optional `<fail=...>` element option accepts either a single-quoted ANTLR string literal (`<fail='message'>`) or a target-language expression (`<fail={"exceeded " + $max}>`); see [options.md](options.md#semantic-predicate-failure-message-fail).

---

## Finding Visible Predicates (and Fork Warning `206`)

Prediction **cannot** consult predicates that appear after an **embedded action**, a **token reference**, or a **non-nullable rule reference**:

* **After an action:** Actions may have arbitrary side effects and cannot run speculatively during prediction, so any predicate following an action cannot be evaluated safely before committing to the alternative:
  ```antlr
  @members { boolean allowgoto = false; }
  stat : { System.out.println("goto"); allowgoto = true; } {allowgoto}? 'goto' ID ';'
       | ...
       ;
  ```
* **After a token reference:** Consuming a token advances the input stream, so a predicate inspecting the current token would see the wrong token if hoisted past the preceding terminal:
  ```antlr
  stat : '{' decl '}'
       | '{' expr '}'
       ;
  decl : {istype(getCurrentToken().getText())}? ID ID ';' ;
  expr : {isvar(getCurrentToken().getText())}? ID ;
  ```
  At the decision in `stat`, the current token is `'{'`, not `ID`, so prediction ignores both inner predicates.

> **Fork diagnostics (Warning `206` & opt-in `-perf-lint` / `-diag-ambiguity`):** In this optimized fork, `PredicatePurityAnalyzer` runs automatically during grammar compilation and performs an **intra-rule** check that emits **Warning `206`** (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`) whenever a semantic predicate appears after token consumption, a non-nullable rule reference, or an embedded action inside a multi-alternative parser decision within the same rule (note that Warning `206` does not trace across separate rules such as `stat` → `decl`/`expr` above). Warning `206` reminds you that ALL(\*) prediction ignores the predicate (though it is still evaluated once the committed alternative reaches it) and integrates cleanly with `-Werror`. On `4.13.2.25-SNAPSHOT`, opt-in **`-perf-lint`** adds inter-procedural `ActionPredicatePurityLint` (`PL108` for innermost non-LL(1) conflicting arms calling callee rules with post-token/post-action predicates ignored during ALL(\*) prediction; `PL109` for action-mutated semantic predicates and conservative `Parser.parseTwoStage()` / SLL DFA invariance hazards) and `AmbiguityCounterexampleLint` (`PL106`/`PL107`, also runnable standalone via **`-diag-ambiguity`** with dual derivation trees) emitted as informational advisories without failing `-Werror`.

---

## Using Context-Dependent Predicates (and Fork Warning `207`)

A predicate referencing parameters or locals of its enclosing rule (via ANTLR `$`-attribute syntax, such as `{$i <= 5}?`) is **context-dependent** (`PredicateTransition.isCtxDependent == true`):

```antlr
prog : vec5 | ... ;

vec5
locals [int i=1]
    : ( {$i<=5}? INT {$i++;} )*
    ;
```

Context-dependent predicates can only be evaluated within the exact rule invocation that owns those attributes. During adaptive LL(\*) prediction, ANTLR automatically ignores context-dependent predicates when prediction leaves the originating rule invocation—even if prediction loops back into the same rule recursively:

```antlr
prog : stat+ ;
stat
locals [int i=0]
    : {$i==0}? 'if' expr 'then' stat {$i=5;} ('else' stat)?
    | 'break' ';'
    ;
```

> **Fork diagnostic (Warning `207` — `RAW_JAVA_CONTEXT_IN_PREDICATE`):** `ActionSplitter` is the sole writer of `PredicateTransition.isCtxDependent`, detecting context dependence from ANTLR `$`-attribute references (such as `$ctx`, `$i`, or `$label`). In Java parser grammars, referencing raw Java parser context identifiers (`_ctx`, `_localctx`, `getContext`, `getRuleContext`, or `getInvokingContext`) without `$` leaves `isCtxDependent == false`, so `sempred(...)` may receive a `null` local context during prediction (while `JavaOutputModelOptimizer` separately disables deferred-context entry on grammars with strict raw-context predicate matches). In this fork, `UseDefAnalyzer` emits Java-only **Warning `207`** whenever a non-context-dependent parser semantic predicate references raw Java context identifiers or returns `INCONCLUSIVE` from `JavaIdentifierScanner` (e.g., raw `\` outside literals/comments, `\u` inside comments, delimiter-decoding or malformed `\u` escapes in literals, or Java 15+ text blocks `"""`). Prefer `$ctx` or rule/token labels instead.

---

## Runtime Predicate Optimizations in This Fork

This fork accelerates predicated decisions without breaking stateful or side-effecting user predicates:

* **Compiled `PredDecisionTree`:** Predicated parser accept states with 2+ alternatives and up to `4` distinct context-independent (`!isCtxDependent`) atomic predicates on `4.13.2.24`—expanded on `4.13.2.25-SNAPSHOT` to `6` atoms (`MAX_ATOMS = 6`, `MAX_NODES = 63`) and mixed semantic + precedence predicate states—are compiled into a stateless binary decision tree (`DFAState.getPredTree()`), evaluating each atomic predicate at most once per decision without caching results across calls.
* **Allow-listed symbolic predicate memoization & canonical CSE (`PredicateAllowListMatcher`, `PurePredicateMemo`, `PredicateCseSupport`, `Recognizer.getSempredText`):** Across SLL→LL failover within a single `adaptivePredict` call—and on `4.13.2.25-SNAPSHOT` (under strict action/listener-free guards via `PredicateCseSupport` with `WeakReference`-safe `ClassValue` caching) across decisions at the same token index—`PurePredicateMemo` (re-entrant stacked frames, capacity 16) deduplicates a `!isCtxDependent` predicate **only** if its source text returned by `Recognizer.getSempredText(int, int)` matches `PredicateAllowListMatcher`'s closed pure grammar: on `4.13.2.24`, `true`/`false`, `&&`/`||`/`!`/`()`, and `_input.LA(k)` compared with `==`/`!=` against integers or `Token.EOF`; expanded on `4.13.2.25-SNAPSHOT` (via package-private `PredicateAllowListParser` and `PredicateRuntimeSymbolResolver`, plus public `isForwardOnlyAllowListed` and `evaluateAllowListed`) to include `_input.LT(k).getType()`, `IntStream.EOF`, resolved grammar token constants, `_input.LT(k).getChannel()` compared against integers or channel constants, `_input.LT(k).getText().equals("...")` / `"...".equals(_input.LT(k).getText())`, and contextual soft-keyword guards `_kw(k, "...")` (generated automatically for `TOKEN_REF<text='...'>`; see [options.md](options.md#contextual-soft-keyword-text-since-413225)). For Java parser grammars, `JavaFlatDispatchOptimizer.populateAllowListedSempredTexts` (sharing `GrammarPredicateAllowList` with `LookaheadCliffLint`, `ActionPredicatePurityLint`, `ConflictWitnessVerifier` [`-diag-ambiguity`], and `GreenCstCodeGenSupport` [`-green-cst`] on `4.13.2.25-SNAPSHOT`) queries the exact same runtime matcher at codegen time and `Java.stg` (plus `DirectJavaCodeEmitter` on `4.13.2.25-SNAPSHOT`) conditionally emits `getSempredText` only when allow-listed predicates exist (`0 B` overhead otherwise). Impure user predicates are never silently deduplicated. On `4.13.2.25-SNAPSHOT`, `SemanticContext` also applies lattice absorption to simplify redundant `AND`/`OR` expressions.
* **Flat O(1) `sempred()` and `action()` dispatch:** `JavaTarget` replaces two-level `(ruleIndex -> predIndex/actionIndex)` dispatch with a flat `switch` (compiling to `tableswitch`) across both parser and lexer `sempred()` (and lexer `action()`).

See [optimized-fork.md](optimized-fork.md#cursorless-warm-sll-fast-path-transient-full-context-simulation-allow-listed-predicate-memoization-and-tryfastsll) for implementation details.

---

## Predicates in Lexer Rules

Unlike parser rules (which prefer predicates on the left edge), lexer rules match longest-first across characters and typically place predicates on the **right edge**. A lexer predicate may execute multiple times during a single token match, and returning `false` deactivates that lexer rule.

Because lexer actions are queued in `LexerActionExecutor` and executed only **after** the lexer selects a winning token rule, lexer predicates cannot observe side effects of lexer actions in the same token (place lexer actions after predicates semantically):

```antlr
lexer grammar Enum3;

ENUM : [a-z]+ {getText().equals("enum")}?
       { System.out.println("enum!"); }
     ;
ID   : [a-z]+ { System.out.println("ID " + getText()); } ;
WS   : [ \t\r\n]+ -> skip ;
```

```text
$ antlr4 Enum3.g4
$ javac Enum3*.java
$ grun Enum3 tokens
enum abc
^D
enum!
ID abc
```

For simple fixed keywords, a literal rule (`ENUM : 'enum' ;`) placed before `ID` is both clearer and faster.

> **Fork optimization — `LexerPredEdgeTable`:** Standard ANTLR suppresses static DFA edges whenever lexer reach traverses a `PredicateTransition`, forcing full ATN simulation on every occurrence of that character. This fork's `LexerPredEdgeTable` caches deterministic binary decision trees of `(ruleIndex, predIndex)` outcomes (up to depth 8) per predicated mode start state and ASCII transition, delivering warm single-predicate hits with zero allocation (see [optimized-fork.md](optimized-fork.md#predicate-guarded-ascii-lexer-edge-cache-lexerprededgetable)).

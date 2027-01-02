# Left-Recursive Rules

Many common language constructs—such as arithmetic expressions and C declarators—are most naturally written with **direct left recursion**. Although left-recursive context-free grammars are ambiguous on their own (for example, `1 + 2 * 3`), ANTLR 4 automatically eliminates direct left recursion and resolves operator precedence and associativity using precedence predicates:

```antlr
stat : expr '=' expr ';' // e.g., x = y; or x = f(x);
     | expr ';'          // e.g., f(x); or f(g(x));
     ;

expr : expr '*' expr
     | expr '+' expr
     | expr '(' expr ')' // f(x)
     | ID
     ;
```

Conceptually, ANTLR rewrites `expr` into a non-left-recursive precedence-climbing rule guarded by precedence predicates (`_prec(N)` backed by `Parser._precedenceStack`, passing precedence levels via internal `<p=N>` options and `enterRecursionRule`):

```antlr
// Conceptual illustration of the precedence-climbing rewrite:
expr[int pr]
    : ID
      ( {4 >= $pr}? '*' expr[5]
      | {3 >= $pr}? '+' expr[4]
      | {2 >= $pr}? '(' expr[0] ')'
      )*
    ;
```

Alternatives listed earlier in the rule have higher precedence. A recursive subexpression `expr<p=N>` can only continue with operators whose precedence meets or exceeds `N`.

---

## Formal Rules & Associativity

ANTLR 4's direct left-recursion transformation (described in the [ALL(\*) paper](papers/Adaptive.LL%28%E2%88%97%29.Parsing%EF%BC%9AThe.Power.of.Dynamic.Analysis%282714064.2660202%29.pdf)) classifies alternatives of a left-recursive rule as follows:

* **Binary:** recursive reference to the rule as both the first and last element of the alternative (ternary operators such as `e '?' e ':' e` are handled as binary expressions).
* **Suffix:** recursive reference as the first element, but not the last.
* **Prefix:** recursive reference as the last element, but not the first.
* **Primary (other):** recursive reference is neither first nor last (the four categories are mutually exclusive). Every left-recursive rule must include at least one non-left-recursive alternative—either a **prefix** or a **primary** alternative—otherwise ANTLR reports `error(147)` (`NO_NON_LR_ALTS`), and neither a left-recursive operator suffix nor a nullable closure inside a left-recursive rule may match empty input (`error(148)` `EPSILON_LR_FOLLOW`).

### Right Associativity (`<assoc=right>`)

Operators are **left-associative** by default. Specify `<assoc=right>` as an **alternative option** immediately after `|` (or `:`) for right-associative operators such as exponentiation, ternary conditional, or assignment:

```antlr
e : e '*' e
  | e '+' e
  | <assoc=right> e '?' e ':' e
  | <assoc=right> e '=' e
  | INT
  ;
```

> **Note:** Placing `<assoc=right>` on an operator token (e.g., `e '^'<assoc=right> e`) is obsolete, emits **Warning `157`** (`UNRECOGNIZED_ASSOC_OPTION`), and is ignored.

---

## Direct vs. Indirect Left Recursion & Fork Notes

* **Direct left recursion only:** Like reference ANTLR 4, this fork transforms **direct (immediate)** left recursion only (`LeftRecursiveRuleTransformer`, delegating classification and `hasImmediateRecursiveRuleRefs` directly to `DirectLeftRecursiveRuleAnalyzer` on `4.13.2.25-SNAPSHOT` while preserving `LeftRecursiveRuleAnalyzer` ABI parity). **Mutual (indirect) left recursion** (such as `a : b ; b : a ;`) is **not** automatically eliminated and is rejected by `LeftRecursionDetector` with **`error(119)`** (`LEFT_RECURSION_CYCLES`). Non-conforming directly left-recursive rules (for example, left-recursive rules declaring runtime `[args]` parameters or `a : a | b ;`) are rejected by `LeftRecursiveRuleTransformer` with **`error(169)`** (`NONCONFORMING_LR_RULE`); note that compile-time parameterized template rules (`rule<P>`, `@since 4.13.2.25`) expand in `ParameterizedRuleExpander` *before* `LeftRecursiveRuleTransformer` runs. Left-recursive rules support `@init`, `@after`, `@version`, custom `catch [...]` clauses, and `finally`.
* **Related fork features:**
  * **`baseContext` compatibility:** Left-recursive rules work with `options { baseContext=...; }` to share a single context class across syntactic variants.
  * **`@leftfactor{ruleName}`:** For rules with shared leading prefixes rather than left recursion, opt-in `@leftfactor{ruleName}` performs parse-tree-preserving left factoring (see [optimized-fork.md](optimized-fork.md#automated-left-factoring)).
  * **Soft keywords, CSTs & typed AST projection (`4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`):** Contextual soft keywords (`TOKEN_REF<text='...'>`) are supported inside left-recursive primary alternatives (including primary alternative 0 at `k = 1`), and left-recursive rules are supported across opt-in `-flat-cst`, `-green-cst`, and declarative `-gen-ast` / `-ast-spec` typed AST projection.
  * **Runtime & codegen speedups:** This fork accelerates left-recursive expression rules with per-decision dense `ATN.precedenceLL1` unsigned-byte lookup tables seeded statically by `StaticLL1Analyzer` / `PrecedenceLL1Analyzer` (with `ParserATNFactory` running `ATNOptimizer.markPrecedenceDecisions` after ATN optimization on `4.13.2.25-SNAPSHOT`; [prediction tables](optimized-fork.md#volatile-snapshot-dense-ll1-atnll1table-and-precedence-ll1-prediction-tables)), compact `_prec(int)` / `_enterRecAlt` hooks, Tier 2c deferred context allocation for left-recursive primaries, and (`@since 4.13.2.24`) opt-in direct inline precedence checks (`supportsDirectPrecedenceCheck`), fast left-recursive rules (`supportsFastLeftRecursiveRule` / `Parser._setRecStop()`), and direct precedence operator switches (`supportsDirectPrecedenceSwitch` / `JavaPrecedenceSwitchOptimizer` / `Parser._canDirectPrecSwitch()`)—extended on `4.13.2.25-SNAPSHOT` by `supportsCompactRuleDispatch()` (`@since 4.13.2.25`, hoisting invariant unlabeled `pushNewRecursionContext` prologues out of left-recursive operator switch arms in `JavaCompactLayoutOptimizer`, shrinking `perf-Java.g4`'s `JavaParser.expression(int)` bytecode by `19.96%` vs. prior `4.13.2.25-SNAPSHOT`) and `BoundedLL2PrecedenceOptimizer` for colliding operators under opt-in `-bounded-ll2` ([codegen summary](optimized-fork.md#tool-static-analysis-and-java-code-generation)). It also eliminates O(D²) deep-nesting closure slowdowns via static zero-token acyclicity bypassing (`ZeroTokenCycleAnalyzer`), wave-bounded `FreshReturnTracker`, and O(D) bottom-up `computeStartState` ([closure engines](optimized-fork.md#unified-epsilonclosure-bfsclosureworklist-freshreturntracker-reachcomputation-zero-sort-conflictdetector-and-interpreters)).

# Parser Rules

Parsers consist of a set of parser rules in either a `parser grammar` or a combined `grammar`. A Java application starts parsing by calling the generated method for the desired start rule. The simplest parser rule has one alternative terminated by `;`:

```antlr
/** Javadoc comment can precede a rule */
retstat : 'return' expr ';' ;
```

Rules may have multiple alternatives separated by the `|` operator:

```antlr
stat
    : retstat
    | 'break' ';'
    | 'continue' ';'
    ;
```

An alternative may also be empty, making the rule optional:

```antlr
superClass
    : 'extends' ID
    | // empty alternative makes the clause optional
    ;
```

---

## Alternative Labels

You can label the outermost alternatives of a rule with `# LabelName` to generate dedicated context subclasses and listener/visitor methods. Either **all** outermost alternatives of a rule must be labeled, or **none** of them:

```antlr
grammar A;
stat : 'return' e ';' # Return
     | 'break' ';'    # Break
     ;
e    : e '*' e        # Mult
     | e '+' e        # Add
     | INT            # Int
     ;
```

ANTLR generates a context subclass per label and corresponding methods on `AListener`. *(Fork note: unlike upstream `org.antlr:4.13.2`, both `me.sunlan:4.13.2.24` and `com.tunnelvisionlabs:4.9.0` also declare base-rule `enter`/`exit` methods such as `enterStat`/`enterE` alongside alt-specific methods on generated listeners and visitors—prefer subclassing `ABaseListener` rather than implementing `AListener` directly.)*

```java
public interface AListener extends ParseTreeListener {
    void enterStat(@NotNull AParser.StatContext ctx);
    void exitStat(@NotNull AParser.StatContext ctx);
    void enterReturn(@NotNull AParser.ReturnContext ctx);
    void exitReturn(@NotNull AParser.ReturnContext ctx);
    void enterBreak(@NotNull AParser.BreakContext ctx);
    void exitBreak(@NotNull AParser.BreakContext ctx);
    void enterE(@NotNull AParser.EContext ctx);
    void exitE(@NotNull AParser.EContext ctx);
    void enterMult(@NotNull AParser.MultContext ctx);
    void exitMult(@NotNull AParser.MultContext ctx);
    void enterAdd(@NotNull AParser.AddContext ctx);
    void exitAdd(@NotNull AParser.AddContext ctx);
    void enterInt(@NotNull AParser.IntContext ctx);
    void exitInt(@NotNull AParser.IntContext ctx);
}
```

Multiple alternatives can share the same label when they should trigger the same listener/visitor callback:

```antlr
e : e '*' e # BinaryOp
  | e '+' e # BinaryOp
  | INT     # Int
  ;
```

```java
void enterE(@NotNull AParser.EContext ctx);
void exitE(@NotNull AParser.EContext ctx);
void enterBinaryOp(@NotNull AParser.BinaryOpContext ctx);
void exitBinaryOp(@NotNull AParser.BinaryOpContext ctx);
void enterInt(@NotNull AParser.IntContext ctx);
void exitInt(@NotNull AParser.IntContext ctx);
```

Alternative labels cannot collide with any rule name after decapitalizing the label's first character (`Utils.decapitalize`, e.g., `Stat` → `stat`); collisions report `error(124)` (and reusing the same alt label across two *different* rules reports `error(123)` `ALT_LABEL_REDEF` unless the rules share a `baseContext`). For example, changing `# Add` to `# e` and `# Int` to `# Stat` in `A.g4` above produces:

```text
$ antlr4 A.g4
error(124): A.g4:6:24: rule alt label 'e' conflicts with rule 'e'
error(124): A.g4:7:24: rule alt label 'Stat' conflicts with rule 'stat'
```

---

## Rule Context Objects

For each rule, ANTLR generates a static `ParserRuleContext` subclass with accessors for referenced child rules and tokens. A single reference yields a zero-argument getter:

```antlr
inc : e '++' ;
```

```java
public static class IncContext extends ParserRuleContext {
    public EContext e() { ... }
}
```

Multiple references to the same rule yield both an indexed getter and a list getter. Note that in this optimized fork (and `com.tunnelvisionlabs:4.9.0`, unlike `org.antlr:4.13.2`'s invariant `List<EContext>`), generated list getters return **covariant wildcard lists** (`List<? extends EContext>` and `List<? extends TerminalNode>`):

```antlr
field : e '.' e ;
```

```java
public static class FieldContext extends ParserRuleContext {
    public EContext e(int i) { ... }
    public List<? extends EContext> e() { ... }
}
```

Embedded actions, listeners, and visitors therefore assign the returned list to `List<? extends EContext>`:

```antlr
s : field
    {
        List<? extends EContext> x = $field.ctx.e();
        ...
    }
  ;
```

> **Compact & lazy parse-tree children in this fork:** Behind `public List<ParseTree> children`, `ParserRuleContext` in `me.sunlan:4.13.2.24` transparently uses package-private **monomorphic 32-byte `SmallChildList`** (vs. 80 B minimum for `new ArrayList<>()` in both `org.antlr:4.13.2` and `com.tunnelvisionlabs:4.9.0`), storing up to 3 children inline with zero backing array allocation (`INITIAL_TAIL_CAPACITY = 6` on `4.13.2.25-SNAPSHOT`, holding up to 8 children in a 40-byte tail array), storing matched terminal leaves in place as raw `Token` references, and lazily materializing `TerminalNodeImpl` wrappers on first access (eager when parse listeners are attached, `setTrimParseTree(true)` is enabled, or `createTerminalNode` is overridden; cold tail/insert growth outlined to `SmallChildListOps`). On `4.13.2.25-SNAPSHOT`, grammars can also opt into **`-flat-cst`** (broadened to support non-escaping locals, args, context-free hooks, read-only token labels, and hybrid islands via `FlatCstBroadEligibilityHelper` + `FlatCstHybridSupport`, plus on-demand lossless `FlatCstTriviaIndex`, cutting parse allocation by `74.6%` and CST heap by `57.1%` vs. default `ParserRuleContext` / `treeOn`), **`-green-cst`** (incremental lossless `GreenCst` / `RedNode` / `RedCursor`), and **`-gen-ast` / `-ast-spec`** (immutable typed `<Grammar>Ast` + iterative `<Grammar>AstProjector`). See [Three-Way Distribution Comparison](antlr4-three-way-comparison.md) and [Optimized Fork Technical Reference](optimized-fork.md#parser-runtime-parse-trees-and-error-handling).

---

## Rule Element Labels

Use `=` to bind a token or rule reference to a named field on the generated context class:

```antlr
stat : 'return' value=e ';' # Return
     | 'break' ';'          # Break
     ;
```

Here `value` holds the `EContext` parse-tree node for rule `e` (including any `returns [...]` fields and child accessors):

```java
public static class ReturnContext extends StatContext {
    public EContext value;
    // ...
}
```

Use the `+=` list-label operator to collect repeated tokens or rule contexts into a `List` field:

```antlr
array : '{' el+=INT (',' el+=INT)* '}' ;
elist : exprs+=e (',' exprs+=e)* ;
```

```java
public static class ArrayContext extends ParserRuleContext {
    public List<Token> el = new ArrayList<Token>();
    // ... plus temporary INT field and List<? extends TerminalNode> INT() getter
}
public static class ElistContext extends ParserRuleContext {
    public List<EContext> exprs = new ArrayList<EContext>();
    // ... plus temporary e field and List<? extends EContext> e() getter
}
```

---

## Rule Elements

| Syntax | Description |
| --- | --- |
| `T` | Match token `T` at the current input position. Token names begin with an uppercase letter. |
| `T<text='...'>` | *(Fork feature, `4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`)* Match token `T` as a contextual soft keyword whose text equals the single-quoted literal without reserving it globally in the lexer (lowers to `_matchKw` or allow-listed `_kw`). |
| `'literal'` | Match the fixed string-literal token at the current input position. |
| `r` | Invoke parser rule `r` at the current input position. Parser rule names begin with a non-uppercase `NameStartChar` (typically a lowercase letter or caseless Unicode letter; see [lexicon.md](lexicon.md#identifiers)). |
| `r[args]` | Invoke parser rule `r` with target-language runtime arguments. |
| `r<A1, A2>` | *(Fork feature, `4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`)* Instantiate compile-time parameterized template rule `r` (or a `stdMacros` macro such as `separatedList<',', expr>`) with grammar arguments before ATN construction. |
| `{action}` | Execute an embedded target-language action at this point in the alternative, translating ANTLR attribute references such as `$x` and `$x.y`. |
| `{p}?` | Evaluate semantic predicate `p`. During prediction, `false` disables the surrounding alternative; during parsing, `false` throws `FailedPredicateException`. |
| `.` | Match any single token other than `EOF` (the wildcard operator). |

Use `~` to match any single token outside a token set: `~INT`, `~','`, or `~(INT|ID)`.

Alternatives, parser blocks, token references, and semantic predicates also accept options (`<assoc=right>`, `options { sll=true; }`, `ID<text='...'>`, `{...}?<fail='...'>`). See [Options](options.md).

---

## Subrules

Parser rules support parenthesized EBNF subrules (subrules cannot declare `locals` or `returns`; plain parenthesized choice blocks and the inner multi-alternative body of `(...)*`/`(...)+` loops accept `options { sll=true; }`):

| Syntax | Description |
| --- | --- |
| ![Choice subrule (x\|y\|z)](images/xyz.png) | `(x\|y\|z)` — Match one alternative once. Example: `returnType : (type \| 'void') ;` |
| ![Optional subrule (x\|y\|z)?](images/xyz_opt.png) | `(x\|y\|z)?` — Match zero or one time. Example: `classDeclaration : 'class' ID (typeParameters)? ('extends' type)? ('implements' typeList)? classBody ;` |
| ![Zero-or-more subrule (x\|y\|z)*](images/xyz_star.png) | `(x\|y\|z)*` — Match zero or more times. Example: `annotationName : ID ('.' ID)* ;` |
| ![One-or-more subrule (x\|y\|z)+](images/xyz_plus.png) | `(x\|y\|z)+` — Match one or more times. Example: `annotations : (annotation)+ ;` |

Suffix `?`, `*`, or `+` with `?` for nongreedy matching (`??`, `*?`, `+?`); see [Wildcard Operator and Nongreedy Subrules](wildcard.md). Parentheses may be omitted for a single element (`ID+`, `ids+=INT+`).

---

## Catching Exceptions and Error Recovery

By default, each generated Java parser rule wraps its body in `try / catch / finally` (in this fork's Java codegen, the default `catch` delegates to the compact `_recover(_localctx, re)` hook and rule methods carry `@RuleVersion(...)`):

```java
@RuleVersion(0)
public final RContext r() throws RecognitionException {
    RContext _localctx = _enter(new RContext(_ctx, getState()), 0, RULE_r);
    try {
        // rule body
    }
    catch (RecognitionException re) {
        _recover(_localctx, re);
    }
    finally {
        exitRule();
    }
    return _localctx;
}
```

To customize exception handling for a single rule, add `catch` and/or `finally` clauses after the rule's `;` (supplying any `catch` suppresses the default `RecognitionException` catch):

```antlr
r : ...
  ;
  catch[FailedPredicateException fpe] { ... }
  catch[RecognitionException e] { throw e; }
  finally { System.out.println("exit rule r"); }
```

`finally` runs immediately before `exitRule()` even when an exception occurs; `@after` runs only after a normal match, prior to `finally`.

### Parser Error Strategies in This Fork

* **`DefaultErrorStrategy`** (default) — Preserves standard ANTLR 4 recovery behavior while accelerating sync and panic-mode recovery with precomputed `ATNStaticSummary` bit vectors.
* **`BailErrorStrategy`** — Aborts parsing immediately by throwing `ParseCancellationException` (commonly used in Stage 1 of two-stage `SLL` → `LL` parsing; its `isSyncRequired()` returns `false`, skipping virtual `sync` on hot paths).
* **`ResilientErrorStrategy`** *(opt-in fork feature)* — Reduces error cascades on broken source files using customizable/cached `DelimiterRecoveryTable` (`4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`) structural anchors and panic-stop boundaries, an O(n) opener-stack delimiter-scoped recovery set, top-frame balanced `consumeUntil`, optional rule-condensed expected-token summaries, optional `minErrorDistance` cascade suppression, and optional compiled `ErrorMessageCatalog` (`.messages` workflow). Shares `Parser`'s zero-overhead `fastErrorHandler` sync fast path on `4.13.2.25-SNAPSHOT` (gated behind `anyResilientHandlerConstructed`).
* **`BoundedRepairErrorStrategy`** *(opt-in fork feature, `extends ResilientErrorStrategy`, `4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`)* — Bounded minimum-cost multi-token repair search inspired by CPCT+ (`DEFAULT_MAX_EDITS = 3`, `DEFAULT_SHIFT_HORIZON = 3`, `DEFAULT_MAX_EXPANDED_NODES = 256`, `DEFAULT_MAX_TOTAL_REPAIR_NODES_PER_PARSE = 16,384`) that finds minimal insert/delete/shift repair sequences within strict per-error and per-parse budgets before falling back to `ResilientErrorStrategy`. See [optimized-fork.md](optimized-fork.md#parser-runtime-parse-trees-and-error-handling) and [faq/error-handling.md](faq/error-handling.md).

### Exception Hierarchy

| Exception | Description |
| --- | --- |
| `RecognitionException` | Unchecked superclass (extends `RuntimeException`) recording offending token, input stream, ATN state, and rule invocation context. |
| `NoViableAltException` | The parser could not select a viable alternative from the remaining input. On static LL(1) reject certificates in this fork, `getStaticExpectedTokens()` exposes the precomputed expected token set. |
| `LexerNoViableAltException` | Lexer equivalent of `NoViableAltException`. |
| `InputMismatchException` | The current token does not match the expected token. |
| `FailedPredicateException` | A semantic predicate evaluated to `false` outside prediction during normal parsing. |

---

## Rule Attributes, Named Actions, and Fork Extensions

Rules can declare parameters, return values, and local variables—all stored as fields on the generated `ParserRuleContext` subclass:

```antlr
rulename[args] returns [retvals] locals [localvars] : ... ;
```

```antlr
// Return the argument plus the integer value of the INT token
add[int x] returns [int result] : '+=' INT { $result = $x + $INT.int; } ;
```

For the bundled Java target, `[...]` declarations use Java `Type name` syntax (optionally with initializers such as `[int x = 32, Map<String, String> m]`), parsed by [`ScopeParser.java`](../tool/src/org/antlr/v4/parse/ScopeParser.java) (see [`TestToolFeaturesAndOptimizations.java`](../tool/test/org/antlr/v4/tool/TestToolFeaturesAndOptimizations.java) and [`TestToolLegacyWavesAndParity.java`](../tool/test/org/antlr/v4/test/tool/TestToolLegacyWavesAndParity.java) for declaration parsing tests).

### Rule-Level Named Actions and Fork Annotations

Rules accept the following named actions and annotations after `args` / `returns` / `locals`:

* **`@init { ... }`** — Runs immediately before matching the rule body.
* **`@after { ... }`** — Runs immediately after a normal match (before `finally` / `exitRule()`).
* **`@version{N}`** *(fork feature)* — Emits `@RuleVersion(N)` on the generated rule method for compile-time (`RuleDependencyProcessor`) and runtime (`RuleDependencyChecker`) validation of `@RuleDependency` listeners/visitors.
* **`@leftfactor{ruleName}`** *(fork feature)* — Automatically left-factors a single common leading rule reference across alternatives while preserving valid-input parse trees (see [optimized-fork.md](optimized-fork.md#automated-left-factoring)).
* **`rule<P1, P2>` / `@inline` / `options { inline=true; }`** *(fork feature, `4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`)* — Declares a compile-time parameterized parser rule template expanded by `ParameterizedRuleExpander` before ATN construction (either synthesizing a mangled helper rule or inlining at each call site when marked `@inline` / `options { inline=true; }`, capped at `4,500 B` caller bytecode; see [options.md](options.md#rule-options)).
* **`options { baseContext=otherRule; }`** *(fork feature)* — Shares `otherRule`'s `ParserRuleContext` class across syntactic rule variants (see [options.md](options.md#rule-options)).

```antlr
@header { import java.util.*; } // JavaParser imports List/ArrayList by default, not Map/HashMap

row[String[] columns]
    returns [Map<String, String> values]
    locals [int col=0]
    @init {
        $values = new HashMap<String, String>();
    }
    @after {
        if ($values != null && !$values.isEmpty()) {
            System.out.println("values = " + $values);
        }
    }
    : ...
    ;
```

In generated Java code, rule arguments are passed as method parameters and copied into the context object. Generated rules enter their context via compact `Parser` hooks (delegating to `enterRule`): `_enter` (or `_enter1` for unlabeled single-alternative rules without `@init`); labeled multi-alternative rules without `args`, `locals`, `returns`, or `@init` may use deferred-entry hooks (`_enterDeferred`, `_enterDeferredAlt`, `_enterDeferredSyncAlt`, `_enterDeferredError`):

```java
@RuleVersion(0)
public final RowContext row(String[] columns) throws RecognitionException {
    RowContext _localctx = _enter(new RowContext(_ctx, getState(), columns), 2, RULE_row);
    ...
}
```

---

## Start Rules and `EOF`

Any parser rule may be called as a start rule. Start rules do **not** automatically consume the entire input—they stop as soon as they match one valid alternative:

```antlr
s : ID
  | ID '+'
  | ID '+' INT
  ;
```

That behavior is convenient for parsing a fragment (such as a single method inside an IDE), whereas rules meant to validate an entire file should terminate explicitly with `EOF`:

```antlr
config : element* ;      // matches empty prefix even on invalid input
file   : element* EOF ;  // forces the parser to consume the entire input
```
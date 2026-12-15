# Error Handling

## How do I perform semantic checking with ANTLR?

Keep your grammar focused on syntax and perform semantic validation (symbol resolution, type checking, range constraints, duplicate-declaration checks) in a post-parse pass using a [listener or visitor](../listeners.md)—or via `PureSemanticSpec.validateAlt(...)` when using [`ParserInterpreter` / `MSLLParserInterpreter`](../interpreters.md#post-parse-evaluation-with-puresemanticspecv). Report semantic errors through your application's diagnostic collector or `Parser.notifyErrorListeners(...)`. See also [How to implement error handling in ANTLR 4 (Stack Overflow)](https://stackoverflow.com/questions/21613421/how-to-implement-error-handling-in-antlr4/21615751#21615751).

---

## How do I reduce error cascades on broken input (`ResilientErrorStrategy`)?

`DefaultErrorStrategy` remains the default error strategy with frozen ANTLR 4 observable recovery semantics. For IDE, language-server, or compiler workloads where missing delimiters can otherwise trigger cascading syntax errors, this fork provides opt-in **`org.antlr.v4.runtime.ResilientErrorStrategy`** (never installed by default):

```java
parser.setErrorHandler(new ResilientErrorStrategy());
// Or pass `true` for rule-condensed expected-token summaries:
parser.setErrorHandler(new ResilientErrorStrategy(true));
```

Backed by package-private `StructuralTokens` (a lock-free weak cache deriving delimiter pairs and anchors once per vocabulary), `ResilientErrorStrategy` adds four targeted overrides over `DefaultErrorStrategy`:

1. Protects fixed literal anchors (`;`, `then`, `else`, `elif`, `elsif`, `elseif`, `end`, `catch`, `finally`, `do`, `fi`, `done`) and closing delimiters (`)`, `}`, `]`) with an unclosed matching opener on an active rule frame from `singleTokenDeletion`.
2. Computes a single-pass O(n) opener-stack delimiter-scoped `getErrorRecoverySet`.
3. Uses top-frame-only balanced `consumeUntil` (popping depth only when a closer matches the top expected closer).
4. Optionally emits rule-condensed expected-token summaries when constructed with `new ResilientErrorStrategy(true)`.

See [optimized-fork.md](../optimized-fork.md#parser-runtime-parse-trees-and-error-handling) for documented limitations and non-contractual opt-in status.

---

## What is `NoViableAltException.getStaticExpectedTokens()`?

When this fork's dense `ATN.Ll1Table` hits a static `0xFF` (`ATN.LL1_NO_VIABLE_ALT`) reject certificate on a multi-alternative, non-precedence, non-nullable decision, the thrown `NoViableAltException` populates `getStaticExpectedTokens()` with the precomputed over-approximate expected-token `IntervalSet` from `ATNStaticSummary.getStateNextTokens(decisionStateNumber)` while preserving default error-message formatting. Dynamic exceptions return `null` from `getStaticExpectedTokens()`.

---

## What should custom `ANTLRErrorStrategy` subclasses override in this fork?

Base `DefaultErrorStrategy` accelerates sync and panic-mode recovery with precomputed `ATNStaticSummary` bit vectors (`consumeUntilRecoveryBits`), and `ANTLRErrorStrategy` exposes two Java 8 default methods—`isSyncRequired()` (default `true`; `BailErrorStrategy` returns `false`) and `isReportMatchRequired()` (default `true`; `DefaultErrorStrategy` returns `false`)—so generated parsers can skip redundant virtual calls on hot paths:

* Custom implementations directly implementing `ANTLRErrorStrategy` automatically inherit `true` for both and need no changes.
* Subclasses of **`DefaultErrorStrategy`** that override `reportMatch` or `inErrorRecoveryMode` to run logic on every successful match should override `isReportMatchRequired()` to return `true`.
* Subclasses of **`BailErrorStrategy`** that override `sync` should override `isSyncRequired()` to return `true`.

See [API Compatibility and Subclass Contracts](../optimized-fork.md#api-compatibility-and-subclass-contracts). For diagnosing tricky ambiguities or parse failures on `.g4` grammars directly, see [`MSLLParserInterpreter` and `TestRig -msll`](../interpreters.md#msllparserinterpreter-and-testrig--msll) (`ConflictDeathTrace` / `getFarthestDeathTrace()`).

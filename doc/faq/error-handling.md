# Error Handling

## How do I write a custom error listener for a `Parser` vs. a `Lexer` in this fork?

Unlike upstream `org.antlr:4.13.2`—where `BaseErrorListener` implements a raw `ANTLRErrorListener` usable on both lexers and parsers—this fork (descending from `com.tunnelvisionlabs`) types **`ANTLRErrorListener<Symbol>` generically**, with **`BaseErrorListener implements ParserErrorListener` (`ANTLRErrorListener<Token>`) restricted to parsers only**:

* **For a `Parser`:** Subclass `BaseErrorListener` (using `<T extends Token>` on `syntaxError` and `SimulatorState` on `reportAttemptingFullContext` / `reportContextSensitivity`):
  ```java
  import org.antlr.v4.runtime.BaseErrorListener;
  import org.antlr.v4.runtime.RecognitionException;
  import org.antlr.v4.runtime.Recognizer;
  import org.antlr.v4.runtime.Token;

  public class MyParserErrorListener extends BaseErrorListener {
      @Override
      public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer,
                                                T offendingSymbol,
                                                int line,
                                                int charPositionInLine,
                                                String msg,
                                                RecognitionException e) {
          System.err.println("parser error " + line + ":" + charPositionInLine + " " + msg);
      }
  }
  // Usage:
  // parser.removeErrorListeners();
  // parser.addErrorListener(new MyParserErrorListener());
  ```
* **For a `Lexer`:** Do **not** pass a `BaseErrorListener` to `lexer.addErrorListener(...)` (it will not compile). Implement `ANTLRErrorListener<Integer>` (or `ANTLRErrorListener<Object>` for a shared listener usable on both lexers and parsers):
  ```java
  import org.antlr.v4.runtime.ANTLRErrorListener;
  import org.antlr.v4.runtime.RecognitionException;
  import org.antlr.v4.runtime.Recognizer;

  public class MyLexerErrorListener implements ANTLRErrorListener<Integer> {
      @Override
      public <T extends Integer> void syntaxError(Recognizer<T, ?> recognizer,
                                                  T offendingSymbol,
                                                  int line,
                                                  int charPositionInLine,
                                                  String msg,
                                                  RecognitionException e) {
          System.err.println("lexer error " + line + ":" + charPositionInLine + " " + msg);
      }
  }
  // Usage:
  // lexer.removeErrorListeners();
  // lexer.addErrorListener(new MyLexerErrorListener());
  ```

See the full [Migration Friction Matrix](../antlr4-three-way-comparison.md#52-migration-friction-matrix) for all upstream-vs-fork listener differences.

---

## How do I perform semantic checking with ANTLR?

Keep your grammar focused on syntax and perform semantic validation (symbol resolution, type checking, range constraints, duplicate-declaration checks) in a post-parse pass using a [listener or visitor](../listeners.md)—or via `PureSemanticSpec.validateAlt(...)` when using [`ParserInterpreter` / `MSLLParserInterpreter`](../interpreters.md#post-parse-evaluation-with-puresemanticspecv).

Report semantic errors through your application's diagnostic collector, or via the **3-argument** `parser.notifyErrorListeners(offendingToken, msg, null)` overload (avoid the 1-argument `parser.notifyErrorListeners(msg)` post-parse, because after parsing finishes `getCurrentToken()` points at `EOF` rather than the offending AST token). See also [How to implement error handling in ANTLR 4 (Stack Overflow)](https://stackoverflow.com/questions/21613421/how-to-implement-error-handling-in-antlr4/21615751#21615751) *(note: that Stack Overflow answer uses upstream `org.antlr` `BaseErrorListener` signatures; adapt them per the FAQ above for `me.sunlan`)*.

---

<a id="how-do-i-reduce-error-cascades-on-broken-input-resilienterrorstrategy"></a>

## How do I reduce error cascades on broken input (`ResilientErrorStrategy` & `BoundedRepairErrorStrategy`)?

`DefaultErrorStrategy` remains the default error strategy with frozen ANTLR 4 observable recovery semantics. For IDE, language-server, or compiler workloads where missing delimiters or localized typos can otherwise trigger cascading syntax errors, this fork provides two opt-in strategies (never installed by default):

```java
// Structural delimiter-aware recovery:
parser.setErrorHandler(new ResilientErrorStrategy());
// Or rule-condensed expected-token summaries + custom DelimiterRecoveryTable + compiled ErrorMessageCatalog (@since 4.13.2.25):
ResilientErrorStrategy resilient = new ResilientErrorStrategy(true, myDelimiterTable, myCatalog);
resilient.setMinErrorDistance(2); // optional cascade suppression
parser.setErrorHandler(resilient);

// Or bounded minimum-cost multi-token repair search (@since 4.13.2.25):
parser.setErrorHandler(new BoundedRepairErrorStrategy(true, myDelimiterTable, myCatalog));
```

Backed on `4.13.2.25-SNAPSHOT` by customizable or auto-cached **`DelimiterRecoveryTable`** (`@since 4.13.2.25`, with public `fromVocabulary(Vocabulary, int)` / `builder()` and package-private `DelimiterRecoveryTable.getCached(Vocabulary, int)` owning a 16-slot lock-free weak cache deriving defaults via package-private `StructuralTokens.fromVocabulary(...)`), `ResilientErrorStrategy` adds seven targeted overrides over `DefaultErrorStrategy`:

1. Protects fixed/registered anchors (`;`, `then`, `else`, `elif`, `elsif`, `elseif`, `end`, `catch`, `finally`, `do`, `fi`, `done`, or custom `DelimiterRecoveryTable` anchors) and closing delimiters (`)`, `}`, `]`, or custom pairs) with an unclosed matching opener on an active rule frame from `singleTokenDeletion`.
2. Computes a single-pass O(n) opener-stack delimiter-scoped `getErrorRecoverySet`.
3. Uses top-frame-only balanced `consumeUntil` (popping depth only when a closer matches the top expected closer, and honoring `DelimiterRecoveryTable.isPanicStopAnchor(int)`).
4. Optionally emits rule-condensed expected-token summaries (`condenseExpectedRules = true`), enforces `minErrorDistance`, and consults a compiled/custom `ErrorMessageCatalog` (`ErrorMessageContext`, `@since 4.13.2.25`).
5. **Continuation-token `reportNoViableAlternative` diagnostics (`@since 4.13.2.24`):** Appends expected continuations computed from static `0xFF` certificates or predicate-filtered dead-end ATN configurations.
6. **ATN-inferred missing-separator diagnostics (`@since 4.13.2.24`):** Recognizes missing separators in greedy non-precedence `(SEP elem)*` loops in `sync` / `reportInputMismatch` and emits `"missing <SEP> before <tok>"`.
7. **Non-precedence `STAR_LOOP_ENTRY` loop-stay recovery (`4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`):** When a non-nullable star-loop entry encounters multiple extraneous tokens before a loop element or follow token, `tryStarLoopEntryStay` synchronizes inside the loop rather than aborting the enclosing rule.

**`BoundedRepairErrorStrategy`** (`extends ResilientErrorStrategy`, `@since 4.13.2.25`) adds a bounded CPCT+-inspired minimum-cost multi-token repair search (`DEFAULT_MAX_EDITS = 3`, `DEFAULT_SHIFT_HORIZON = 3`, `DEFAULT_MAX_EXPANDED_NODES = 256`, `DEFAULT_MAX_TOTAL_REPAIR_NODES_PER_PARSE = 16,384`, configurable via setters) before falling back to `ResilientErrorStrategy`. On `4.13.2.25-SNAPSHOT`, exact `ResilientErrorStrategy` and `BoundedRepairErrorStrategy` instances also share `Parser`'s zero-overhead `fastErrorHandler` sync fast path on valid inputs (lazily gated behind `anyResilientHandlerConstructed` so neither class loads on default parses).

For declarative human-written syntax error messages, `4.13.2.25-SNAPSHOT` provides a Menhir-inspired `.messages` workflow (`-gen-error-messages <file>`, `-check-error-messages <file>` with optional `-require-full-coverage`, and `-compile-error-messages <file>` generating `<Grammar>ErrorMessages.java` implementing `ErrorMessageCatalog`; also supported via `antlr4-maven-plugin` parameters `<compileErrorMessages>`, `<checkErrorMessages>`, and `<requireFullCoverage>` — see [tool-options.md](../tool-options.md#-gen-error-messages--check-error-messages--compile-error-messages-and--require-full-coverage)).

For lexer errors and zero-table source-line caret formatting with full Unicode code-point escaping, `me.sunlan:4.13.2.24` (and later) also provides opt-in **`org.antlr.v4.runtime.LexerDiagnostics`** (`formatLexerError`, `escapeCodePoint`, `escapeText`, `getSourceLine`, `formatSourceCaret` — `0.00%` happy-path cost, leaving default `Lexer.notifyListeners` unchanged). See [optimized-fork.md](../optimized-fork.md#parser-runtime-parse-trees-and-error-handling) for documented limitations and non-contractual opt-in status.

---

## What is `NoViableAltException.getStaticExpectedTokens()`?

When this fork's dense `ATN.Ll1Table` hits a static `0xFF` reject certificate (package-private `ATN.LL1_NO_VIABLE_ALT = 0xFF`; exposed as `public static final int ATNStaticSummary.LL1_NO_VIABLE_ALT = -1` on `ATNStaticSummary` queries) on a multi-alternative, non-precedence, non-nullable decision, the thrown `NoViableAltException` populates `getStaticExpectedTokens()` with the precomputed over-approximate expected-token `IntervalSet` from `ATNStaticSummary.getStateNextTokens(decisionStateNumber)` while preserving default error-message formatting. Dynamic `NoViableAltException`s return `null` from `getStaticExpectedTokens()`—callers inspecting expected tokens should fall back to `e.getExpectedTokens()` when `getStaticExpectedTokens()` is `null`.

---

## What should custom `ANTLRErrorStrategy` subclasses override in this fork?

Base `DefaultErrorStrategy` accelerates sync and panic-mode recovery with precomputed `ATNStaticSummary` bit vectors (`consumeUntilRecoveryBits`), and `ANTLRErrorStrategy` exposes two Java 8 default methods—`isSyncRequired()` (default `true`; `BailErrorStrategy` returns `false`) and `isReportMatchRequired()` (default `true`; `DefaultErrorStrategy` returns `false`)—so generated parsers can skip redundant virtual calls on hot paths:

* Custom implementations directly implementing `ANTLRErrorStrategy` automatically inherit `true` for both and need no changes.
* Subclasses of **`DefaultErrorStrategy`** that override `reportMatch` or `inErrorRecoveryMode` to run logic on every successful match should override `isReportMatchRequired()` to return `true` (and if overriding `beginErrorCondition` / `endErrorCondition`, still delegate to `super` so `DefaultErrorStrategy`'s recovery-mode state and `Parser`'s fast-path checks stay in sync).
* Subclasses of **`BailErrorStrategy`** that override `sync` should override `isSyncRequired()` to return `true`.
* **Always install strategies via `parser.setErrorHandler(...)`:** Never assign `protected ANTLRErrorStrategy _errHandler` directly in a `Parser` subclass, because `setErrorHandler(...)` updates the cached fast-path flags (`fastErrorHandler`, `errorSyncEnabled`, `reportMatchRequired`) read by `Parser` and `ParserInterpreter`.

See [API Compatibility and Subclass Contracts](../optimized-fork.md#api-compatibility-and-subclass-contracts). For diagnosing tricky ambiguities or parse failures on `.g4` grammars directly, see [`MSLLParserInterpreter` and `TestRig -msll`](../interpreters.md#msllparserinterpreter-and-testrig--msll) (`ConflictDeathTrace` / `getFarthestDeathTrace()`), or run `org.antlr.v4.Tool -diag-ambiguity` (`@since 4.13.2.25`) for static ambiguity and SLL→LL counterexample witnesses.

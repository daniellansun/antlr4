# Parser and Lexer Interpreters

ANTLR 4 can parse input directly from a grammar's ATN without generating or compiling target-language source files. This is ideal for rapid grammar prototyping, dynamic grammars, IDE tooling, and interactive ambiguity diagnosis.

This optimized fork (`me.sunlan`, latest tag **`4.13.2.24`**, source line **`4.13.2.25-SNAPSHOT`**) provides **six** interpreter capabilities on Java 8+:

1. **`LexerInterpreter` & `ParserInterpreter`** (`org.antlr.v4.runtime`) — Fast single-stack ATN interpreters using ANTLR's ALL(\*) simulator.
2. **`GrammarParserInterpreter`** (`org.antlr.v4.tool`) — Tool-side subclass that records outer alternative numbers and supports ambiguous-tree extraction.
3. **`org.antlr.v4.gui.Interpreter`** (`@since 4.13.2.25`) — Zero-`javac` command-line grammar interpreter for combined `.g4` grammars or split `<Parser.g4> <Lexer.g4>` pairs (auto-swapping when the first file ends with `lexer.g4`), supporting `-tokens`, `-tree`, `-gui`, `-trace`, `-encoding`, and `-profile <filename.csv>`.
4. **`IncrementalParserInterpreter`** (`org.antlr.v4.runtime.incremental`, opt-in, `@since 4.13.2.25`) — Lossless incremental `GreenCst` interpreter pairing `IncrementalLexerSession` + `IncrementalParseSession` (`parseInitial`, `applyEdits`, `parseFresh`) for live IDE/LSP re-parsing without regenerating or compiling Java parser classes.
5. **`MSLLParserInterpreter` & `TestRig -msll`** (`org.antlr.v4.runtime.msll`, opt-in) — Copy-free, arena-backed multi-stack interpreter for exploring all parse trees of ambiguous grammars and inspecting `ConflictDeathTrace` failure diagnostics without running `javac`.
6. **`PureSemanticSpec<V>`** (`org.antlr.v4.runtime.tree`, opt-in) — Side-effect-free bottom-up post-parse semantic evaluation and validation via `parseAndEvaluate(...)` on both `ParserInterpreter` and `MSLLParserInterpreter`.

---

## Actions and Semantic Predicates in Interpreters

Because interpreters execute the grammar's ATN rather than compiled target-language methods, embedded action/predicate code behaves differently from generated recognizers:

* **`LexerInterpreter`:** Executes built-in lexer commands (`-> skip`, `-> channel(...)`, `-> mode(...)`, `-> pushMode(...)`, `-> popMode`, `-> type(...)`, `-> more`), but does **not** execute custom embedded `{ ... }` lexer actions or custom predicates unless overridden in a subclass.
* **`ParserInterpreter`:** Evaluates precedence predicates (`PrecedencePredicateTransition`) normally for left-recursive rules; dispatches `PredicateTransition` to `sempred(...)` (which returns `true` by default unless overridden) and `ActionTransition` to `action(...)` (a no-op unless overridden).
* **`MSLLParserInterpreter`:** Evaluates precedence predicates on each stack's precedence spine and skips `ActionTransition` edges without executing them. Unlike `ParserInterpreter`, it **refuses** any ATN containing a `PredicateTransition` before parsing starts—returning a failed `MSLLResult` (`isSuccess() == false`, `isInputExhausted() == false`) containing a `ConflictDeathTrace` rather than throwing—unless the caller passes an explicit `MSLLParserInterpreter.PredicateEvaluator` per call via `parse(startRuleIndex, predicateEvaluator)` or `parseAndEvaluate(startRuleIndex, spec, predicateEvaluator)`.
* **Post-parse semantic evaluation:** For both `ParserInterpreter` and `MSLLParserInterpreter`, you can attach a pure bottom-up evaluator/validator via `parseAndEvaluate(int startRuleIndex, PureSemanticSpec<V> spec)` instead of embedding target actions in the grammar.

---

## Using `LexerInterpreter` and `ParserInterpreter` in Java

### From In-Memory Grammar Strings

*(Note: `new LexerGrammar(String)` and `new Grammar(String, LexerGrammar)` declare the checked exception `org.antlr.runtime.RecognitionException`.)*

```java
LexerGrammar lg = new LexerGrammar(
    "lexer grammar L;\n" +
    "A : 'a' ;\n" +
    "B : 'b' ;\n" +
    "C : 'c' ;\n");
Grammar g = new Grammar(
    "parser grammar T;\n" +
    "s : (A|B)* C ;\n",
    lg);

LexerInterpreter lexEngine = lg.createLexerInterpreter(CharStreams.fromString("abac"));
CommonTokenStream tokens = new CommonTokenStream(lexEngine);
ParserInterpreter parser = g.createParserInterpreter(tokens);
ParseTree t = parser.parse(g.rules.get("s").index);
System.out.println(t.toStringTree(parser));
```

### From a Combined Grammar File

*(Note: `Grammar.load(fileName)` reports a tool error rather than throwing `IOException` if the grammar file is missing, which leads to a `NullPointerException` when constructing the grammar; ensure the path exists before calling `Grammar.load`.)*

```java
public static ParseTree parseCombined(String inputFileName,
                                      String combinedGrammarFileName,
                                      String startRule) throws IOException {
    Grammar g = Grammar.load(combinedGrammarFileName);
    CharStream input = CharStreams.fromFileName(inputFileName);
    LexerInterpreter lexEngine = g.createLexerInterpreter(input);
    CommonTokenStream tokens = new CommonTokenStream(lexEngine);
    ParserInterpreter parser = g.createParserInterpreter(tokens);
    ParseTree t = parser.parse(g.getRule(startRule).index);
    System.out.println("parse tree: " + t.toStringTree(parser));
    return t;
}
```

### From Separate Lexer and Parser Grammar Files

`Grammar.load(String)` accepts a single file path. For separate lexer and parser `.g4` files, choose based on whether the parser grammar declares `options { tokenVocab = ...; }`:

* **Parser grammar *without* `options { tokenVocab = ...; }`:** Load the `LexerGrammar` first, read the parser grammar text, and pass both to `new Grammar(parserGrammarFileName, parserText, lg, null)` (passing `parserGrammarFileName` preserves relative `import` resolution):
  ```java
  public static ParseTree parseSplitWithoutTokenVocab(String inputFileName,
                                                      String lexerGrammarFileName,
                                                      String parserGrammarFileName,
                                                      String startRule) throws Exception {
      LexerGrammar lg = (LexerGrammar) Grammar.load(lexerGrammarFileName);
      String parserText = new String(
          Files.readAllBytes(Paths.get(parserGrammarFileName)), StandardCharsets.UTF_8);
      Grammar pg = new Grammar(parserGrammarFileName, parserText, lg, null);

      CharStream input = CharStreams.fromFileName(inputFileName);
      LexerInterpreter lexEngine = lg.createLexerInterpreter(input);
      CommonTokenStream tokens = new CommonTokenStream(lexEngine);
      ParserInterpreter parser = pg.createParserInterpreter(tokens);
      ParseTree t = parser.parse(pg.getRule(startRule).index);
      System.out.println("parse tree: " + t.toStringTree(parser));
      return t;
  }
  ```
* **Parser grammar *with* `options { tokenVocab = MyLexer; }`:** During `new Grammar(...)`, `SemanticPipeline` unconditionally invokes `TokenVocabParser.load()` to read `MyLexer.tokens` from disk; if no `.tokens` file exists yet, ANTLR reports `error(114)` and aborts before constructing `pg.atn` (causing `createParserInterpreter` to throw `NullPointerException`). Either generate `MyLexer.tokens` first (so `Grammar.load(parserGrammarFileName)` resolves it directly from the working or `-lib` directory) or omit/strip the `tokenVocab` option before passing `lg` in memory.

> **Runtime enhancements in this fork:** `ParserInterpreter.parse(int)` uses a unified iterative ATN loop with `ClassValue` hook probing, a parallel reference/primitive parent stack (`ParserRuleContext[]` + `int[]`, avoiding `Tuple2` boxing on left-recursive rules), single-edge epsilon fast-forwarding, `tryFastLl1` fast paths, and an active-spine cycle guard that throws `IllegalStateException` on zero-consumption left-recursion cycles. For full-tool ambiguity analysis with outer alternative tracking, call `g.createGrammarParserInterpreter(tokens)` (`org.antlr.v4.tool.GrammarParserInterpreter`).

---

## Command-Line Grammar Interpreter (`org.antlr.v4.gui.Interpreter`, `@since 4.13.2.25`)

On `4.13.2.25-SNAPSHOT`, `org.antlr.v4.gui.Interpreter` runs `LexerInterpreter` + `GrammarParserInterpreter` directly from the command line without generating or compiling Java sources—supporting both combined `.g4` grammars and split `[XParser.g4 XLexer.g4]` pairs (auto-swapping when the first filename ends with `lexer.g4` case-insensitively, and wiring the split parser directly to the in-memory lexer vocabulary without needing a pre-generated `.tokens` file):

```bash
# Combined grammar
java -cp "$ANTLR4_CP" org.antlr.v4.gui.Interpreter \
  Hello.g4 r -tokens -tree -trace input.txt

# Split parser + lexer grammars with CSV profiling
java -cp "$ANTLR4_CP" org.antlr.v4.gui.Interpreter \
  MyParser.g4 MyLexer.g4 prog -encoding UTF-8 -profile profile.csv input.txt
```

Supported flags: `-tokens`, `-tree`, `-gui`, `-encoding <name>`, `-trace`, and `-profile <filename.csv>` (using `Interpreter.profilerColumnNames`). Omitting `input-filename` reads from `stdin`.

---

## `MSLLParserInterpreter` and `TestRig -msll`

*Opt-in fork feature (introduced in `4.13.2.22`)*

`org.antlr.v4.runtime.msll.MSLLParserInterpreter` implements a copy-free, arena-backed multi-stack parser interpreter inspired by MSLL (*arXiv:2609.19063*). It is never installed as `Parser`'s default interpreter and does not affect generated recognizers.

### Interactive CLI Usage (`TestRig -msll`)

Pass `-msll` together with a **combined `.g4` grammar** (or a standalone lexer `.g4` grammar with start rule `tokens`) to `org.antlr.v4.gui.TestRig` (`grun`) to parse input directly without generating or compiling Java sources (using `$ANTLR4_CP` containing `me.sunlan:antlr4:4.13.2.24` and its Maven dependencies; see [getting-started.md](getting-started.md#command-line-setup-organtlrv4tool-and-testrig)):

```bash
java -cp "$ANTLR4_CP" \
  org.antlr.v4.gui.TestRig AmbigExpr.g4 expr -msll -tree -diagnostics input.txt
```

* **Grammar scope:** `-msll` requires a grammar filename ending in `.g4` (otherwise it prints a usage error and exits without loading compiled classes) and calls `g.createLexerInterpreter(input)` directly, so it works on **combined `.g4` grammars** (or pure lexer `.g4` grammars with start rule `tokens`) and throws `IllegalStateException` on separate `parser grammar` `.g4` files (for split grammars, wire `LexerInterpreter` + `pg.createMSLLParserInterpreter(tokens)` programmatically).
* **Supported vs. ignored flags:** In `-msll` mode, `TestRig` honors `-tokens`, `-tree` (printing every distinct parse tree in `MSLLResult.getTrees()`, numbered when `result.isAmbiguous()` is `true`), `-diagnostics` (printing summary telemetry `trees`, `forks`, `peakStacks`, `arenaEvents`, `success`, `truncated` followed by each `ConflictDeathTrace`), and `-encoding`. Flags `-gui`, `-ps`, `-trace`, and `-SLL` are ignored in `-msll` mode.

### Programmatic API

```java
Grammar g = Grammar.load("AmbigExpr.g4");
LexerInterpreter lexer = g.createLexerInterpreter(CharStreams.fromString("1 + 2 + 3"));
CommonTokenStream tokens = new CommonTokenStream(lexer);
tokens.fill();

MSLLParserInterpreter msll = g.createMSLLParserInterpreter(tokens);
msll.setMaxActiveStacks(4096); // configurable safety cap (default: 4096)

MSLLResult<Void> result = msll.parse(g.getRule("expr").index);
if (result.isSuccess()) {
    for (ParserRuleContext tree : result.getTrees()) {
        // MSLLParserInterpreter does not extend Parser, so pass rule names explicitly:
        System.out.println(tree.toStringTree(Arrays.asList(g.getRuleNames())));
    }
}
else {
    ConflictDeathTrace farthest = result.getFarthestDeathTrace();
    System.err.println("Parse failed (exhausted=" + result.isInputExhausted()
        + ", truncated=" + result.isTruncated() + "): " + farthest);
}
```

Key design guarantees of `MSLLParserInterpreter`:
* **Exact 5-component stack merge:** Duplicate stacks are merged in `MsllStepMergeTable` only when all five components `(atnState, callSpine, precSpine, inputIndex, treeEventHead)` match—preventing false diamond ambiguities while never collapsing distinct parse trees.
* **Automatic EOF/exhaustion check:** Unlike `ParserInterpreter` (which succeeds on prefixes unless the start rule references `EOF`), `MSLLParserInterpreter` automatically requires full-input EOF exhaustion without needing an explicit `EOF` token in the start rule, and `MSLLResult.isSuccess()` requires `!isTruncated() && isInputExhausted() && !getTrees().isEmpty()`.
* **Per-call predicate safety gate:** Grammars containing `PredicateTransition` are refused up front—returning a failed `MSLLResult` (`isSuccess() == false`, `isInputExhausted() == false`) with a `ConflictDeathTrace` (`"semantic predicate not supported"`) rather than throwing—unless you pass an explicit `MSLLParserInterpreter.PredicateEvaluator` via `msll.parse(startRuleIndex, predicateEvaluator)` or `msll.parseAndEvaluate(startRuleIndex, spec, predicateEvaluator)`.
* **Compact tree event arena:** Tree events are recorded in a 3-int (`12 B`) `MsllEventArena` and materialized into standard `ParserRuleContext` trees only for surviving parses.

---

## Post-Parse Evaluation with `PureSemanticSpec<V>`

Both `ParserInterpreter` and `MSLLParserInterpreter` provide `parseAndEvaluate(int startRuleIndex, PureSemanticSpec<V> spec)` for bottom-up semantic evaluation and dynamic validation strictly **after** parse-tree materialization (no speculative rollback):

```java
final int INT = g.getTokenType("INT");

PureSemanticSpec<Integer> evaluator = new PureSemanticSpec<Integer>() {
    @Override
    public Integer onTerminal(Token token) {
        return token.getType() == INT ? Integer.valueOf(token.getText()) : 0;
    }

    @Override
    public Integer reduceAlt(int ruleIndex, int altNum, List<Integer> childValues, List<Token> tokens) {
        // childValues has one entry per direct child in order (both child rules and onTerminal(tok));
        // tokens contains only the direct terminal tokens of this rule node.
        return childValues.isEmpty() ? 0 : childValues.get(0);
    }
};

Integer value = parserInterpreter.parseAndEvaluate(startRuleIndex, evaluator);
// Or across all surviving ambiguous parses in MSLL:
MSLLResult<Integer> msllResult = msll.parseAndEvaluate(startRuleIndex, evaluator);
List<Integer> values = msllResult.getValues();
```

Override `PureSemanticSpec.validateAlt(int ruleIndex, int altNum, List<V> childValues, List<Token> tokens)` to reject semantically invalid alternatives during post-parse reduction. Note three important runtime semantics:

* **`altNum` is `0` (`ATN.INVALID_ALT_NUMBER`) on plain interpreters:** Both `ParserInterpreter` and `MSLLParserInterpreter` build plain `InterpreterRuleContext` nodes whose `getAltNumber()` returns `0`. Only `GrammarParserInterpreter` (which creates `GrammarInterpreterRuleContext` recording `outerAltNum`) or a custom `ParserInterpreter` subclass overriding `createInterpreterRuleContext` populates a non-zero `altNum`. Dispatch on `ruleIndex`, `childValues`, and `tokens` when targeting `ParserInterpreter` or `MSLLParserInterpreter`.
* **Different `validateAlt(...) == false` behaviors:** `ParserInterpreter.parseAndEvaluate` **throws `IllegalStateException`**, whereas `MSLLParserInterpreter.parseAndEvaluate` **filters out** the rejected tree from `getTrees()` / `getValues()` and records a `ConflictDeathTrace` (`"PureSemanticSpec.validateAlt rejected"`)—leaving `isSuccess() == false` (while `isInputExhausted()` stays `true`) if every candidate tree is rejected.
* **Traversal order:** On `4.13.2.25-SNAPSHOT`, `Trees.evaluatePureTree` / `tryEvaluatePureTree` walk the materialized tree **iteratively** using an explicit heap stack (`PureEvalFrame<V>[]`, stack-safe on deeply nested parse trees; tag `4.13.2.24` walked recursively). Since `4.13.2.24`, `ParseTreeWalker.DEFAULT` recurses to depth 64 and then spills to `walkIterative` (backed by `SmallChildListWalker` on `4.13.2.25-SNAPSHOT`), and `IterativeParseTreeWalker` (`@since 4.13.2.24`) always uses the iterative heap stack. Tag `4.13.2.23` walked `ParseTreeWalker.DEFAULT` entirely on an `ArrayDeque` and did not ship `IterativeParseTreeWalker`.

---

## Incremental `GreenCst` Interpreter (`IncrementalParserInterpreter`, `@since 4.13.2.25`)

*Opt-in fork feature (`org.antlr.v4.runtime.incremental`, `@since 4.13.2.25`)*

`IncrementalParserInterpreter` pairs an `IncrementalLexerSession` and an `IncrementalParseSession` over a `Lexer` (for example, `LexerInterpreter`) and a parser `ATN` to construct and incrementally re-parse lossless [`GreenCst`](../runtime/Java/src/org/antlr/v4/runtime/tree/green/GreenCst.java) trees (`parseInitial(CharStream, int)`, `applyEdits(CharStream, EditMap, int)`, and `parseFresh(CharStream, int)`) without running `javac`. Callers can traverse immutable `GreenCst` nodes via `RedNode` / `RedCursor` with full leading/trailing trivia preserved, or use generated `-green-cst` parser entries (`GreenCstParserDriver`) for compiled recognizers.

---

## Interpreter Data Files (`.interp`)

Whenever `org.antlr.v4.Tool` generates code for a grammar, it also emits `<Grammar>.interp` (and `<Grammar>Lexer.interp` for combined grammars) containing token literals, symbolic names, rule names, and the serialized ATN (plus channel names and lexer modes for lexer `.interp` files). Programmatically, `public static String Tool.generateInterpreterData(Grammar)` (`@since 4.13.2.25`, `4.13.2.25-SNAPSHOT`) returns the formatted `.interp` text in memory for a compiled `Grammar` without writing to disk.

* External/non-Java runtimes without the Java `tool` JAR can load `.interp` files directly to construct `LexerInterpreter` and `ParserInterpreter`.
* In this Java runtime, `org.antlr.v4.runtime.misc.InterpreterDataReader` parses `.interp` files into `InterpreterDataReader.InterpreterData` (note: its fields are currently package-private to `org.antlr.v4.runtime.misc`; Java applications typically either depend on `me.sunlan:antlr4` to load grammars via `Grammar.load(...)` or pass an existing recognizer's `Vocabulary`, `ruleNames`, and `ATN` directly to `new ParserInterpreter(...)` / `new MSLLParserInterpreter(...)`).
* **ATN `varint32` auto-promotion and read-only ATN v4 `.interp` auto-detection (`4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`):** Grammars exceeding 16-bit ATN v3 integer limits (`> 65,535` non-sentinel counts/slots such as states, rules, modes, decisions, token types, edges, or sets; or `>= 65,535` / max `65,534` for sentinel-aliased fields such as `ruleIndex`, `ruleToTokenType`, `actionIndex`, and lexer action args) automatically promote to the zero-`\u0000` 31-bit `varint32` ATN v3 extension (`ADDED_VARINT32_ENCODING`), preserving 100% byte-identical v3 `.interp` output for all standard-sized grammars. `InterpreterDataReader` and `ATNDeserializer` (`deserialize(int[])`, `decodeIntsEncodedAs16BitWords`, `encodeIntsWith16BitWords`) also auto-detect and read upstream `org.antlr:4.13.2` ATN v4 `.interp` files and `int[]` streams read-only without changing this fork's default v3 emitter.

---

## Reference Tests

* [TestParserInterpreter.java](../tool/test/org/antlr/v4/test/tool/TestParserInterpreter.java)
* [TestGrammarParserInterpreter.java](../tool/test/org/antlr/v4/test/tool/TestGrammarParserInterpreter.java)
* [TestMSLLParserInterpreter.java](../runtime/Java/test/org/antlr/v4/runtime/msll/TestMSLLParserInterpreter.java)

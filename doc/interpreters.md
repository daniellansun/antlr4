# Parser and Lexer Interpreters

ANTLR 4 can parse input directly from a grammar's ATN without generating or compiling target-language source files. This is ideal for rapid grammar prototyping, dynamic grammars, IDE tooling, and interactive ambiguity diagnosis.

This optimized fork (`4.13.2.22`, `me.sunlan`) provides **four** interpreter capabilities on Java 8+:

1. **`LexerInterpreter` & `ParserInterpreter`** (`org.antlr.v4.runtime`) — Fast single-stack ATN interpreters using ANTLR's ALL(\*) simulator.
2. **`GrammarParserInterpreter`** (`org.antlr.v4.tool`) — Tool-side subclass that records outer alternative numbers and supports ambiguous-tree extraction.
3. **`MSLLParserInterpreter` & `TestRig -msll`** (`org.antlr.v4.runtime.msll`, opt-in) — Copy-free, arena-backed multi-stack interpreter for exploring all parse trees of ambiguous grammars and inspecting `ConflictDeathTrace` failure diagnostics without running `javac`.
4. **`PureSemanticSpec<V>`** (`org.antlr.v4.runtime.tree`, opt-in) — Side-effect-free bottom-up post-parse semantic evaluation and validation via `parseAndEvaluate(...)` on both `ParserInterpreter` and `MSLLParserInterpreter`.

---

## Actions and Semantic Predicates in Interpreters

Because interpreters execute the grammar's ATN rather than compiled target-language methods, embedded action/predicate code behaves differently from generated recognizers:

* **`LexerInterpreter`:** Executes built-in lexer commands (`-> skip`, `-> channel(...)`, `-> mode(...)`, `-> pushMode(...)`, `-> popMode`, `-> type(...)`, `-> more`), but does **not** execute custom embedded `{ ... }` lexer actions or custom predicates unless overridden in a subclass.
* **`ParserInterpreter`:** Evaluates precedence predicates (`PrecedencePredicateTransition`) normally for left-recursive rules; dispatches `PredicateTransition` to `sempred(...)` (which returns `true` by default unless overridden) and `ActionTransition` to `action(...)` (a no-op unless overridden).
* **`MSLLParserInterpreter`:** Evaluates precedence predicates on each stack's precedence spine and skips `ActionTransition` edges without executing them. Unlike `ParserInterpreter`, it **refuses** any ATN containing a `PredicateTransition` before parsing starts unless the caller provides an explicit `MSLLParserInterpreter.PredicateEvaluator`—preventing silent mis-parses on predicate-dependent grammars.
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

`Grammar.load(String)` accepts a single file path. For separate lexer and parser `.g4` files, read the parser grammar text and pass the loaded `LexerGrammar` to `new Grammar(String grammarText, LexerGrammar tokenVocabSource)`:

```java
public static ParseTree parseSplit(String inputFileName,
                                   String lexerGrammarFileName,
                                   String parserGrammarFileName,
                                   String startRule) throws Exception {
    LexerGrammar lg = (LexerGrammar) Grammar.load(lexerGrammarFileName);
    String parserText = new String(
        Files.readAllBytes(Paths.get(parserGrammarFileName)), StandardCharsets.UTF_8);
    Grammar pg = new Grammar(parserText, lg);

    CharStream input = CharStreams.fromFileName(inputFileName);
    LexerInterpreter lexEngine = lg.createLexerInterpreter(input);
    CommonTokenStream tokens = new CommonTokenStream(lexEngine);
    ParserInterpreter parser = pg.createParserInterpreter(tokens);
    ParseTree t = parser.parse(pg.getRule(startRule).index);
    System.out.println("parse tree: " + t.toStringTree(parser));
    return t;
}
```

> **Runtime enhancements in this fork:** `ParserInterpreter.parse(int)` uses a unified iterative ATN loop with `ClassValue` hook probing, a parallel reference/primitive parent stack (`ParserRuleContext[]` + `int[]`, avoiding `Tuple2` boxing on left-recursive rules), single-edge epsilon fast-forwarding, `tryFastLl1` fast paths, and an active-spine cycle guard that throws `IllegalStateException` on zero-consumption left-recursion cycles. For full-tool ambiguity analysis with outer alternative tracking, call `g.createGrammarParserInterpreter(tokens)` (`org.antlr.v4.tool.GrammarParserInterpreter`).

---

## `MSLLParserInterpreter` and `TestRig -msll`

*Opt-in fork feature (introduced in `4.13.2.22`)*

`org.antlr.v4.runtime.msll.MSLLParserInterpreter` implements a copy-free, arena-backed multi-stack parser interpreter inspired by MSLL (*arXiv:2609.19063*). It is never installed as `Parser`'s default interpreter and does not affect generated recognizers.

### Interactive CLI Usage (`TestRig -msll`)

Pass `-msll` together with a `.g4` grammar file to `org.antlr.v4.gui.TestRig` (`grun`) to parse input directly without generating or compiling Java sources (using `$ANTLR4_CP` containing `me.sunlan:antlr4:4.13.2.22` and its Maven dependencies; see [getting-started.md](getting-started.md#command-line-setup-organtlrv4tool-and-testrig)):

```bash
java -cp "$ANTLR4_CP" \
  org.antlr.v4.gui.TestRig AmbigExpr.g4 expr -msll -tree -diagnostics input.txt
```

* With `-tree`, `TestRig` prints every distinct parse tree returned by `MSLLResult.getTrees()` (numbering them when `result.isAmbiguous()` is `true`).
* With `-diagnostics`, `TestRig` prints summary telemetry (`trees`, `forks`, `peakStacks`, `arenaEvents`, `success`, `truncated`) followed by each `ConflictDeathTrace`.
* `-msll` requires a grammar filename ending in `.g4` (otherwise it prints a usage error and exits without loading compiled classes).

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
* **Explicit EOF/exhaustion check:** `MSLLResult.isSuccess()` requires `!isTruncated() && isInputExhausted() && !getTrees().isEmpty()`.
* **Predicate safety gate:** Grammars containing `PredicateTransition` are rejected up front unless a `MSLLParserInterpreter.PredicateEvaluator` is registered.
* **Compact tree event arena:** Tree events are recorded in a 3-int (`12 B`) `MsllEventArena` and materialized into standard `ParserRuleContext` trees only for surviving parses.

---

## Post-Parse Evaluation with `PureSemanticSpec<V>`

Both `ParserInterpreter` and `MSLLParserInterpreter` provide `parseAndEvaluate(int startRuleIndex, PureSemanticSpec<V> spec)` for bottom-up semantic evaluation and dynamic validation strictly **after** parse-tree materialization (no speculative rollback):

```java
PureSemanticSpec<Integer> evaluator = new PureSemanticSpec<Integer>() {
    @Override
    public Integer onTerminal(Token token) {
        return token.getType() == INT ? Integer.valueOf(token.getText()) : 0;
    }

    @Override
    public Integer reduceAlt(int ruleIndex, int altNum, List<Integer> childValues, List<Token> tokens) {
        // Combine child semantic values and direct terminal tokens into a result for this rule node
        return childValues.isEmpty() ? 0 : childValues.get(0);
    }
};

Integer value = parserInterpreter.parseAndEvaluate(startRuleIndex, evaluator);
// Or across all surviving ambiguous parses in MSLL:
MSLLResult<Integer> msllResult = msll.parseAndEvaluate(startRuleIndex, evaluator);
List<Integer> values = msllResult.getValues();
```

Override `PureSemanticSpec.validateAlt(int ruleIndex, int altNum, List<V> childValues, List<Token> tokens)` to reject semantically invalid alternatives during post-parse reduction.

---

## Interpreter Data Files (`.interp`)

Whenever `org.antlr.v4.Tool` generates code for a grammar, it also emits `<Grammar>.interp` (and `<Grammar>Lexer.interp` for combined grammars) containing token literals, symbolic names, rule names, and the serialized ATN (plus channel names and lexer modes for lexer `.interp` files).

* External/non-Java runtimes without the Java `tool` JAR can load `.interp` files directly to construct `LexerInterpreter` and `ParserInterpreter`.
* In this Java runtime, `org.antlr.v4.runtime.misc.InterpreterDataReader` parses `.interp` files into `InterpreterDataReader.InterpreterData` (note: its fields are currently package-private to `org.antlr.v4.runtime.misc`; Java applications typically either depend on `me.sunlan:antlr4` to load grammars via `Grammar.load(...)` or pass an existing recognizer's `Vocabulary`, `ruleNames`, and `ATN` directly to `new ParserInterpreter(...)` / `new MSLLParserInterpreter(...)`).

---

## Reference Tests

* [TestParserInterpreter.java](../tool/test/org/antlr/v4/test/tool/TestParserInterpreter.java)
* [TestGrammarParserInterpreter.java](../tool/test/org/antlr/v4/test/tool/TestGrammarParserInterpreter.java)
* [TestMSLLParserInterpreter.java](../runtime/Java/test/org/antlr/v4/runtime/msll/TestMSLLParserInterpreter.java)
